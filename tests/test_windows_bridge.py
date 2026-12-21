import json
import os
import socket
import subprocess
import tempfile
import threading
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from queue import Queue
from unittest.mock import patch

from bridge.browser import BrowserRouter
from bridge.paths import HOST_NAME, windows_app_data
from bridge.protocol import read_frame, write_frame
from bridge.windows_host import REGISTRY_BROWSER_PATHS, launcher, launcher_source, register_manifest
from bridge.windows_ipc import ENDPOINT_FILE, BrowserIpcServer, connect


ROOT = Path(__file__).resolve().parents[1]


class WindowsIpcTest(unittest.TestCase):
    def test_authenticates_and_relays_native_messages(self):
        snapshots = Queue()

        class State:
            def record_snapshot(self, source, items):
                snapshots.put((source, items))

        router = BrowserRouter(State())
        with tempfile.TemporaryDirectory() as workspace:
            directory = Path(workspace)
            with BrowserIpcServer(directory, router) as server:
                listener = threading.Thread(target=server.serve_forever, daemon=True)
                listener.start()
                try:
                    endpoint_path = directory / ENDPOINT_FILE
                    endpoint = json.loads(endpoint_path.read_text())
                    endpoint_path.write_text(json.dumps({**endpoint, "key": "00" * 32}))
                    with self.assertRaises(OSError):
                        connect(directory)
                    endpoint_path.write_text(json.dumps(endpoint))
                    with socket.create_connection(server.server_address) as silent:
                        with connect(directory) as native, native.makefile("rwb") as stream, ThreadPoolExecutor() as pool:
                            native.settimeout(2)
                            self.assertGreaterEqual(silent.fileno(), 0)
                            write_frame(stream, {"type": "snapshot", "source": "teams", "state": "ready", "items": []})
                            self.assertEqual(snapshots.get(timeout=2), ("teams", []))
                            operation = pool.submit(router.history, "teams:example", None)
                            request = read_frame(stream)
                            self.assertEqual(request["id"], "teams:example")
                            write_frame(stream, {"type": "result", "requestId": request["requestId"], "ok": True,
                                                 "result": {"messages": [], "before": None}})
                            self.assertEqual(operation.result(timeout=2), {"messages": [], "before": None})
                finally:
                    server.shutdown()
            listener.join(3)
            self.assertFalse(listener.is_alive())
            self.assertFalse((directory / ENDPOINT_FILE).exists())

    def test_launcher_embeds_absolute_paths_and_disables_shell_expansion(self):
        source = launcher_source(r"C:\Program Files\Python\python.exe", r"C:\Work\100% Central!")
        self.assertIn(b"setlocal DisableDelayedExpansion\r\n", source)
        self.assertIn(b'cd /d "C:\\Work\\100%% Central!"', source)
        self.assertIn(b'"C:\\Program Files\\Python\\python.exe" -E -s -m bridge.native_host', source)

    @unittest.skipUnless(os.name == "nt", "Windows required for HKCU")
    def test_registers_only_the_current_user_and_preserves_existing_value(self):
        import winreg

        registry = rf"Software\Central-test-{uuid.uuid4().hex}"
        key_path = registry + "\\" + HOST_NAME
        manifest = Path(r"C:\Central\test-host.json")
        with patch.dict(REGISTRY_BROWSER_PATHS, edge=registry):
            try:
                register_manifest("edge", manifest)
                register_manifest("edge", manifest)
                with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key_path) as key:
                    self.assertEqual(winreg.QueryValueEx(key, ""), (str(manifest), winreg.REG_SZ))
                with self.assertRaises(ValueError):
                    register_manifest("edge", manifest.with_name("another-host.json"))
            finally:
                for path in (key_path, registry):
                    try:
                        winreg.DeleteKey(winreg.HKEY_CURRENT_USER, path)
                    except FileNotFoundError:
                        pass

    @unittest.skipUnless(os.name == "nt", "Windows required for CMD and the native host")
    def test_windows_launcher_forwards_both_directions(self):
        snapshots = Queue()

        class State:
            def record_snapshot(self, source, items):
                snapshots.put((source, items))

        router = BrowserRouter(State())
        with tempfile.TemporaryDirectory(dir=windows_app_data()) as workspace:
            directory = Path(workspace)
            script = launcher("edge", directory, ROOT)
            with BrowserIpcServer(directory, router) as server:
                threading.Thread(target=server.serve_forever, daemon=True).start()
                host = subprocess.Popen([os.environ["ComSpec"], "/d", "/c", str(script)],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.PIPE, env={**os.environ, "CENTRAL_STATE_DIR": workspace})
                try:
                    write_frame(host.stdin, {"type": "snapshot", "source": "teams", "state": "ready", "items": []})
                    self.assertEqual(snapshots.get(timeout=5), ("teams", []))
                    with ThreadPoolExecutor() as pool:
                        operation = pool.submit(router.history, "teams:example", None)
                        pending_read = pool.submit(read_frame, host.stdout)
                        try:
                            request = pending_read.result(timeout=5)
                            self.assertEqual(request["action"], "history")
                            write_frame(host.stdin, {"type": "result", "requestId": request["requestId"], "ok": True,
                                                     "result": {"messages": [], "before": None}})
                            self.assertEqual(operation.result(timeout=5), {"messages": [], "before": None})
                        except BaseException:
                            host.terminate()
                            raise
                    host.stdin.close()
                    self.assertEqual(host.wait(timeout=5), 0)
                finally:
                    if host.poll() is None:
                        host.kill()
                        host.wait(timeout=5)
                    for stream in (host.stdin, host.stdout, host.stderr):
                        stream.close()
                    server.shutdown()
