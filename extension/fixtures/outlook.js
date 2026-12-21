"use strict";

const panel = document.querySelector("main");
document.querySelector("time").dateTime = new Date(Date.now() - 60_000).toISOString();
document.querySelector("[data-message-id]").addEventListener("click", (event) => {
  panel.dataset.messageId = event.currentTarget.dataset.messageId;
  panel.innerHTML = `
    <h1 data-testid="mail-subject">Ata de teste</h1>
    <p data-testid="mail-sender">Ângela</p>
    <p data-testid="mail-body">Texto fictício da ata.</p>
    <button id="must-not-send">Responder</button>`;
  panel.querySelector("button").addEventListener("click", () => { panel.dataset.failed = "true"; });
});
