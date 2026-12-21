import itertools
import socketserver
import threading

from .protocol import (
    SOURCE_STATES, InvalidMessage, field, history_result, item_source, read_frame, snapshot_items, write_frame,
)


class BrowserError(RuntimeError):
    def __init__(self, message, *, delivered=False):
        super().__init__(message)
        self.delivered = delivered


class Pending:
    def __init__(self):
        self.done = threading.Event()
        self.value = None


class BrowserPeer:
    def __init__(self, output):
        self.output = output
        self.write_lock = threading.Lock()
        self.lock = threading.Lock()
        self.closed = False
        self.pending = {}

    def call(self, request, timeout):
        request_id = request["requestId"]
        pending = Pending()
        with self.lock:
            if self.closed:
                raise BrowserError("A extensão está desconectada.")
            self.pending[request_id] = pending
        try:
            with self.write_lock:
                write_frame(self.output, request)
            if not pending.done.wait(timeout) or pending.value is None:
                raise BrowserError("O navegador não confirmou a operação.", delivered=True)
            return pending.value
        except OSError as exc:
            raise BrowserError("A conexão com a extensão foi interrompida.", delivered=True) from exc
        finally:
            with self.lock:
                self.pending.pop(request_id, None)

    def complete(self, response):
        request_id = response.get("requestId")
        if not isinstance(request_id, str):
            raise InvalidMessage("Invalid request ID")
        with self.lock:
            pending = self.pending.get(request_id)
            if pending is not None and not pending.done.is_set():
                pending.value = response
                pending.done.set()

    def close(self):
        with self.lock:
            self.closed = True
            for pending in self.pending.values():
                pending.done.set()


class BrowserRouter:
    def __init__(self, state):
        self.state = state
        self.lock = threading.Lock()
        self.sources = {}
        self.activity = {source: threading.Lock() for source in ("teams", "outlook")}
        self.ids = itertools.count(1)

    def receive(self, peer, message):
        kind = message.get("type")
        if kind == "result":
            peer.complete(message)
        elif kind == "snapshot":
            source = message.get("source")
            status = message.get("state")
            if not isinstance(source, str) or source not in self.activity or status not in SOURCE_STATES:
                raise InvalidMessage("Invalid browser source")
            items = snapshot_items(source, message.get("items", []))
            with self.lock:
                self.sources[source] = (peer, status)
                if status == "ready":
                    self.state.record_snapshot(source, items)
        elif kind != "hello":
            raise InvalidMessage("Unknown browser message")

    def disconnect(self, peer):
        peer.close()
        with self.lock:
            for source in list(self.sources):
                if self.sources[source][0] is peer:
                    del self.sources[source]

    def statuses(self):
        with self.lock:
            return {source: self.sources.get(source, (None, "unavailable"))[1] for source in self.activity}

    def can_use(self, source):
        return self.statuses()[source] == "ready"

    def command(self, action, item_id, **extra):
        source = item_source(item_id)
        activity = self.activity[source]
        if not activity.acquire(blocking=False):
            raise BrowserError("O navegador já está atendendo a outra ação nesta origem.")
        try:
            with self.lock:
                peer, status = self.sources.get(source, (None, "unavailable"))
                request_id = f"bridge-{next(self.ids)}"
            if status == "signed_out":
                raise BrowserError("Entre novamente na conta pelo navegador do Fedora.")
            if not peer or status != "ready":
                raise BrowserError("A extensão ou a aba selecionada está indisponível.")
            return peer.call(
                {"type": "command", "requestId": request_id, "action": action, "id": item_id, **extra}, 25,
            )
        finally:
            activity.release()

    def history(self, item_id, before):
        extras = {"before": before} if before is not None else {}
        response = self.command("history", item_id, **extras)
        if response.get("ok") is True:
            return history_result(response.get("result"))
        raise BrowserError("O navegador não conseguiu abrir este item.")

    def send_reply(self, request_id, item_id, text):
        try:
            response = self.command("reply", item_id, text=text)
            result = response.get("result")
            if response.get("ok") is True and isinstance(result, dict):
                state = result.get("state")
                if state == "sent":
                    self.state.finish_reply(request_id, state)
                    return
                if state == "failed":
                    error = field(result.get("error"), "error", 500, optional=True)
                    self.state.finish_reply(request_id, state, error or "O navegador recusou o envio.")
                    return
            # A malformed or negative response cannot establish whether Send was pressed.
            self.state.finish_reply(request_id, "uncertain", "O Teams não confirmou o envio. Confira o chat.")
        except BrowserError as exc:
            self.state.finish_reply(request_id, "uncertain" if exc.delivered else "failed", str(exc))
        except (InvalidMessage, OSError):
            self.state.finish_reply(request_id, "uncertain", "O Teams não confirmou o envio. Confira o chat.")


class BrowserHandler(socketserver.StreamRequestHandler):
    def handle(self):
        router = self.server.router
        peer = BrowserPeer(self.wfile)
        try:
            while (message := read_frame(self.rfile)) is not None:
                router.receive(peer, message)
        except (InvalidMessage, OSError):
            pass
        finally:
            router.disconnect(peer)


class BrowserServer(socketserver.ThreadingUnixStreamServer):
    daemon_threads = True

    def __init__(self, path, router):
        self.router = router
        super().__init__(str(path), BrowserHandler)
