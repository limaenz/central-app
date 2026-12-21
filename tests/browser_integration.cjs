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
      "Servidor de páginas fictícias",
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
    const outlook = await browser.newPage();
    await outlook.goto(fixtureUrl + "/outlook.html");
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
    token = (await call("/v1/pair", { code })).data.token;
    assert(token);
    const inbox = (await expectEventually(
      () => call("/v1/inbox"), (result) => result.data.items?.length >= 3, "Caixa de entrada",
    )).data;
    const chat = inbox.items.find((item) => item.id === "teams:19%3Apiloto01%40thread.v2");
    const mail = inbox.items.find((item) => item.source === "outlook");
    await teams.evaluate(() => {
      const row = document.querySelector("[data-conversation-id]");
      row.dataset.lastMessageId = "fixture-new-notification";
      row.querySelector("[data-tid='chat-list-item-preview']").textContent = "Chegou durante a pausa";
      row.querySelector("time").dateTime = new Date().toISOString();
    });
    const catchUp = (await expectEventually(
      () => call("/v1/inbox?after=" + inbox.cursor),
      (result) => result.data.updates?.teams === 1,
      "Recuperação do aviso durante pausa",
    )).data;
    assert.deepEqual((await call("/v1/inbox?after=" + catchUp.cursor)).data.updates, { teams: 0, outlook: 0 });
    const first = await call("/v1/history", { id: chat.id });
    assert.equal(first.status, 200, JSON.stringify(first.data));
    assert(first.data.messages.length > 0);
    assert(first.data.before);
    const older = await call("/v1/history", { id: chat.id, before: first.data.before });
    assert.equal(older.status, 200);
    assert(older.data.messages.length > 0);
    assert(older.data.messages.some((message) => !first.data.messages.find((previous) => previous.id === message.id)));
    const email = await call("/v1/history", { id: mail.id });
    assert.equal(email.status, 200);
    assert.match(email.data.messages[0].text, /Texto fictício/);
    assert.equal((await call("/v1/replies", { id: mail.id, text: "teste", requestId: randomUUID() })).status, 403);

    const requestId = randomUUID();
    const reply = { id: chat.id, text: "Resposta pelo APK simulado", requestId };
    assert.equal((await call("/v1/replies", reply)).status, 200);
    const delivery = await expectEventually(
      () => call("/v1/replies/" + requestId),
      (result) => result.data.state && result.data.state !== "pending",
      "Confirmação de envio",
    );
    assert.equal(delivery.data.state, "sent", JSON.stringify(delivery.data));
    assert.equal((await call("/v1/replies", reply)).data.state, "sent");
    assert.equal(await teams.getByText(reply.text, { exact: true }).count(), 1);
    assert.equal(await outlook.locator("[data-failed]").count(), 0);
    console.log("OK: extensão, Native Messaging e HTTP com recuperação de avisos, histórico, Outlook somente leitura e envio Teams idempotente.");
  } finally {
    if (browser) await browser.close();
    await stop(server);
    await stop(service);
    await rm(temporary, { recursive: true, force: true });
  }
}

main().catch((error) => { console.error(error); process.exitCode = 1; });
