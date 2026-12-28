"use strict";

// Set PLAYWRIGHT_MODULE if Playwright is available outside this directory.
const assert = require("node:assert/strict");
const { spawn, execFileSync } = require("node:child_process");
const { once } = require("node:events");
const { mkdtemp, readFile, rm, writeFile } = require("node:fs/promises");
const { tmpdir } = require("node:os");
const path = require("node:path");
const readline = require("node:readline");
const { randomUUID } = require("node:crypto");
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || "playwright");

const root = path.resolve(__dirname, "..");
const fixtureUrl = "http://127.0.0.1:8766";

async function expectEventually(get, check, label) {
  const end = Date.now() + 12_000;
  let result;
  while (Date.now() < end) {
    result = await get();
    if (check(result)) return result;
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  throw new Error(label + ": " + JSON.stringify(result));
}

async function stop(child) {
  if (child && child.exitCode === null && child.signalCode === null) {
    const done = once(child, "exit");
    child.kill("SIGTERM");
    await done;
  }
}

async function main() {
  const temporary = await mkdtemp(path.join(tmpdir(), "central-browser-"));
  const packed = path.join(temporary, "fixture-extension");
  const state = path.join(temporary, "state");
  const profile = path.join(temporary, "profile");
  const manifestDir = path.join(profile, "NativeMessagingHosts");
  const env = { ...process.env, CENTRAL_STATE_DIR: state };
  let browser, server, service;
  try {
    execFileSync(process.execPath, ["extension/build-package.mjs", "chromium", packed, "--fixture"], { cwd: root });
    const manifestPath = path.join(packed, "manifest.json");
    const manifest = JSON.parse(await readFile(manifestPath, "utf8"));
    // This permission is intentionally added only to a temporary fixture package.
    manifest.host_permissions = ["http://127.0.0.1/*"];
    await writeFile(manifestPath, JSON.stringify(manifest));
    service = spawn("python3", ["-m", "bridge", "serve", "--pair", "--port", "0"], { cwd: root, env });
    const lines = readline.createInterface({ input: service.stdout })[Symbol.asyncIterator]();
    const api = (await lines.next()).value.match(/http:\/\/127\.0\.0\.1:\d+/)[0];
    const code = (await lines.next()).value.match(/\d{8}/)[0];
    server = spawn("python3", ["-m", "http.server", "8766", "--bind", "127.0.0.1", "-d", "extension/fixtures"], {
      cwd: root, stdio: "ignore",
    });
    await expectEventually(
      () => fetch(fixtureUrl + "/teams.html").catch(() => null),
      (response) => response?.ok,
      "Fixture server",
    );
    browser = await chromium.launchPersistentContext(profile, {
      executablePath: process.env.CHROMIUM_BIN,
      channel: "chromium",
      headless: true,
      env,
      args: ["--disable-extensions-except=" + packed, "--load-extension=" + packed],
    });
    const worker = browser.serviceWorkers()[0] || await browser.waitForEvent("serviceworker");
    const id = new URL(worker.url()).host;
    execFileSync("python3", ["-m", "bridge", "install-host", "--browser", "chromium", "--extension-id", id,
      "--manifest-dir", manifestDir], { cwd: root, env });

    const popup = await browser.newPage();
    await popup.goto("chrome-extension://" + id + "/popup.html");
    const teams = await browser.newPage();
    await teams.goto(fixtureUrl + "/teams.html");
    await teams.evaluate(() => {
      document.querySelector("[data-conversation-id] time").dateTime = new Date(Date.now() - 60_000).toISOString();
    });
    const outlook = await browser.newPage();
    await outlook.goto(fixtureUrl + "/outlook.html");
    await outlook.evaluate(() => {
      const row = document.querySelector("[data-message-id]");
      row.querySelector("time").remove();
      row.insertAdjacentHTML("beforeend", `
        <span data-testid="mail-sender">Ângela da Silva</span>
        <span title="Seg, 21/12/2026 10:20">10:20</span>
        <span role="button" aria-label="Marcar como não lido"></span>
        <span role="img" aria-label="Anexo"></span>
      `);
      document.body.insertAdjacentHTML("afterbegin", `
        <form role="search">
          <input id="topSearchInput" aria-label="Pesquisar">
          <button type="submit">Pesquisar</button>
        </form>
      `);
      const search = document.querySelector("form[role='search']");
      const input = search.querySelector("input");
      search.addEventListener("submit", (event) => {
        event.preventDefault();
        const results = document.createElement("section");
        results.setAttribute("role", "region");
        results.dataset.testid = "search-results";
        results.dataset.searchQuery = input.value;
        results.innerHTML = `
          <button data-testid="close-search" aria-label="Fechar pesquisa">Fechar pesquisa</button>
          <button data-testid="mail-list-item" data-message-id="AAMkAGResultadoIsolado01">
            <span data-testid="mail-subject">Resultado isolado</span>
          </button>
        `;
        results.querySelector("[data-testid='mail-list-item']").addEventListener("click", () => {
          document.body.dataset.searchHitOpened = "true";
        });
        results.querySelector("[data-testid='close-search']").addEventListener("click", () => {
          results.remove();
          input.value = "";
        });
        document.body.append(results);
      });
    });
    for (const name of ["teams", "outlook"]) {
      const selected = await popup.evaluate(async (source) => {
        const tabs = await chrome.tabs.query({});
        const tab = tabs.find((item) => item.url?.endsWith("/" + source + ".html"));
        return chrome.runtime.sendMessage({ central: "select", tabId: tab.id, url: tab.url });
      }, name);
      assert.deepEqual(selected, { ok: true });
    }

    let token;
    async function call(endpoint, body) {
      const response = await fetch(api + endpoint, {
        headers: {
          ...(token ? { "Authorization": "Bearer " + token } : {}),
          ...(body ? { "Content-Type": "application/json" } : {}),
        },
        ...(body ? { method: "POST", body: JSON.stringify(body) } : {}),
      });
      return { status: response.status, data: await response.json() };
    }
    assert.equal((await call("/v1/items", { query: "ata" })).status, 401);
    assert.equal((await call("/v1/search", { source: "outlook", query: "ata" })).status, 401);
    token = (await call("/v1/pair", { code })).data.token;
    assert(token);
    const inbox = (await expectEventually(
      () => call("/v1/inbox"), (result) => result.data.items?.length >= 3, "Caixa de entrada",
    )).data;
    const chat = inbox.items.find((item) => item.id === "teams:19%3Apiloto01%40thread.v2");
    const mail = inbox.items.find((item) => item.source === "outlook");
    assert(chat.binding);
    assert(mail.binding);
    assert.notEqual(chat.binding, mail.binding);
    assert.equal(inbox.sourceDetails.teams.binding, chat.binding);
    assert.equal(inbox.sourceDetails.outlook.binding, mail.binding);
    assert(inbox.sourceDetails.outlook.lastSnapshot > 0);
    const bindings = { teams: chat.binding, outlook: mail.binding };
    const refreshedTeams = await call("/v1/refresh", { source: "teams", bindings });
    assert.deepEqual(refreshedTeams.data, { sources: { teams: { ok: true } } });
    const refreshedBoth = await call("/v1/refresh", { bindings });
    assert.deepEqual(refreshedBoth.data, { sources: { teams: { ok: true }, outlook: { ok: true } } });
    assert.equal(mail.title, "Ata de teste");
    assert.equal(mail.metadata.sender, "Ângela da Silva");
    assert.equal(mail.metadata.civilTime, "2026-12-21T10:20");
    assert.equal(mail.timestamp, 0);

    // A change between subscribing and reading must not be lost, even if
    // only the preview changed and the notification cursor stayed the same.
    await popup.bringToFront();
    for (const [source, tab, selector, item] of [
      ["teams", teams, "[data-tid='chat-list-item-preview']", chat],
      ["outlook", outlook, "[data-testid='mail-preview']", mail],
    ]) {
      const rounds = Number(process.env.CENTRAL_BENCH_ROUNDS || 1);
      assert(Number.isInteger(rounds) && rounds > 0 && rounds <= 200);
      const timings = [];
      for (let round = 0; round < rounds; round++) {
        const before = (await call("/v1/inbox")).data;
        const start = performance.now();
        const preview = "Atualização " + source + " " + round;
        await tab.locator(selector).first().evaluate((node, value) => { node.textContent = value; }, preview);
        let revision = before.revision;
        for (;;) {
          const wake = await call("/v1/changes?seconds=8&revision=" + revision);
          assert.equal(wake.data.changed, true);
          const next = (await call("/v1/inbox?after=" + before.cursor)).data;
          assert.equal(next.cursor, before.cursor);
          assert(performance.now() - start < 3000);
          if (next.items.find(row => row.id === item.id)?.preview === preview) break;
          revision = next.revision;
        }
        timings.push(performance.now() - start);
      }
      timings.sort((a, b) => a - b);
      const percentile = p => Math.round(timings[Math.ceil(rounds * p) - 1]);
      console.log(source, "DOM → HTTP (ms)", { rounds, p50: percentile(.5), p95: percentile(.95), max: percentile(1) });
    }

    const filtered = await call("/v1/items", {
      source: "outlook", query: "angela ata", readState: "read", hasAttachment: true,
      from: "2026-12-21", to: "2026-12-22", timeZone: "America/Sao_Paulo",
    });
    assert.equal(filtered.status, 200);
    assert.deepEqual(filtered.data.items.map((item) => item.id), [mail.id]);
    assert.equal(filtered.data.total, 1);

    const searchBody = { source: "outlook", query: "isolado", binding: mail.binding };
    assert.equal((await call("/v1/search", { ...searchBody, binding: chat.binding })).status, 409);
    const search = await call("/v1/search", searchBody);
    assert.equal(search.status, 200, JSON.stringify(search.data));
    assert.deepEqual(search.data.items.map((item) => item.title), ["Resultado isolado"]);
    assert.equal(search.data.partial, true);
    assert.equal(await outlook.locator("[data-testid='search-results']").count(), 0);
    assert.equal(await outlook.locator("body[data-search-hit-opened]").count(), 0);
    assert.equal((await call("/v1/items", { query: "isolado" })).data.total, 0);
    assert.deepEqual((await call("/v1/inbox?after=" + inbox.cursor)).data.updates, { teams: 0, outlook: 0 });

    await outlook.evaluate(() => {
      document.querySelector("[data-testid='mail-preview']").textContent = "Prévia fictícia enriquecida";
      document.querySelector("[data-testid='mail-list']").insertAdjacentHTML("beforeend", `
        <button role="option" data-message-id="AAMkAGHistorico01">
          <span data-testid="mail-subject">Descoberta de histórico</span>
        </button>
      `);
    });
    const enriched = (await expectEventually(
      () => call("/v1/inbox?after=" + inbox.cursor),
      (result) => result.data.items?.some((item) => item.id === mail.id && item.preview === "Prévia fictícia enriquecida") &&
        result.data.items.some((item) => item.title === "Descoberta de histórico"),
      "Metadados enriquecidos e itens antigos observados",
    )).data;
    assert.deepEqual(enriched.updates, { teams: 0, outlook: 0 });

    await teams.evaluate(() => {
      const row = document.querySelector("[data-conversation-id]");
      row.dataset.lastMessageId = "fixture-new-notification";
      row.querySelector("[data-tid='chat-list-item-preview']").textContent = "Chegou durante a pausa";
      row.querySelector("time").dateTime = new Date().toISOString();
    });
    const catchUp = (await expectEventually(
      () => call("/v1/inbox?after=" + inbox.cursor),
      (result) => result.data.updates?.teams === 1,
      "Catch up on alerts after pause",
    )).data;
    assert.equal(catchUp.itemId, chat.id);
    assert.deepEqual((await call("/v1/inbox?after=" + catchUp.cursor)).data.updates, { teams: 0, outlook: 0 });
    // A background read must not activate Teams, even briefly.
    await outlook.bringToFront();
    await popup.evaluate(() => {
      globalThis.tabChanges = [];
      chrome.tabs.onActivated.addListener(({ tabId }) => globalThis.tabChanges.push(tabId));
    });
    const otherChat = inbox.items.find(item => item.id === "teams:19%3Apiloto02%40thread.v2");
    const otherHistory = await call("/v1/history", { id: otherChat.id, binding: chat.binding });
    assert.equal(otherHistory.status, 200, JSON.stringify(otherHistory.data));
    assert.deepEqual(otherHistory.data.messages.map(message => message.id), ["otherchat"]);
    const first = await call("/v1/history", { id: chat.id, binding: chat.binding });
    assert.equal(first.status, 200, JSON.stringify(first.data));
    assert.equal(first.data.messages.length, 28);
    assert(first.data.before);
    const older = await call("/v1/history", { id: chat.id, binding: chat.binding, before: first.data.before });
    assert.equal(older.status, 200);
    assert.deepEqual(await popup.evaluate(() => globalThis.tabChanges), []);
    assert(older.data.messages.length > 0);
    assert(older.data.messages.some((message) => !first.data.messages.find((previous) => previous.id === message.id)));
    const check = await call("/v1/history", { id: chat.id, binding: chat.binding, probe: first.data.messages.at(-1).id });
    assert.equal(check.data.monitored, true);
    assert.deepEqual(check.data.messages, []);
    await teams.evaluate(() => {
      const canvas = document.createElement("canvas");
      canvas.width = 1800;
      canvas.height = 900;
      const image = canvas.toDataURL();
      document.querySelector('[role="log"]').insertAdjacentHTML("beforeend",
        `<div data-tid="chat-pane-message" data-mid="new-photo"><img src="${image}"></div>`);
    });
    await teams.evaluate(() => {
      const viewport = document.querySelector("[role=log]");
      viewport.scrollTop = viewport.scrollHeight;
    });
    const photo = await call("/v1/history", { id: chat.id, binding: chat.binding, probe: first.data.messages.at(-1).id });
    assert.equal(photo.status, 200, JSON.stringify(photo.data));
    console.log("History bytes (unchanged / with photo)", JSON.stringify(check.data).length, JSON.stringify(photo.data).length);
    assert.equal(photo.data.messages.at(-1).id, "new-photo");
    assert.match(photo.data.messages.at(-1).images[0], /^\/9j\//);
    assert.equal(photo.data.messages.at(-1).expandable, true);
    const details = { id: chat.id, binding: chat.binding, messageId: "new-photo", index: 0, edge: 1440 };
    const full = await call("/v1/image", details);
    assert.equal(full.status, 200);
    assert(full.data.image.length <= 480000);
    assert.deepEqual(await teams.evaluate(async data => {
      const img = new Image();
      img.src = "data:image/jpeg;base64," + data;
      await img.decode();
      return [img.naturalWidth, img.naturalHeight];
    }, full.data.image), [1440, 720]);
    assert.equal((await call("/v1/image", { ...details, binding: mail.binding })).status, 409);
    assert.equal((await call("/v1/image", { ...details, edge: 2049 })).status, 400);
    assert.equal((await call("/v1/image", { ...details, index: 4 })).status, 400);
    assert.equal((await call("/v1/image", { ...details, id: otherChat.id })).data.image, "");
    assert.deepEqual(await popup.evaluate(() => globalThis.tabChanges), []);
    const email = await call("/v1/history", { id: mail.id, binding: mail.binding });
    assert.equal(email.status, 200);
    assert.match(email.data.messages[0].text, /Texto fictício/);
    assert.equal((await call("/v1/replies", { id: mail.id, text: "teste", requestId: randomUUID() })).status, 403);

    const requestId = randomUUID();
    const reply = { id: chat.id, binding: chat.binding, text: "Resposta pelo APK simulado", requestId };
    assert.equal((await call("/v1/replies", reply)).status, 200);
    const delivery = await expectEventually(
      () => call("/v1/replies/" + requestId),
      (result) => result.data.state && result.data.state !== "pending",
      "Reply confirmation",
    );
    assert.equal(delivery.data.state, "sent", JSON.stringify(delivery.data));
    assert.equal((await call("/v1/replies", reply)).data.state, "sent");
    assert.equal(await teams.getByText(reply.text, { exact: true }).count(), 1);
    assert.equal(await outlook.locator("[data-failed]").count(), 0);

    assert.deepEqual(await popup.evaluate(async () => {
      const tab = (await chrome.tabs.query({})).find((item) => item.url && new URL(item.url).pathname === "/teams.html");
      return chrome.runtime.sendMessage({ central: "select", tabId: tab.id, url: tab.url });
    }), { ok: true });
    await expectEventually(() => call("/v1/inbox"),
      (result) => result.data.items?.some((item) => item.id === chat.id && item.binding && item.binding !== chat.binding),
      "New binding for the same conversation");
    assert.equal((await call("/v1/history", { id: chat.id, binding: chat.binding })).status, 409);
    assert.equal((await call("/v1/replies", { ...reply, requestId: randomUUID() })).status, 409);
    assert.equal(await teams.getByText(reply.text, { exact: true }).count(), 1);
    await teams.close();
    await expectEventually(
      () => call("/v1/inbox"),
      (result) => result.data.sources?.teams === "unavailable" && result.data.sources?.outlook === "ready",
      "Fechamento de uma origem com a outra ainda conectada",
    );
    console.log("OK: extension, Native Messaging, and HTTP integration with metadata, isolated search, alerts, history, read-only Outlook, and idempotent Teams replies scoped to a linked tab.");
  } finally {
    if (browser) await browser.close();
    await stop(server);
    await stop(service);
    await rm(temporary, { recursive: true, force: true });
  }
}

main().catch((error) => { console.error(error); process.exitCode = 1; });
