(function () {
  "use strict";

  const sources = {
    teams: new Set(["teams.microsoft.com", "teams.cloud.microsoft"]),
    outlook: new Set(["outlook.office.com", "outlook.office365.com", "outlook.cloud.microsoft"])
  };

  function isTeamsId(value) {
    return typeof value === "string" && (value === "48:notes" || /^19:[A-Za-z0-9_:+.-]{6,240}@(thread\.v2|unq\.gbl\.spaces)$/.test(value));
  }

  function isOutlookId(value) {
    return typeof value === "string" && /^[A-Za-z0-9_+\/=\-]{12,512}$/.test(value);
  }

  function classify(url, fixtureAllowed = false) {
    try {
      const parsed = new URL(url);
      if (parsed.username || parsed.password) return null;
      if (fixtureAllowed && parsed.origin === "http://127.0.0.1:8766") {
        const match = /^\/(teams|outlook)\.html$/.exec(parsed.pathname);
        return match ? { name: match[1], origin: parsed.origin, fixture: true } : null;
      }
      if (parsed.protocol !== "https:" || parsed.port) return null;
      for (const [name, hosts] of Object.entries(sources)) {
        if (hosts.has(parsed.hostname)) return { name, origin: parsed.origin, fixture: false };
      }
      return null;
    } catch {
      return null;
    }
  }

  function readSourceRef(source, link, base, fixtureAllowed) {
    try {
      const url = new URL(link, base);
      const origin = classify(url.href, fixtureAllowed);
      if (origin?.name !== source || url.origin !== new URL(base).origin) return null;
      if (origin.fixture) {
        return url.searchParams.get(source === "teams" ? "chatId" : "itemId");
      }
      if (source === "teams") {
        const deepLink = /^\/(?:l\/chat|v2\/chat|chat)\/([^/]+)(?:\/0)?\/?$/.exec(url.pathname);
        return deepLink ? decodeURIComponent(deepLink[1]) : url.searchParams.get("chatId");
      }
      const mailLink = /^\/mail\/(?:[^/]+\/)*id\/([^/]+)\/?$/.exec(url.pathname);
      return mailLink ? decodeURIComponent(mailLink[1]) : null;
    } catch {
      return null;
    }
  }

  function makeId(source, ref) {
    const valid = source === "teams" ? isTeamsId(ref) : source === "outlook" && isOutlookId(ref);
    return valid ? `${source}:${encodeURIComponent(ref)}` : null;
  }

  function parseId(id) {
    if (typeof id !== "string" || id.length > 1550) return null;
    const split = id.indexOf(":");
    if (split < 0) return null;
    try {
      const source = id.slice(0, split);
      const ref = decodeURIComponent(id.slice(split + 1));
      return makeId(source, ref) === id ? { source, ref } : null;
    } catch {
      return null;
    }
  }

  function text(value, limit = 240) {
    return typeof value === "string" ? value.replace(/\s+/g, " ").trim().slice(0, limit) : "";
  }

  function body(value, limit = 12000) {
    return typeof value === "string" ? value.replace(/\r\n?/g, "\n").trim().slice(0, limit) : "";
  }

  function timestamp(value) {
    if (typeof value !== "string" || !/^\d{4}-\d\d-\d\dT/.test(value)) return 0;
    const ms = Date.parse(value);
    return Number.isSafeInteger(ms) && ms > 0 ? ms : 0;
  }

  function validateCommand(command) {
    if (!command || command.type !== "command" || typeof command.requestId !== "string" ||
        !/^[A-Za-z0-9-]{1,80}$/.test(command.requestId)) return "Operação inválida.";
    if (command.binding !== undefined && (typeof command.binding !== "string" ||
        !/^[A-Za-z0-9_-]{1,100}$/.test(command.binding))) return "Vínculo de aba inválido.";
    if (command.action === "search") {
      if (typeof command.source !== "string" || !Object.hasOwn(sources, command.source) || typeof command.query !== "string" ||
          command.query.length > 300 || !text(command.query, 300)) return "Busca inválida.";
      return null;
    }
    if (command.action === "refresh") {
      return typeof command.source === "string" && Object.hasOwn(sources, command.source) && command.binding
        ? null : "Origem ou vínculo inválido.";
    }
    const target = parseId(command.id);
    if (!target) return "Destino inválido.";
    if (command.action === "image") {
      return target.source === "teams" && command.binding && typeof command.messageId === "string" &&
        /^[A-Za-z0-9_:.+=%@~-]{1,240}$/.test(command.messageId) &&
        Number.isInteger(command.index) && command.index >= 0 && command.index < 4 &&
        Number.isInteger(command.edge) && command.edge >= 1 && command.edge <= 2048
        ? null : "Imagem inválida.";
    }
    if (command.action === "history") {
      if (command.before !== undefined && command.before !== null &&
          (typeof command.before !== "string" || command.before.length > 360)) {
        return "Cursor de histórico inválido.";
      }
      return null;
    }
    if (command.action === "reply") {
      if (target.source !== "teams") return "O Outlook está disponível somente para leitura.";
      if (typeof command.text !== "string" || command.text.length > 4000 || !body(command.text)) {
        return "Resposta vazia ou longa demais.";
      }
      return null;
    }
    return "Operação desconhecida.";
  }

  globalThis.CentralContract = Object.freeze({
    classify, readSourceRef, makeId, parseId, text, body, timestamp, validateCommand
  });
})();
