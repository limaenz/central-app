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
    runtime: { id: "fixture", onMessage: event(), connectNative: () => bridge },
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
        if (message.central === "start") return { binding: message.binding };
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
