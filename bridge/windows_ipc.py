"""Authenticated loopback transport for the Windows native messaging host."""

import hmac
import json
import secrets
import socket
import socketserver

from .browser import BrowserHandler
from .protocol import InvalidMessage, read_exact


ENDPOINT_FILE = "browser-ipc.json"
NONCE_SIZE = 32
AUTH_TIMEOUT = 3


def proof(key, role, client, server):
    return hmac.digest(key, b"central-ipc-v1:" + role + client + server, "sha256")


def expect(stream, size):
    value = read_exact(stream, size)
    if value is None:
        raise OSError("The bridge closed local authentication.")
    return value


def connect(directory):
    try:
        endpoint = json.loads((directory / ENDPOINT_FILE).read_text(encoding="utf-8"))
        port = endpoint["port"]
        key = bytes.fromhex(endpoint["key"])
        if type(port) is not int or not 1 <= port <= 65535 or len(key) != 32:
            raise ValueError("Invalid IPC endpoint")
    except (KeyError, TypeError, ValueError) as exc:
        raise OSError("Invalid local bridge registration.") from exc

    connection = socket.create_connection(("127.0.0.1", port), timeout=AUTH_TIMEOUT)
    try:
        client = secrets.token_bytes(NONCE_SIZE)
        connection.sendall(client)
        with connection.makefile("rb", buffering=0) as stream:
            server = expect(stream, NONCE_SIZE)
            server_proof = expect(stream, 32)
        if not hmac.compare_digest(server_proof, proof(key, b"server", client, server)):
            raise OSError("Could not authenticate the local bridge.")
        connection.sendall(proof(key, b"client", client, server))
        connection.settimeout(None)
        return connection
    except InvalidMessage as exc:
        connection.close()
        raise OSError("Invalid response from the local bridge.") from exc
    except OSError:
        connection.close()
        raise


class BrowserIpcHandler(BrowserHandler):
    def handle(self):
        self.request.settimeout(AUTH_TIMEOUT)
        try:
            client = expect(self.rfile, NONCE_SIZE)
            server = secrets.token_bytes(NONCE_SIZE)
            key = self.server.key
            self.wfile.write(server + proof(key, b"server", client, server))
            client_proof = expect(self.rfile, 32)
            if not hmac.compare_digest(client_proof, proof(key, b"client", client, server)):
                return
        except (OSError, InvalidMessage):
            return
        self.request.settimeout(None)
        super().handle()


class BrowserIpcServer(socketserver.ThreadingTCPServer):
    daemon_threads = True

    def __init__(self, directory, router):
        self.router = router
        self.path = directory / ENDPOINT_FILE
        self.key = secrets.token_bytes(32)
        super().__init__(("127.0.0.1", 0), BrowserIpcHandler)
        temporary = self.path.with_suffix(".tmp")
        try:
            temporary.write_text(json.dumps({"port": self.server_address[1], "key": self.key.hex()}), encoding="utf-8")
            temporary.replace(self.path)
        except OSError:
            self.server_close()
            temporary.unlink(missing_ok=True)
            raise

    def server_bind(self):
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()

    def server_close(self):
        try:
            self.path.unlink(missing_ok=True)
        finally:
            super().server_close()
