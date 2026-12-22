"use strict";

const api = globalThis.browser ?? chrome;
const connection = document.getElementById("connection");
const select = document.getElementById("select");
const toggle = document.getElementById("enabled");
const notice = document.getElementById("notice");
const strings = {
  en: {
    install: "Installation ID", silent: "The extension did not respond.", paused: "Extension paused",
    connected: "Connected to the local bridge", waiting: "Waiting for the local bridge",
    bound: "Tab bound", unbound: "No tab bound", use: "Use this $1 tab", open: "Open a Teams or Outlook tab",
    pause: "Pause extension", resume: "Resume extension", unconfirmed: "The extension did not confirm the change.",
    denied: "Permission for this site was not granted."
  },
  pt: {
    install: "Identificação para instalação", silent: "A extensão não respondeu.", paused: "Extensão pausada",
    connected: "Conectada à ponte local", waiting: "Aguardando a ponte local",
    bound: "Aba vinculada", unbound: "Sem aba vinculada", use: "Usar esta aba do $1", open: "Abra uma aba do Teams ou Outlook",
    pause: "Pausar extensão", resume: "Ativar extensão", unconfirmed: "A extensão não confirmou a alteração.",
    denied: "A permissão para esta origem não foi concedida."
  },
  es: {
    install: "Identificación para la instalación", silent: "La extensión no respondió.", paused: "Extensión en pausa",
    connected: "Conectada al puente local", waiting: "Esperando al puente local",
    bound: "Pestaña vinculada", unbound: "Sin pestaña vinculada", use: "Usar esta pestaña de $1", open: "Abre una pestaña de Teams u Outlook",
    pause: "Pausar extensión", resume: "Activar extensión", unconfirmed: "La extensión no confirmó el cambio.",
    denied: "No se concedió el permiso para este sitio."
  }
};
const language = navigator.language.slice(0, 2).toLowerCase();
const words = strings[language] ?? strings.en;
document.documentElement.lang = strings[language] ? language : "en";
document.getElementById("install").textContent = words.install;
let current;
let currentPage;
let enabled;

function error(message) {
  notice.hidden = !message;
  notice.textContent = message || "";
}

async function status() {
  [current] = await api.tabs.query({ active: true, currentWindow: true });
  currentPage = CentralContract.classify(current?.url, CentralConfig.fixtureAllowed);
  const state = await api.runtime.sendMessage({ central: "status" });
  if (!state || state.error) throw new Error(state?.error ?? words.silent);
  enabled = state.enabled;
  connection.textContent = !enabled ? words.paused :
    state.hostActive ? words.connected : words.waiting;
  document.getElementById("id").textContent = state.id;
  for (const name of ["teams", "outlook"]) {
    document.getElementById(name).textContent = state.sources[name] ? words.bound : words.unbound;
  }
  select.disabled = !currentPage;
  select.hidden = toggle.hidden = false;
  select.textContent = currentPage ? words.use.replace("$1", currentPage.name === "teams" ? "Teams" : "Outlook") : words.open;
  toggle.disabled = !Object.keys(state.sources).length;
  toggle.textContent = enabled ? words.pause : words.resume;
}

async function control(message) {
  const result = await api.runtime.sendMessage(message);
  if (!result?.ok) throw new Error(result?.error ?? words.unconfirmed);
  await status();
}

select.addEventListener("click", async () => {
  error("");
  if (!currentPage) return;
  select.disabled = true;
  try {
    const granted = await api.permissions.request({ origins: [`${currentPage.origin}/*`] });
    if (!granted) throw new Error(words.denied);
    await control({ central: "select", tabId: current.id, url: current.url });
  } catch (failure) {
    error(failure.message);
  } finally {
    await status().catch(failure => error(failure.message));
  }
});

toggle.addEventListener("click", async () => {
  error("");
  toggle.disabled = true;
  try {
    await control({ central: enabled ? "pause" : "resume" });
  } catch (failure) {
    error(failure.message);
  } finally {
    await status().catch(failure => error(failure.message));
  }
});

void status().catch(failure => error(failure.message));
