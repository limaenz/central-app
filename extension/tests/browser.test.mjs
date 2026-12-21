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

async function page(browser, name) {
  const tab = await browser.newPage();
  await tab.route("**/*", async (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== origin || !/^\/(teams|outlook)\.(html|js)$/.test(url.pathname)) {
      await route.abort();
      return;
    }
    await route.fulfill({
      body: await readFile(new URL(url.pathname.slice(1), fixture), "utf8"),
      contentType: url.pathname.endsWith(".html") ? "text/html; charset=utf-8" : "text/javascript; charset=utf-8"
    });
  });
  await tab.goto(`${origin}/${name}.html`);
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
    assert.match(forbidden.error, /somente para leitura/);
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

test("a dispatched Teams reply without confirmation remains uncertain", async () => {
  await launch(async (browser) => {
    const tab = await page(browser, "teams");
    await tab.evaluate(() => {
      globalThis.clicks = 0;
      document.querySelector('[data-tid="send-message-button"]').addEventListener("click", event => {
        globalThis.clicks++;
        event.stopImmediatePropagation();
      }, { capture: true });
    });
    const result = await command(tab, teamId, "reply", { text: "Envio a verificar" });
    assert.equal(result.ok, true);
    assert.equal(result.result.state, "uncertain");
    assert.equal(await tab.evaluate(() => globalThis.clicks), 1);
  });
});
