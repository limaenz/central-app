import json
import os
import re
import signal
import subprocess
import tempfile
import threading
import time
import unittest
import uuid
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from bridge.protocol import read_frame, write_frame
from bridge.state import now_ms

ROOT = Path(__file__).resolve().parents[1]
TEAMS = "teams:chat-ficticio"
OUTLOOK = "outlook:email-ficticio"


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
        self.url = address.removeprefix("API local em ")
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
        self.assertIn("requer TLS", result.stderr)


if __name__ == "__main__":
    unittest.main()
