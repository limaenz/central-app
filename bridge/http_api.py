import hashlib
import json
import socket
import threading
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

from .browser import BrowserError
from .protocol import SOURCES, InvalidMessage, enum, field, item_source

MAX_HTTP_BODY = 40 * 1024


class ApiError(Exception):
    def __init__(self, status, code, message):
        super().__init__(message)
        self.status = status
        self.code = code


class ApiHandler(BaseHTTPRequestHandler):
    server_version = "CentralTrabalho"
    sys_version = ""

    def setup(self):
        self.request.settimeout(35)
        super().setup()

    def log_message(self, _format, *_args):
        # Avoid logging identifiers, tokens, and work activity.
        pass

    def respond(self, status, value):
        payload = json.dumps(value, ensure_ascii=True, separators=(",", ":")).encode()
        # Conditional requests are checked only after authentication. Cover the
        # entire inbox, including metadata-only edits and source state changes.
        tag = None
        if status == 200 and self.command == "GET" and urlsplit(self.path).path == "/v1/inbox":
            tag = '"' + hashlib.sha256(payload).hexdigest() + '"'
            if self.headers.get("If-None-Match") == tag:
                self.send_response(304)
                self.send_header("ETag", tag)
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                return
        self.send_response(status)
        if tag:
            self.send_header("ETag", tag)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def body(self):
        length = self.headers.get("Content-Length", "")
        if not length.isascii() or not length.isdecimal() or len(length) > 6:
            raise ApiError(400, "invalid_length", "Corpo da requisição inválido.")
        size = int(length)
        if size > MAX_HTTP_BODY:
            raise ApiError(413, "too_large", "Requisição grande demais.")
        if self.headers.get_content_type() != "application/json":
            raise ApiError(415, "invalid_content_type", "Envie um objeto JSON.")
        try:
            value = json.loads(self.rfile.read(size))
        except (ValueError, UnicodeError) as exc:
            raise InvalidMessage("JSON inválido.") from exc
        if not isinstance(value, dict):
            raise InvalidMessage("JSON inválido.")
        return value

    def authenticate(self):
        kind, _, token = self.headers.get("Authorization", "").partition(" ")
        if kind != "Bearer" or not self.server.state.is_device(token):
            raise ApiError(401, "unauthorized", "Pareie o aplicativo com este computador.")

    def dispatch(self, method):
        url = urlsplit(self.path)
        path = url.path
        state = self.server.state
        router = self.server.router
        if method == "GET" and path == "/v1/health":
            return 200, {"ok": True}
        if method == "POST" and path == "/v1/pair":
            code = self.body().get("code")
            if not isinstance(code, str) or len(code) != 8 or not code.isascii() or not code.isdecimal():
                raise ApiError(400, "invalid_code", "Informe os oito dígitos do código.")
            token = state.pair(code)
            if not token:
                raise ApiError(401, "invalid_code", "Código inválido, usado ou expirado.")
            return 200, {"token": token}

        self.authenticate()
        if method == "GET" and path == "/v1/changes":
            query = parse_qs(url.query)
            revision = query.get("revision", [""])[0]
            seconds = query.get("seconds", [""])[0]
            if len(revision) != 32 or any(c not in "0123456789abcdef" for c in revision) or seconds not in ("8", "20"):
                raise InvalidMessage("Espera inválida.")
            changed = router.wait_for_change(revision, int(seconds))
            self.authenticate()
            return 200, {"changed": changed}
        if method == "GET" and path == "/v1/inbox":
            after = parse_qs(url.query).get("after", ["0"])[0]
            if len(after) > 18 or not after.isascii() or not after.isdecimal():
                raise InvalidMessage("Cursor inválido.")
            return 200, router.inbox(int(after))
        if method == "POST" and path == "/v1/items":
            return 200, state.query_items(self.body())
        if method == "POST" and path == "/v1/refresh":
            data = self.body()
            source = data.get("source")
            sources = (enum(source, "source", SOURCES),) if source is not None else SOURCES
            bindings = data.get("bindings", {})
            if not isinstance(bindings, dict) or set(bindings).difference(SOURCES):
                raise InvalidMessage("Vínculos inválidos.")
            requested = {
                origin: field(bindings.get(origin), "binding", 200, optional=True)
                for origin in sources
            }
            automatic = data.get("automatic", False)
            if type(automatic) is not bool:
                raise InvalidMessage("Modo de atualização inválido.")
            return 200, {"sources": router.refresh(requested, automatic)}
        if method == "POST" and path == "/v1/search":
            data = self.body()
            source = enum(data.get("source"), "source", SOURCES)
            binding = self.binding(data, source)
            query = field(data.get("query"), "query", 300).strip()
            if not query or len(query.encode("utf-16-le")) > 600 or any(ord(char) < 32 for char in query):
                raise InvalidMessage("Digite um termo de busca.")
            return 200, router.search(source, query, binding)
        if method == "POST" and path == "/v1/image":
            data = self.body()
            item_id = data.get("id")
            if item_source(item_id) != "teams":
                raise InvalidMessage("Imagem inválida.")
            binding = self.binding(data, "teams")
            message_id = field(data.get("messageId"), "messageId", 240)
            index, edge = data.get("index"), data.get("edge")
            if (not binding or not message_id or type(index) is not int or not 0 <= index < 4
                    or type(edge) is not int or not 1 <= edge <= 2048):
                raise InvalidMessage("Imagem inválida.")
            if not state.has_item(item_id):
                raise ApiError(404, "item_unknown", "Este item não está na central.")
            return 200, router.image(item_id, binding, message_id, index, edge)
        if method == "POST" and path == "/v1/history":
            data = self.body()
            item_id = data.get("id")
            binding = self.binding(data, item_source(item_id))
            before = field(data.get("before"), "before", 3000, optional=True)
            if not state.has_item(item_id):
                raise ApiError(404, "item_unknown", "Este item não está na central.")
            probe = field(data.get("probe"), "probe", 240, optional=True)
            if probe is not None and (before is not None or not binding or item_source(item_id) != "teams"):
                raise InvalidMessage("Consulta de conversa inválida.")
            return 200, router.history(item_id, before, binding, probe)
        if method == "POST" and path == "/v1/replies":
            return self.reply(self.body())
        if method == "GET" and path.startswith("/v1/replies/"):
            item = state.reply(reply_id(path.removeprefix("/v1/replies/")))
            if item is not None:
                return 200, item
            raise ApiError(404, "reply_unknown", "Envio não encontrado.")
        raise ApiError(404, "not_found", "Recurso não encontrado.")

    def binding(self, data, source):
        supplied = field(data.get("binding"), "binding", 200, optional=True)
        expected, _ = self.server.state.source_identity(source)
        if supplied != expected:
            raise ApiError(409, "binding_changed", "A aba vinculada mudou. Atualize este item na Central.")
        return supplied

    def reply(self, data):
        state = self.server.state
        router = self.server.router
        item_id = data.get("id")
        if item_source(item_id) != "teams":
            raise ApiError(403, "read_only", "O Outlook está em modo de leitura.")
        binding = self.binding(data, "teams")
        request_id = reply_id(data.get("requestId"))
        text = field(data.get("text"), "text", 4000)
        if not text.strip():
            raise InvalidMessage("Digite uma mensagem.")
        if state.reply(request_id) is None and not state.has_item(item_id):
            raise ApiError(404, "item_unknown", "Este chat não está na central.")
        status, value = state.claim_reply(request_id, item_id, text, binding)
        if status == "binding_changed":
            raise ApiError(409, status, "A aba vinculada mudou. Atualize este item na Central.")
        if status == "conflict":
            raise ApiError(409, "reply_conflict", "Já existe outra operação com este identificador.")
        if status == "claimed":
            threading.Thread(target=router.send_reply, args=(request_id, item_id, text, binding), daemon=True).start()
        return 200, value

    def handle_api(self, method):
        try:
            try:
                code, value = self.dispatch(method)
            except ApiError as exc:
                code, value = exc.status, {"error": str(exc), "code": exc.code}
            except (InvalidMessage, ValueError):
                code, value = 400, {"error": "Dados da requisição inválidos.", "code": "invalid_input"}
            except BrowserError as exc:
                code, value = 503, {"error": str(exc), "code": "browser_unavailable"}
            self.respond(code, value)
        except (BrokenPipeError, ConnectionResetError, socket.timeout):
            pass

    def do_GET(self):
        self.handle_api("GET")

    def do_POST(self):
        self.handle_api("POST")


def reply_id(value):
    if not isinstance(value, str) or len(value) != 36:
        raise InvalidMessage("Identificador de envio inválido.")
    return str(uuid.UUID(value))


class ApiServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, state, router):
        self.state = state
        self.router = router
        super().__init__(address, ApiHandler)
