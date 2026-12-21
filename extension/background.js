"use strict";

if (typeof importScripts === "function") importScripts("config.js", "contract.js");

const api = globalThis.browser ?? chrome;
const HOST = "com.central_trabalho.bridge";
const RECONNECT = "central-bridge";
const SOURCES = ["teams", "outlook"];
const { classify, parseId, validateCommand } = CentralContract;
const { fixtureAllowed } = CentralConfig;
let port;
let mutation = Promise.resolve();
const operations = new Map();

function serialize(action) {
  const result = mutation.then(action);
  mutation = result.catch(() => {});
  return result;
}

async function load() {
  return (await api.storage.session.get("selection")).selection ?? { enabled: false, sources: {} };
}

function save(selection) {
  return api.storage.session.set({ selection });
}

function sameTab(binding, sender) {
  if (!binding || binding.tabId !== sender.tab?.id || (sender.frameId ?? 0) !== 0) return false;
  const page = classify(sender.url, fixtureAllowed);
  return Boolean(page && page.origin === binding.origin && page.name === binding.name);
}

function post(target, value) {
  try {
    target?.postMessage(value);
  } catch {
    // The native connection can have closed while a command was still running.
  }
}

function state(source, status = "unavailable") {
  post(port, { type: "snapshot", source, state: status, items: [] });
}

function stoppedError() {
  return new Error("Conexão pausada ou aba indisponível.");
}

async function attach(binding) {
  await api.scripting.executeScript({
    target: { tabId: binding.tabId, frameIds: [0] },
    files: ["config.js", "contract.js", "content.js"]
  });
  await api.tabs.sendMessage(binding.tabId, { central: "start", name: binding.name }, { frameId: 0 });
}

async function stopTab(binding) {
  if (!binding) return;
  await api.tabs.sendMessage(binding.tabId, { central: "stop" }, { frameId: 0 }).catch(() => {});
}

function disconnect() {
  const previous = port;
  port = undefined;
  previous?.disconnect();
}

async function syncTabs(selection) {
  await Promise.all(SOURCES.map(async (source) => {
    const binding = selection.sources[source];
    if (!binding) {
      state(source);
      return;
    }
    try {
      const current = await api.tabs.get(binding.tabId);
      if (!sameTab(binding, { tab: current, url: current.url })) throw stoppedError();
      await attach(binding);
    } catch {
      state(source);
    }
  }));
}

async function ensureConnected(selection) {
  if (!selection.enabled || !Object.keys(selection.sources).length) return;
  if (!port) {
    const connection = api.runtime.connectNative(HOST);
    port = connection;
    connection.onDisconnect.addListener(() => {
      // Reading lastError avoids an unchecked Chrome error when the host is absent.
      void api.runtime.lastError;
      if (port === connection) port = undefined;
    });
    connection.onMessage.addListener((message) => void command(connection, message));
  }
  await syncTabs(selection);
}

async function command(connection, message) {
  if (connection !== port || message?.type !== "command") return;
  const { requestId } = message;
  const respond = (result) => post(connection, { type: "result", requestId, ...result });
  const error = validateCommand(message);
  if (error) {
    respond({ ok: false, error });
    return;
  }
  if (operations.has(requestId)) return;
  const { source } = parseId(message.id);
  const result = (async () => {
    const selection = await load();
    const binding = selection.sources[source];
    if (!selection.enabled || !binding || connection !== port) throw stoppedError();
    const current = await api.tabs.get(binding.tabId);
    if (!sameTab(binding, { tab: current, url: current.url })) throw stoppedError();
    const dispatched = api.tabs.sendMessage(binding.tabId, { central: "command", command: message }, { frameId: 0 });
    try {
      return await dispatched;
    } catch {
      if (message.action === "reply") {
        return { ok: true, result: { state: "uncertain", error: "A aba mudou durante a operação." } };
      }
      throw stoppedError();
    }
  })();
  operations.set(requestId, result);
  try {
    respond(await result);
  } catch (failure) {
    respond({ ok: false, error: failure.message });
  } finally {
    operations.delete(requestId);
  }
}

async function onPopup(message) {
  const selection = await load();
  switch (message.central) {
    case "status":
      return { ...selection, hostActive: Boolean(port), id: api.runtime.id };
    case "select": {
      const current = await api.tabs.get(message.tabId);
      const page = classify(current.url, fixtureAllowed);
      if (!page || current.url !== message.url || !await api.permissions.contains({
        origins: [`${page.origin}/*`]
      })) throw new Error("Selecione uma aba permitida do Teams ou Outlook.");
      if (selection.sources[page.name]?.tabId !== current.id) {
        await stopTab(selection.sources[page.name]);
      }
      selection.sources[page.name] = { tabId: current.id, origin: page.origin, name: page.name };
      selection.enabled = true;
      await save(selection);
      await ensureConnected(selection);
      return { ok: true };
    }
    case "pause":
      selection.enabled = false;
      await save(selection);
      await Promise.all(SOURCES.map((source) => stopTab(selection.sources[source])));
      for (const source of SOURCES) state(source);
      disconnect();
      return { ok: true };
    case "resume":
      selection.enabled = true;
      await save(selection);
      await ensureConnected(selection);
      return { ok: true };
    default:
      return { error: "Operação inválida." };
  }
}

api.runtime.onMessage.addListener((message, sender, reply) => {
  if (!message || sender.id !== api.runtime.id) return false;
  if (message.central === "snapshot") {
    void load().then((selection) => {
      const snapshot = message.snapshot;
      if (selection.enabled && sameTab(selection.sources[snapshot?.source], sender)) {
        post(port, snapshot);
      }
    }).catch(() => {});
    return false;
  }
  if (sender.url !== api.runtime.getURL("popup.html")) return false;
  serialize(() => onPopup(message)).then(reply, (failure) => reply({ error: failure.message }));
  return true;
});

api.tabs.onRemoved.addListener((tabId) => {
  void serialize(async () => {
    const selection = await load();
    for (const source of SOURCES) {
      if (selection.sources[source]?.tabId === tabId) {
        delete selection.sources[source];
        state(source);
      }
    }
    await save(selection);
    if (!Object.keys(selection.sources).length) disconnect();
  }).catch(() => {});
});

api.tabs.onUpdated.addListener((tabId, changes, tab) => {
  if (!changes.url && changes.status !== "complete") return;
  void serialize(async () => {
    const selection = await load();
    if (!selection.enabled) return;
    for (const source of SOURCES) {
      const binding = selection.sources[source];
      if (binding?.tabId !== tabId) continue;
      if (!sameTab(binding, { tab, url: changes.url ?? tab.url })) {
        state(source, changes.url?.startsWith("https://login.microsoftonline.com/") ? "signed_out" : "unavailable");
      } else if (changes.status === "complete") {
        await attach(binding).catch(() => state(source));
      }
    }
  }).catch(() => {});
});

api.alarms.onAlarm.addListener((alarm) => {
  if (alarm.name === RECONNECT) void serialize(async () => ensureConnected(await load())).catch(() => {});
});
void api.alarms.create(RECONNECT, { periodInMinutes: 0.5 });
void serialize(async () => ensureConnected(await load())).catch(() => {});
