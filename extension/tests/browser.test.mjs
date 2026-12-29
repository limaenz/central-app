import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { chromium } from "playwright";

const fixture = new URL("../fixtures/", import.meta.url);
const scripts = ["contract.js", "content.js"];
const origin = "http://127.0.0.1:8766";
const teamId = "teams:19%3Apiloto01%40thread.v2";
const secondTeamId = "teams:19%3Apiloto02%40thread.v2";
const mailId = "outlook:AAMkAGFicticio01";

async function launch(callback) {
  const browser = await chromium.launch({
    executablePath: process.env.CENTRAL_TEST_CHROMIUM || undefined,
    headless: true
  });
  try {
    await callback(browser);
  } finally {
    await browser.close();
  }
}

async function page(browser, name, pageOrigin = origin) {
  const tab = await browser.newPage();
  await tab.route("**/*", async (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== pageOrigin || !/^\/(teams|outlook)\.(html|js)$/.test(url.pathname)) {
      await route.abort();
      return;
    }
    await route.fulfill({
      body: await readFile(new URL(url.pathname.slice(1), fixture), "utf8"),
      contentType: url.pathname.endsWith(".html") ? "text/html; charset=utf-8" : "text/javascript; charset=utf-8"
    });
  });
  await tab.goto(`${pageOrigin}/${name}.html`);
  await tab.evaluate(() => {
    globalThis.CentralConfig = { fixtureAllowed: true };
    globalThis.snapshots = [];
    globalThis.chrome = {
      runtime: {
        id: "fixture-ext",
        sendMessage: async message => globalThis.snapshots.push(message.snapshot),
        onMessage: {
          addListener(listener) {
            globalThis.extensionMessage = message => new Promise(resolve => {
              listener(message, { id: "fixture-ext" }, resolve);
            });
          }
        }
      }
    };
  });
  for (const file of scripts) {
    await tab.addScriptTag({ content: await readFile(new URL(`../${file}`, import.meta.url), "utf8") });
  }
  await tab.evaluate(source => globalThis.extensionMessage({ central: "start", name: source }), name);
  return tab;
}

function command(tab, id, action, fields = {}) {
  return tab.evaluate(message => globalThis.extensionMessage({
    central: "command", command: message
  }), { type: "command", requestId: "fixture-1", action, id, ...fields });
}

test("Chromium reads Teams pages and sends only to the selected stable conversation", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "teams");
    const [snapshot] = await tab.evaluate(() => globalThis.snapshots);
    assert.equal(snapshot.state, "ready");
    assert.deepEqual(snapshot.items.map(item => item.id), [teamId, secondTeamId]);
    assert.deepEqual(snapshot.items.map(item => item.title), ["Ana", "Ana"]);
    const recent = await command(tab, teamId, "history");
    assert.equal(recent.ok, true);
    assert.equal(recent.result.messages.length, 25);
    assert.equal(recent.result.before, "hist03");
    const earlier = await command(tab, teamId, "history", { before: recent.result.before });
    assert.deepEqual(earlier.result.messages.map(item => item.id), ["hist00", "hist01", "hist02"]);
    const older = await command(tab, teamId, "history", { before: earlier.result.before });
    assert.deepEqual(older.result.messages.map(item => item.id), ["older1"]);
    const result = await command(tab, secondTeamId, "reply", { text: "Confirmado. Obrigado!" });
    assert.deepEqual(result, { ok: true, result: { state: "sent" } });
    assert.equal(await tab.locator("main").getAttribute("data-conversation-id"), "19:piloto02@thread.v2");
    assert.equal(await tab.locator('main [data-tid="message-body"]').last().textContent(), "Confirmado. Obrigado!");
  });
});

test("Chromium leaves Outlook read-only and refuses a conflicting Teams destination", async () => {
  await launch(async (browser) => {
    const outlook = await page(browser, "outlook");
    const mail = await command(outlook, mailId, "history");
    assert.equal(mail.ok, true);
    assert.equal(mail.result.messages[0].text, "Texto fictício da ata.");
    const forbidden = await command(outlook, mailId, "reply", { text: "Esse envio é proibido" });
    assert.equal(forbidden.ok, false);
    assert.match(forbidden.error, /read-only/);
    assert.equal(await outlook.locator("main").getAttribute("data-failed"), null);
    const teams = await page(browser, "teams");
    await teams.evaluate(() => {
      const original = document.querySelector('[data-conversation-id="19:piloto02@thread.v2"]');
      original.after(original.cloneNode(true));
    });
    const ambiguous = await command(teams, secondTeamId, "reply", { text: "Não envie este texto" });
    assert.equal(ambiguous.result.state, "failed");
    assert.equal(await teams.locator("main").getAttribute("data-conversation-id"), "19:piloto01@thread.v2");
    assert.equal(await teams.locator('main [data-is-own="true"]').count(), 14);
    await teams.evaluate(() => {
      document.querySelector("main").dataset.chatId = "19:piloto02@thread.v2";
    });
    const conflicting = await command(teams, teamId, "reply", { text: "Também não envie" });
    assert.equal(conflicting.result.state, "failed");
    assert.equal(await teams.locator('main [data-is-own="true"]').count(), 14);
  });
});

test("a matching Teams message outside an own-message wrapper leaves delivery uncertain", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      globalThis.clicks = 0;
      const panel = document.querySelector("main");
      panel.classList.add("fui-ChatMyMessage");
      document.querySelector('[data-tid="send-message-button"]').addEventListener("click", event => {
        globalThis.clicks++;
        event.stopImmediatePropagation();
        const composer = panel.querySelector('[data-tid="sendbox"]');
        const wrapper = document.createElement("div");
        wrapper.setAttribute("data-testid", "message-wrapper");
        const message = document.createElement("div");
        message.setAttribute("data-tid", "chat-pane-item");
        message.setAttribute("data-message-id", "incoming-same-text");
        message.setAttribute("data-timestamp", new Date().toISOString());
        const value = document.createElement("div");
        value.setAttribute("data-tid", "message-body");
        value.textContent = composer.value ?? composer.textContent;
        message.append(value);
        wrapper.append(message);
        composer.before(wrapper);
        if (typeof composer.value === "string") composer.value = "";
        else composer.textContent = "";
      }, { capture: true });
    });
    const result = await command(tab, teamId, "reply", { text: "Envio a verificar" });
    assert.equal(result.ok, true);
    assert.equal(result.result.state, "uncertain");
    assert.equal(await tab.evaluate(() => globalThis.clicks), 1);
    assert.equal(await tab.locator('[data-message-id="incoming-same-text"]').textContent(), "Envio a verificar");
  });
});

test("a Teams CKEditor reply uses plain text paste and still validates its destination", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      document.body.innerHTML = `
        <div role="tree" data-tid="simple-collab-dnd-rail">
          <div role="treeitem" data-testid="list-item" data-item-type="chat"
               data-fui-tree-item-value="folder/48:notes"><span role="text">Notas</span></div>
        </div>
        <div data-tid="message-pane-layout">
          <div class="ck-editor__editable" data-tid="ckeditor" contenteditable="true"></div>
          <button data-tid="sendMessageCommands-send" data-track-thread-id="48:notes" disabled>Enviar</button>
        </div>`;
      document.execCommand = () => false;
      const editor = document.querySelector('[data-tid="ckeditor"]');
      const send = document.querySelector('button');
      globalThis.clicks = 0;
      editor.addEventListener("paste", event => {
        event.preventDefault();
        editor.textContent = event.clipboardData.getData("text/plain");
        send.dataset.tid = "newMessageCommands-send";
        send.disabled = false;
      });
      send.addEventListener("click", () => {
        globalThis.clicks++;
        const wrapper = document.createElement("div");
        wrapper.setAttribute("data-testid", "message-wrapper");
        const own = document.createElement("div");
        own.className = "fui-ChatMyMessage";
        const time = document.createElement("time");
        time.dateTime = new Date().toISOString();
        const message = document.createElement("div");
        message.setAttribute("data-tid", "chat-pane-message");
        message.setAttribute("data-mid", "test-message-1");
        const value = document.createElement("div");
        value.setAttribute("data-message-content", "");
        value.textContent = editor.textContent;
        message.append(value);
        own.append(time, message);
        wrapper.append(own);
        editor.before(wrapper);
        editor.textContent = "";
      });
    });
    const notesId = "teams:48%3Anotes";
    const editor = tab.locator('[data-tid="ckeditor"]');
    await editor.fill("Rascunho local");
    const blocked = await command(tab, notesId, "reply", { text: "Confirmação fictícia." });
    assert.equal(blocked.result.state, "failed");
    assert.equal(await editor.textContent(), "Rascunho local");
    assert.equal(await tab.evaluate(() => globalThis.clicks), 0);
    await editor.fill("");
    const result = await command(tab, notesId, "reply", { text: "Confirmação fictícia." });
    assert.deepEqual(result, { ok: true, result: { state: "sent" } });
    await tab.evaluate(() => {
      const editor = document.querySelector('[data-tid="ckeditor"]');
      editor.addEventListener("paste", () => {
        document.querySelector('button').dataset.trackThreadId = "19:outra01@thread.v2";
      }, { once: true });
    });
    const changed = await command(tab, notesId, "reply", { text: "Não enviar." });
    assert.equal(changed.result.state, "failed");
    assert.equal(await tab.evaluate(() => globalThis.clicks), 1);
  });
});

test("Teams dates the verified last message without changing the chat event", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "teams");
    const notesId = "teams:48%3Anotes";
    await tab.evaluate(() => {
      history.replaceState(null, "", "?chatId=48%3Anotes");
      document.body.innerHTML = `
        <div role="tree" data-tid="simple-collab-dnd-rail">
          <div role="treeitem" data-testid="list-item" data-item-type="chat"
               data-fui-tree-item-value="folder/48:notes" aria-describedby="activity">
            <span role="text">Notas</span><span id="activity">Primeira atividade</span>
          </div>
          <div role="treeitem" data-testid="list-item" data-item-type="chat"
               data-fui-tree-item-value="folder/19:outra01@thread.v2">
            <span role="text">Outro chat</span><span title="Seg, 21/12/2026 09:00">09:00</span>
          </div>
        </div>
        <div data-tid="message-pane-layout">
          <div data-tid="message-pane-list-viewport" style="height:100px;overflow:auto">
            <div data-testid="message-wrapper">
              <time datetime="2026-12-21T12:00:00"></time>
              <div data-tid="chat-pane-message" data-mid="first" data-last-visible="true">Mensagem</div>
            </div>
          </div>
          <button data-tid="sendMessageCommands-send" data-track-thread-id="19:outra01@thread.v2">Enviar</button>
        </div>`;
    });
    const publish = () => tab.evaluate(async () => {
      await globalThis.extensionMessage({ central: "start", name: "teams" });
      return globalThis.snapshots.at(-1).items;
    });
    const [initial, other] = await publish();
    assert.equal(initial.id, notesId);
    assert.equal(initial.timestamp, 0);
    assert.equal(other.timestamp, 0);

    await tab.evaluate(() => {
      document.querySelector("[data-track-thread-id]").dataset.trackThreadId = "48:notes";
    });
    assert.equal((await publish())[0].timestamp, 0);

    await tab.evaluate(() => {
      document.querySelector("time").dateTime = "2026-12-21T09:00:00-03:00";
      const spacer = document.createElement("div");
      spacer.id = "more-history";
      spacer.style.height = "240px";
      document.querySelector('[data-tid="message-pane-list-viewport"]').append(spacer);
    });
    assert.equal((await publish())[0].timestamp, 0);

    await tab.evaluate(() => {
      document.querySelector("#more-history").remove();
    });
    const [dated] = await publish();
    assert.equal(dated.timestamp, Date.parse("2026-12-21T12:00:00Z"));
    assert.equal(dated.eventKey, initial.eventKey);

    await tab.evaluate(() => {
      document.querySelector("#activity").textContent = "Nova atividade sem data";
    });
    const [undatedRevision] = await publish();
    assert.notEqual(undatedRevision.eventKey, initial.eventKey);
    assert.equal(undatedRevision.timestamp, 0);

    await tab.evaluate(() => {
      document.querySelector("time").dateTime = "2026-12-21T13:00:00Z";
    });
    assert.equal((await publish())[0].timestamp, Date.parse("2026-12-21T13:00:00Z"));
  });
});

test("live-style Teams tree and Outlook listbox expose only confirmed conversations", async () => {
  await launch(async (browser) => {
    const teams = await page(browser, "teams");
    const notesId = "teams:48%3Anotes";
    await teams.evaluate(() => {
      document.body.innerHTML = `
        <div role="tree" data-tid="simple-collab-dnd-rail">
          <div role="treeitem" data-testid="list-item" data-item-type="chat"
               data-fui-tree-item-value="folder/48:notes" aria-describedby="notes-preview">
            <span role="text">Meu chat fictício</span><span id="notes-preview">Prévia</span>
          </div>
        </div>
        <div data-tid="message-pane-layout">
          <div data-testid="message-wrapper">
            <span data-tid="message-author-name">Pessoa fictícia</span>
            <time datetime="2026-12-21T13:00:00Z"></time>
            <div data-tid="chat-pane-message" data-mid="1797858000000">
              <div data-message-content>Histórico disponível</div>
            </div>
          </div>
          <div data-tid="ckeditor" contenteditable="true"></div>
          <button data-tid="sendMessageCommands-send" data-track-thread-id="48:notes">Enviar</button>
        </div>`;
    });
    await teams.evaluate(() => globalThis.extensionMessage({ central: "start", name: "teams" }));
    const channels = await teams.evaluate(() => globalThis.snapshots.at(-1).items);
    assert.deepEqual(channels.map(item => item.id), [notesId]);
    const conversation = await command(teams, notesId, "history");
    assert.equal(conversation.result.messages[0].text, "Histórico disponível");
    await teams.evaluate(() => {
      document.querySelector("[data-track-thread-id]").dataset.trackThreadId = "19:outra01@thread.v2";
      document.querySelector("button").onclick = () => { globalThis.clicked = true; };
    });
    const unconfirmed = await command(teams, notesId, "reply", { text: "Não enviar" });
    assert.equal(unconfirmed.result.state, "failed");
    assert.equal(await teams.evaluate(() => globalThis.clicked), undefined);

    const outlook = await page(browser, "outlook");
    await outlook.evaluate(() => {
      history.replaceState(null, "", "?itemId=AAMkAGFicticio01");
      document.body.innerHTML = `
        <div role="listbox">
          <div data-testid="virtuoso-item-list">
            <div role="option" data-focusable-row data-convid="AAMkAGFicticio01"
                 aria-selected="true" aria-label="Mensagem fictícia">
              <span title="Seg, 21/12/2026 09:00">09:00</span>
            </div>
          </div>
        </div>
        <div data-rp-focused-item data-itempart-id="ItemFicticio001">
          <div role="document" aria-live="polite">Leitura exclusiva do e-mail.</div>
        </div>`;
    });
    await outlook.evaluate(() => globalThis.extensionMessage({ central: "start", name: "outlook" }));
    const inbox = await outlook.evaluate(() => globalThis.snapshots.at(-1).items);
    assert.deepEqual(inbox.map(item => item.id), [mailId]);
    assert.equal(inbox[0].timestamp, 0);
    const email = await command(outlook, mailId, "history");
    assert.equal(email.result.messages[0].text, "Leitura exclusiva do e-mail.");
  });
});

test("Outlook captures separate list fields and announces only a confirmed newer inbox item", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "outlook");
    // Drive each snapshot explicitly. The 100 ms observer can otherwise publish
    // the baseline before the next Playwright call on a busy machine.
    await tab.clock.install({ time: new Date("2026-12-21T12:00:00Z") });
    await tab.clock.pauseAt(new Date("2026-12-21T12:01:00Z"));
    await tab.evaluate(() => {
      document.documentElement.lang = "pt-BR";
      document.body.innerHTML = `
        <div role="tree"><div role="treeitem" aria-selected="true">Caixa de Entrada 2</div></div>
        <button role="tab" aria-selected="true">Destaques</button>
        <button id="mailListFilterMenu" aria-label="Filtrar" aria-expanded="false"><span aria-hidden="true">&#xE8A7;</span></button>
        <div data-testid="virtuoso-scroller">
          <div role="listbox"><div data-testid="virtuoso-item-list"></div></div>
        </div>`;
      globalThis.syntheticRow = (id, date, readAction, first = true) => {
        const list = document.querySelector('[data-testid="virtuoso-item-list"]');
        const row = document.createElement("div");
        row.setAttribute("role", "option");
        row.dataset.focusableRow = "true";
        row.dataset.convid = id;
        row.setAttribute("aria-label", "Pessoa Teste, Assunto Teste, Prévia Teste");
        row.innerHTML = `<span aria-hidden="true">PT</span><div><span title="Pessoa Teste">Pessoa Teste</span></div>
          <div><span>Assunto Teste</span></div><span title="${date}">09:05</span><div><span>Prévia Teste</span></div>
          <button aria-label="${readAction}"></button><i title="Contém anexos"></i>`;
        if (first) list.prepend(row);
        else list.append(row);
      };
      globalThis.syntheticRow("AAMkAGFicticio01", "Seg, 21/12/2026 09:05", "Marcar como não lido");
      globalThis.syntheticRow("AAMkAGFicticio02", "Seg, 14/12/2026 10:04", "Marcar como lido", false);
    });
    const publish = () => tab.evaluate(async () => {
      await globalThis.extensionMessage({ central: "start", name: "outlook" });
      return globalThis.snapshots.at(-1);
    });
    const baseline = await publish();
    assert.equal(baseline.mode, "baseline");
    assert.equal(baseline.items[0].title, "Assunto Teste");
    assert.equal(baseline.items[0].preview, "Prévia Teste");
    assert.equal(baseline.items[0].timestamp, 0);
    assert.deepEqual(baseline.items[0].metadata, {
      folder: "Caixa de Entrada", sender: "Pessoa Teste", civilTime: "2026-12-21T09:05", timeMeaning: "mail_received", readState: "read", hasAttachment: true
    });
    await tab.evaluate(() => globalThis.syntheticRow("AAMkAGFicticio03", "Seg, 07/12/2026 09:05", "Marcar como lido", false));
    assert.equal((await publish()).items.some(item => item.arrival), false);
    await tab.evaluate(() => globalThis.syntheticRow("AAMkAGFicticio04", "Seg, 21/12/2026 10:05", "Marcar como lido"));
    const updated = await publish();
    assert.equal(updated.mode, "monitor");
    assert.deepEqual(updated.items.filter(item => item.arrival).map(item => item.id), ["outlook:AAMkAGFicticio04"]);
    await tab.evaluate(() => globalThis.syntheticRow("AAMkAGFicticio09", "Seg, 21/12/2026 10:05", "Marcar como lido"));
    assert.deepEqual((await publish()).items.filter(item => item.arrival).map(item => item.id), ["outlook:AAMkAGFicticio09"]);
    await tab.evaluate(() => {
      document.querySelector('[data-convid="AAMkAGFicticio09"] span[title^="Seg"]').title = "Seg, 21/12/2026 10:06";
    });
    const reply = (await publish()).items[0];
    assert.equal(reply.arrival, true);
    assert.equal(reply.eventKey, "mail:2026-12-21T10:06");
    assert.equal((await publish()).items.some(item => item.arrival), false);
    await tab.evaluate(() => {
      document.querySelector('[role="tab"]').textContent = "Outros";
      globalThis.syntheticRow("AAMkAGFicticio05", "Seg, 21/12/2026 11:05", "Marcar como lido");
    });
    assert.equal((await publish()).items.some(item => item.arrival), false);
    await tab.evaluate(() => {
      const filter = document.querySelector("#mailListFilterMenu");
      filter.setAttribute("aria-expanded", "true");
      filter.setAttribute("aria-label", "Não lidos");
      filter.setAttribute("aria-expanded", "false");
      document.querySelector('[data-testid="virtuoso-item-list"]').replaceChildren();
      globalThis.syntheticRow("AAMkAGFicticio06", "Seg, 21/12/2026 08:05", "Marcar como lido");
    });
    assert.equal((await publish()).items.some(item => item.arrival), false);
    await tab.evaluate(() => document.querySelector("#mailListFilterMenu").setAttribute("aria-label", "Filter"));
    assert.equal((await publish()).mode, "baseline");
    await tab.evaluate(() => globalThis.syntheticRow("AAMkAGFicticio07", "Seg, 21/12/2026 10:55", "Marcar como lido"));
    assert.equal((await publish()).items.some(item => item.arrival), false);
    await tab.evaluate(() => globalThis.syntheticRow("AAMkAGFicticio08", "Seg, 21/12/2026 12:05", "Marcar como lido"));
    assert.deepEqual((await publish()).items.filter(item => item.arrival).map(item => item.id), ["outlook:AAMkAGFicticio08"]);
  });
});

test("native search confirms the query and exits without publishing results or opening items", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "outlook");
    await tab.evaluate(() => {
      document.body.insertAdjacentHTML("beforeend", `
        <form role="search"><input id="topSearchInput" />
          <button type="submit" aria-label="Pesquisar">Pesquisar</button></form>`);
      const form = document.querySelector('form[role="search"]');
      form.addEventListener("submit", event => {
        event.preventDefault();
        const section = document.createElement("section");
        section.setAttribute("role", "region");
        section.dataset.testid = "search-results";
        section.dataset.searchQuery = form.querySelector("input").value;
        section.innerHTML = `<button data-testid="close-search">Fechar pesquisa</button>
          <div role="option" data-message-id="AAMkAGFicticio02">
            <span data-subject>Assunto encontrado</span>
            <span data-preview>Prévia encontrada</span>
          </div>`;
        section.querySelector('[role="option"]').onclick = () => { globalThis.openedResult = true; };
        section.querySelector("button").onclick = () => {
          form.querySelector("input").value = "";
          section.remove();
        };
        document.body.append(section);
      });
    });
    await tab.evaluate(() => globalThis.extensionMessage({ central: "start", name: "outlook", binding: "fixture-bound" }));
    assert.equal(await tab.evaluate(() => globalThis.snapshots.at(-1).search), true);
    const denied = await command(tab, null, "search", { source: "outlook", query: "teste", binding: "other" });
    assert.equal(denied.ok, false);
    const search = await command(tab, null, "search", { source: "outlook", query: "teste", binding: "fixture-bound" });
    assert.equal(search.ok, true);
    assert.equal(search.result.partial, true);
    assert.deepEqual(search.result.items.map(item => item.id), ["outlook:AAMkAGFicticio02"]);
    assert.equal(await tab.evaluate(() => globalThis.openedResult), undefined);
    assert.equal(await tab.locator('[data-testid="search-results"]').count(), 0);
    assert.equal(await tab.evaluate(() => globalThis.snapshots.some(snapshot => snapshot.items.some(item => item.id === "outlook:AAMkAGFicticio02"))), false);
  });
});

test("live Outlook search recognizes the default text input type", async () => {
  await launch(async (browser) => {
    // The page helper intercepts every request and fulfills this origin with local fixtures.
    const tab = await page(browser, "outlook", "https://outlook.cloud.microsoft");
    await tab.evaluate(() => {
      document.body.insertAdjacentHTML("beforeend", `
        <div role="search"><div id="searchBoxId-Mail">
          <input id="topSearchInput" role="combobox" aria-label="Pesquise emails, reuniões, arquivos e muito mais.">
        </div><button type="button" aria-label="Pesquisar"></button></div>`);
    });
    const supportsSearch = () => tab.evaluate(async () => {
      await globalThis.extensionMessage({ central: "start", name: "outlook" });
      return globalThis.snapshots.at(-1).search;
    });
    assert.equal(await tab.locator("#topSearchInput").getAttribute("type"), null);
    assert.equal(await supportsSearch(), true);
    await tab.evaluate(() => { document.querySelector("#topSearchInput").type = "number"; });
    assert.equal(await supportsSearch(), false);
  });
});

test("live Outlook search waits for mounted controls and clears an unsubmitted query", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "outlook", "https://outlook.cloud.microsoft");
    await tab.evaluate(() => {
      document.body.insertAdjacentHTML("beforeend", `
        <div role="search"><div id="searchBoxId-Mail">
          <input id="topSearchInput" role="combobox" aria-label="Pesquise emails, reuniões, arquivos e muito mais.">
        </div></div>`);
      const root = document.querySelector('[role="search"]');
      const initial = root.querySelector("input");
      root.addEventListener("input", event => {
        if (event.target.value && !root.querySelector("button")) globalThis.wroteBeforeControls = true;
      }, { capture: true });
      initial.addEventListener("focus", () => setTimeout(() => {
        const replacement = initial.cloneNode();
        initial.replaceWith(replacement);
        root.insertAdjacentHTML("beforeend", `
          <button type="button" aria-label="Pesquisar"></button>
          <button type="button" aria-label="Sair da pesquisa"></button>`);
        replacement.addEventListener("input", () => {
          if (replacement.value) {
            globalThis.receivedQuery = true;
            root.querySelectorAll("button").forEach(button => button.remove());
          }
        });
      }, 180), { once: true });
    });
    const result = await command(tab, null, "search", { source: "outlook", query: "teste" });
    assert.equal(result.ok, false);
    assert.equal(await tab.evaluate(() => globalThis.receivedQuery), true);
    assert.equal(await tab.evaluate(() => globalThis.wroteBeforeControls), undefined);
    assert.equal(await tab.locator("#topSearchInput").inputValue(), "");
    assert.equal(await tab.evaluate(() => document.activeElement.id), "");
  });
});

test("live Outlook search waits for rendered controls and a remount without window focus", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "outlook", "https://outlook.cloud.microsoft");
    await tab.evaluate(() => {
      Object.defineProperty(document, "hasFocus", { value: () => false });
      const inboxRoute = "/mail/0/inbox";
      history.replaceState(null, "", inboxRoute);
      const originalList = document.querySelector('[data-testid="mail-list"]');
      originalList.hidden = true;
      document.body.insertAdjacentHTML("beforeend", `
        <div role="search" hidden><div id="searchBoxId-Mail">
          <input id="topSearchInput" role="combobox" aria-label="Pesquise emails, reuniões, arquivos e muito mais.">
        </div></div>`);
      const root = document.querySelector('[role="search"]');
      const initialInput = root.querySelector("input");
      setTimeout(() => {
        originalList.hidden = false;
        root.hidden = false;
      }, 180);
      initialInput.addEventListener("focus", () => setTimeout(() => {
        const replacement = initialInput.cloneNode();
        initialInput.replaceWith(replacement);
        replacement.addEventListener("focusin", mountSearchControls);
      }, 60), { once: true });
      function mountSearchControls(event) {
        if (event.isTrusted || !event.composed) return;
        const input = event.currentTarget;
        globalThis.backgroundFocusEvents = (globalThis.backgroundFocusEvents ?? 0) + 1;
        setTimeout(() => {
          root.insertAdjacentHTML("beforeend", `
            <button type="button" aria-label="Pesquisar"></button>
            <button type="button" aria-label="Sair da pesquisa"></button>`);
          const [submit, exit] = root.querySelectorAll("button");
          const results = document.createElement("section");
          results.id = "MailList";
          results.innerHTML = `<div role="listbox"><div data-testid="virtuoso-item-list">
            <div role="option" data-focusable-row data-convid="AAMkAGFicticio02" aria-selected="false">
              <span data-testid="mail-subject">Localizado</span>
            </div>
          </div></div>`;
          results.querySelector('[role="option"]').onclick = () => { globalThis.openedResult = true; };
          submit.onclick = () => {
            history.replaceState(null, "", "/mail/0/id/AAMkAGBuscaIsolada");
            originalList.replaceWith(results);
          };
          exit.onclick = () => {
            results.replaceWith(originalList);
            history.replaceState(null, "", inboxRoute);
            input.value = "";
            input.blur();
            submit.remove();
            exit.remove();
          };
        }, 180);
      }
    });
    const result = await command(tab, null, "search", { source: "outlook", query: "teste" });
    assert.equal(result.ok, true);
    assert.deepEqual(result.result.items.map(item => item.id), ["outlook:AAMkAGFicticio02"]);
    assert.equal(await tab.evaluate(() => document.hasFocus()), false);
    assert.equal(await tab.evaluate(() => globalThis.backgroundFocusEvents), 1);
    assert.equal(await tab.evaluate(() => globalThis.openedResult), undefined);
    assert.equal(new URL(tab.url()).pathname, "/mail/0/inbox");
    assert.equal(await tab.locator("#topSearchInput").inputValue(), "");
    assert.equal(await tab.evaluate(() => globalThis.snapshots.some(snapshot =>
      snapshot.items.some(item => item.id === "outlook:AAMkAGFicticio02"))), false);
    await tab.evaluate(() => {
      const other = document.createElement("input");
      other.id = "other-editor";
      other.value = "Rascunho";
      document.body.append(other);
      other.focus();
    });
    const denied = await command(tab, null, "search", { source: "outlook", query: "outro teste" });
    assert.equal(denied.ok, false);
    assert.equal(await tab.evaluate(() => document.activeElement.id), "other-editor");
    assert.equal(await tab.locator("#other-editor").inputValue(), "Rascunho");
  });
});

test("live Teams search returns only message previews and restores the same chat", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams", "https://teams.cloud.microsoft");
    await tab.evaluate(() => {
      Object.defineProperty(document, "hasFocus", { configurable: true, value: () => false });
      document.body.insertAdjacentHTML("beforeend", `
        <div role="navigation"><button role="button" aria-label="Chat" aria-pressed="true"
          data-tid="3b64df9d-7e97-4d9c-ac5c-2e0a5d8e6f40">Chat</button></div>
        <form role="search"><div id="ms-searchux-command-executer">
          <input type="search" role="combobox" data-tid="AUTOSUGGEST_INPUT" id="ms-searchux-input">
        </div></form>
        <div id="teams-fixture-results"></div>`);
      const chat = document.querySelector('button[aria-label="Chat"]');
      const box = document.querySelector('#ms-searchux-input');
      const results = document.querySelector('#teams-fixture-results');
      const display = (node, id) => node.setAttribute("data-testid", "search-" + id + "-tab");
      box.form.onsubmit = event => {
        event.preventDefault();
        if (box.value !== "livro") return;
        chat.setAttribute("aria-pressed", "false");
        results.innerHTML = `
          <div data-tid="search-header"><button role="tab" data-tid="messages-tab"
            aria-selected="false">Mensagens</button></div>
          <div data-tid="search-content" data-testid="search-all-tab"></div>`;
        results.querySelector('[role="tab"]').onclick = ({ currentTarget }) => {
          currentTarget.setAttribute("aria-selected", "true");
          box.value += " is:Mensagens ";
          const all = results.querySelector('[data-tid="search-content"]');
          const messages = document.createElement("div");
          messages.setAttribute("data-tid", "search-content");
          display(messages, "messages");
          messages.innerHTML = `
            <div data-tid="search-card"><div data-tid="search-layout"><div role="row">
              <div role="rowheader"><span data-tid="message-app-card-header">Pessoa fictícia</span></div>
              <div role="gridcell"><span data-tid="search-message-card"></span>Prévia do livro</div>
            </div></div></div>`;
          messages.querySelector('[role="row"]').onclick = () => { globalThis.openedResult = true; };
          all.replaceWith(messages);
        };
      };
      chat.onclick = () => {
        results.replaceChildren();
        box.value = "";
        chat.setAttribute("aria-pressed", "true");
      };
    });
    const result = await command(tab, undefined, "search", { source: "teams", query: "livro" });
    assert.deepEqual(result, { ok: true, result: { partial: true, items: [
      { id: "teams:search:1", source: "teams", title: "Pessoa fictícia", preview: "Prévia do livro", timestamp: 0 }
    ] } });
    assert.equal(await tab.locator('[data-tid="search-header"]').count(), 0);
    assert.equal(await tab.evaluate(() => globalThis.openedResult), undefined);
    assert.equal(await tab.evaluate(() => globalThis.snapshots.some(snapshot =>
      snapshot.items.some(item => item.id === "teams:search:1"))), false);
  });
});

test("Teams history waits for the selected chat to finish rendering without focus", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      document.querySelectorAll("nav button")[1].addEventListener("click", () => {
        const list = document.querySelector('main [role="log"]');
        const message = list.firstElementChild;
        list.replaceChildren();
        setTimeout(() => list.append(message), 350);
      });
    });
    const other = await browser.newPage();
    await other.bringToFront();
    const result = await command(tab, secondTeamId, "history");
    assert.equal(result.ok, true, result.error);
    assert.deepEqual(result.result.messages.map(message => message.id), ["otherchat"]);
  });
});

test("Teams never returns the previous chat while the panel ID switches first", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      const button = document.querySelectorAll("nav button")[1];
      button.addEventListener("click", event => {
        event.stopImmediatePropagation();
        document.querySelector("main").dataset.conversationId = button.dataset.conversationId;
        setTimeout(() => open(button), 300);
      }, { capture: true });
    });
    const result = await command(tab, secondTeamId, "history");
    assert.deepEqual(result.result.messages.map(message => message.id), ["otherchat"]);
  });
});

test("Teams reads a selected read-only panel with its own ID but cannot use it to send", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      document.querySelector("main").dataset.tid = "message-pane-layout";
      document.querySelector("main button").remove();
    });
    const result = await command(tab, teamId, "history");
    assert.equal(result.result.messages.length, 25);
    const reply = await command(tab, teamId, "reply", { text: "Não enviar" });
    assert.equal(reply.result.state, "failed");
    assert.equal(await tab.locator("textarea").inputValue(), "");
  });
});

test("Teams reads a message shown in nested wrappers once without accepting ambiguous siblings", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      document.querySelector("main [role=log]").innerHTML = `
        <div data-tid="chat-pane-item" id="chat-message-m1">
          <div data-tid="chat-pane-message" data-mid="m1"><span data-message-content>Teste</span></div>
        </div>
        <div data-tid="chat-pane-message" data-mid="m2"><span data-message-content>Ambígua</span></div>
        <div data-tid="chat-pane-message" data-mid="m2"><span data-message-content>Outra</span></div>
        <div data-tid="chat-pane-message" data-mid="m3"><span data-message-content>Última</span></div>`;
    });
    const read = await command(tab, teamId, "history");
    assert.deepEqual(read.result.messages.map(m => m.id), ["m1", "m3"]);
  });
});

test("a background history read finds a virtualized chat and restores the list position", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(async () => {
      Object.defineProperty(document, "hasFocus", { value: () => false });
      const list = document.querySelector("nav");
      list.style.cssText = "height:80px;overflow-y:auto";
      list.insertAdjacentHTML("beforeend", '<div style="height:600px"></div>');
      const target = list.querySelectorAll("button")[1];
      await globalThis.extensionMessage({ central: "start", name: "teams" });
      list.addEventListener("scroll", () => {
        if (list.scrollTop === 0) list.append(target);
        else target.remove();
      });
      target.remove();
      list.scrollTop = 400;
    });
    const result = await command(tab, secondTeamId, "history");
    assert.equal(result.ok, true, result.error);
    assert.equal(result.result.messages[0].id, "otherchat");
    assert.equal(await tab.locator("nav").evaluate(list => list.scrollTop), 400);
  });
});

test("live Teams updates the same chat during continuous mutations without a timestamp", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams", "https://teams.cloud.microsoft");
    await tab.evaluate(async () => {
      document.body.innerHTML = `
        <div role="tree" data-tid="simple-collab-dnd-rail">
          <div role="treeitem" data-testid="list-item" data-item-type="chat"
               data-fui-tree-item-value="folder/48:notes" aria-describedby="prev">
            <span role="text">Notas</span><span id="prev">Uma prévia</span>
          </div>
        </div>
        <div data-tid="message-pane-layout">
          <div data-tid="message-pane-list-viewport">
            <div data-tid="chat-pane-message" data-mid="m1" data-last-visible="true">Primeira</div>
          </div>
          <button data-tid="sendMessageCommands-send" data-track-thread-id="48:notes">Enviar</button>
        </div><div id="presence"></div>`;
      await globalThis.extensionMessage({ central: "start", name: "teams" });
      const message = document.querySelector("[data-mid]");
      message.dataset.mid = "m2";
      message.textContent = "Segunda";
      setInterval(() => { document.querySelector("#presence").textContent = String(Date.now()); }, 60);
    });
    await tab.waitForFunction(() => globalThis.snapshots.at(-1)?.items[0]?.preview === "Segunda", null, { timeout: 2500 });
    const row = await tab.evaluate(() => globalThis.snapshots.at(-1).items[0]);
    assert.equal(row.eventKey, "message:m2");
    assert.equal(row.timestamp, 0);
    assert.equal(row.arrival, undefined);
  });
});

test("history reaches the virtualized tail and keeps image-only, mixed and unavailable images", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      const viewport = document.querySelector('[role="log"]');
      viewport.scrollTop = 40;
      const canvas = document.createElement("canvas");
      canvas.width = 900;
      const src = canvas.toDataURL();
      viewport.addEventListener("scroll", () => {
        if (viewport.scrollTop + viewport.clientHeight < viewport.scrollHeight - 3 || viewport.dataset.tail) return;
        viewport.dataset.tail = "1";
        setTimeout(() => {
          viewport.insertAdjacentHTML("beforeend", `
            <div data-tid="chat-pane-message" data-mid="mixed"><p>recente</p><img src="${src}"><img class="emoji" src="${src}"></div>
            <div data-tid="chat-pane-message" data-mid="blocked"><img src="data:,broken"></div>
            <div data-tid="chat-pane-message" data-mid="latest"><img src="${src}"></div>`);
        }, 40);
      });
      document.hasFocus = () => false;
    });
    const response = await command(tab, teamId, "history");
    assert.equal(response.ok, true);
    const last = response.result.messages.slice(-3);
    assert.deepEqual(last.map(m => m.id), ["mixed", "blocked", "latest"]);
    assert.equal(last[0].text, "recente");
    assert.equal(last[0].images.length, 1);
    assert.deepEqual(last[1].images, [""]);
    assert.equal(last[2].text, "");
    assert.match(last[2].images[0], /^\/9j\//);
    assert(!JSON.stringify(response).includes("data:"));
  });
});

test("a passive check catches late pixels without switching chats or resending unchanged images", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      const viewport = document.querySelector('[role="log"]');
      viewport.insertAdjacentHTML("beforeend",
        '<div data-tid="chat-pane-message" data-mid="late"><span data-message-content>Texto</span></div>');
      viewport.scrollTop = viewport.scrollHeight;
    });
    const first = await command(tab, teamId, "history");
    assert.equal(first.result.messages.at(-1).text, "Texto");
    const wrong = await command(tab, secondTeamId, "history", { probe: "late" });
    assert.equal(wrong.ok, false);
    assert.equal(await tab.locator("main").getAttribute("data-conversation-id"), "19:piloto01@thread.v2");
    await tab.evaluate(async () => {
      const img = new Image();
      img.src = document.createElement("canvas").toDataURL();
      await img.decode();
      document.querySelector('[data-mid="late"]').append(img);
      const viewport = document.querySelector('[role="log"]');
      viewport.scrollTop = viewport.scrollHeight;
    });
    const next = await command(tab, teamId, "history", { probe: "late" });
    assert.match(next.result.messages.at(-1).images[0], /^\/9j\//);
    assert.deepEqual((await command(tab, teamId, "history", { probe: "late" })).result.messages, []);
  });
});

test("Teams excludes unfurled artwork before encoding while retaining a pasted photo with a URL", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      const view = document.querySelector('[role="log"]');
      const src = document.createElement("canvas").toDataURL();
      view.insertAdjacentHTML("beforeend", `
        <div data-tid="chat-pane-message" data-mid="link"><a href="https://example.org/">https://example.org/</a><img src="${src}"></div>
        <div data-tid="chat-pane-message" data-mid="card">Título<div data-tid="link-preview"><img src="${src}"></div></div>
        <div data-tid="chat-pane-message" data-mid="photo"><a href="https://example.org/">https://example.org/</a>
          <div data-tid="inline-image"><img src="${src}"></div>
          <div data-tid="url-unfurl"><img src="${src}"></div>
        </div>`);
      view.scrollTop = view.scrollHeight;
    });
    const response = await command(tab, teamId, "history");
    const [link, card, photo] = response.result.messages.slice(-3);
    assert.equal(link.text, "https://example.org/");
    assert.equal(link.images, undefined);
    assert.equal(card.images, undefined);
    assert.equal(photo.inlineOnly, true);
    assert.equal(photo.images.length, 1);
    assert.match(photo.images[0], /^\/9j\//);
  });
});

test("a hidden Outlook tab gathers the rows it does not render and opens one of them", async () => {
  await launch(async browser => {
    const tab = await page(browser, "outlook", "https://outlook.cloud.microsoft");
    await tab.evaluate(() => {
      globalThis.background = false;
      Object.defineProperty(document, "hidden", { get: () => globalThis.background });
      Object.defineProperty(document, "hasFocus", { value: () => !globalThis.background });
      history.replaceState(null, "", "/mail/");
      document.documentElement.lang = "pt-BR";
      document.body.innerHTML = `
        <div role="tree"><div role="treeitem" aria-selected="true" title="Caixa de Entrada - 3.313 itens (2 não lidos)">&#xE8A7; Caixa de Entrada selecionado 2 não lidas</div></div>
        <button role="tab" aria-selected="true">Destaques</button>
        <button id="mailListFilterMenu" aria-label="Filtrar" aria-expanded="false"></button>
        <div data-testid="virtuoso-scroller" style="height:320px;overflow-y:auto">
          <div role="listbox"><div data-testid="virtuoso-item-list" style="position:relative"></div></div>
        </div><section></section>`;
      const scroller = document.querySelector('[data-testid="virtuoso-scroller"]');
      const list = document.querySelector('[data-testid="virtuoso-item-list"]');
      let selected;
      globalThis.mails = Array.from({ length: 25 }, (_, index) => index);
      globalThis.render = () => {
        list.style.height = `${globalThis.mails.length * 80}px`;
        const first = Math.floor(scroller.scrollTop / 80);
        list.replaceChildren(...globalThis.mails.slice(first, first + 5).map((mail, offset) => {
          const row = document.createElement("div");
          row.setAttribute("role", "option");
          row.setAttribute("aria-selected", String(selected === mail));
          row.setAttribute("aria-label", `Pessoa Teste, Assunto ${mail}, Nenhuma visualização está disponível.`);
          row.dataset.focusableRow = "true";
          row.dataset.convid = `AAQkFicticio${String(mail).padStart(4, "0")}`;
          row.style.cssText = `position:absolute;height:80px;top:${(first + offset) * 80}px`;
          row.innerHTML = `${mail === 1 ? "<i><span>Promoções</span></i>" : ""}<div><span title="Pessoa Teste">Pessoa Teste</span></div><div><span>Assunto ${mail}</span></div>
            <span title="Seg, 21/12/2026 ${String(23 - Math.floor(mail / 2)).padStart(2, "0")}:${mail % 2 ? "05" : "35"}">x</span>
            <div><span>Nenhuma visualização está disponível.</span></div>`;
          row.onclick = () => {
            selected = mail;
            history.replaceState(null, "", `/mail/inbox/id/${row.dataset.convid}`);
            globalThis.render();
            document.querySelector("section").innerHTML = '<div data-rp-focused-item data-itempart-id="Item"><div role="document" aria-live="polite"></div></div>';
            setTimeout(() => { document.querySelector('[role="document"]').textContent = `Corpo ${mail}`; }, 150);
          };
          return row;
        }));
      };
      globalThis.render();
      // A hidden page never reports its own scroll. Only the reader's event counts.
      scroller.addEventListener("scroll", event => { if (!event.isTrusted) globalThis.render(); });
      // Simulate Outlook restoring the scroll offset from yesterday's inbox.
      scroller.scrollTop = 881;
      globalThis.render();
    });
    const latest = count => tab.waitForFunction(expected => {
      const last = globalThis.snapshots.filter(Boolean).at(-1);
      return last?.covered && last.items.length === expected && last;
    }, count, { timeout: 5000 }).then(handle => handle.jsonValue());
    await tab.evaluate(() => globalThis.extensionMessage({ central: "start", name: "outlook", binding: "tab-1" }));
    const top = () => tab.locator('[data-testid="virtuoso-scroller"]').evaluate(node => node.scrollTop);
    assert.equal(await top(), 881, "leave the user's active viewport alone");
    await tab.evaluate(() => {
      globalThis.background = true;
      document.dispatchEvent(new Event("visibilitychange"));
    });
    const gathered = await latest(25);
    assert.equal(gathered.items[0].metadata.folder, "Caixa de Entrada");
    assert.equal(gathered.items[0].metadata.timeMeaning, "mail_received");
    assert.equal(gathered.items[0].preview, "");
    assert.deepEqual([gathered.items[1].title, gathered.items[1].metadata.sender, gathered.items[1].metadata.categories], ["Assunto 1", "Pessoa Teste", ["Promoções"]]);
    assert.equal(gathered.items.at(-1).title, "Assunto 24");
    assert.equal(gathered.covered, "2026-12-21T11:35");
    assert.equal(gathered.items.some(item => item.arrival), false);
    assert.equal(await top(), 0);

    const mail = await command(tab, "outlook:AAQkFicticio0020", "history", { binding: "tab-1" });
    assert.equal(mail.ok, true, mail.error);
    assert.equal(mail.result.messages[0].text, "Corpo 20");
    assert.equal(await top(), 0);

    // Without text, a readable picture is sent and an external one keeps its place.
    await tab.evaluate(() => {
      const canvas = document.createElement("canvas");
      canvas.width = canvas.height = 120;
      document.querySelector('[role="document"]').innerHTML = `<img src="${canvas.toDataURL()}">`;
    });
    await tab.waitForFunction(() => document.querySelector('[role="document"] img').complete);
    const picture = await command(tab, "outlook:AAQkFicticio0020", "history", { binding: "tab-1" });
    assert.equal(picture.result.messages[0].text, "");
    assert.match(picture.result.messages[0].images[0], /^\/9j\//);

    await tab.waitForTimeout(3100);
    await tab.evaluate(() => { globalThis.mails.splice(2, 1); globalThis.render(); });
    const removed = await latest(24);
    assert.equal(removed.items.some(item => item.title === "Assunto 2"), false);
  });
});

test("live Teams rows carry preview, folder and unread state, and announce only a new unread message", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams", "https://teams.cloud.microsoft");
    const now = Date.now();
    await tab.evaluate(now => {
      globalThis.row = (id, title, preview, time, { unread = false, type = "chat" } = {}) => `
        <div role="treeitem" data-testid="list-item" data-item-type="${type}" data-fui-tree-item-value="folder/${id}">
          ${unread ? '<div id="unread-label" data-tid="unread">Não lido</div>' : ""}<span role="text">${title}</span>
          <div id="time-chat-list-item_${id}"><time datetime="${new Date(now - time * 1000).toISOString()}">x</time></div>
          <div id="message-preview-chat-list-item_${id}" data-testid="comfy-message">${preview}</div>
        </div>`;
      globalThis.show = (...rows) => {
        document.body.innerHTML ||= "";
        document.querySelector('[role="group"]').innerHTML = rows.map(row => globalThis.row(...row)).join("");
      };
      document.body.innerHTML = `<div role="tree" data-tid="simple-collab-dnd-rail">
        <div role="treeitem" data-conversation-folder="true"><div data-testid="conversation-folder-header">Projeto</div><div role="group"></div></div></div>`;
    }, now);
    const [first, second, muted] = ["19:ficticio01@thread.v2", "19:ficticio02@thread.v2", "19:ficticio03@thread.v2"];
    const read = async rows => {
      await tab.evaluate(async rows => {
        globalThis.show(...rows);
        await globalThis.extensionMessage({ central: "start", name: "teams", binding: "tab-1" });
      }, rows);
      return tab.evaluate(() => globalThis.snapshots.filter(Boolean).at(-1).items);
    };
    const start = await read([[first, "Equipe", "Ana: Feito:", 50], [second, "Revisão", "Beto: Oi", 90, { unread: true }], [muted, "Avisos", "Bot: 1", 95, { type: "muted-chat" }]]);
    assert.deepEqual(start.map(item => [item.preview, item.metadata.section, item.metadata.readState, item.arrival ?? false]), [
      ["Ana: Feito:", "Projeto", "read", false], ["Beto: Oi", "Projeto", "unread", false], ["Bot: 1", "Projeto", "read", false]
    ]);
    assert.equal(start[0].timestamp, now - 50000);
    const arrived = async rows => (await read(rows)).filter(item => item.arrival).map(item => item.preview);
    // An own message moves the chat but stays read. The unread mark can come after the new time.
    assert.deepEqual(await arrived([[first, "Equipe", "Você: Ok", 20], [second, "Revisão", "Beto: Oi", 90, { unread: true }], [muted, "Avisos", "Bot: 2", 15, { type: "muted-chat", unread: true }]]), []);
    assert.deepEqual(await arrived([[first, "Equipe", "Ana: Novo", 10], [second, "Revisão", "Beto: Oi", 90, { unread: true }]]), []);
    assert.deepEqual(await arrived([[first, "Equipe", "Ana: Novo", 10, { unread: true }], [second, "Revisão", "Beto: Oi", 90]]), ["Ana: Novo"]);
    assert.deepEqual(await arrived([["19:ficticio04@thread.v2", "Pessoa nova", "Oi", 5, { unread: true }], [first, "Equipe", "Ana: Novo", 10]]), ["Oi"]);
  });
});

test("both hidden readers deliver a burst without waiting for a throttled page timer", async () => {
  await launch(async browser => {
    for (const source of ["teams", "outlook"]) {
      const tab = await page(browser, source);
      await tab.evaluate(source => {
        Object.defineProperty(document, "hidden", { get: () => true });
        globalThis.setTimeout = () => 0;
        chrome.runtime.sendMessage = async message => {
          if (message.central === "nap") return true;
          snapshots.push(message.snapshot);
          return { accepted: true };
        };
        const preview = document.querySelector(source === "teams" ?
          '[data-tid="chat-list-item-preview"]' : '[data-testid="mail-preview"]');
        preview.textContent = "Primeira";
        preview.textContent = "Segunda";
      }, source);
      await tab.waitForFunction(() => snapshots.at(-1).items[0].preview === "Segunda", null, { timeout: 1500 });
      assert.equal(await tab.evaluate(() => snapshots.length), 2);
    }
  });
});

test("a linked Teams reader returns to Chat only when the page is hidden and idle", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams");
    await tab.evaluate(async () => {
      await extensionMessage({ central: "stop" });
      const list = document.querySelector('[data-tid="chat-list"]');
      list.hidden = true;
      document.body.insertAdjacentHTML("beforeend", `
        <div role="navigation"><button role="button" aria-label="Chat" aria-pressed="false"
          data-tid="3b64df9d-7e97-4d9c-ac5c-2e0a5d8e6f40">Chat</button></div>`);
      const chat = document.querySelector('button[aria-label="Chat"]');
      chat.addEventListener("click", () => {
        chat.setAttribute("aria-pressed", "true");
        list.hidden = false;
      });
      Object.defineProperty(document, "hasFocus", { configurable: true, value: () => false });
      Object.defineProperty(document, "hidden", { configurable: true, value: false });
      await extensionMessage({ central: "v5:start", name: "teams", binding: "test" });
    });
    assert.equal(await tab.locator('button[aria-label="Chat"]').getAttribute("aria-pressed"), "false");
    await tab.evaluate(async () => {
      Object.defineProperty(document, "hidden", { configurable: true, value: true });
      await extensionMessage({ central: "v5:start", name: "teams", binding: "test" });
    });
    await tab.waitForFunction(() => globalThis.snapshots.at(-1)?.state === "ready");
    assert.equal(await tab.locator('button[aria-label="Chat"]').getAttribute("aria-pressed"), "true");
  });
});

test("Teams keeps monitoring a rendered rail behind an accessibility overlay", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams", "https://teams.cloud.microsoft");
    const snapshot = await tab.evaluate(async () => {
      const list = document.querySelector('[data-tid="chat-list"]');
      list.setAttribute("data-tid", "simple-collab-dnd-rail");
      list.setAttribute("role", "tree");
      const wrapper = document.createElement("section");
      wrapper.setAttribute("aria-hidden", "true");
      list.replaceWith(wrapper);
      wrapper.append(list);
      list.lastElementChild.setAttribute("aria-hidden", "true");
      await extensionMessage({ central: "v5:start", name: "teams", binding: "test" });
      return snapshots.at(-1);
    });
    assert.equal(snapshot.state, "ready");
    assert.equal(snapshot.search, false);
    assert.deepEqual(snapshot.items.map(item => item.id), [teamId]);
  });
});

test("explicit Teams history and image reads recover from the account menu", async () => {
  await launch(async browser => {
    const tab = await page(browser, "teams", "https://teams.cloud.microsoft");
    await tab.evaluate(async () => {
      const canvas = document.createElement("canvas");
      canvas.width = 900;
      canvas.height = 100;
      document.querySelector('[role="log"]').insertAdjacentHTML("beforeend",
        `<div data-tid="chat-pane-message" data-mid="account-photo"><img src="${canvas.toDataURL()}"></div>`);
      window.coverChat = () => {
        const shell = document.querySelector("main").parentElement;
        const menu = document.createElement("div");
        menu.setAttribute("role", "dialog");
        menu.dataset.tid = "me-control-menu-dialog";
        menu.innerHTML = '<button data-tid="me-control-sign-out-button">Sign out</button>';
        shell.setAttribute("aria-hidden", "true");
        const trigger = document.createElement("button");
        trigger.dataset.tid = "me-control-avatar-trigger";
        trigger.setAttribute("aria-expanded", "true");
        trigger.textContent = "Account";
        shell.after(trigger, menu);
        trigger.addEventListener("click", () => {
          trigger.remove();
          menu.remove();
          setTimeout(() => shell.removeAttribute("aria-hidden"), 150);
        });
      };
      Object.defineProperty(document, "hasFocus", {configurable: true, value: () => false});
      await extensionMessage({ central: "v9:start", name: "teams", binding: "test" });
      window.coverChat();
    });
    const probe = await command(tab, teamId, "history", { probe: "account-photo" });
    assert.equal(probe.ok, false);
    assert.equal(await tab.locator('[data-tid="me-control-menu-dialog"]').count(), 1);
    const history = await command(tab, teamId, "history");
    assert.equal(history.ok, true, history.error);
    assert.match(history.result.messages.find(message => message.id === "account-photo").images[0], /^\/9j\//);
    await tab.evaluate(() => window.coverChat());
    const photo = await command(tab, teamId, "image", { binding: "test", messageId: "account-photo", index: 0, edge: 1080 });
    assert.equal(photo.ok, true, photo.error);
    assert.match(photo.result.image, /^\/9j\//);
    await tab.evaluate(() => {
      window.coverChat();
      Object.defineProperty(document, "hasFocus", { value: () => true });
    });
    await command(tab, teamId, "history");
    assert.equal(await tab.locator('[data-tid="me-control-menu-dialog"]').count(), 1);
  });
});
