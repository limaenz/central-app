"use strict";

const api = globalThis.browser ?? chrome;
const connection = document.getElementById("connection");
const select = document.getElementById("select");
const toggle = document.getElementById("enabled");
const notice = document.getElementById("notice");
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
  if (!state || state.error) throw new Error(state?.error ?? "A extensão não respondeu.");
  enabled = state.enabled;
  connection.textContent = !enabled ? "Extensão pausada" :
    state.hostActive ? "Conectada à ponte local" : "Aguardando a ponte local";
  document.getElementById("id").textContent = state.id;
  for (const name of ["teams", "outlook"]) {
    document.getElementById(name).textContent = state.sources[name] ? "Aba vinculada" : "Sem aba vinculada";
  }
  select.disabled = !currentPage;
  select.textContent = currentPage ? `Usar esta aba do ${currentPage.name === "teams" ? "Teams" : "Outlook"}` :
    "Abra uma aba do Teams ou Outlook";
  toggle.disabled = !Object.keys(state.sources).length;
  toggle.textContent = enabled ? "Pausar extensão" : "Ativar extensão";
}

async function control(message) {
  const result = await api.runtime.sendMessage(message);
  if (!result?.ok) throw new Error(result?.error ?? "A extensão não confirmou a alteração.");
  await status();
}

select.addEventListener("click", async () => {
  error("");
  if (!currentPage) return;
  select.disabled = true;
  try {
    const granted = await api.permissions.request({ origins: [`${currentPage.origin}/*`] });
    if (!granted) throw new Error("A permissão para esta origem não foi concedida.");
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
