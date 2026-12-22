(function () {
  "use strict";

  // A newer worker can replace the reader in place, without navigating Teams.
  const previousReader = globalThis.CentralContentLoaded;
  if (previousReader?.revision === 3) return;
  previousReader?.dispose?.();

  const api = globalThis.browser ?? globalThis.chrome;
  const { classify, readSourceRef, makeId, parseId, text, body, timestamp, validateCommand } = CentralContract;
  const fixtureAllowed = CentralConfig.fixtureAllowed;
  const snapshotLimit = 80;
  const teamsHistoryTimes = new Map();
  const chatOffsets = new Map();
  // Weak keys avoid retaining nodes recycled by Teams. A late image can finish
  // after its text, without changing the last message ID.
  const imageStates = new WeakMap();
  const outlookFrontiers = new Map();
  const definition = {
    teams: {
      rows: '[data-tid="chat-list-item"],[data-tid="chat-list-item-button"],[role="treeitem"][data-conversation-id],[role="treeitem"][data-testid="list-item"][data-item-type="chat"],[role="treeitem"][data-testid="list-item"][data-item-type="muted-chat"]',
      directId: ["data-conversation-id", "data-chat-id"],
      title: '[data-tid="chat-list-item-title"],[data-tid="chat-list-item-name"],[role="text"]',
      preview: '[data-tid="chat-list-item-preview"],[data-tid="chat-list-item-message-preview"]',
      latest: "data-last-message-id",
      list: '[data-tid="chat-list"],[data-tid="chat-list-container"]',
      liveList: '[role="tree"][data-tid="simple-collab-dnd-rail"]',
      panel: '[data-tid="chat-pane"],[data-tid="chat-pane-content"],main[data-conversation-id]',
      livePanel: '[data-tid="message-pane-layout"]',
      panelHeading: '[data-tid="chat-header-title"],[data-tid="chat-title"],[role="heading"],h1,h2',
      history: '[data-tid="message-list"],[data-tid="chat-pane-message-list"],[role="log"]',
      liveHistory: '[data-tid="message-pane-list-viewport"]',
      message: '[data-tid="chat-pane-item"][data-message-id],[data-tid="chat-pane-item"][id],[data-message-id][data-tid="message-bubble"],[data-tid="chat-pane-message"][data-mid]',
      messageText: '[data-tid="message-body"],[data-tid="message-content"],[data-tid="chat-pane-message"],[data-message-content]',
      author: '[data-tid="message-author"],[data-tid="message-author-name"]',
      own: '[data-is-own="true"],[data-tid="message-bubble-own"],.fui-ChatMyMessage',
      composer: '[data-tid="sendbox"][contenteditable=true],[data-tid="sendbox"] [contenteditable=true][role=textbox],[data-tid="ckeditor"][contenteditable=true],textarea[data-tid="sendbox"]',
      send: 'button[data-tid="send-message-button"],button[data-tid="send-button"],button[data-tid="sendMessageCommands-send"]'
    },
    outlook: {
      rows: '[role="option"][data-message-id],[role="option"][data-itemid],[role="option"][data-item-id],[data-testid="mail-list-item"],[role="option"][data-focusable-row][data-convid]',
      directId: ["data-message-id", "data-itemid", "data-item-id"],
      title: '[data-testid="mail-subject"],[data-testid="MailListItemSubject"],[data-subject]',
      preview: '[data-testid="mail-preview"],[data-testid="MailListItemPreview"],[data-preview]',
      latest: null,
      list: '[aria-label="Message list"],[aria-label="Lista de mensagens"],[data-testid="mail-list"]',
      liveList: '[role="listbox"]:has([data-testid="virtuoso-item-list"])',
      panel: '[data-testid="reading-pane"],[data-testid="MailReadingPane"],main[data-message-id]',
      livePanel: '[data-rp-focused-item][data-itempart-id]',
      panelHeading: '[data-testid="mail-subject"],[data-subject],[role="heading"],h1,h2',
      mailBody: '[data-testid="mail-body"],[data-testid="MessageBody"],[aria-label="Message body"],[aria-label="Corpo da mensagem"],[role="document"][aria-live]',
      author: '[data-testid="mail-sender"],[data-testid="SenderName"],[data-sender]'
    }
  };
  let active = null;
  let observer;
  let timer;
  let previous;
  let busy = false;
  let activity;
  let searchInProgress = false;
  let searchGuard;
  const searchResults = '[role="region"][data-testid="search-results"],[role="region"][data-tid="search-results"]';
  const searchLabel = /^(?:pesquisar|buscar|procurar|search)$/iu;
  const outlookSearchLabel = /^(?:pesquise\s+(?:e-?mails?|mensagens)|search\s+(?:mail|e-?mails?|messages)|busca(?:r)?\s+(?:correos|mensajes))\b/iu;
  const exitSearchLabel = /^(?:close search|exit search|fechar busca|sair da busca|sair da pesquisa|fechar pesquisa|fechar a pesquisa|cerrar b[uú]squeda|salir de la b[uú]squeda)$/iu;
  const teamsSearchHeader = '[data-tid="search-header"]';
  const teamsSearchContent = '[data-tid="search-content"]';
  const teamsChatButton = 'div[role="navigation"] button[role="button"][aria-label="Chat"][data-tid="3b64df9d-7e97-4d9c-ac5c-2e0a5d8e6f40"]';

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
    return /(?:Z|[+-]\d{2}:\d{2})$/.test(value ?? "") ? timestamp(value) : 0;
  }

  function civilTime(value) {
    const match = /^(?:(?<weekday>[\p{L}.-]+),?\s+)?(?<first>\d{1,2})[\/.](?<second>\d{1,2})[\/.](?<year>\d{4}),?\s+(?<hour>\d{1,2}):(?<minute>\d{2})(?:\s*(?<meridiem>[AP]M))?$/iu.exec(text(value));
    if (!match) return null;
    const { weekday, first, second, year, hour, minute, meridiem } = match.groups;
    const locale = document.documentElement.lang.toLowerCase();
    const localizedWeekday = /^(?:seg|ter|qua|qui|sex|sáb|dom|lun|mar|mié|jue|vie)/iu.test(weekday ?? "");
    const firstNumber = Number(first);
    const secondNumber = Number(second);
    const monthFirst = firstNumber > 12 ? false : secondNumber > 12 ? true :
      localizedWeekday || /^(?:pt|es|en-gb)(?:-|$)/.test(locale) ? false : /^en-us(?:-|$)/.test(locale) ? true : null;
    if (monthFirst === null && firstNumber !== secondNumber) return null;
    const [day, month] = monthFirst ? [secondNumber, firstNumber] : [firstNumber, secondNumber];
    const rawHour = Number(hour);
    if (Number(year) < 1000 || Number(minute) > 59 || (meridiem ? rawHour < 1 || rawHour > 12 : rawHour > 23)) return null;
    const hours = meridiem ? (rawHour % 12) + (meridiem.toUpperCase() === "PM" ? 12 : 0) : rawHour;
    // Use UTC solely to validate calendar fields, never as the Outlook timestamp.
    const date = new Date(Date.UTC(Number(year), month - 1, day, hours, Number(minute)));
    if (date.getUTCMonth() !== month - 1 || date.getUTCDate() !== day) return null;
    return date.toISOString().slice(0, 16);
  }

  const inboxName = /^(?:inbox|caixa de entrada|bandeja de entrada)(?:\s+\d+)?$/iu;
  const sentName = /^(?:sent items|itens enviados|elementos enviados)(?:\s+\d+)?$/iu;

  function outlookContext(current) {
    const route = /^\/mail\/(?:\d+\/)?(inbox|sentitems)(?:\/|$)/i.exec(location.pathname)?.[1]?.toLowerCase();
    const rail = matches(document, '[role="treeitem"][aria-selected="true"],[role="treeitem"][aria-current="page"]');
    const folder = rail.length === 1 ? text(rail[0].querySelector('[title]')?.title ||
      rail[0].getAttribute("aria-label") || content(rail[0]), 180) : "";
    const kind = inboxName.test(folder) || (!folder && route === "inbox") ? "inbox" :
      sentName.test(folder) || (!folder && route === "sentitems") ? "sentitems" : null;
    const context = folder || kind || (current.fixture ? "fixture" : "");
    return { kind, folder: kind ? folder.replace(/\s+\d+$/, "") || kind : folder, context: kind ?? context };
  }

  function outlookFields(element, current, folder) {
    const { spec } = current;
    const fields = {
      title: text(content(element.querySelector(spec.title)), 180),
      preview: text(content(element.querySelector(spec.preview)), 500),
      metadata: {}
    };
    const metadata = fields.metadata;
    const explicitSender = text(content(element.querySelector(spec.author)), 180);
    if (explicitSender) metadata.sender = explicitSender;
    if (folder.folder) metadata.folder = folder.folder;

    const spans = matches(element, "span").filter(span => !span.children.length && text(content(span)));
    const dates = spans.filter(span => civilTime(span.title));
    if (dates.length === 1) {
      const time = dates[0];
      metadata.civilTime = civilTime(time.title);
      metadata.timeMeaning = folder.kind === "inbox" ? "mail_received" : folder.kind === "sentitems" ? "message_sent" : "unknown";
      // The current compact layout renders sender, subject, clock and preview as separate leaves.
      const [sender, subject, clock, preview] = spans;
      const label = text(element.getAttribute("aria-label"), 2500);
      if (spans.length === 4 && clock === time && sender.title &&
          subject.parentElement !== preview.parentElement &&
          [sender, subject, preview].every(span => label.includes(text(content(span))))) {
        metadata.sender ||= text(content(sender), 180);
        fields.title ||= text(content(subject), 180);
        fields.preview ||= text(content(preview), 500);
      }
    }

    const labels = new Set([...element.querySelectorAll('button,[role="button"],[role="img"],[data-icon-name],i[title],svg[aria-label],img[alt]')]
      .filter(control => !control.closest('[hidden],[aria-hidden="true"]'))
      .flatMap(control => [control.getAttribute("aria-label"), control.getAttribute("title"), control.getAttribute("alt")]).map(value => text(value)));
    for (const [key, positive, negative, yes, no] of [
      ["readState", /^(?:mark as unread|marcar como n[ãa]o lid[oa]|marcar como no le[ií]do)$/iu,
        /^(?:mark as read|marcar como lid[oa]|marcar como le[ií]do)$/iu, "read", "unread"],
      ["flagged", /^(?:clear flag|unflag|remover sinalizador|limpar sinalizador|quitar marca)$/iu,
        /^(?:flag|sinalizar|marcar para seguimiento)$/iu, true, false],
      ["hasAttachment", /^(?:(?:has )?attachments?|(?:(?:tem|contém|possui) )?anexos?|(?:tiene )?adjuntos?)$/iu,
        /^(?:no attachments|sem anexos|sin adjuntos)$/iu, true, false],
      ["importance", /^(?:high importance|alta import[âa]ncia|importancia alta)$/iu,
        /^(?:low importance|baixa import[âa]ncia|importancia baja)$/iu, "high", "low"]
    ]) {
      const values = [...labels];
      const hasPositive = values.some(label => positive.test(label));
      const hasNegative = values.some(label => negative.test(label));
      if (hasPositive !== hasNegative) metadata[key] = hasPositive ? yes : no;
    }
    return fields;
  }

  function teamsFields(element, current) {
    const metadata = {};
    if (element.getAttribute("data-item-type") === "muted-chat") metadata.muted = true;
    const section = element.parentElement?.closest('[role="group"][aria-labelledby],[data-item-type="section"]');
    if (section) {
      const label = section.getAttribute("aria-labelledby");
      const heading = label && !label.includes(" ") ? document.getElementById(label) : section.querySelector('[role="heading"]');
      const name = text(content(heading), 180);
      if (name && !element.contains(heading)) metadata.section = name;
    }
    return {
      title: text(content(element.querySelector(current.spec.title)), 180),
      preview: text(content(element.querySelector(current.spec.preview)) || linkedPreview(element), 500),
      metadata
    };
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

  function refFromTeamsTree(element) {
    const value = element.getAttribute("data-fui-tree-item-value") ?? "";
    const ids = value.match(/(?:19:[A-Za-z0-9_:+.-]{6,240}@(thread\.v2|unq\.gbl\.spaces)|48:notes)/g) ?? [];
    return ids.length === 1 && value.endsWith(ids[0]) ? ids[0] : null;
  }

  function listFor(current) {
    const { liveList, list } = current.spec;
    return unique(document, liveList) ?? unique(document, list);
  }

  function linkedPreview(element) {
    const refs = (element.getAttribute("aria-describedby") ?? "").split(/\s+/);
    return refs.map(id => document.getElementById(id))
      .filter(node => node && element.contains(node) && !node.closest('[hidden],[aria-hidden="true"]'))
      .map(node => text(content(node), 160)).filter(Boolean).join(" · ");
  }

  function reference(element, current) {
    const direct = attributeRef(element, current);
    if (direct === false) return null;
    const teamsTree = current.name === "teams" && element.matches('[role="treeitem"][data-testid="list-item"]');
    const outlookList = current.name === "outlook" && element.matches('[role="option"][data-focusable-row]');
    const liveRef = teamsTree ? refFromTeamsTree(element) : outlookList ? element.getAttribute("data-convid") : null;
    const signals = [direct, liveRef, hrefRef(element, current)];
    for (const anchor of element.querySelectorAll("a[href]")) signals.push(hrefRef(anchor, current));
    const ids = new Set(signals.filter(ref => makeId(current.name, ref)));
    return ids.size === 1 ? ids.values().next().value : null;
  }

  function collect(current, resultList = null, onlyId = null) {
    const { name, spec } = current;
    const uniqueRows = new Map();
    const duplicateIds = new Set();
    const list = resultList ?? listFor(current);
    if (!list || list.closest(spec.panel) || list.closest(spec.livePanel)) return uniqueRows;
    const folder = resultList ? {} : name === "outlook" ? outlookContext(current) : {};
    const matchingRows = matches(list, spec.rows);
    for (const element of matchingRows) {
      if (element.parentElement?.closest(spec.rows)) continue;
      const ref = reference(element, current);
      const id = makeId(name, ref);
      if (!id || (onlyId && id !== onlyId)) continue;
      if (uniqueRows.has(id)) {
        duplicateIds.add(id);
        continue;
      }
      const fields = name === "outlook" ? outlookFields(element, current, folder) : teamsFields(element, current);
      const title = fields.title || text(element.getAttribute("aria-label"), 180);
      if (!title) continue;
      const { preview, metadata } = fields;
      const time = readTime(element);
      const last = spec.latest && element.getAttribute(spec.latest);
      if (time && name === "teams") metadata.timeMeaning = "last_activity";
      const eventKey = last ? text(last, 200) : name === "outlook" ? id : current.fixture ? JSON.stringify([time, preview]) : null;
      uniqueRows.set(id, { element, item: { id, source: name, title, preview, timestamp: time, eventKey, metadata } });
    }
    for (const id of duplicateIds) uniqueRows.delete(id);
    return uniqueRows;
  }

  function chatScroller(list) {
    for (let node = list; node && node !== document.body; node = node.parentElement) {
      if (node.scrollHeight > node.clientHeight && /auto|scroll/.test(getComputedStyle(node).overflowY)) return node;
    }
    return null;
  }

  // Virtual lists discard rows outside their viewport. An offset is only a hint:
  // the same exact, unambiguous ID must be present again before any click.
  function rememberOffsets(list, rows) {
    const scroller = chatScroller(list);
    if (!scroller) return;
    const offset = scroller.scrollTop;
    for (const id of rows.keys()) {
      chatOffsets.delete(id);
      chatOffsets.set(id, offset);
      if (chatOffsets.size > 200) chatOffsets.delete(chatOffsets.keys().next().value);
    }
  }

  function recordOpenTeamsTime(current, rows) {
    const { spec } = current;
    const panel = unique(document, spec.livePanel);
    const control = panel && unique(panel, 'button[data-tid="sendMessageCommands-send"][data-track-thread-id]');
    const ref = control?.getAttribute("data-track-thread-id");
    const id = makeId("teams", ref);
    const row = rows.get(id);
    if (!row || panelFor(current, { ref }, row) !== panel) return;

    const history = unique(panel, spec.liveHistory);
    if (!history || history.scrollHeight - history.scrollTop - history.clientHeight > 3) return;
    const last = unique(history, '[data-tid="chat-pane-message"][data-mid][data-last-visible="true"]');
    if (!last) return;
    const wrapper = last.closest('[data-testid="message-wrapper"]') ?? last;
    const time = readTime(last) || readTime(wrapper);
    const known = teamsHistoryTimes.get(id);
    const mid = last.getAttribute("data-mid");
    if ((!time && !current.fixture && (!known || mid !== known.mid)) ||
        time > (known?.timestamp ?? 0) ||
        (time && known?.mid === mid && time === known.timestamp && known.eventKey === row.item.eventKey)) {
      const preview = text(content(messageBody(last, spec)), 500) ||
        (messageImages(last).length ? "📷" : "");
      teamsHistoryTimes.delete(id);
      teamsHistoryTimes.set(id, { timestamp: time, eventKey: row.item.eventKey, mid, preview, listPreview: row.item.preview });
      if (teamsHistoryTimes.size > snapshotLimit) teamsHistoryTimes.delete(teamsHistoryTimes.keys().next().value);
    }
    return time && /^[A-Za-z0-9_:.+=%@~-]{1,240}$/.test(mid) ? { id, mid, time, panel, viewport: history } : null;
  }

  function outlookPivot() {
    const pivot = matches(document, '[role="tab"][aria-selected="true"]').map(element => text(content(element)));
    const visiblePivots = pivot.filter(name => /^(?:focused|other|destaques|outros|prioritarios|otros)$/iu.test(name));
    return visiblePivots.length === 1 ? visiblePivots[0] : "";
  }

  function outlookActivity(current, list, rows) {
    if (!list || outlookContext(current).kind !== "inbox") return null;
    const viewport = list.closest('[data-testid="virtuoso-scroller"]') ?? unique(list, '[data-testid="virtuoso-scroller"]');
    const pivot = outlookPivot();
    if (!viewport || viewport.scrollTop > 2 || !pivot) return null;
    const filter = unique(document, 'button#mailListFilterMenu');
    if (!filter || filter.getAttribute("aria-expanded") === "true") return null;
    // Selecting a filter replaces the icon-only default label.
    const defaultLabel = /^(?:filter|filtrar)$/iu.test(filter.getAttribute("aria-label") ?? "") && !filter.hasAttribute("title") &&
      !filter.hasAttribute("data-value") && !text(content(filter).replace(/\p{Private_Use}/gu, ""));
    if (!defaultLabel && filter.getAttribute("data-value") !== "all") return null;
    const dated = [...rows.values()].map(({ item }) => item).filter(item => item.metadata.civilTime);
    if (!dated.length) return null;
    const firstDate = dated[0].metadata.civilTime;
    if (dated.some(item => item.metadata.civilTime > firstDate)) return null;
    const context = `inbox:${pivot}:all`;
    const previousLatest = outlookFrontiers.get(context);
    const latest = previousLatest && previousLatest > firstDate ? previousLatest : firstDate;
    outlookFrontiers.set(context, latest);
    return { viewport, context, latest, seenIds: new Set(rows.keys()) };
  }

  function publish(force = false, reset = false, manual = false) {
    const current = session();
    if (!current) return;
    const signedOut = Boolean(document.querySelector('form[action*="login.microsoftonline.com"],input[name="loginfmt"],input[autocomplete="current-password"]'));
    if (!signedOut && (searchInProgress || blockedBySearch(current))) return;
    const rows = signedOut ? new Map() : collect(current);
    const list = listFor(current);
    const ready = Boolean(list && !list.closest(current.spec.panel) && !list.closest(current.spec.livePanel));
    const teams = current.name === "teams";
    if (teams && ready && !signedOut) rememberOffsets(list, rows);
    const signal = ready && !signedOut ? teams ? {
      viewport: list,
      context: "teams:chats",
      open: recordOpenTeamsTime(current, rows),
      revisions: new Map([...rows.values()].map(({ element, item }) =>
        [item.id, { latest: specLatest(element, current), timestamp: readTime(element) }]))
    } : outlookActivity(current, list, rows) : null;
    const context = teams ? "teams:chats" : signal?.context ?? outlookContext(current).context;
    const continuous = !reset && signal && activity?.context === context && activity.signal?.viewport === signal.viewport;
    const prior = continuous ? activity.signal : null;
    const items = [...rows.values()].slice(0, snapshotLimit).map(({ item }) => {
      const saved = teamsHistoryTimes.get(item.id);
      const known = saved && (!item.preview || item.preview === saved.listPreview) ? saved : null;
      if (!item.timestamp && known?.timestamp && known.eventKey === item.eventKey) {
        item.timestamp = known.timestamp;
        item.metadata.timeMeaning = "last_activity";
      }
      if (!current.fixture && known && known.eventKey === item.eventKey && /^[A-Za-z0-9_:.+=%@~-]{1,240}$/.test(known.mid)) {
        item.eventKey = `message:${known.mid}`;
        item.preview = known.preview || item.preview;
      }
      const open = signal?.open;
      const priorOpen = prior?.open;
      if (teams && open?.id === item.id && open.mid) {
        const arrival = priorOpen?.id === item.id && priorOpen.panel === open.panel && priorOpen.viewport === open.viewport &&
          priorOpen.mid !== open.mid && open.time > priorOpen.time;
        // Keep the last-message revision stable across metadata-only updates.
        if (arrival || (priorOpen?.mid === open.mid && priorOpen.revision)) {
          open.revision = `message:${open.mid}`;
          item.eventKey = open.revision;
        }
        if (arrival) item.arrival = true;
      }
      const revision = signal?.revisions?.get(item.id);
      const priorRevision = prior?.revisions?.get(item.id);
      if (revision?.latest && priorRevision?.latest && priorRevision.timestamp &&
          revision.latest !== priorRevision.latest && revision.timestamp > priorRevision.timestamp) item.arrival = true;
      if (!teams && prior && !prior.seenIds.has(item.id) && item.metadata.readState === "unread" &&
          item.metadata.civilTime > prior.latest) item.arrival = true;
      return item;
    });
    const mode = reset || activity?.context !== context ? "baseline" : continuous ? "monitor" : "backfill";
    const snapshot = {
      type: "snapshot",
      source: current.name,
      state: signedOut ? "signed_out" : ready ? "ready" : "unavailable",
      context,
      mode,
      binding: current.binding,
      search: ready && !signedOut && Boolean(current.name === "teams" && !current.fixture ?
        teamsSearchEntry() && teamsChatView(current) : searchControls(current)),
      items: signedOut ? [] : items
    };
    activity = ready && !signedOut ? { context, signal } : null;
    const encoded = JSON.stringify(snapshot);
    if (force || encoded !== previous) {
      previous = encoded;
      const delivered = api.runtime.sendMessage({ central: "snapshot", snapshot }).catch(() => null);
      if (manual) return delivered.then(ack => snapshot.state === "ready" && ack?.accepted === true);
    }
  }

  function specLatest(element, current) {
    return current.spec.latest ? text(element.getAttribute(current.spec.latest), 200) : "";
  }

  function start(name, binding, reset = false) {
    const page = classify(location.href, fixtureAllowed);
    if (page?.name !== name) return;
    if (!active || active.binding !== binding || active.name !== name) {
      stop();
      active = { ...page, spec: definition[name], binding };
    }
    if (!observer) {
      observer = new MutationObserver(records => {
        if (records.some(record => record.target.id === "mailListFilterMenu" &&
            ["aria-expanded", "aria-label", "title", "data-value"].includes(record.attributeName))) {
          activity = undefined;
        }
        // Continuous DOM churn (presence, clocks, typing) must not starve snapshots.
        timer ??= setTimeout(() => {
          timer = undefined;
          publish();
        }, 220);
      });
      observer.observe(document.documentElement, {
        subtree: true, childList: true, attributes: true, characterData: true,
        attributeFilter: ["aria-label", "aria-hidden", "aria-current", "aria-selected", "data-last-message-id",
          "data-conversation-id", "data-chat-id", "data-message-id", "data-itemid", "data-item-id",
          "data-timestamp", "data-fui-tree-item-value", "data-convid", "data-track-thread-id", "data-last-visible", "data-mid", "aria-describedby", "datetime", "href", "title",
          "aria-expanded", "data-value"]
      });
    }
    publish(true, reset);
  }

  function stop() {
    active = null;
    observer?.disconnect();
    observer = undefined;
    clearTimeout(timer);
    timer = undefined;
    previous = undefined;
    activity = undefined;
    teamsHistoryTimes.clear();
    chatOffsets.clear();
    outlookFrontiers.clear();
  }

  function panelFor(current, target, row, reading = false) {
    if (session() !== current || blockedBySearch(current)) return null;
    const livePanel = unique(document, current.spec.livePanel);
    const panel = livePanel ?? unique(document, current.spec.panel);
    if (!panel) return null;
    const explicit = attributeRef(panel, current);
    const route = readSourceRef(current.name, location.href, location.href, fixtureAllowed);
    if (explicit === false || (explicit && explicit !== target.ref) || (route && route !== target.ref)) return null;
    if (livePanel && current.name === "teams") {
      const buttons = matches(panel, 'button[data-tid="sendMessageCommands-send"][data-track-thread-id]');
      if (buttons.length) {
        const confirmed = row || (reading && (explicit === target.ref || route === target.ref));
        return confirmed && buttons.length === 1 && buttons[0].getAttribute("data-track-thread-id") === target.ref ? panel : null;
      }
      // A read-only chat can lack a composer. Require an independent panel ID
      // and its selected row. Never use this fallback to authorize a reply.
      return reading && explicit === target.ref && row?.element.matches('[aria-selected="true"]') ? panel : null;
    }
    if (livePanel && current.name === "outlook") {
      const list = listFor(current);
      const selectedRows = list && matches(list, '[role="option"][data-focusable-row][aria-selected="true"]');
      return route === target.ref && row && selectedRows?.length === 1 &&
        selectedRows[0] === row.element ? panel : null;
    }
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

  function buttonLabel(button) {
    return text(button.getAttribute("aria-label") || button.getAttribute("title") || content(button));
  }

  function actionButton(root, label) {
    const buttons = matches(root, 'button[type="button"]').filter(button => label.test(buttonLabel(button)));
    return buttons.length === 1 ? buttons[0] : null;
  }

  function outlookSearchInput(current) {
    if (current.name !== "outlook" || current.fixture) return null;
    const input = unique(document, 'input#topSearchInput[role="combobox"]');
    const root = input?.closest('[role="search"]');
    const label = text(input?.getAttribute("aria-label") || input?.placeholder);
    if (!root || input.type !== "text" || !input.closest("#searchBoxId-Mail") || input.disabled || input.readOnly ||
        !searchLabel.test(label) && !outlookSearchLabel.test(label)) return null;
    return { input, root, submit: actionButton(root, searchLabel), exit: actionButton(root, exitSearchLabel) };
  }

  function searchControls(current) {
    const outlook = outlookSearchInput(current);
    if (outlook) return outlook;
    if (!current.fixture) return null;
    const selectors = current.name === "outlook" ?
      'input#topSearchInput,input[data-testid="mail-search-box"]' :
      'input[data-tid="search-input"],input[data-tid="search-box-input"]';
    const input = unique(document, selectors);
    const form = input?.closest('form[role="search"],[role="search"]');
    if (!form || input.disabled || input.readOnly) return null;
    const submit = unique(form, 'button[type="submit"],button[data-testid="submit-search"]');
    if (!submit || submit.form && submit.form !== form || !searchLabel.test(buttonLabel(submit))) return null;
    const action = form.getAttribute("action");
    if (action && classify(new URL(action, location.href).href, fixtureAllowed)?.origin !== current.origin) return null;
    return { input, submit, fixture: true };
  }

  function searchScope(current) {
    const list = listFor(current);
    if (!list || list.closest(searchResults)) return null;
    if (current.name !== "outlook") return `${location.href}\nteams:chats`;
    const folder = outlookContext(current);
    const url = new URL(location.href);
    const match = /^(\/mail\/(?:\d+\/)?(inbox|sentitems))(?:\/id\/[^/]+)?\/?$/i.exec(url.pathname);
    if (match && match[2].toLowerCase() === folder.kind &&
        (!/\/id\//.test(url.pathname) || makeId(current.name, readSourceRef(current.name, url.href, url.href, fixtureAllowed)))) {
      url.pathname = match[1];
    }
    return `${url.href}\n${folder.context}\n${outlookPivot()}`;
  }

  function blockedBySearch(current) {
    if (current.name === "teams" && !current.fixture && matches(document, `${teamsSearchHeader},${teamsSearchContent}`).length) return true;
    const outlook = outlookSearchInput(current);
    if (outlook?.input.value && outlook.exit) return true;
    if (matches(document, searchResults).length || /(?:^|\/)search(?:\/|$)/i.test(location.pathname)) return true;
    if (!searchGuard) return false;
    if (searchInProgress || searchScope(current) !== searchGuard.scope || searchControls(current)?.input.value !== "") return true;
    searchGuard = undefined;
    return false;
  }

  function appliedOutlookSearch(current, query, scope) {
    const controls = outlookSearchInput(current);
    if (!controls?.exit || controls.input.value !== query || searchScope(current) === scope ||
        !/^\/mail\/(?:\d+\/)?id\/[^/]+\/?$/i.test(location.pathname) ||
        matches(document, current.spec.livePanel).length ||
        matches(document, '[role="treeitem"][aria-selected="true"],[role="treeitem"][aria-current="page"]').length) return null;
    return controls;
  }

  function confirmedResults(current, query, scope) {
    const outlook = outlookSearchInput(current);
    if (outlook) {
      const mailList = unique(document, "#MailList");
      const empty = mailList && unique(mailList, "#EmptyState_MainMessage");
      if (!mailList || !appliedOutlookSearch(current, query, scope)) return null;
      const noResults = empty && /^(?:n[ãa]o encontramos|we couldn['’]t find|no (?:se encontraron|encontramos))(?:\b|$)/iu.test(text(content(empty)));
      if (noResults) return { region: mailList, exit: outlook.exit, empty: true };
      const list = unique(mailList, current.spec.liveList);
      if (!list || list === searchGuard?.list || matches(list, '[role="option"][aria-selected="true"]').length ||
          !matches(list, '[role="option"][data-focusable-row][data-convid]').length) return null;
      return { region: list, exit: outlook.exit };
    }
    const results = unique(document, searchResults);
    if (!results) return null;
    const heading = unique(results, '[role="heading"],h1,h2');
    const name = text(results.getAttribute("data-search-query") || content(heading), 350);
    const resultName = name.replace(/^(?:search results for|resultados (?:da pesquisa|da busca) (?:para|por)|resultados de b[uú]squeda para)\s*[:\-]?\s*/iu, "");
    const normalized = resultName.replace(/^["“«](.*)["”»]$/u, "$1");
    const exit = unique(results, 'button[data-testid="close-search"],button[data-tid="close-search"]');
    return normalized === query ? { region: results, exit: exit && exitSearchLabel.test(buttonLabel(exit)) ? exit : null } : null;
  }

  function setSearchValue(input, value) {
    const valueSetter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set;
    valueSetter.call(input, value);
    const inputType = value ? "insertText" : "deleteContentBackward";
    input.dispatchEvent(new InputEvent("input", { bubbles: true, inputType, data: value || null }));
  }

  function canFocusSearch(input, priorFocus) {
    const focused = document.activeElement;
    return focused === input || focused === document.body || (focused && focused === priorFocus &&
      !focused.isContentEditable && !focused.matches('input,textarea,select,iframe,[role="textbox"]'));
  }

  async function openSearchSurface(current) {
    const read = () => {
      const controls = searchControls(current);
      const scope = searchScope(current);
      return controls && scope ? { controls, scope } : null;
    };
    if (current.fixture) return read();
    const initialRoute = location.href;
    let previous;
    return waitFor(() => {
      if (session() !== current || location.href !== initialRoute) return null;
      const next = read();
      const settled = next && previous?.scope === next.scope && previous.controls.input === next.controls.input;
      previous = next;
      return settled ? next : null;
    }, 1200);
  }

  async function prepareSearch(current, controls, scope, priorFocus) {
    if (controls.fixture) return controls;
    let focusedInput;
    let focusedAt = 0;
    let notifiedBackgroundFocus = false;
    const prepared = await waitFor(() => {
      if (session() !== current || searchScope(current) !== scope) return null;
      const candidate = outlookSearchInput(current);
      if (!candidate || candidate.input.value) return null;
      if (candidate.input !== focusedInput && canFocusSearch(candidate.input, priorFocus)) {
        focusedInput = candidate.input;
        focusedAt = performance.now();
        focusedInput.focus();
      }
      if (document.activeElement !== candidate.input) return null;
      if (candidate.submit && candidate.exit) return candidate;
      // Chromium can select the DOM field while its window is in the background without delivering focusin.
      if (!notifiedBackgroundFocus && !document.hasFocus() && candidate.input === focusedInput &&
          performance.now() - focusedAt >= 200 && !candidate.submit && !candidate.exit) {
        notifiedBackgroundFocus = true;
        const relatedTarget = priorFocus === candidate.input ? null : priorFocus;
        candidate.input.dispatchEvent(new FocusEvent("focusin", { bubbles: true, composed: true, relatedTarget }));
      }
      return null;
    }, 2200);
    if (!prepared) throw new Error("O Outlook não confirmou os controles de busca na aba vinculada.");
    return prepared;
  }

  async function search(current, value) {
    const query = text(value, 300);
    const priorFocus = document.activeElement;
    const surface = await openSearchSurface(current);
    if (!surface || blockedBySearch(current) || surface.controls.input.value || !canFocusSearch(surface.controls.input, priorFocus)) {
      throw new Error("A aba não apresentou uma busca disponível ou já está sendo usada.");
    }
    const { controls, scope } = surface;
    searchGuard = { scope, list: listFor(current) };
    searchInProgress = true;
    activity = undefined;
    const resolved = () => session() === current ? confirmedResults(current, query, scope) : null;
    let hasResult = false;
    let submitted = false;
    let prepared;
    try {
      prepared = await prepareSearch(current, controls, scope, priorFocus);
      if (session() !== current || searchScope(current) !== scope || prepared.input.value ||
          (!prepared.fixture && document.activeElement !== prepared.input)) {
        throw new Error("A aba mudou antes da busca.");
      }
      setSearchValue(prepared.input, query);
      const live = await waitFor(() => {
        if (session() !== current || searchScope(current) !== scope) return null;
        const candidate = searchControls(current);
        if (!candidate?.submit || candidate.submit.disabled || candidate.input.value !== query) return null;
        if (prepared.fixture) return candidate.input === prepared.input ? candidate : null;
        return candidate.exit && document.activeElement === candidate.input ? candidate : null;
      }, 2200);
      if (!live) throw new Error("A aba mudou ou não confirmou o controle de busca.");
      submitted = true;
      live.submit.click();
      const results = await waitFor(() => {
        const found = resolved();
        return found?.region.getAttribute("aria-busy") !== "true" ? found : null;
      }, 4000);
      if (!results) throw new Error("A aba não confirmou os resultados da busca.");
      hasResult = true;
      return {
        items: results.empty ? [] : [...collect(current, results.region).values()].slice(0, 60).map(({ item }) => item),
        partial: !results.empty
      };
    } finally {
      const results = resolved();
      const sameSession = session() === current;
      const visible = !submitted && sameSession && searchScope(current) === scope ? searchControls(current) : null;
      const ownedQuery = prepared && visible?.input.value === query;
      const applied = submitted && sameSession ? appliedOutlookSearch(current, query, scope) : null;
      const exit = results?.exit ?? applied?.exit ?? (ownedQuery ? visible.exit : null);
      if (exit) {
        exit.click();
        await waitFor(() => session() === current && !unique(document, searchResults) && searchScope(current) === scope &&
          searchControls(current)?.input.value === "", 2000);
      } else if (ownedQuery) {
        setSearchValue(visible.input, "");
        if (document.activeElement === visible.input) visible.input.blur();
      } else if (!prepared && visible?.input === document.activeElement && !visible.input.value) {
        visible.input.blur();
      }
      searchInProgress = false;
      if (session() === current && !blockedBySearch(current)) publish(true, true);
      else if (hasResult) throw new Error("A aba não confirmou o retorno à lista original após a busca.");
    }
  }

  function teamsSearchEntry() {
    const input = unique(document, 'input#ms-searchux-input[data-tid="AUTOSUGGEST_INPUT"][role="combobox"]');
    const form = input?.closest('form[role="search"]');
    const opener = unique(document, 'button[data-tid="title-bar-toggle-search-btn"]');
    if (form && form.contains(input.closest('#ms-searchux-command-executer')) && input.type === "search" && !input.disabled && !input.readOnly) {
      return { input, form };
    }
    if (opener && /^(?:expandir caixa de pesquisa|expand search box|expandir cuadro de b[uú]squeda)$/iu.test(buttonLabel(opener))) {
      return { opener };
    }
    return null;
  }

  function teamsChatView(current) {
    if (!listFor(current) || matches(document, `${teamsSearchHeader},${teamsSearchContent}`).length) return null;
    const chat = unique(document, `${teamsChatButton}[aria-pressed="true"]`);
    const panel = unique(document, current.spec.livePanel) ?? unique(document, current.spec.panel);
    const control = panel && unique(panel, 'button[data-tid="sendMessageCommands-send"][data-track-thread-id]');
    const ref = control?.getAttribute("data-track-thread-id") ?? panel?.getAttribute("data-conversation-id");
    const thread = makeId("teams", ref);
    if (!chat && !thread) return null;
    return { route: location.href, thread, panel };
  }

  function originalTeamsView(current, original) {
    const now = teamsChatView(current);
    return session() === current && now?.route === original.route &&
      (original.thread ? now.thread === original.thread : now.panel === original.panel);
  }

  function teamsSearchQuery(input, query) {
    const value = text(input?.value, 400);
    return value === query || (value.startsWith(`${query} `) &&
      /^(?:is|em|in):\s*(?:mensagens|messages)$/iu.test(value.slice(query.length + 1)));
  }

  function teamsResultPanel(tab) {
    return unique(document, `${teamsSearchContent}[data-testid="search-${tab}-tab"]`);
  }

  function teamsNoResults(panel) {
    return !matches(panel, '[data-tid="search-card"]').length &&
      Boolean(unique(panel, '[data-tid="search-no-results"],[data-testid="search-no-results"]'));
  }

  function teamsMessageResults(panel) {
    const result = [];
    for (const [index, card] of matches(panel, '[data-tid="search-card"]').slice(0, 60).entries()) {
      const row = unique(card, '[data-tid="search-layout"] [role="row"]');
      if (!row) continue;
      const title = text(content(unique(row, '[data-tid="message-app-card-header"]')), 180);
      const cells = matches(row, '[role="gridcell"]').filter(cell => cell.parentElement === row &&
        cell.querySelector('[data-tid="search-message-card"]') && text(content(cell), 500));
      if (!title || cells.length !== 1) continue;
      result.push({ id: `teams:search:${index + 1}`, source: "teams", title, preview: text(content(cells[0]), 500), timestamp: 0 });
    }
    return result;
  }

  function canFocusTeamsSearch(input, priorFocus, current) {
    if (canFocusSearch(input, priorFocus)) return true;
    return document.activeElement === priorFocus &&
      priorFocus.matches(current.spec.composer) &&
      Boolean(priorFocus.closest('[data-tid="chat-pane-compose-message-footer"]')) &&
      !composerText(priorFocus) &&
      !priorFocus.querySelector('img,video,audio,[contenteditable="false"]');
  }

  async function searchTeams(current, value) {
    const query = text(value, 300);
    const initialRoute = location.href;
    const priorFocus = document.activeElement;
    const initial = await waitFor(() => {
      const view = teamsChatView(current);
      const entry = teamsSearchEntry();
      return session() === current && view?.route === initialRoute && entry && canFocusTeamsSearch(entry.input, priorFocus, current) ? { view, entry } : null;
    }, 1200);
    if (!initial || initial.entry.input?.value) throw new Error("O Teams não apresentou a pesquisa global em uma visão compatível.");

    const { view, entry } = initial;
    let written = false;
    let submitted = false;
    let header;
    let completed = false;
    searchInProgress = true;
    activity = undefined;
    try {
      if (entry.opener && originalTeamsView(current, view) && canFocusTeamsSearch(null, priorFocus, current)) entry.opener.click();
      const input = await waitFor(() => {
        if (!originalTeamsView(current, view)) return null;
        const candidate = teamsSearchEntry()?.input;
        const allowedFocus = document.activeElement === entry.opener ? entry.opener : priorFocus;
        return candidate && !candidate.value && canFocusTeamsSearch(candidate, allowedFocus, current) ? candidate : null;
      }, 1600);
      if (!input) throw new Error("O Teams não abriu o campo da pesquisa global.");
      input.focus();
      if (!originalTeamsView(current, view) || document.activeElement !== input || input.value) {
        throw new Error("A aba mudou antes da pesquisa do Teams.");
      }
      written = true;
      setSearchValue(input, query);
      const submittedForm = await waitFor(() => {
        const candidate = teamsSearchEntry();
        return originalTeamsView(current, view) && candidate?.input?.value === query &&
          document.activeElement === candidate.input ? candidate.form : null;
      }, 1400);
      if (!submittedForm) throw new Error("O Teams não confirmou o termo no campo de pesquisa.");
      submitted = true;
      submittedForm.dispatchEvent(new SubmitEvent("submit", { bubbles: true, cancelable: true, composed: true }));
      const all = await waitFor(() => {
        const heading = unique(document, teamsSearchHeader);
        const panel = teamsResultPanel("all");
        return session() === current && heading && panel && teamsSearchEntry()?.input?.value === query ?
          { heading, panel } : null;
      }, 3300);
      if (!all) throw new Error("O Teams não confirmou a pesquisa global.");
      header = all.heading;
      const messages = unique(header, '[role="tab"][data-tid="messages-tab"]');
      if (!messages || !/^(?:mensagens|messages)$/iu.test(buttonLabel(messages))) {
        if (teamsNoResults(all.panel)) {
          completed = true;
          return { items: [], partial: false };
        }
        throw new Error("O Teams não apresentou a aba Mensagens.");
      }
      messages.click();
      const matchesFound = await waitFor(() => {
        if (session() !== current || unique(document, teamsSearchHeader) !== header ||
            !unique(header, '[role="tab"][data-tid="messages-tab"][aria-selected="true"]') ||
            !teamsSearchQuery(teamsSearchEntry()?.input, query)) return null;
        const panel = teamsResultPanel("messages");
        if (!panel || panel === all.panel || panel.getAttribute("aria-busy") === "true") return null;
        if (teamsNoResults(panel)) return { items: [], partial: false };
        const items = teamsMessageResults(panel);
        return items.length ? { items, partial: true } : null;
      }, 3300);
      if (!matchesFound) throw new Error("O Teams não confirmou os resultados da aba Mensagens.");
      completed = true;
      return matchesFound;
    } finally {
      const shownHeader = unique(document, teamsSearchHeader);
      const input = teamsSearchEntry()?.input;
      if (session() === current && submitted && shownHeader && (!header || header === shownHeader) && teamsSearchQuery(input, query)) {
        unique(document, `${teamsChatButton}[aria-pressed="false"]`)?.click();
      } else if (written && !submitted && originalTeamsView(current, view) && input?.value === query) {
        setSearchValue(input, "");
        if (document.activeElement === input) input.blur();
      }
      const restored = await waitFor(() => originalTeamsView(current, view) && !teamsSearchEntry()?.input?.value, 1700);
      searchInProgress = false;
      if (restored) publish(true, true);
      else if (completed) throw new Error("O Teams não confirmou o retorno ao chat original.");
    }
  }

  async function openTarget(current, id, target, reading = false) {
    const getRow = () => session() === current && !blockedBySearch(current) && collect(current).get(id);
    const existing = panelFor(current, target, getRow(), reading);
    if (existing) return existing;
    // Teams may briefly unmount its list while rendering a new snapshot.
    const row = reading ? await waitFor(getRow, 1500) : getRow();
    if (!row) throw new Error("O item não está disponível na lista atual.");
    const anchor = row.element.matches("a[href]") ? row.element :
      [...row.element.querySelectorAll("a[href]")].find(link => hrefRef(link, current) === target.ref);
    const button = row.element.matches('button,[role="button"],[role="treeitem"],[role="option"]') ?
      row.element : null;
    const control = anchor ?? button;
    if (!control || (anchor && hrefRef(anchor, current) !== target.ref)) {
      throw new Error("O navegador não apresentou um controle seguro para abrir o item.");
    }
    if (reading && getRow()?.element !== row.element) throw new Error("A lista mudou durante a leitura.");
    const previous = reading ? new Set(matches(document, current.spec.message).map(messageId).filter(Boolean)) : null;
    control.click();
    const opened = await waitFor(() => {
      const panel = panelFor(current, target, getRow(), reading);
      if (!panel || !reading) return panel;
      // Teams can switch the thread ID before replacing the previous messages.
      return matches(panel, current.spec.message).some(node => previous.has(messageId(node))) ? null : panel;
    }, reading ? 5000 : 3000);
    if (!opened) throw new Error("A aba não confirmou o item selecionado.");
    return opened;
  }

  function messageId(node) {
    return node.getAttribute("data-message-id") || node.getAttribute("data-mid") ||
      /^chat-message-(.+)$/.exec(node.id)?.[1];
  }

  function messageBody(node, spec) {
    return node.querySelector(spec.messageText) ??
      (node.matches('[data-tid="chat-pane-message"][data-mid]') ? node : null);
  }

  function imageState(img) {
    return img.complete && img.naturalWidth > 0;
  }

  function messageImages(node) {
    const images = node.querySelectorAll("img");
    if (!images.length) return [];
    const excluded = '[hidden],[role="presentation"][aria-hidden="true"],[data-tid*="avatar" i],' +
      '[data-tid*="emoji" i],[class*="emoji" i],[data-tid*="reaction" i],[data-tid*="quote" i],blockquote,' +
      '[data-tid*="unfurl" i],[data-testid*="unfurl" i],[data-tid*="link-preview" i],' +
      '[data-testid*="link-preview" i],[data-tid*="url-preview" i],[data-tid*="link-card" i],' +
      '[data-tid*="linkpreview" i],[data-tid*="rich-link" i],[data-tid*="adaptive-card" i]';
    const hasLink = Boolean(node.querySelector('a[href], [role="link"]')) ||
      /(?:https?:\/\/|www\.)\S+/i.test(node.textContent);
    return [...images].filter(img => {
      if (img.closest(excluded)) return false;
      const sent = img.closest('[itemtype*="AMSImage" i],[data-tid*="inline-image" i],' +
        '[data-tid*="image-attachment" i],[data-tid="image-renderer"],[data-tid="chat-image"]');
      if (!sent && (hasLink || img.closest('a[href],[role="link"]'))) return false;
      return !(img.complete && img.naturalWidth && Math.max(img.naturalWidth, img.naturalHeight) <= 24);
    }).slice(0, 4);
  }

  // Only pixels already readable by the page. Never forward URLs or fetch media.
  function encodePhoto(img, remaining, detailEdge = 0) {
    if (!img.complete || !img.naturalWidth || remaining < 1024) return "";
    const canvas = document.createElement("canvas");
    try {
      const sizes = detailEdge ? [detailEdge, Math.round(detailEdge * 0.75), Math.round(detailEdge * 0.5)] : [720, 420, 240];
      for (const edge of sizes) {
        const scale = Math.min(1, edge / Math.max(img.naturalWidth, img.naturalHeight));
        canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
        canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
        const ctx = canvas.getContext("2d");
        ctx.fillStyle = "#fff";
        ctx.fillRect(0, 0, canvas.width, canvas.height);
        ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
        const data = canvas.toDataURL("image/jpeg", detailEdge ? 0.91 : 0.8).split(",")[1];
        if (data?.startsWith("/9j/") && data.length <= remaining) return data;
      }
    } catch { /* Cross-origin or unavailable pixels still get a visible placeholder. */ }
    return "";
  }

  // A high-resolution request must never navigate, scroll or use a media URL.
  function imageDetail(current, command, target) {
    const row = collect(current, null, command.id).get(command.id);
    const panel = panelFor(current, target, row, true);
    if (!panel || panel.matches('[aria-busy="true"]')) return { image: "" };
    const nodes = matches(panel, current.spec.message).filter(node =>
      !node.querySelector(current.spec.message) && messageId(node) === command.messageId);
    if (nodes.length !== 1) return { image: "" };
    const img = messageImages(nodes[0])[command.index];
    return { image: img ? encodePhoto(img, 480000, command.edge) : "" };
  }

  function readTeams(panel, spec, media) {
    const messages = new Map();
    const duplicateIds = new Set();
    for (const node of matches(panel, spec.message)) {
      const id = messageId(node);
      // Both a wrapper and its inner message can expose the same stable ID.
      // Sibling collisions remain ambiguous and are removed below.
      if (node.querySelector(spec.message)) continue;
      if (!id || !/^[A-Za-z0-9_:.+=%@~-]{1,240}$/.test(id)) continue;
      const messageText = body(content(messageBody(node, spec)), 4000);
      const images = (media || !messageText) ? messageImages(node) : [];
      if (!messageText && !images.length) continue;
      if (images.length) media?.set(id, images);
      if (messages.has(id)) {
        duplicateIds.add(id);
        continue;
      }
      const wrapper = node.closest('[data-testid="message-wrapper"]') ?? node;
      const author = text(content(wrapper.querySelector(spec.author)), 160);
      const ownAncestor = node.closest(spec.own);
      const ownedInWrapper = ownAncestor !== null && wrapper.contains(ownAncestor);
      const own = ownedInWrapper || Boolean(node.querySelector(spec.own));
      messages.set(id, { id, author, text: messageText, timestamp: readTime(node) || readTime(wrapper), own });
    }
    for (const id of duplicateIds) messages.delete(id);
    return [...messages.values()];
  }

  function page(messages, before = null, hasEarlier = true, limit = 25) {
    const index = before ? messages.findIndex(message => message.id === before) : messages.length;
    if (index < 0) throw new Error("O navegador não confirmou a posição no histórico.");
    // Reuse rows already loaded by Teams. Bound the serialized payload even
    // when long messages require JSON escaping in Native Messaging.
    let start = index;
    let remaining = 120000;
    while (start > 0 && index - start < limit) {
      const row = messages[start - 1];
      remaining -= row.text.length + row.author.length + row.id.length;
      if (remaining < 0) break;
      start--;
    }
    const result = messages.slice(start, index);
    return { messages: result, before: result.length && (start > 0 || hasEarlier) ? result[0].id : null };
  }

  async function history(current, command, target) {
    // Periodic checks must never open another conversation or move a user's reading position.
    if (command.probe !== undefined) return readHistory(current, command, target);
    if (current.name !== "teams" || document.hasFocus() || !chatOffsets.has(command.id) ||
        blockedBySearch(current) || collect(current).has(command.id) || panelFor(current, target, null, true)) {
      return readHistory(current, command, target);
    }
    const scroller = chatScroller(listFor(current));
    if (!scroller) return readHistory(current, command, target);
    const original = scroller.scrollTop;
    scroller.scrollTop = chatOffsets.get(command.id);
    const applied = scroller.scrollTop;
    try {
      return await readHistory(current, command, target);
    } finally {
      if (session() === current && !document.hasFocus() && scroller.isConnected && scroller.scrollTop === applied) {
        scroller.scrollTop = original;
      }
    }
  }

  async function readHistory(current, command, target) {
    const { spec } = current;
    const teams = current.name === "teams";
    // Recheck identity after asynchronous DOM work without extracting unrelated previews.
    const currentPanel = () => panelFor(current, target, collect(current, null, command.id).get(command.id), teams);
    const panel = command.probe !== undefined
      ? currentPanel()
      : await openTarget(current, command.id, target, teams);
    if (!panel) throw new Error("A conversa não está aberta.");
    const ensurePanel = () => currentPanel() === panel;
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
    const media = new Map();
    let settled = true;
    let messages = await waitFor(() => {
      if (!ensurePanel()) throw new Error("A conversa mudou durante a leitura.");
      if (panel.matches('[aria-busy="true"]') || panel.querySelector(
        '[data-tid="message-pane-list-viewport"][aria-busy="true"],[role="log"][aria-busy="true"]'
      )) return null;
      if (!command.before) {
        const viewport = unique(panel, spec.liveHistory) ?? unique(panel, spec.history);
        if (viewport && viewport.scrollHeight - viewport.scrollTop - viewport.clientHeight > 3) {
          if (document.hasFocus() && (command.probe !== undefined || viewport.matches(spec.liveHistory))) {
            throw new Error("O Teams está exibindo mensagens anteriores.");
          }
          viewport.scrollTop = viewport.scrollHeight;
          settled = false;
          return null;
        }
        // Virtualized lists may replace all rows after the first layout.
        if (!settled) {
          settled = true;
          return null;
        }
      }
      if (command.probe) {
        const recent = matches(panel, spec.message).slice(-12);
        const last = recent.at(-1);
        if (last && messageId(last) === command.probe && recent.every(node =>
          node.querySelector(spec.message) ||
          messageImages(node).every(img => imageStates.get(img) === imageState(img))
        )) return [];
      }
      media.clear();
      const loaded = readTeams(panel, spec, media);
      return loaded.length ? loaded : null;
    }, 4000);
    if (!ensurePanel()) throw new Error("A conversa mudou durante a leitura.");
    if (!messages) throw new Error("O Teams ainda não apresentou mensagens identificáveis.");
    const resultPage = (rows, before = null, hasEarlier = true, limit = 25) => {
      const result = page(rows, before, hasEarlier, limit);
      let remaining = 240000;
      let attempts = 12;
      for (let i = result.messages.length - 1; i >= 0; i--) {
        const message = result.messages[i];
        const images = media.get(message.id);
        if (!images) continue;
        message.inlineOnly = true;
        message.expandable = images.some(img => Math.max(img.naturalWidth, img.naturalHeight) > 720);
        message.images = images.map(img => {
          imageStates.set(img, imageState(img));
          const data = attempts-- > 0 ? encodePhoto(img, Math.min(64000, remaining)) : "";
          remaining -= data.length;
          return data;
        });
      }
      return result;
    };
    if (!command.before) {
      if (command.probe && !messages.length) {
        return { messages: [], before: null, monitored: true };
      }
      if ([...media.values()].some(images => images.some(img => !img.complete))) {
        await waitFor(() => !ensurePanel() ||
          [...media.values()].every(images => images.every(img => img.complete)), 600);
        if (!ensurePanel()) throw new Error("A conversa mudou durante a leitura.");
        media.clear();
        messages = readTeams(panel, spec, media);
        if (!messages.length) throw new Error("Histórico indisponível.");
      }
      return { ...resultPage(messages, null, true, command.binding ? 80 : 25), monitored: true };
    }
    if (messages.findIndex(message => message.id === command.before) > 0) return resultPage(messages, command.before);
    const history = unique(panel, spec.liveHistory) ?? unique(panel, spec.history);
    if (!history) return resultPage(messages, command.before, false);
    const atEnd = history.scrollHeight - history.clientHeight - history.scrollTop <= 3;
    try {
      // A cursor restored from disk can precede the currently rendered window.
      // Fetch bounded chunks only when the user explicitly requests older rows.
      for (let attempt = 0; attempt < 3; attempt++) {
        const first = messages[0].id;
        history.scrollTop = 0;
        const more = await waitFor(() => {
          if (!ensurePanel()) throw new Error("A conversa mudou durante a leitura.");
          media.clear();
          const loaded = readTeams(panel, spec, media);
          return loaded.length && loaded[0].id !== first ? loaded : null;
        }, 1100);
        if (!ensurePanel()) throw new Error("A conversa mudou durante a leitura.");
        if (!more) {
          media.clear();
          return resultPage(readTeams(panel, spec, media), command.before, false);
        }
        messages = more;
        if (messages.findIndex(message => message.id === command.before) > 0) return resultPage(messages, command.before);
      }
      return resultPage(messages, command.before);
    } finally {
      if (atEnd && ensurePanel()) history.scrollTop = history.scrollHeight;
    }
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
    if (composer.matches('[data-tid="ckeditor"].ck-editor__editable')) {
      // Let CKEditor apply the plain text to its own model, including in a background tab.
      const clipboardData = new DataTransfer();
      clipboardData.setData("text/plain", outgoing);
      composer.dispatchEvent(new ClipboardEvent("paste", { clipboardData, bubbles: true, cancelable: true }));
    } else {
      document.execCommand("insertText", false, outgoing);
    }
    const send = await waitFor(() => {
      if (!stillOpen() || composerText(composer) !== outgoing) return null;
      const candidate = unique(panel, spec.send);
      return submitAvailable(candidate) ? candidate : null;
    }, 1500);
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
    const target = ["search", "refresh"].includes(command.action) ? { source: command.source } : parseId(command.id);
    if (!current || current.name !== target.source || (command.binding !== undefined && command.binding !== current.binding)) {
      return { ok: false, error: "A aba da origem está indisponível ou mudou de vínculo." };
    }
    if (busy) {
      const error = "Há outra operação em andamento nesta aba.";
      return command.action === "reply" ? { ok: true, result: { state: "failed", error } } :
        { ok: false, error };
    }
    busy = true;
    try {
      if (command.action === "refresh") {
        const confirmed = await publish(true, true, true);
        return confirmed ? { ok: true } : { ok: false, error: "A aba não apresentou uma lista disponível." };
      }
      const result = command.action === "search" ? await (current.name === "teams" && !current.fixture ?
        searchTeams(current, command.query) : search(current, command.query)) :
        command.action === "history" ? await history(current, command, target) :
        command.action === "image" ? imageDetail(current, command, target) :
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

  function listener(message, sender, reply) {
    if (!message || sender.id !== api.runtime.id) return false;
    // Accept legacy envelopes until the worker restarts. New envelopes bypass
    // the previous generation's listener, even if the page still contains it.
    const action = message.central?.replace(/^v[23]:/, "");
    if (action === "start") {
      start(message.name, message.binding, message.reset);
      reply({ ok: true, binding: active?.binding });
    } else if (action === "stop") {
      stop();
      reply({ ok: true });
    } else if (action === "command") {
      void run(message.command).then(reply);
      return true;
    }
    return false;
  }
  api.runtime.onMessage.addListener(listener);
  globalThis.CentralContentLoaded = {
    revision: 3,
    dispose() {
      stop();
      api.runtime.onMessage.removeListener(listener);
    }
  };
})();
