import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import vm from "node:vm";

function event() {
  const listeners = new Set();
  return {
    addListener: listener => listeners.add(listener),
    removeListener: listener => listeners.delete(listener),
    emit: (...args) => [...listeners].forEach(listener => listener(...args))
  };
}

test("a frozen Outlook tab can wake only with ready search proof for its binding", async () => {
  const url = "https://outlook.cloud.microsoft/mail/inbox";
  let selection = { enabled: true, sources: { outlook: { id: "bound-tab", tabId: 2, name: "outlook", origin: new URL(url).origin } } };
  const previousTab = { id: 1, windowId: 1, active: true };
  const outlookTab = { id: 2, windowId: 1, url, active: false, frozen: false, discarded: false };
  const tabs = [previousTab, outlookTab];
  const activations = [];
  const posts = [];
  let writes = 0;
  const bridge = { onMessage: event(), onDisconnect: event(), postMessage: value => posts.push(value) };
  const api = {
    alarms: { create() {}, onAlarm: event() },
    runtime: { id: "fixture", onStartup: event(), onMessage: event(), connectNative: () => bridge },
    storage: { session: {
      get: async () => ({ selection: structuredClone(selection) }),
      set: async update => {
        writes++;
        selection = structuredClone(update.selection);
      }
    } },
    tabs: {
      onUpdated: event(), onRemoved: event(), onActivated: event(),
      get: async id => ({ ...tabs.find(tab => tab.id === id) }),
      query: async () => tabs.filter(tab => tab.active).map(tab => ({ ...tab })),
      update: async id => {
        activations.push(id);
        for (const tab of tabs) tab.active = tab.id === id;
        api.tabs.onActivated.emit({ tabId: id, windowId: 1 });
        if (id === outlookTab.id) setTimeout(() => { outlookTab.frozen = false; }, 30);
      },
      sendMessage: async (_, message) => {
        if (message.central === "v5:start") return { binding: message.binding };
        assert.equal(outlookTab.active, true);
        assert.equal(outlookTab.frozen, false);
        return { ok: true, result: { items: [], partial: false } };
      }
    }
  };
  const nativeSearch = { type: "command", action: "search", source: "outlook", requestId: "test-search", query: "teste", binding: "bound-tab" };
  const context = vm.createContext({ browser: api, CentralConfig: { fixtureAllowed: false }, URL, setTimeout, nativeSearch });
  for (const file of ["contract.js", "background.js"]) {
    vm.runInContext(await readFile(new URL(`../${file}`, import.meta.url), "utf8"), context);
  }
  const idle = () => vm.runInContext("mutation", context);
  const search = () => vm.runInContext("command(port, nativeSearch)", context);
  const freeze = async () => {
    outlookTab.frozen = true;
    api.tabs.onUpdated.emit(outlookTab.id, { frozen: true });
    await idle();
  };
  const ready = async (binding = "bound-tab", search = true) => {
    api.runtime.onMessage.emit({ central: "snapshot", snapshot: { type: "snapshot", source: "outlook", state: "ready", binding, search, items: [] } },
      { id: "fixture", tab: outlookTab, url });
    await idle();
  };

  await idle();
  await ready("another-binding");
  await freeze();
  assert.equal(posts.at(-1).search, false);
  await search();
  assert.equal(posts.at(-1).ok, false);
  assert.deepEqual(activations, []);

  outlookTab.frozen = false;
  api.tabs.onUpdated.emit(outlookTab.id, { frozen: false });
  await idle();
  await ready();
  await ready();
  assert.equal(writes, 1);
  await freeze();
  assert.equal(posts.at(-1).state, "frozen");
  assert.equal(posts.at(-1).search, true);
  await search();
  assert.equal(posts.at(-1).ok, true);
  assert.deepEqual(activations, [2, 1]);

  outlookTab.discarded = true;
  api.tabs.onUpdated.emit(outlookTab.id, { discarded: true });
  await idle();
  assert.equal(posts.at(-1).state, "discarded");
  assert.equal(selection.sources.outlook.search, undefined);
  await search();
  assert.equal(posts.at(-1).ok, false);
  assert.deepEqual(activations, [2, 1]);
});

test("a lost Teams listener reconnects once on the same tab without activation or reply replay", async () => {
  const url = "https://teams.cloud.microsoft/v2/";
  const tab = { id: 4, url, windowId: 2, active: false };
  const binding = { id: "teams-binding", tabId: 4, origin: new URL(url).origin, name: "teams" };
  const posts = [];
  const bridge = { onMessage: event(), onDisconnect: event(), postMessage: value => posts.push(value) };
  let attached = true;
  let injections = 0;
  let attempts = 0;
  const api = {
    alarms: { create() {}, onAlarm: event() },
    runtime: { id: "fixture", onStartup: event(), onMessage: event(), connectNative: () => bridge },
    storage: { session: { get: async () => ({ selection: { enabled: true, sources: { teams: binding } } }) } },
    scripting: { executeScript: async ({ target }) => {
      assert.equal(target.tabId, tab.id);
      injections++;
      attached = true;
    } },
    tabs: {
      onRemoved: event(), onUpdated: event(), query: async () => [], get: async () => tab,
      sendMessage: async (id, message) => {
        assert.equal(id, tab.id);
        if (message.central === "v5:command") attempts++;
        if (!attached) throw new Error("Receiving end does not exist");
        if (message.central === "v5:start") return { binding: binding.id };
        return { ok: true, result: { messages: [] } };
      }
    }
  };
  const request = { type: "command", requestId: "test", action: "history", id: "teams:48%3Anotes", binding: binding.id };
  const context = vm.createContext({ browser: api, CentralConfig: { fixtureAllowed: false }, URL, setTimeout, request });
  for (const file of ["contract.js", "background.js"]) {
    vm.runInContext(await readFile(new URL(`../${file}`, import.meta.url), "utf8"), context);
  }
  await vm.runInContext("mutation", context);
  attached = false;
  await vm.runInContext("command(port, request)", context);
  assert.equal(posts.at(-1).ok, true);
  assert.equal(injections, 1);
  assert.equal(attempts, 2);
  attached = false;
  Object.assign(request, { requestId: "send", action: "reply", text: "Uma vez" });
  await vm.runInContext("command(port, request)", context);
  assert.equal(posts.at(-1).result.state, "uncertain");
  assert.equal(attempts, 3);
  assert.equal(injections, 1);
});

test("replaces legacy readers in place and restores only discarded bound tabs", async () => {
  const url = "https://teams.cloud.microsoft/v2/";
  const tab = { id: 4, url, windowId: 2, active: false, status: "complete" };
  const binding = { id: "team", tabId: 4, origin: new URL(url).origin, name: "teams" };
  const posts = [];
  const bridge = { onMessage: event(), onDisconnect: event(), postMessage: value => posts.push(value) };
  const actions = [];
  let currentReader = false;
  const api = {
    alarms: { create() {}, onAlarm: event() },
    runtime: { id: "fixture", onStartup: event(), onMessage: event(), connectNative: () => bridge },
    storage: { session: { get: async () => ({ selection: { enabled: true, sources: { teams: binding } } }) } },
    scripting: { executeScript: async ({ target }) => {
      assert.equal(target.tabId, tab.id);
      actions.push("inject");
      currentReader = true;
    } },
    windows: { get: async () => ({ focused: true }) },
    tabs: {
      onRemoved: event(), onUpdated: event(), query: async () => [], get: async () => ({ ...tab }),
      reload: async id => {
        assert.equal(id, tab.id);
        assert(tab.discarded);
        actions.push("restore");
        tab.discarded = false;
        currentReader = false;
      },
      sendMessage: async (_, message) => {
        if (message.central === "stop") actions.push("stop");
        if (message.central === "v5:start" && currentReader) return { binding: binding.id };
        if (message.central === "v5:command" && currentReader) return { ok: true };
      }
    }
  };
  const request = { type: "command", requestId: "test", action: "refresh", source: "teams", automatic: true, binding: binding.id };
  const context = vm.createContext({ browser: api, CentralConfig: { fixtureAllowed: false }, URL, setTimeout, request });
  for (const file of ["contract.js", "background.js"]) {
    vm.runInContext(await readFile(new URL(`../${file}`, import.meta.url), "utf8"), context);
  }
  await vm.runInContext("mutation", context);
  const refresh = () => vm.runInContext("command(port, request)", context);
  await refresh();
  assert.equal(posts.at(-1).ok, true);
  assert.deepEqual(actions, ["stop", "inject"]);
  tab.frozen = true;
  await refresh();
  assert.equal(posts.at(-1).ok, false);
  tab.frozen = false;
  tab.discarded = true;
  tab.url = "https://example.org/";
  await refresh();
  assert.equal(posts.at(-1).ok, false);
  assert.deepEqual(actions, ["stop", "inject"]);
  tab.url = url;
  await refresh();
  assert.equal(posts.at(-1).ok, true);
  assert.deepEqual(actions, ["stop", "inject", "restore", "stop", "inject"]);
});

test("a browser restart links the permitted tabs again without a click", async () => {
  const start = async ({ tabs, allowed, local = {}, session = {} }) => {
    const posts = [];
    let connections = 0;
    const pick = (store, key) => key in store ? { [key]: structuredClone(store[key]) } : {};
    const api = {
      alarms: { create() {}, onAlarm: event() },
      runtime: { id: "fixture", getURL: path => path, onStartup: event(), onMessage: event(), connectNative: () => {
        connections++;
        return { onMessage: event(), onDisconnect: event(), postMessage: value => posts.push(value), disconnect() {} };
      } },
      permissions: { contains: async ({ origins }) => origins.every(origin => allowed.includes(origin)) },
      storage: {
        session: { get: async key => pick(session, key), set: async update => Object.assign(session, structuredClone(update)) },
        local: { get: async key => pick(local, key), set: async update => Object.assign(local, structuredClone(update)) }
      },
      tabs: {
        onRemoved: event(), onUpdated: event(), query: async () => tabs, get: async id => tabs.find(tab => tab.id === id),
        sendMessage: async (_, message) => message.central === "v5:start" ? { binding: message.binding } : undefined
      }
    };
    const pending = [];
    const context = vm.createContext({ browser: api, crypto, CentralConfig: { fixtureAllowed: false }, URL,
      setTimeout: (run, ms) => pending.push({ run, ms }) });
    for (const file of ["contract.js", "background.js"]) {
      vm.runInContext(await readFile(new URL(`../${file}`, import.meta.url), "utf8"), context);
    }
    await vm.runInContext("mutation", context);
    return {
      session, local, connections: () => connections,
      loseConnection: () => vm.runInContext("port.onDisconnect.emit()", context),
      retry: async () => {
        const timer = pending.shift();
        timer.run();
        await vm.runInContext("mutation", context);
        return timer.ms;
      },
      popup: central => new Promise(reply => api.runtime.onMessage.emit({ central }, { id: "fixture", url: "popup.html" }, reply)),
      alarm: async () => {
        api.alarms.onAlarm.emit({ name: "central-bridge" });
        await vm.runInContext("mutation", context);
      }
    };
  };
  const teams = { id: 7, url: "https://teams.cloud.microsoft/v2/" };
  const outlook = { id: 8, url: "https://outlook.cloud.microsoft/mail/" };
  const allowed = ["https://teams.cloud.microsoft/*", "https://outlook.cloud.microsoft/*"];
  const linked = browser => Object.fromEntries(Object.entries(browser.session.selection?.sources ?? {}).map(([name, { tabId }]) => [name, tabId]));

  const restarted = await start({ tabs: [{ id: 1 }, teams, outlook], allowed });
  assert.deepEqual(linked(restarted), { teams: 7, outlook: 8 });
  assert.equal(restarted.connections(), 1);
  const original = structuredClone(restarted.session.selection);
  restarted.loseConnection();
  assert.equal(await restarted.retry(), 1000);
  assert.equal(restarted.connections(), 2);
  assert.deepEqual(restarted.session.selection, original);
  restarted.loseConnection();
  assert.equal(await restarted.retry(), 2000);
  assert.equal(restarted.connections(), 3);

  const denied = await start({ tabs: [teams, outlook], allowed: allowed.slice(0, 1) });
  assert.deepEqual(linked(denied), { teams: 7 });

  const ambiguous = await start({ tabs: [teams, { ...teams, id: 9 }, { ...outlook, incognito: true }], allowed });
  assert.deepEqual(linked(ambiguous), {});
  assert.equal(ambiguous.connections(), 0);

  const tabs = [];
  const late = await start({ tabs, allowed });
  assert.deepEqual(linked(late), {});
  tabs.push(teams);
  await late.alarm();
  assert.deepEqual(linked(late), { teams: 7 });

  restarted.loseConnection();
  assert.equal((await restarted.popup("pause")).ok, true);
  assert.equal(await restarted.retry(), 4000);
  assert.equal(restarted.connections(), 3);
  const paused = await start({ tabs: [teams, outlook], allowed, local: restarted.local });
  assert.deepEqual(linked(paused), {});
  assert.equal(paused.connections(), 0);
  assert.equal((await paused.popup("resume")).ok, true);
  assert.deepEqual(linked(paused), { teams: 7, outlook: 8 });
  assert.equal(paused.local.paused, false);
});

test("opening an item wakes its page, linked pages stay loaded, and new files on disk are applied", async () => {
  const url = "https://outlook.cloud.microsoft/mail/inbox";
  const binding = { id: "mail", tabId: 2, origin: new URL(url).origin, name: "outlook" };
  const previousTab = { id: 1, windowId: 1, active: true };
  const tab = { id: 2, windowId: 1, url, active: false, frozen: false, discarded: false, autoDiscardable: true };
  const posts = [];
  const activations = [];
  let version = "1.0.0";
  let stuck = false;
  let reloads = 0;
  let selection = { enabled: true, sources: { outlook: binding } };
  const bridge = { onMessage: event(), onDisconnect: event(), postMessage: value => posts.push(value), disconnect() {} };
  const api = {
    alarms: { create() {}, onAlarm: event() },
    runtime: { id: "fixture", onStartup: event(), onMessage: event(), connectNative: () => bridge,
      getURL: path => path, getManifest: () => ({ version: "1.0.0" }), reload: () => { reloads++; } },
    storage: {
      session: { get: async () => ({ selection: structuredClone(selection) }), set: async update => { selection = structuredClone(update.selection); } },
      local: { get: async () => ({}), set: async () => {} }
    },
    permissions: { contains: async () => false },
    tabs: {
      onUpdated: event(), onRemoved: event(), onActivated: event(),
      get: async id => ({ ...(id === 1 ? previousTab : tab) }),
      query: async () => [previousTab, tab].filter(item => item.active).map(item => ({ ...item })),
      update: async (id, changes) => {
        if ("autoDiscardable" in changes) tab.autoDiscardable = changes.autoDiscardable;
        if (!changes.active) return;
        activations.push(id);
        previousTab.active = id === 1;
        tab.active = id === 2;
        if (id === 2) tab.frozen = false;
      },
      sendMessage: async (_, message) => message.central === "v5:start" ? { binding: message.binding } :
        stuck && !tab.active ? { ok: false, error: "A aba não confirmou o item selecionado.", asleep: true } :
        { ok: true, result: { messages: [], before: null } }
    }
  };
  const request = { type: "command", requestId: "open", action: "history", id: "outlook:AAMkAGFicticio01", binding: "mail" };
  const context = vm.createContext({ browser: api, CentralConfig: { fixtureAllowed: false }, URL, setTimeout, request, crypto,
    fetch: async () => ({ json: async () => ({ version }) }) });
  for (const file of ["contract.js", "background.js"]) {
    vm.runInContext(await readFile(new URL(`../${file}`, import.meta.url), "utf8"), context);
  }
  const send = () => vm.runInContext("command(port, request)", context);
  const message = value => new Promise(reply => api.runtime.onMessage.emit(value, { id: "fixture", url: "popup.html" }, reply));
  await vm.runInContext("mutation", context);
  assert.equal(tab.autoDiscardable, false);

  // A PC left on the browser must not block an automatic wake. Restore its previous tab.
  api.windows = { get: async () => ({ focused: true }) };
  tab.frozen = true;
  await vm.runInContext('command(port, { type: "command", requestId: "wake", action: "refresh", source: "outlook", automatic: true, binding: "mail" })', context);
  assert.equal(posts.at(-1).ok, true);
  assert.deepEqual(activations.splice(0), [2, 1]);
  assert.equal(previousTab.active, true);
  assert.equal(tab.active, false);

  tab.frozen = true;
  await send();
  assert.equal(posts.at(-1).ok, true);
  assert.deepEqual(activations, [2, 1]);
  tab.frozen = true;
  Object.assign(request, { requestId: "probe", id: "teams:48%3Anotes", probe: "last" });
  selection.sources.teams = { ...binding, name: "teams", origin: "https://teams.cloud.microsoft" };
  await send();
  assert.equal(posts.at(-1).ok, false);
  assert.deepEqual(activations, [2, 1]);
  delete selection.sources.teams;
  tab.frozen = false;

  // A hidden page that does not change its view is shown once, and never for a periodic check.
  stuck = true;
  delete request.probe;
  Object.assign(request, { requestId: "stuck", id: "outlook:AAMkAGFicticio01" });
  await send();
  assert.equal(posts.at(-1).ok, true);
  assert.deepEqual(activations, [2, 1, 2, 1]);
  stuck = false;

  assert.equal(await message({ central: "nap" }), true);
  const alarm = async () => {
    api.alarms.onAlarm.emit({ name: "central-bridge" });
    await new Promise(resolve => setTimeout(resolve, 50));
  };
  await alarm();
  assert.equal(reloads, 0);
  version = "1.0.1";
  await alarm();
  assert.equal(reloads, 1);
  assert.equal((await message({ central: "pause" })).ok, true);
  assert.equal(tab.autoDiscardable, true);
});
