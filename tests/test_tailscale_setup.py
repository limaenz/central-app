import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

from bridge.state import MAX_PAIR_ATTEMPTS, State
from bridge.tailscale_setup import prepare_tailscale, running_pairing_code, serve_matches

HOST = "desktop.exemplo.ts.net"
TARGET = "http://127.0.0.1:8787"


def serve_config(port, target):
    return {
        "TCP": {str(port): {"HTTPS": True}},
        "Web": {f"{HOST}:{port}": {"Handlers": {"/": {"Proxy": target}}}},
    }


class ServeSetupTest(unittest.TestCase):
    def test_reuses_private_proxy_and_confirms_https(self):
        status = {"BackendState": "Running", "Self": {"DNSName": f"{HOST}."}}
        with (
            patch("bridge.tailscale_setup.tailscale_binary", return_value="tailscale"),
            patch("bridge.tailscale_setup.tailscale_json", side_effect=[status, serve_config(443, TARGET)]),
            patch("bridge.tailscale_setup.bridge_healthy", return_value=True) as healthy,
            patch("bridge.tailscale_setup.subprocess.run") as run,
        ):
            self.assertEqual(prepare_tailscale(8787, 443), f"https://{HOST}")
            run.assert_not_called()
            self.assertEqual([call.args[0] for call in healthy.call_args_list], [TARGET, f"https://{HOST}"])

    def test_installs_only_on_free_port_and_verifies_config(self):
        status = {"BackendState": "Running", "Self": {"DNSName": f"{HOST}."}}
        with (
            patch("bridge.tailscale_setup.tailscale_binary", return_value="tailscale"),
            patch("bridge.tailscale_setup.tailscale_json", side_effect=[status, {}, serve_config(8443, TARGET)]),
            patch("bridge.tailscale_setup.bridge_healthy", return_value=True),
            patch("bridge.tailscale_setup.subprocess.run") as run,
        ):
            self.assertEqual(prepare_tailscale(8787, 8443), f"https://{HOST}:8443")
            run.assert_called_once_with(["tailscale", "serve", "--bg", "--https=8443", TARGET], check=True)

    def test_refuses_to_reuse_other_service_or_funnel(self):
        with self.assertRaisesRegex(ValueError, "já está configurada"):
            serve_matches(serve_config(443, "http://127.0.0.1:3000"), HOST, 443, TARGET)
        config = serve_config(443, TARGET)
        config["AllowFunnel"] = {f"{HOST}:443": True}
        with self.assertRaisesRegex(ValueError, "Funnel"):
            serve_matches(config, HOST, 443, TARGET)
        self.assertFalse(serve_matches(config, HOST, 8443, TARGET))


class LivePairingCodeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.path = self.directory / "central.sqlite3"
        self.state = State(self.path)
        self.addCleanup(self.state.db.close)

    def test_refresh_from_another_connection_preserves_pending_replies(self):
        self.state.claim_reply("request", "teams:chat-ficticio", "mensagem")
        with patch("bridge.state.secrets.randbelow", side_effect=[123, 456]):
            first = self.state.issue_pairing_code()
            second = running_pairing_code(self.directory)
        self.assertIsNone(self.state.pair(first))
        token = self.state.pair(second)
        self.assertTrue(self.state.is_device(token))
        self.assertIsNone(self.state.pair(second))
        self.assertEqual(self.state.reply("request")["state"], "pending")

    def test_expiry_and_attempts_are_enforced_by_the_service(self):
        issued = running_pairing_code(self.directory)
        wrong = "10000000" if issued == "00000000" else "00000000"
        for _ in range(MAX_PAIR_ATTEMPTS):
            self.assertIsNone(self.state.pair(wrong))
        self.assertIsNone(self.state.pair(issued))
        issued = running_pairing_code(self.directory)
        with closing(sqlite3.connect(self.path)) as connection, connection:
            connection.execute("UPDATE pairing SET expires = 0")
        self.assertIsNone(self.state.pair(issued))
