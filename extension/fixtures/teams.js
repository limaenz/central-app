"use strict";

const panel = document.querySelector("main");
const rows = [...document.querySelectorAll("nav button")];
const fixtureStart = Date.now();
const minutesAgo = (minutes) => new Date(fixtureStart - minutes * 60_000).toISOString();
let nextId = 50;

rows[0].querySelector("time").dateTime = minutesAgo(2);

function append(group, id, author, messageText, date, own = false) {
  const article = document.createElement("article");
  article.dataset.tid = "chat-pane-item";
  article.dataset.messageId = id;
  article.dataset.isOwn = String(own);
  article.dataset.timestamp = date;
  const from = document.createElement("div");
  from.dataset.tid = "message-author";
  from.textContent = author;
  const content = document.createElement("div");
  content.dataset.tid = "message-body";
  content.textContent = messageText;
  article.append(from, content);
  group.append(article);
}

function open(row) {
  const id = row.dataset.conversationId;
  const first = row === rows[0];
  panel.dataset.conversationId = id;
  panel.innerHTML = `
    <h1 data-tid="chat-header-title">Ana</h1>
    <div data-tid="message-list" role="log" style="height:100px;overflow:auto"></div>
    <textarea data-tid="sendbox" aria-label="Mensagem"></textarea>
    <button data-tid="send-message-button" disabled>Enviar</button>`;
  const history = panel.querySelector('[role="log"]');
  const composer = panel.querySelector("textarea");
  const send = panel.querySelector("button");
  if (first) {
    for (let n = 0; n < 28; n++) {
      append(history, `hist${String(n).padStart(2, "0")}`, n % 2 ? "Eu" : "Ana",
        `Histórico de teste ${n}`, minutesAgo(150 - n), Boolean(n % 2));
    }
  } else {
    append(history, "otherchat", "Ana", "Outro chat com o mesmo nome", minutesAgo(3));
  }
  history.scrollTop = history.scrollHeight;
  history.addEventListener("scroll", () => {
    if (history.scrollTop > 0 || history.dataset.expanded) return;
    history.dataset.expanded = "true";
    const older = document.createDocumentFragment();
    append(older, "older1", "Ana", "Histórico carregado ao rolar", minutesAgo(180));
    history.prepend(older);
  });
  composer.addEventListener("input", () => { send.disabled = !composer.value.trim(); });
  send.addEventListener("click", () => {
    const message = composer.value;
    if (!message.trim()) return;
    composer.value = "";
    send.disabled = true;
    append(history, `new${nextId++}`, "Eu", message, new Date().toISOString(), true);
  });
  for (const item of rows) item.setAttribute("aria-selected", String(item === row));
}

for (const row of rows) row.addEventListener("click", () => open(row));
open(rows[0]);
