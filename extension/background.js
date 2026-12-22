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
let tabActivation = Promise.resolve();
const operations = new Map();
const inactiveTabs = new Set();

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

function state(source, status = "unavailable", binding = null) {
  const snapshot = { type: "snapshot", source, state: status, items: [] };
  if (binding?.id) snapshot.binding = binding.id;
  if (status === "frozen" && binding?.id) {
    snapshot.search = binding.search === true && !binding.signedOut;
  }
  post(port, snapshot);
}

function updateSearchProof(binding, available) {
  if ((binding.search === true) === available) return false;
  if (available) binding.search = true;
  else delete binding.search;
  return true;
}

async function unavailable(selection, source, binding, status = "unavailable") {
  inactiveTabs.add(binding.tabId);
  if (updateSearchProof(binding, false)) await save(selection);
  state(source, status, binding);
}

function stoppedError() {
  return new Error("Conexão pausada ou aba indisponível.");
}

async function attach(binding, reset) {
  const message = { central: "v3:start", name: binding.name, binding: binding.id, reset };
  const existing = await api.tabs.sendMessage(binding.tabId, message, { frameId: 0 }).catch(() => null);
  if (existing?.binding === binding.id) return;
  // Older readers ignore the versioned handshake. Retire their observer
  // before installing this package's reader. Never reload a live page.
  await api.tabs.sendMessage(binding.tabId, { central: "stop" }, { frameId: 0 }).catch(() => {});
  await api.scripting.executeScript({
    target: { tabId: binding.tabId, frameIds: [0] },
    files: ["config.js", "contract.js", "content.js"]
  });
  const started = await api.tabs.sendMessage(binding.tabId, message, { frameId: 0 });
  if (started?.binding !== binding.id) throw stoppedError();
}

async function stopTab(binding) {
  if (!binding) return;
  const current = await api.tabs.get(binding.tabId).catch(() => null);
  if (!current || current.frozen || current.discarded) return;
  await api.tabs.sendMessage(binding.tabId, { central: "stop" }, { frameId: 0 }).catch(() => {});
}

function disconnect() {
  const previous = port;
  port = undefined;
  previous?.disconnect();
}

async function signedOut(selection, source) {
  const binding = selection.sources[source];
  if (!binding.signedOut) {
    binding.signedOut = true;
    binding.id = crypto.randomUUID();
    updateSearchProof(binding, false);
    inactiveTabs.add(binding.tabId);
    await save(selection);
  }
  state(source, "signed_out", binding);
}

async function updateTab(selection, source, tab, reset) {
  const binding = selection.sources[source];
  if (tab.url?.startsWith("https://login.microsoftonline.com/")) {
    await signedOut(selection, source);
  } else if (!sameTab(binding, { tab, url: tab.url })) {
    await unavailable(selection, source, binding);
  } else if (tab.discarded) {
    await unavailable(selection, source, binding, "discarded");
  } else if (tab.frozen) {
    inactiveTabs.add(tab.id);
    state(source, "frozen", binding);
  } else {
    const resumed = inactiveTabs.delete(tab.id);
    await attach(binding, reset || resumed);
  }
}

async function syncTabs(selection, reset) {
  let upgraded = false;
  for (const binding of Object.values(selection.sources)) {
    if (!binding.id) {
      binding.id = crypto.randomUUID();
      upgraded = true;
    }
  }
  if (upgraded) await save(selection);
  for (const source of SOURCES) {
    const binding = selection.sources[source];
    if (!binding) {
      state(source);
      continue;
    }
    try {
      const current = await api.tabs.get(binding.tabId);
      await updateTab(selection, source, current, reset);
    } catch {
      await unavailable(selection, source, binding);
    }
  }
}

async function ensureConnected(selection) {
  if (!selection.enabled || !Object.keys(selection.sources).length) return;
  const reconnecting = !port;
  if (reconnecting) {
    const connection = api.runtime.connectNative(HOST);
    port = connection;
    connection.onDisconnect.addListener(() => {
      // Reading lastError avoids an unchecked Chrome error when the host is absent.
      void api.runtime.lastError;
      if (port === connection) port = undefined;
    });
    connection.onMessage.addListener((message) => void command(connection, message));
  }
  await syncTabs(selection, reconnecting);
}

async function dispatch(tabId, message) {
  const result = await api.tabs.sendMessage(tabId, { central: "v3:command", command: message }, { frameId: 0 });
  if (typeof result?.ok !== "boolean") throw stoppedError();
  return result;
}

async function restoreDiscarded(binding) {
  // A discarded tab has no document to receive messages. Only target the
  // original tab while its URL and current binding are still confirmed.
  const selection = await load();
  const live = selection.sources[binding.name];
  const tab = await api.tabs.get(binding.tabId);
  if (!selection.enabled || live?.id !== binding.id || live.signedOut ||
      !tab.discarded || !sameTab(live, { tab, url: tab.url })) throw stoppedError();
  await api.tabs.reload(tab.id);
  const deadline = Date.now() + 7000;
  do {
    await new Promise(resolve => setTimeout(resolve, 250));
    const updated = await api.tabs.get(tab.id);
    if (!sameTab(binding, { tab: updated, url: updated.url })) throw stoppedError();
    if (updated.discarded || updated.status !== "complete") continue;
    const current = await load();
    const selected = current.sources[binding.name];
    if (!current.enabled || selected?.id !== binding.id || selected.signedOut ||
        selected.tabId !== updated.id) throw stoppedError();
    return updated;
  } while (Date.now() < deadline);
  throw stoppedError();
}

async function waitForActiveSearchTab(binding, interrupted) {
  const deadline = Date.now() + 2000;
  do {
    const tab = await api.tabs.get(binding.tabId);
    if (interrupted() || !tab.active || tab.discarded || !sameTab(binding, { tab, url: tab.url })) throw stoppedError();
    if (!tab.frozen) return;
    await new Promise(resolve => setTimeout(resolve, 100));
  } while (Date.now() < deadline);
  throw stoppedError();
}

async function searchInActiveTab(tab, binding, message) {
  const [previous] = await api.tabs.query({ active: true, windowId: tab.windowId });
  if (!previous) throw stoppedError();

  const changedTab = previous.id !== tab.id;

  let interrupted = false;
  const onActivated = ({ tabId, windowId }) => {
    if (windowId === tab.windowId && tabId !== tab.id) interrupted = true;
  };
  api.tabs.onActivated.addListener(onActivated);
  try {
    if (changedTab || tab.frozen) await api.tabs.update(tab.id, { active: true });
    await waitForActiveSearchTab(binding, () => interrupted);
    const selection = await load();
    const current = selection.sources[binding.name];
    if (interrupted || !selection.enabled || current?.id !== binding.id || current.signedOut ||
        (tab.frozen && message.action === "search" && current.search !== true)) throw stoppedError();
    if (tab.frozen || inactiveTabs.has(tab.id)) {
      await attach(current, inactiveTabs.delete(tab.id));
    }
    if (interrupted) throw stoppedError();
    return await dispatch(tab.id, message);
  } finally {
    try {
      const [current, original] = await Promise.all([
        api.tabs.get(tab.id).catch(() => null), api.tabs.get(previous.id).catch(() => null)
      ]);
      if (changedTab && !interrupted && current?.active && current.windowId === tab.windowId && original?.windowId === tab.windowId) {
        await api.tabs.update(previous.id, { active: true }).catch(() => {});
      }
    } finally {
      api.tabs.onActivated.removeListener(onActivated);
    }
  }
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
  const { source } = ["search", "refresh"].includes(message.action) ? message : parseId(message.id);
  const result = (async () => {
    const selection = await load();
    const binding = selection.sources[source];
    if (!selection.enabled || !binding || binding.signedOut || connection !== port ||
        message.binding !== undefined && message.binding !== binding.id) throw stoppedError();
    let current = await api.tabs.get(binding.tabId);
    const activateForSearch = message.action === "search";
    const isRefresh = message.action === "refresh";
    if (isRefresh && current.discarded && message.binding === binding.id) {
      current = await restoreDiscarded(binding);
    }
    if (isRefresh && message.automatic && current.frozen && !current.active &&
        (await api.windows.get(current.windowId)).focused) throw stoppedError();
    const canWake = isRefresh || (activateForSearch && binding.search === true);
    if ((current.frozen && !canWake) || current.discarded ||
        !sameTab(binding, { tab: current, url: current.url })) throw stoppedError();
    try {
      if (activateForSearch || (isRefresh && current.frozen)) {
        const activated = tabActivation.then(() => searchInActiveTab(current, binding, message));
        tabActivation = activated.catch(() => {});
        return await activated;
      }
      if (isRefresh) await attach(binding, inactiveTabs.delete(binding.tabId));
      return await dispatch(binding.tabId, message);
    } catch {
      if (message.action === "reply") {
        return { ok: true, result: { state: "uncertain", error: "A aba mudou durante a operação." } };
      }
      // Reconnect a missing content listener once, without activating or
      // reloading the tab. No recovery path may replay a send.
      if (message.action === "history" && source === "teams" && message.binding === binding.id) {
        const selected = await load();
        const live = selected.sources[source];
        const tab = await api.tabs.get(binding.tabId);
        if (connection === port && selected.enabled && live?.id === binding.id && !live.signedOut &&
            !tab.frozen && !tab.discarded && sameTab(live, { tab, url: tab.url })) {
          await attach(live, true);
          return await dispatch(tab.id, message);
        }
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
      const old = selection.sources[page.name];
      const oldTab = old && await api.tabs.get(old.tabId).catch(() => null);
      if (oldTab && !oldTab.frozen && !oldTab.discarded) await stopTab(old);
      selection.sources[page.name] = { tabId: current.id, origin: page.origin, name: page.name, id: crypto.randomUUID() };
      selection.enabled = true;
      await save(selection);
      await ensureConnected(selection);
      return { ok: true };
    }
    case "pause":
      selection.enabled = false;
      await save(selection);
      await Promise.all(SOURCES.map((source) => stopTab(selection.sources[source])));
      for (const source of SOURCES) state(source, "unavailable", selection.sources[source]);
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
    void serialize(async () => {
      const selection = await load();
      const snapshot = message.snapshot;
      const binding = selection.sources[snapshot?.source];
      if (!selection.enabled || !sameTab(binding, sender) || snapshot.binding !== binding.id) return;
      if (snapshot.state === "signed_out") {
        await signedOut(selection, snapshot.source);
      } else if (!inactiveTabs.has(binding.tabId)) {
        const changed = updateSearchProof(binding, snapshot.state === "ready" && snapshot.search === true);
        const signedIn = binding.signedOut && snapshot.state === "ready";
        if (signedIn) binding.signedOut = false;
        if (changed || signedIn) await save(selection);
        if (!port) return { accepted: false };
        post(port, snapshot);
        return { accepted: true };
      }
      return { accepted: false };
    }).then(reply, () => reply({ accepted: false }));
    return true;
  }
  if (sender.url !== api.runtime.getURL("popup.html")) return false;
  serialize(() => onPopup(message)).then(reply, (failure) => reply({ error: failure.message }));
  return true;
});

api.tabs.onRemoved.addListener((tabId) => {
  void serialize(async () => {
    const selection = await load();
    for (const source of SOURCES) {
      const binding = selection.sources[source];
      if (binding?.tabId === tabId) {
        inactiveTabs.delete(tabId);
        delete selection.sources[source];
        state(source, "unavailable", binding);
      }
    }
    await save(selection);
    if (!Object.keys(selection.sources).length) disconnect();
  }).catch(() => {});
});

api.tabs.onUpdated.addListener((tabId, changes) => {
  if (!changes.url && changes.status !== "complete" && typeof changes.frozen !== "boolean" &&
      typeof changes.discarded !== "boolean") return;
  void serialize(async () => {
    const selection = await load();
    if (!selection.enabled) return;
    for (const source of SOURCES) {
      const binding = selection.sources[source];
      if (binding?.tabId !== tabId) continue;
      try {
        const tab = await api.tabs.get(tabId);
        if (tab.frozen && changes.url && updateSearchProof(binding, false)) await save(selection);
        await updateTab(selection, source, tab, changes.status === "complete");
      } catch {
        await unavailable(selection, source, binding);
      }
    }
  }).catch(() => {});
});

api.alarms.onAlarm.addListener((alarm) => {
  if (alarm.name === RECONNECT) void serialize(async () => ensureConnected(await load())).catch(() => {});
});
void api.alarms.create(RECONNECT, { periodInMinutes: 0.5 });
void serialize(async () => ensureConnected(await load())).catch(() => {});
