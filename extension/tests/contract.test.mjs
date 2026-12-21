import assert from "node:assert/strict";
import test from "node:test";
import "../contract.js";

const { classify, makeId, parseId, readSourceRef, timestamp, validateCommand } = globalThis.CentralContract;
const team = makeId("teams", "19:piloto01@thread.v2");
const mail = makeId("outlook", "AAMkAGFicticio01");

test("production accepts only exact documented HTTPS hosts", () => {
  assert.equal(classify("https://teams.microsoft.com/v2/").name, "teams");
  assert.equal(classify("https://outlook.office365.com/mail/").name, "outlook");
  for (const address of [
    "http://teams.microsoft.com/v2/",
    "https://teams.microsoft.com.attacker.test/v2/",
    "https://outlook.office.com@attacker.test/",
    "https://teams.microsoft.com:8080/v2/",
    "http://127.0.0.1:8766/teams.html"
  ]) assert.equal(classify(address), null, address);
});

test("fixture permission never accepts arbitrary localhost paths or ports", () => {
  assert.equal(classify("http://127.0.0.1:8766/teams.html", true).name, "teams");
  assert.equal(classify("http://127.0.0.1:8767/teams.html", true), null);
  assert.equal(classify("http://127.0.0.1:8766/debug.html", true), null);
  assert.equal(classify("http://localhost:8766/teams.html", true), null);
});

test("stable source identities and navigation are same origin", () => {
  assert.deepEqual(parseId(team), { source: "teams", ref: "19:piloto01@thread.v2" });
  assert.deepEqual(parseId(mail), { source: "outlook", ref: "AAMkAGFicticio01" });
  assert.equal(parseId("teams:19%3apiloto01%40thread.v2"), null);
  assert.equal(parseId("teams:../../"), null);
  assert.equal(readSourceRef("teams", "/l/chat/19%3Apiloto01%40thread.v2/0", "https://teams.microsoft.com/v2/"), "19:piloto01@thread.v2");
  assert.equal(readSourceRef("teams", "https://teams.cloud.microsoft/l/chat/19%3Apiloto01%40thread.v2/0", "https://teams.microsoft.com/v2/"), null);
  assert.equal(readSourceRef("outlook", "/mail/0/inbox/id/AAMkAGFicticio01", "https://outlook.office.com/mail/"), "AAMkAGFicticio01");
});

test("Outlook is read-only and unsupported operations fail closed", () => {
  assert.equal(validateCommand({ type: "command", requestId: "1", id: team, action: "reply", text: "Olá" }), null);
  assert.match(validateCommand({ type: "command", requestId: "2", id: mail, action: "reply", text: "Olá" }), /somente para leitura/);
  assert.equal(validateCommand({ type: "command", requestId: "3", id: mail, action: "history" }), null);
  assert.match(validateCommand({ type: "command", requestId: "4", id: team, action: "history", before: {} }), /inválido/);
  assert.match(validateCommand({ type: "command", requestId: "5", id: team, action: "reply", text: "   " }), /vazia/);
  assert.match(validateCommand({ type: "command", requestId: "6", id: team, action: "navigate" }), /desconhecida/);
});

test("relative times do not create invented event timestamps", () => {
  assert.equal(timestamp("Ontem"), 0);
  assert.equal(timestamp("2026-12-21"), 0);
  assert.equal(timestamp("2026-12-21T10:20:00-03:00"), Date.parse("2026-12-21T13:20:00Z"));
});
