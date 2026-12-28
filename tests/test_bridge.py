import json
import os
import re
import signal
import sqlite3
import subprocess
import tempfile
import threading
import time
import unittest
import uuid
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from bridge.browser import BrowserError, BrowserRouter
from bridge.inbox_items import sort_key
from bridge.protocol import InvalidMessage, history_result, read_frame, write_frame
from bridge.state import RETENTION_MS, State, digest, now_ms

ROOT = Path(__file__).resolve().parents[1]
TEAMS = "teams:chat-ficticio"
OUTLOOK = "outlook:email-ficticio"


class HistoryMediaTest(unittest.TestCase):
    def test_legacy_link_art_is_dropped_without_removing_explicit_inline_photos(self):
        link = {"id": "a", "text": "https://example.org", "author": "", "timestamp": 0, "own": False,
                "images": ["/9j//9k="]}
        self.assertNotIn("images", history_result({"messages": [link]})["messages"][0])
        link["inlineOnly"] = True
        self.assertEqual(history_result({"messages": [link]})["messages"][0], link)

    def test_image_slots_are_bounded_and_do_not_accept_urls(self):
        row = {"id": "a", "text": "", "author": "", "timestamp": 0, "own": False}
        for images in ("x", ["https://example.org/photo"], ["YQ=="], [""] * 5, ["A" * 64001]):
            with self.subTest(images_type=type(images)), self.assertRaises(InvalidMessage):
                history_result({"messages": [dict(row, images=images)]})
        self.assertEqual(history_result({"messages": [dict(row, images=[""])]})["messages"][0]["images"], [""])


class InboxOrderTest(unittest.TestCase):
    def test_chats_and_emails_share_one_timeline(self):
        def item(key, timestamp=0, civil=None, folder=None, observed=1):
            return {"id": key, "source": "outlook" if folder else "teams", "timestamp": timestamp, "context": folder,
                    "observedAt": observed, "metadata": {"civilTime": civil, "folder": folder}}

        def chat(key, local):
            return item(key, int(datetime.fromisoformat(local).timestamp() * 1000))

        items = [
            chat("chat-old", "2026-12-21T10:00"), item("undated", observed=99),
            item("mail-yesterday", civil="2026-12-21T18:00", folder="Archive"),
            chat("chat-new", "2026-12-22T15:25"), item("mail-new", civil="2026-12-22T15:01", folder="Inbox"),
            chat("chat-noon", "2026-12-22T12:10"), item("ancient", civil="0001-01-01T00:00", folder="Archive"),
        ]
        self.assertEqual([entry["id"] for entry in sorted(items, key=sort_key)], [
            "chat-new", "mail-new", "chat-noon", "mail-yesterday", "chat-old", "ancient", "undated"])


    def test_chats_without_time_follow_the_order_of_the_teams_list(self):
        state = State(":memory:")
        self.addCleanup(state.db.close)

        def show(*names):
            state.record_snapshot("teams", [
                {"id": f"teams:{name}", "source": "teams", "title": name, "preview": "", "timestamp": time_of.get(name, 0),
                 "eventKey": None, "metadata": {}} for name in names
            ], mode="monitor", context="teams:chats", binding="b")
            return [item["title"] for item in state.inbox(0)["items"]]

        time_of = {"dated": now_ms()}
        self.assertEqual(show("c", "a", "dated", "b"), ["dated", "c", "a", "b"])
        settled = [item["observedAt"] for item in state.inbox(0)["items"]]
        time.sleep(0.01)
        show("c", "a", "dated", "b")
        self.assertEqual([item["observedAt"] for item in state.inbox(0)["items"]], settled)
        self.assertEqual(show("b", "c", "dated", "a"), ["dated", "b", "c", "a"])


class BridgeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="central-test-")
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)
        self.env = {**os.environ, "CENTRAL_STATE_DIR": directory.name}
        self.start()

    def start(self):
        service = subprocess.Popen(
            ["python3", "-m", "bridge", "serve", "--pair", "--port", "0"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, env=self.env, cwd=ROOT,
        )
        self.addCleanup(self.stop, service)
        address = service.stdout.readline().strip()
        self.url = address.removeprefix("Local API at ")
        self.assertTrue(self.url.startswith("http://127.0.0.1:"), address)
        code_line = service.stdout.readline().strip()
        self.code = re.search(r"\b[0-9]{8}\b", code_line).group()
        self.service = service

    @staticmethod
    def stop(service):
        if service.poll() is None:
            service.send_signal(signal.SIGINT)
            try:
                service.wait(3)
            except subprocess.TimeoutExpired:
                service.kill()
                service.wait(3)
        service.stdout.close()

    def request(self, path, body=None, token=None):
        headers = {}
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        if token:
            headers["Authorization"] = f"Bearer {token}"
        try:
            response = urlopen(Request(self.url + path, data=data, headers=headers), timeout=6)
        except HTTPError as exc:
            response = exc
        with response:
            return response.status, json.load(response)

    def pair(self):
        status, value = self.request("/v1/pair", {"code": self.code})
        self.assertEqual(status, 200, value)
        return value["token"]

    def attach_browser(self, receive):
        host = subprocess.Popen(
            [str(ROOT / "bridge/native_host.py")], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, env=self.env,
        )
        self.addCleanup(self.stop_host, host)

        def listen():
            try:
                while (command := read_frame(host.stdout)) is not None:
                    receive(host, command)
            except OSError:
                return

        threading.Thread(target=listen, daemon=True).start()
        return host

    @staticmethod
    def stop_host(host):
        if host.poll() is None:
            host.stdin.close()
            try:
                host.wait(3)
            except subprocess.TimeoutExpired:
                host.kill()
                host.wait(3)
        host.stdout.close()

    def snapshot(self, host, source, event, item_id=None):
        item_id = item_id or (TEAMS if source == "teams" else OUTLOOK)
        write_frame(host.stdin, {"type": "snapshot", "source": source, "state": "ready", "items": [{
            "id": item_id, "source": source, "title": "Conversa fictícia",
            "preview": event, "timestamp": now_ms(), "eventKey": event,
        }]})

    def until(self, callback, predicate):
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            result = callback()
            if predicate(result):
                return result
            time.sleep(0.03)
        self.fail(f"Estado não atingido: {result}")

    def test_live_wait_handles_both_sources_and_changes_before_registration(self):
        token = self.pair()
        host = self.attach_browser(lambda *_: None)
        revision = self.request("/v1/inbox", token=token)[1]["revision"]
        self.assertEqual(self.request("/v1/changes")[0], 401)
        self.assertEqual(self.request("/v1/changes?seconds=99", token=token)[0], 400)
        for source in ("teams", "outlook"):
            path = f"/v1/changes?revision={revision}&seconds=8"
            results = []
            waiter = threading.Thread(target=lambda: results.append(self.request(path, token=token)))
            waiter.start()
            time.sleep(0.1)
            self.assertTrue(waiter.is_alive())
            self.snapshot(host, source, "nova")
            waiter.join(2)
            self.assertEqual(results, [(200, {"changed": True})])
            self.assertEqual(self.request(path, token=token), results[0])
            revision = self.request("/v1/inbox", token=token)[1]["revision"]

    def test_inbox_validators_require_auth_and_change_with_the_snapshot(self):
        headers = {"Authorization": "Bearer " + self.pair()}
        url = self.url + "/v1/inbox?after=1"
        with urlopen(Request(url, headers=headers), timeout=6) as response:
            headers["If-None-Match"] = response.headers["ETag"]
        with self.assertRaises(HTTPError) as unchanged:
            urlopen(Request(url, headers=headers), timeout=6)
        self.assertEqual(unchanged.exception.code, 304)
        self.assertEqual(unchanged.exception.read(), b"")
        unchanged.exception.close()
        with self.assertRaises(HTTPError) as denied:
            urlopen(Request(url, headers={"If-None-Match": headers["If-None-Match"]}), timeout=6)
        self.assertEqual(denied.exception.code, 401)
        denied.exception.close()
        self.snapshot(self.attach_browser(lambda *_: None), "teams", "atividade")
        self.until(lambda: self.request("/v1/inbox", token=headers["Authorization"][7:])[1],
                   lambda inbox: bool(inbox["items"]))
        with urlopen(Request(url, headers=headers), timeout=6) as response:
            self.assertNotEqual(response.headers["ETag"], headers["If-None-Match"])
            self.assertEqual(json.load(response)["items"][0]["id"], TEAMS)

    def test_revocation_invalidates_an_unused_invitation_even_without_devices(self):
        subprocess.run(["python3", "-m", "bridge", "revoke-all"], env=self.env, cwd=ROOT, check=True, capture_output=True)
        self.assertEqual(self.request("/v1/pair", {"code": self.code})[0], 401)

    def test_pairing_catch_up_history_and_idempotent_reply(self):
        commands = []

        def receive(host, command):
            commands.append(command)
            if command["action"] == "history":
                result = {"messages": [{
                    "id": "antiga-1", "author": "Pessoa de teste", "text": "Mensagem anterior.",
                    "timestamp": 0, "own": False,
                }], "before": "pagina-anterior"}
            else:
                result = {"state": "sent"}
            write_frame(host.stdin, {"type": "result", "requestId": command["requestId"], "ok": True, "result": result})

        self.assertEqual(self.request("/v1/inbox")[0], 401)
        token = self.pair()
        self.assertEqual(self.request("/v1/pair", {"code": self.code})[0], 401)
        host = self.attach_browser(receive)
        self.snapshot(host, "teams", "Primeira mensagem")
        self.snapshot(host, "outlook", "Primeiro assunto")
        pull = lambda: self.request("/v1/inbox?after=0", token=token)[1]
        first = self.until(pull, lambda inbox: len(inbox["items"]) == 2)
        self.assertEqual(first["updates"], {"teams": 0, "outlook": 0})
        cursor = first["cursor"]

        # Simulate events delivered while the mobile client is paused.
        self.snapshot(host, "teams", "Mensagem durante a pausa")
        self.snapshot(host, "outlook", "Outro assunto", "outlook:email-2")
        resume = lambda: self.request(f"/v1/inbox?after={cursor}", token=token)[1]
        batch = self.until(resume, lambda inbox: inbox["updates"]["outlook"] == 1)
        self.assertEqual(batch["updates"], {"teams": 1, "outlook": 1})
        self.snapshot(host, "teams", "Mensagem durante a pausa")
        self.assertEqual(
            self.request(f"/v1/inbox?after={batch['cursor']}", token=token)[1]["updates"],
            {"teams": 0, "outlook": 0},
        )

        code, history = self.request("/v1/history", {"id": TEAMS, "before": "cursor-1"}, token)
        self.assertEqual(code, 200)
        self.assertEqual(history["messages"][0]["id"], "antiga-1")
        self.assertEqual(commands[0]["before"], "cursor-1")
        code, outlook = self.request("/v1/history", {"id": OUTLOOK}, token)
        self.assertEqual(code, 200)
        self.assertEqual(outlook["messages"][0]["text"], "Mensagem anterior.")

        request_id = str(uuid.uuid4())
        body = {"id": TEAMS, "requestId": request_id, "text": "Resposta fictícia"}
        self.assertEqual(self.request("/v1/replies", body, token)[1]["state"], "pending")
        read_status = lambda: self.request(f"/v1/replies/{request_id}", token=token)[1]
        self.until(read_status, lambda reply: reply["state"] == "sent")
        self.assertEqual(self.request("/v1/replies", body, token)[1]["state"], "sent")
        self.assertEqual(self.request("/v1/replies", {**body, "text": "Outro texto"}, token)[0], 409)
        self.assertEqual(self.request("/v1/replies", {**body, "id": OUTLOOK}, token)[0], 403)
        self.assertEqual(sum(command["action"] == "reply" for command in commands), 1)

        subprocess.run(["python3", "-m", "bridge", "revoke-all"], env=self.env, cwd=ROOT, check=True, capture_output=True)
        self.assertEqual(self.request("/v1/inbox", token=token)[0], 401)

    def test_disconnected_after_send_is_uncertain_and_cannot_be_resent(self):
        def receive(host, command):
            if command["action"] == "reply":
                host.stdin.close()

        token = self.pair()
        host = self.attach_browser(receive)
        self.snapshot(host, "teams", "Conversa")
        self.until(lambda: self.request("/v1/inbox", token=token)[1], lambda inbox: len(inbox["items"]) == 1)
        request_id = str(uuid.uuid4())
        body = {"id": TEAMS, "requestId": request_id, "text": "Resposta"}
        self.assertEqual(self.request("/v1/replies", body, token)[0], 200)
        status = lambda: self.request(f"/v1/replies/{request_id}", token=token)[1]
        self.until(status, lambda reply: reply["state"] == "uncertain")
        self.stop(self.service)
        self.start()
        self.assertEqual(self.request("/v1/replies", body, token)[1]["state"], "uncertain")

    def test_remote_bind_requires_tls(self):
        result = subprocess.run(
            ["python3", "-m", "bridge", "serve", "--bind", "0.0.0.0"],
            env=self.env, cwd=ROOT, capture_output=True, text=True, timeout=5,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("requires TLS", result.stderr)

    def test_metadata_filter_pagination_and_ephemeral_native_search(self):
        def receive(host, command):
            self.assertEqual(command["action"], "search")
            self.assertEqual(command["source"], "outlook")
            self.assertEqual(command["binding"], "inbox-binding")
            result = {"items": [mail("outside", "Arquivo distante")], "partial": True}
            write_frame(host.stdin, {"type": "result", "requestId": command["requestId"], "ok": True, "result": result})

        def mail(key, title, **values):
            return {
                "id": f"outlook:{key}", "title": title, "preview": "Relatório fictício",
                "timestamp": 0, "eventKey": key, "metadata": values,
            }

        token = self.pair()
        host = self.attach_browser(receive)
        write_frame(host.stdin, {"type": "snapshot", "source": "outlook", "state": "ready",
                                 "mode": "baseline", "context": "inbox", "binding": "inbox-binding", "search": True,
                                 "items": [
            mail("1", "Revisão do mês", sender="Café", readState="unread", civilTime="2026-12-21T08:40",
                 folder="Caixa de Entrada", hasAttachment=True, categories=["Trabalho"]),
            mail("2", "Reunião da manhã", sender="Café", readState="unread", civilTime="2026-12-21T08:10",
                 folder="Caixa de Entrada", hasAttachment=True, categories=["Trabalho"]),
            mail("3", "Sem horário", sender="Café", readState="unread", hasAttachment=True,
                 folder="Caixa de Entrada", categories=["Trabalho"]),
        ]})
        inbox = lambda: self.request("/v1/inbox", token=token)[1]
        first = self.until(inbox, lambda value: value["sourceDetails"]["outlook"]["search"])
        self.assertEqual(first["items"][0]["binding"], "inbox-binding")
        self.assertIn("items", first["capabilities"])
        self.assertGreater(first["sourceDetails"]["outlook"]["lastSnapshot"], 0)

        query = {"source": "outlook", "query": "cafe relat", "from": "2026-12-21", "to": "2026-12-22",
                 "context": "Caixa de Entrada", "readState": "unread", "hasAttachment": True, "limit": 1}
        self.assertEqual(self.request("/v1/items", query)[0], 401)
        status, page = self.request("/v1/items", query, token)
        self.assertEqual(status, 200)
        self.assertEqual([item["id"] for item in page["items"]], ["outlook:1"])
        self.assertEqual(page["total"], 2)
        self.assertEqual(page["facets"]["senders"], ["Café"])
        self.assertEqual(page["facets"]["categories"], ["Trabalho"])
        status, next_page = self.request("/v1/items", {**query, "cursor": page["next"]}, token)
        self.assertEqual(status, 200)
        self.assertEqual([item["id"] for item in next_page["items"]], ["outlook:2"])
        self.assertIsNone(next_page["next"])
        self.assertEqual(self.request("/v1/items", {**query, "sender": "Outro", "cursor": page["next"]}, token)[0], 400)

        request = {"source": "outlook", "query": "arquivo", "binding": "inbox-binding"}
        self.assertEqual(self.request("/v1/search", {**request, "binding": "stale"}, token)[0], 409)
        self.assertEqual(self.request("/v1/search", {**request, "query": "😀" * 151}, token)[0], 400)
        status, search = self.request("/v1/search", request, token)
        self.assertEqual(status, 200)
        self.assertTrue(search["partial"])
        self.assertEqual(search["items"][0]["id"], "outlook:outside")
        self.assertNotIn("outlook:outside", [item["id"] for item in inbox()["items"]])

    def test_bound_notifications_require_continuous_context_and_reject_old_replies(self):
        token = self.pair()
        commands = []

        def receive(host, command):
            commands.append(command)
            result = {"messages": [], "before": None}
            write_frame(host.stdin, {"type": "result", "requestId": command["requestId"], "ok": True, "result": result})

        host = self.attach_browser(receive)

        def snapshot(revision, mode, *, binding="first", context="chats", arrival=True):
            write_frame(host.stdin, {
                "type": "snapshot", "source": "teams", "state": "ready",
                "context": context, "mode": mode, "binding": binding, "items": [{
                    "id": TEAMS, "title": "Notas", "preview": revision, "timestamp": 0,
                    "eventKey": revision, "arrival": arrival, "metadata": {"section": context},
                }],
            })

        def observe(revision, cursor=0):
            return self.until(
                lambda: self.request(f"/v1/inbox?after={cursor}", token=token)[1],
                lambda value: any(item["preview"] == revision for item in value["items"]),
            )

        snapshot("original", "baseline")
        cursor = observe("original")["cursor"]
        snapshot("historico", "backfill")
        self.assertEqual(observe("historico", cursor)["updates"]["teams"], 0)
        snapshot("outro-contexto", "monitor", context="arquivo")
        self.assertEqual(observe("outro-contexto", cursor)["updates"]["teams"], 0)
        snapshot("proxima", "monitor", context="arquivo")
        activity = observe("proxima", cursor)
        self.assertEqual(activity["updates"]["teams"], 1)
        self.assertEqual(activity["itemId"], TEAMS)
        self.assertEqual(activity["itemBinding"], "first")
        cursor = activity["cursor"]
        snapshot("metadata", "monitor", context="arquivo", arrival=False)
        self.assertEqual(observe("metadata", cursor)["updates"]["teams"], 0)

        snapshot("troca-de-conta", "monitor", context="arquivo", binding="second")
        self.assertEqual(observe("troca-de-conta", cursor)["updates"]["teams"], 0)
        reply = {"id": TEAMS, "requestId": str(uuid.uuid4()), "text": "Fictícia"}
        self.assertEqual(self.request("/v1/replies", reply, token)[0], 409)
        self.assertEqual(self.request("/v1/replies", {**reply, "binding": "first"}, token)[0], 409)
        self.assertEqual(self.request("/v1/history", {"id": TEAMS, "binding": "first"}, token)[0], 409)
        self.assertEqual(self.request("/v1/history", {"id": TEAMS, "binding": "second"}, token)[0], 200)
        self.assertEqual([command["binding"] for command in commands], ["second"])

    def test_teams_native_search_results_cannot_enter_inbox_or_be_command_targets(self):
        ephemeral = {
            "id": "teams:search:0", "title": "Chat fictício", "preview": "Resultado fictício", "timestamp": 0,
        }

        def receive(host, command):
            self.assertEqual(command["action"], "search")
            item = ephemeral if command["query"] == "fictício" else {**ephemeral, "id": "teams:search:invalid"}
            write_frame(host.stdin, {
                "type": "result", "requestId": command["requestId"], "ok": True,
                "result": {"items": [item], "partial": True},
            })

        token = self.pair()
        host = self.attach_browser(receive)
        ready = {
            "type": "snapshot", "source": "teams", "state": "ready", "mode": "baseline",
            "binding": "teams-binding", "search": True,
        }
        write_frame(host.stdin, {**ready, "items": []})
        inbox = lambda: self.request("/v1/inbox", token=token)[1]
        self.until(inbox, lambda value: value["sourceDetails"]["teams"]["search"])
        query = {"source": "teams", "query": "fictício", "binding": "teams-binding"}
        status, search = self.request("/v1/search", query, token)
        self.assertEqual(status, 200)
        self.assertEqual(search["items"], [{**ephemeral, "source": "teams"}])
        self.assertEqual(self.request("/v1/search", {**query, "query": "inválido"}, token)[0], 400)
        target = {"id": ephemeral["id"], "binding": "teams-binding"}
        self.assertEqual(self.request("/v1/history", target, token)[0], 400)
        self.assertEqual(
            self.request("/v1/replies", {**target, "requestId": str(uuid.uuid4()), "text": "Fictícia"}, token)[0],
            400,
        )
        write_frame(host.stdin, {**ready, "items": [ephemeral]})
        result = self.until(inbox, lambda value: value["sources"]["teams"] == "unavailable")
        self.assertEqual(result["items"], [])

    def test_refresh_dispatches_each_valid_bound_source_and_requires_a_fresh_snapshot(self):
        bindings = {"teams": "teams-binding", "outlook": "outlook-binding"}
        commands = []

        def frame(source, *, status="ready", items=()):
            return {
                "type": "snapshot", "source": source, "state": status, "binding": bindings[source],
                "mode": "baseline", "items": list(items),
            }

        def receive(host, command):
            self.assertEqual(command["action"], "refresh")
            self.assertEqual(command["binding"], bindings[command["source"]])
            commands.append(command)
            if len(commands) != 2:
                return
            # Waiting for both commands before responding proves the HTTP operation dispatches in parallel.
            write_frame(host.stdin, frame("teams", items=[{
                "id": TEAMS, "title": "Notas", "preview": "Atualizado", "timestamp": 0,
                "eventKey": "baseline", "arrival": True,
            }]))
            for request in commands:
                write_frame(host.stdin, {"type": "result", "requestId": request["requestId"], "ok": True})

        token = self.pair()
        host = self.attach_browser(receive)
        write_frame(host.stdin, frame("teams", status="unavailable"))
        write_frame(host.stdin, frame("outlook", status="frozen"))
        pull = lambda: self.request("/v1/inbox", token=token)[1]
        before = self.until(pull, lambda value: value["sourceDetails"]["outlook"]["state"] == "frozen")
        self.assertIn("refresh", before["capabilities"])
        self.assertEqual(self.request("/v1/refresh", {"bindings": bindings})[0], 401)
        self.assertEqual(self.request("/v1/refresh", {"bindings": bindings, "automatic": 1}, token)[0], 400)
        self.assertEqual(self.request("/v1/refresh", {"bindings": {"other": "invalid"}}, token)[0], 400)
        self.assertEqual(self.request("/v1/refresh", {"source": "teams"}, token),
                         (200, {"sources": {"teams": {"ok": False}}}))
        self.assertEqual(self.request("/v1/refresh", {"source": "teams", "bindings": {"teams": "stale"}}, token),
                         (200, {"sources": {"teams": {"ok": False}}}))
        self.assertEqual(
            self.request("/v1/refresh", {"bindings": bindings, "automatic": True}, token),
            (200, {"sources": {"teams": {"ok": True}, "outlook": {"ok": False}}}),
        )
        self.assertEqual({command["source"] for command in commands}, {"teams", "outlook"})
        self.assertTrue(all(command["automatic"] is True for command in commands))
        after = self.request(f"/v1/inbox?after={before['cursor']}", token=token)[1]
        self.assertEqual(after["items"][0]["preview"], "Atualizado")
        self.assertEqual(after["updates"], {"teams": 0, "outlook": 0})


class FrozenSearchTest(unittest.TestCase):
    class Peer:
        def __init__(self):
            self.commands = []

        def call(self, request, timeout):
            self.commands.append(request)
            return {"ok": True, "result": {"items": [], "partial": True}}

        def close(self):
            pass

    def setUp(self):
        self.state = State(":memory:")
        self.addCleanup(self.state.db.close)
        self.router = BrowserRouter(self.state)
        self.peer = self.Peer()

    def snapshot(self, status, *, source="outlook", binding="binding-1", **extra):
        self.router.receive(self.peer, {
            "type": "snapshot", "source": source, "state": status, "binding": binding,
            "items": [], **extra,
        })

    def source_status(self, source="outlook"):
        return self.router.inbox(0)["sourceDetails"][source]

    def test_teams_read_waits_for_previous_action_then_rechecks_the_binding(self):
        self.snapshot("ready", source="teams", mode="baseline")
        activity = self.router.activity["teams"]
        activity.acquire()
        release = threading.Timer(0.1, activity.release)
        release.start()
        self.addCleanup(release.join)
        self.peer.call = lambda request, timeout: {"ok": True, "result": {"messages": [], "before": None}}
        self.assertEqual(self.router.history(TEAMS, None, "binding-1")["messages"], [])
        with self.assertRaises(BrowserError):
            self.router.history(TEAMS, None, "binding-2")

    def test_frozen_search_retains_only_the_source_and_binding_previously_verified(self):
        for source in ("outlook", "teams"):
            with self.subTest(source=source):
                self.snapshot("ready", source=source, mode="baseline", search=True)
                self.snapshot("frozen", source=source)
                self.snapshot("frozen", source=source)
                self.assertEqual(self.source_status(source)["state"], "frozen")
                self.assertTrue(self.source_status(source)["search"])
                self.assertEqual(self.router.search(source, "test query", "binding-1"), {"items": [], "partial": True})
                self.assertEqual(self.peer.commands[-1]["source"], source)
                self.assertEqual(self.peer.commands[-1]["binding"], "binding-1")
                with self.assertRaises(BrowserError):
                    self.router.history(TEAMS, None, "binding-1", probe="last")
                with self.assertRaises(BrowserError):
                    self.router.search(source, "test query", "stale-binding")
                self.snapshot("frozen", source=source, search=False)
                self.assertFalse(self.source_status(source)["search"])
                with self.assertRaises(BrowserError):
                    self.router.search(source, "test query", "binding-1")
        self.assertEqual(len(self.peer.commands), 2)

    def test_opening_an_item_wakes_a_sleeping_page_of_the_same_binding(self):
        self.peer.call = lambda request, timeout: self.peer.commands.append(request) or {
            "ok": True, "result": {"messages": [], "before": None}}
        for source, item in (("outlook", OUTLOOK), ("teams", TEAMS)):
            for status in ("frozen", "discarded"):
                with self.subTest(source=source, status=status):
                    self.snapshot("ready", source=source, mode="baseline")
                    self.snapshot(status, source=source)
                    self.assertEqual(self.router.history(item, None, "binding-1")["messages"], [])
                    with self.assertRaises(BrowserError):
                        self.router.history(item, None, "binding-2")
            self.snapshot("signed_out", source=source)
            with self.assertRaises(BrowserError):
                self.router.history(item, None, "binding-1")
        self.assertEqual(len(self.peer.commands), 4)

    def test_mail_that_left_the_folder_leaves_the_list(self):
        def mail(number, time):
            return {"id": f"outlook:mail-number-{number}", "title": "Fictício", "preview": "", "timestamp": 0,
                    "eventKey": str(number), "metadata": {"civilTime": f"2026-12-21T{time}"}}

        listed = lambda: {item["id"][-1] for item in self.router.inbox(0)["items"]}
        ready = {"mode": "baseline", "context": "inbox"}
        self.snapshot("ready", **ready | {"items": [mail(1, "12:00"), mail(2, "11:00"), mail(3, "10:00"), mail(4, "09:00")]})
        # A partial reading proves nothing about what it does not show.
        self.snapshot("ready", **ready | {"items": [mail(1, "12:00")]})
        self.assertEqual(listed(), set("1234"))
        self.snapshot("ready", **ready | {"context": "archive", "covered": "2026-12-21T00:00", "items": []})
        self.assertEqual(listed(), set("1234"))
        self.snapshot("ready", **ready | {"covered": "2026-12-21T10:00", "items": [mail(1, "12:00"), mail(3, "10:00")]})
        self.assertEqual(listed(), set("134"))
        with self.assertRaises(InvalidMessage):
            self.snapshot("ready", **ready | {"covered": "ontem"})

    def test_frozen_search_does_not_extend_to_unknown_binding_or_other_states(self):
        self.snapshot("frozen", search=True)
        self.assertFalse(self.source_status()["search"])
        self.snapshot("ready", mode="baseline", search=True)
        self.snapshot("frozen", source="teams", search=True)
        self.assertFalse(self.source_status("teams")["search"])
        with self.assertRaises(BrowserError):
            self.router.search("teams", "test query", "binding-1")
        self.snapshot("frozen", binding="binding-2", search=True)
        self.assertFalse(self.source_status()["search"])
        for status in ("discarded", "signed_out", "unavailable"):
            with self.subTest(status=status):
                self.snapshot("ready", binding="binding-2", mode="baseline", search=True)
                self.snapshot(status, binding="binding-2", search=True)
                self.assertFalse(self.source_status()["search"])
                with self.assertRaises(BrowserError):
                    self.router.search("outlook", "test query", "binding-2")
        self.assertEqual(self.peer.commands, [])

    def test_reconnected_frozen_peer_requires_an_explicit_matching_proof(self):
        self.snapshot("ready", mode="baseline", search=True)
        self.router.disconnect(self.peer)
        self.peer = self.Peer()
        self.snapshot("frozen")
        self.assertFalse(self.source_status()["search"])
        self.router.disconnect(self.peer)
        self.peer = self.Peer()
        self.snapshot("frozen", search=True)
        self.assertTrue(self.source_status()["search"])
        self.assertEqual(self.router.search("outlook", "test query", "binding-1"), {"items": [], "partial": True})
        self.router = BrowserRouter(self.state)
        self.peer = self.Peer()
        self.snapshot("frozen", binding="never-observed", search=True)
        self.assertFalse(self.source_status()["search"])


class RecentObservationTest(unittest.TestCase):
    def test_existing_database_preserves_pairing_items_and_alert_cursor(self):
        with tempfile.TemporaryDirectory(prefix="central-old-state-") as directory:
            path = Path(directory) / "state.sqlite3"
            db = sqlite3.connect(path)
            with db:
                db.executescript("""
                    CREATE TABLE devices (digest TEXT PRIMARY KEY);
                    CREATE TABLE items (
                        id TEXT PRIMARY KEY, source TEXT NOT NULL, title TEXT NOT NULL, preview TEXT NOT NULL,
                        timestamp INTEGER NOT NULL, event_key TEXT NOT NULL, seen INTEGER NOT NULL
                    );
                    CREATE TABLE events (
                        seq INTEGER PRIMARY KEY AUTOINCREMENT, source TEXT NOT NULL, seen INTEGER NOT NULL
                    );
                    CREATE TABLE replies (
                        id TEXT PRIMARY KEY, item_id TEXT NOT NULL, digest TEXT NOT NULL,
                        state TEXT NOT NULL, error TEXT, created INTEGER NOT NULL
                    );
                """)
                db.execute("INSERT INTO devices VALUES (?)", (digest("device-test"),))
                db.execute("INSERT INTO items VALUES (?, 'teams', 'Notas', 'Prévia', 0, 'old', ?)", (TEAMS, now_ms()))
                db.execute("INSERT INTO events(source, seen) VALUES ('teams', ?)", (now_ms(),))
            db.close()

            state = State(path)
            try:
                self.assertTrue(state.is_device("device-test"))
                inbox = state.inbox(1)
                self.assertEqual(inbox["cursor"], 2)
                self.assertEqual(inbox["updates"]["teams"], 1)
                self.assertEqual(inbox["items"][0]["metadata"], {})
                self.assertGreater(inbox["items"][0]["observedAt"], 0)
            finally:
                state.db.close()

    def test_old_visible_chat_remains_readable_without_generating_a_catch_up_event(self):
        with tempfile.TemporaryDirectory(prefix="central-state-") as directory:
            state = State(Path(directory) / "state.sqlite3")
            self.addCleanup(state.db.close)
            state.record_snapshot("teams", [])
            cursor = state.inbox(0)["cursor"]
            state.record_snapshot("teams", [{
                "id": TEAMS,
                "source": "teams",
                "title": "Conversa histórica",
                "preview": "Mensagem anterior",
                "timestamp": now_ms() - 2 * RETENTION_MS,
                "eventKey": "old",
            }])
            inbox = state.inbox(cursor)
            self.assertEqual(inbox["items"][0]["id"], TEAMS)
            self.assertEqual(inbox["updates"]["teams"], 0)

    def test_confirmed_dates_sort_first_and_survive_only_for_the_same_event(self):
        with tempfile.TemporaryDirectory(prefix="central-state-") as directory:
            state = State(Path(directory) / "state.sqlite3")
            self.addCleanup(state.db.close)
            recent = now_ms() - 10_000
            older = now_ms() - 20_000
            conversation = {
                "id": TEAMS, "source": "teams", "title": "Notas",
                "preview": "Mensagem", "timestamp": 0, "eventKey": "primeira",
            }
            outlook = [
                {"id": "outlook:antigo", "source": "outlook", "title": "Antigo",
                 "preview": "", "timestamp": older, "eventKey": "antigo"},
                {"id": "outlook:sem-data", "source": "outlook", "title": "Sem data",
                 "preview": "", "timestamp": 0, "eventKey": "sem-data"},
            ]
            state.record_snapshot("teams", [conversation])
            state.record_snapshot("outlook", outlook)
            cursor = state.inbox(0)["cursor"]
            state.record_snapshot("teams", [{**conversation, "timestamp": recent}])
            state.record_snapshot("teams", [conversation])
            inbox = state.inbox(cursor)
            self.assertEqual(inbox["updates"]["teams"], 0)
            self.assertEqual(
                [(item["id"], item["timestamp"]) for item in inbox["items"]],
                [(TEAMS, recent), ("outlook:antigo", older), ("outlook:sem-data", 0)],
            )

            state.record_snapshot("teams", [{**conversation, "eventKey": "nova"}])
            inbox = state.inbox(cursor)
            self.assertEqual(inbox["updates"]["teams"], 1)
            self.assertEqual(next(item["timestamp"] for item in inbox["items"] if item["id"] == TEAMS), 0)

    def test_revision_reappearance_and_unbound_update_are_suppressed(self):
        state = State(":memory:")
        self.addCleanup(state.db.close)
        initial = {
            "id": TEAMS, "title": "Fictícia", "preview": "Original", "timestamp": 0, "eventKey": "initial",
            "metadata": {"section": "Importantes"},
        }
        state.record_snapshot("teams", [initial], mode="baseline", binding="binding")
        cursor = state.inbox(0)["cursor"]
        with state.db:
            state.db.execute("UPDATE items SET seen=0")
        self.assertEqual(state.inbox(cursor)["items"], [])
        state.record_snapshot("teams", [{**initial, "arrival": True}], mode="monitor",
                              binding="binding", arrival_allowed=True)
        self.assertEqual(state.inbox(cursor)["updates"]["teams"], 0)
        state.record_snapshot("teams", [{**initial, "preview": "Sem conta"}], mode="monitor", arrival_allowed=True)
        self.assertEqual(state.inbox(cursor)["items"][0]["preview"], "Original")

    def test_civil_date_remains_local_when_absolute_date_uses_view_tz_boundaries(self):
        state = State(":memory:")
        self.addCleanup(state.db.close)

        def millis(iso):
            return int(datetime.fromisoformat(iso).replace(tzinfo=timezone.utc).timestamp() * 1000)

        item = {"title": "Fictícia", "preview": "", "eventKey": "revision"}
        state.record_snapshot("teams", [{**item, "id": TEAMS, "timestamp": millis("2026-12-21T01:45")}])
        state.record_snapshot("outlook", [{**item, "id": OUTLOOK, "timestamp": 0,
                                          "metadata": {"civilTime": "2026-12-21T01:45"}}])
        query = {
            "from": "2026-12-21", "to": "2026-12-22", "timeZone": "America/Sao_Paulo",
            "fromInstant": millis("2026-12-21T03:00"), "toInstant": millis("2026-12-22T03:00"),
        }
        self.assertEqual([entry["id"] for entry in state.query_items(query)["items"]], [OUTLOOK])


if __name__ == "__main__":
    unittest.main()
