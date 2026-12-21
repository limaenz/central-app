(function () {
  "use strict";

  if (globalThis.CentralContentLoaded) return;
  globalThis.CentralContentLoaded = true;

  const api = globalThis.browser ?? globalThis.chrome;
  const { classify, readSourceRef, makeId, parseId, text, body, timestamp, validateCommand } = CentralContract;
  const fixtureAllowed = CentralConfig.fixtureAllowed;
  const definition = {
    teams: {
      rows: '[data-tid="chat-list-item"],[data-tid="chat-list-item-button"],[role="treeitem"][data-conversation-id]',
      directId: ["data-conversation-id", "data-chat-id"],
      title: '[data-tid="chat-list-item-title"],[data-tid="chat-list-item-name"]',
      preview: '[data-tid="chat-list-item-preview"],[data-tid="chat-list-item-message-preview"]',
      latest: "data-last-message-id",
      list: '[data-tid="chat-list"],[data-tid="chat-list-container"]',
      panel: '[data-tid="chat-pane"],[data-tid="chat-pane-content"],main[data-conversation-id]',
      panelHeading: '[data-tid="chat-header-title"],[data-tid="chat-title"],[role="heading"],h1,h2',
      history: '[data-tid="message-list"],[data-tid="chat-pane-message-list"],[role="log"]',
      message: '[data-tid="chat-pane-item"][data-message-id],[data-tid="chat-pane-item"][id],[data-message-id][data-tid="message-bubble"]',
      messageText: '[data-tid="message-body"],[data-tid="message-content"],[data-tid="chat-pane-message"]',
      author: '[data-tid="message-author"],[data-tid="message-author-name"]',
      own: '[data-is-own="true"],[data-tid="message-bubble-own"],.fui-ChatMyMessage',
      composer: '[data-tid="sendbox"][contenteditable=true],[data-tid="sendbox"] [contenteditable=true][role=textbox],[data-tid="ckeditor"][contenteditable=true],textarea[data-tid="sendbox"]',
      send: 'button[data-tid="send-message-button"],button[data-tid="send-button"]'
    },
    outlook: {
      rows: '[role="option"][data-message-id],[role="option"][data-itemid],[role="option"][data-item-id],[data-testid="mail-list-item"]',
      directId: ["data-message-id", "data-itemid", "data-item-id"],
      title: '[data-testid="mail-subject"],[data-testid="MailListItemSubject"],[data-subject]',
      preview: '[data-testid="mail-preview"],[data-testid="MailListItemPreview"],[data-preview]',
      latest: null,
      list: '[aria-label="Message list"],[aria-label="Lista de mensagens"],[data-testid="mail-list"]',
      panel: '[data-testid="reading-pane"],[data-testid="MailReadingPane"],main[data-message-id]',
      panelHeading: '[data-testid="mail-subject"],[data-subject],[role="heading"],h1,h2',
      mailBody: '[data-testid="mail-body"],[data-testid="MessageBody"],[aria-label="Message body"],[aria-label="Corpo da mensagem"]',
      author: '[data-testid="mail-sender"],[data-testid="SenderName"],[data-sender]'
    }
  };
  let active = null;
  let observer;
  let timer;
  let previous;
  let busy = false;

  function session() {
    const current = classify(location.href, fixtureAllowed);
    return active && current?.name === active.name && current.origin === active.origin ? active : null;
  }

  function matches(scope, selector) {
    return [...scope.querySelectorAll(selector)].filter(element => {
      if (element.closest('[hidden],[aria-hidden="true"]')) return false;
      return element.getClientRects().length > 0;
    });
  }

  function unique(scope, selector) {
    const elements = matches(scope, selector).filter(element => {
      return !element.parentElement?.closest(selector);
    });
    return elements.length === 1 ? elements[0] : null;
  }

  function content(element) {
    return element?.innerText ?? element?.textContent ?? "";
  }

  function readTime(element) {
    const value = element.getAttribute("data-timestamp") ??
      element.querySelector("time[datetime]")?.getAttribute("datetime");
    return timestamp(value);
  }

  function hrefRef(element, current) {
    const link = element.getAttribute("href");
    return link ? readSourceRef(current.name, link, location.href, fixtureAllowed) : null;
  }

  function attributeRef(element, current) {
    const values = new Set(current.spec.directId.map(name => element.getAttribute(name)).filter(Boolean));
    if (!values.size) return null;
    const [ref] = values;
    return values.size === 1 && makeId(current.name, ref) ? ref : false;
  }

  function reference(element, current) {
    const direct = attributeRef(element, current);
    if (direct === false) return null;
    const signals = [direct, hrefRef(element, current)];
    for (const anchor of element.querySelectorAll("a[href]")) signals.push(hrefRef(anchor, current));
    const ids = new Set(signals.filter(ref => makeId(current.name, ref)));
    return ids.size === 1 ? ids.values().next().value : null;
  }

  function collect(current) {
    const { name, spec } = current;
    const uniqueRows = new Map();
    const duplicateIds = new Set();
    const list = unique(document, spec.list);
    if (!list || list.closest(spec.panel)) return uniqueRows;
    const matchingRows = matches(list, spec.rows);
    for (const element of matchingRows) {
      if (element.parentElement?.closest(spec.rows)) continue;
      const ref = reference(element, current);
      const id = makeId(name, ref);
      if (!id) continue;
      if (uniqueRows.has(id)) {
        duplicateIds.add(id);
        continue;
      }
      const title = text(content(element.querySelector(spec.title)) || element.getAttribute("aria-label"), 180);
      if (!title) continue;
      const preview = text(content(element.querySelector(spec.preview)), 500);
      const time = readTime(element);
      const last = spec.latest && element.getAttribute(spec.latest);
      const eventKey = last ? text(last, 200) : JSON.stringify([time, preview]);
      uniqueRows.set(id, { element, item: { id, source: name, title, preview, timestamp: time, eventKey } });
    }
    for (const id of duplicateIds) uniqueRows.delete(id);
    return uniqueRows;
  }

  function publish(force = false) {
    const current = session();
    if (!current) return;
    const items = [...collect(current).values()].slice(0, 80).map(row => row.item);
    const signedOut = Boolean(document.querySelector('form[action*="login.microsoftonline.com"],input[name="loginfmt"],input[autocomplete="current-password"]'));
    const list = unique(document, current.spec.list);
    const ready = Boolean(list && !list.closest(current.spec.panel));
    const snapshot = {
      type: "snapshot",
      source: current.name,
      state: signedOut ? "signed_out" : ready ? "ready" : "unavailable",
      items: signedOut ? [] : items
    };
    const encoded = JSON.stringify(snapshot);
    if (force || encoded !== previous) {
      previous = encoded;
      void api.runtime.sendMessage({ central: "snapshot", snapshot }).catch(() => {});
    }
  }

  function start(name) {
    const page = classify(location.href, fixtureAllowed);
    if (page?.name !== name) return;
    active = { ...page, spec: definition[name] };
    if (!observer) {
      observer = new MutationObserver(() => {
        clearTimeout(timer);
        timer = setTimeout(publish, 160);
      });
      observer.observe(document.documentElement, {
        subtree: true, childList: true, attributes: true, characterData: true,
        attributeFilter: ["aria-label", "aria-hidden", "aria-current", "aria-selected", "data-last-message-id",
          "data-conversation-id", "data-chat-id", "data-message-id", "data-itemid", "data-item-id",
          "data-timestamp", "datetime", "href"]
      });
    }
    publish(true);
  }

  function stop() {
    active = null;
    observer?.disconnect();
    observer = undefined;
    clearTimeout(timer);
    previous = undefined;
  }

  function panelFor(current, target, row) {
    if (!session()) return null;
    const panel = unique(document, current.spec.panel);
    if (!panel) return null;
    const explicit = attributeRef(panel, current);
    const route = readSourceRef(current.name, location.href, location.href, fixtureAllowed);
    if (explicit === false || (explicit && explicit !== target.ref) || (route && route !== target.ref)) return null;
    if (explicit === target.ref) return panel;
    if (route !== target.ref || !row) return null;
    const selected = row.element.matches('[aria-selected="true"],[aria-current="page"],[aria-current="true"]');
    const heading = text(content(panel.querySelector(current.spec.panelHeading)), 180);
    return selected && heading && heading === row.item.title ? panel : null;
  }

  async function waitFor(check, ms) {
    const end = performance.now() + ms;
    while (performance.now() < end && session()) {
      const value = check();
      if (value) return value;
      await new Promise(resolve => setTimeout(resolve, 100));
    }
    return null;
  }

  async function openTarget(current, id, target) {
    const getRow = () => collect(current).get(id);
    const existing = panelFor(current, target, getRow());
    if (existing) return existing;
    const row = getRow();
    if (!row) throw new Error("O item não está disponível na lista atual.");
    const anchor = row.element.matches("a[href]") ? row.element :
      [...row.element.querySelectorAll("a[href]")].find(link => hrefRef(link, current) === target.ref);
    const button = row.element.matches('button,[role="button"],[role="treeitem"],[role="option"]') ?
      row.element : null;
    const control = anchor ?? button;
    if (!control || (anchor && hrefRef(anchor, current) !== target.ref)) {
      throw new Error("O navegador não apresentou um controle seguro para abrir o item.");
    }
    control.click();
    const opened = await waitFor(() => panelFor(current, target, getRow()), 3000);
    if (!opened) throw new Error("A aba não confirmou o item selecionado.");
    return opened;
  }

  function readTeams(panel, spec) {
    const messages = new Map();
    const duplicateIds = new Set();
    for (const node of matches(panel, spec.message)) {
      const id = node.getAttribute("data-message-id") || /^chat-message-(.+)$/.exec(node.id)?.[1];
      if (!id || !/^[A-Za-z0-9_:.+=%@~-]{1,240}$/.test(id)) continue;
      const messageText = body(content(node.querySelector(spec.messageText)), 4000);
      if (!messageText) continue;
      if (messages.has(id)) {
        duplicateIds.add(id);
        continue;
      }
      const author = text(content(node.querySelector(spec.author)), 160);
      const own = node.matches(spec.own) || Boolean(node.querySelector(spec.own));
      messages.set(id, { id, author, text: messageText, timestamp: readTime(node), own });
    }
    for (const id of duplicateIds) messages.delete(id);
    return [...messages.values()];
  }

  function page(messages, before = null, hasEarlier = true) {
    const index = before ? messages.findIndex(message => message.id === before) : messages.length;
    if (index < 0) throw new Error("O navegador não confirmou a posição no histórico.");
    const result = messages.slice(Math.max(0, index - 25), index);
    return { messages: result, before: result.length && (index > 25 || hasEarlier) ? result[0].id : null };
  }

  async function history(current, command, target) {
    const panel = await openTarget(current, command.id, target);
    const { spec } = current;
    const ensurePanel = () => panelFor(current, target, collect(current).get(command.id)) === panel;
    if (current.name === "outlook") {
      if (command.before) return { messages: [], before: null };
      const mailBody = unique(panel, spec.mailBody);
      const value = body(content(mailBody));
      if (!value || !ensurePanel()) throw new Error("O Outlook ainda não apresentou o corpo do e-mail.");
      return {
        messages: [{
          id: command.id, author: text(content(panel.querySelector(spec.author)), 160),
          text: value, timestamp: readTime(panel), own: false
        }],
        before: null
      };
    }
    let messages = readTeams(panel, spec);
    if (!ensurePanel()) throw new Error("A conversa mudou durante a leitura.");
    if (!messages.length) throw new Error("O Teams ainda não apresentou mensagens identificáveis.");
    if (!command.before || messages.some(message => message.id === command.before) &&
        messages[0].id !== command.before) return page(messages, command.before);
    if (messages[0].id !== command.before) {
      throw new Error("O navegador não confirmou a posição no histórico.");
    }
    const history = unique(panel, spec.history);
    if (!history) return page(messages, command.before, false);
    history.scrollTop = 0;
    const more = await waitFor(() => {
      if (!ensurePanel()) return null;
      const loaded = readTeams(panel, spec);
      const before = loaded.findIndex(message => message.id === command.before);
      return before > 0 ? loaded : null;
    }, 1200);
    if (!ensurePanel()) throw new Error("A conversa mudou durante a leitura.");
    messages = more ?? readTeams(panel, spec);
    return page(messages, command.before, Boolean(more));
  }

  function composerText(element) {
    return body(typeof element.value === "string" ? element.value : content(element), 4100);
  }

  function submitAvailable(button) {
    return button && !button.disabled && button.getAttribute("aria-disabled") !== "true";
  }

  async function replyToTeams(current, command, target) {
    // All commands reaching this function were independently checked in both contexts.
    const panel = await openTarget(current, command.id, target);
    const { spec } = current;
    const stillOpen = () => panelFor(current, target, collect(current).get(command.id)) === panel;
    const composer = unique(panel, spec.composer);
    const outgoing = body(command.text, 4000);
    if (!composer || composerText(composer) || !stillOpen()) {
      return { state: "failed", error: "Compositor indisponível ou com um rascunho existente." };
    }
    composer.focus();
    if (document.activeElement !== composer || !stillOpen() || composerText(composer)) {
      return { state: "failed", error: "Não foi possível selecionar o compositor exclusivo do chat." };
    }
    // Use the site's normal editable control and input events. A rejected edit remains a failure.
    const inserted = document.execCommand("insertText", false, outgoing);
    const send = inserted ? await waitFor(() => {
      const candidate = unique(panel, spec.send);
      return submitAvailable(candidate) ? candidate : null;
    }, 600) : null;
    if (!send || !stillOpen() || composerText(composer) !== outgoing || unique(panel, spec.send) !== send) {
      return { state: "failed", error: "O Teams não confirmou o rascunho e o destino antes do envio." };
    }
    const existing = new Set(readTeams(panel, spec).map(message => message.id));
    const dispatchedAt = Date.now();
    try {
      send.click();
      const confirmed = await waitFor(() => {
        if (!stillOpen() || composerText(composer)) return null;
        return readTeams(panel, spec).find(message => message.own && !existing.has(message.id) &&
          message.timestamp >= dispatchedAt - 5000 && message.text === outgoing);
      }, 5000);
      if (confirmed) return { state: "sent" };
    } catch {
      // A failed observation after invoking the control cannot establish the delivery outcome.
    }
    return { state: "uncertain", error: "A página ainda não confirmou a nova mensagem." };
  }

  async function run(command) {
    const error = validateCommand(command);
    if (error) return { ok: false, error };
    const current = session();
    const target = parseId(command.id);
    if (!current || current.name !== target.source) return { ok: false, error: "A aba da origem está indisponível." };
    if (busy) {
      const error = "Há outra operação em andamento nesta aba.";
      return command.action === "reply" ? { ok: true, result: { state: "failed", error } } :
        { ok: false, error };
    }
    busy = true;
    try {
      const result = command.action === "history" ? await history(current, command, target) :
        await replyToTeams(current, command, target);
      return { ok: true, result };
    } catch (failure) {
      return command.action === "reply" ?
        { ok: true, result: { state: "failed", error: failure.message } } :
        { ok: false, error: failure.message };
    } finally {
      busy = false;
    }
  }

  api.runtime.onMessage.addListener((message, sender, reply) => {
    if (!message || sender.id !== api.runtime.id) return false;
    if (message.central === "start") {
      start(message.name);
      reply({ ok: true });
    } else if (message.central === "stop") {
      stop();
      reply({ ok: true });
    } else if (message.central === "command") {
      void run(message.command).then(reply);
      return true;
    }
    return false;
  });
})();
