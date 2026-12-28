import itertools
import socketserver
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass

from .protocol import (
    SOURCE_STATES, InvalidMessage, field, history_result, item_source, jpeg_field, native_search_result, read_frame,
    snapshot_context, snapshot_items, write_frame,
)
from .state import now_ms


STALE_AFTER_SECONDS = 100
REFRESH_TIMEOUT_SECONDS = 12


class BrowserError(RuntimeError):
    def __init__(self, message, *, delivered=False):
        super().__init__(message)
        self.delivered = delivered


@dataclass(frozen=True)
class BrowserSource:
    peer: object
    state: str
    last_snapshot: int | None = None
    binding: str | None = None
    context: str | None = None
    mode: str | None = None
    search: bool = False
    reported: float = 0

    @property
    def status(self):
        if self.state == "ready" and self.mode is not None and time.monotonic() - self.reported > STALE_AFTER_SECONDS:
            return "stale"
        return self.state

    def can_search(self, status):
        return bool(self.peer and self.search and status in ("ready", "frozen"))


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
                raise BrowserError("The extension is disconnected.")
            self.pending[request_id] = pending
        try:
            with self.write_lock:
                write_frame(self.output, request)
            if not pending.done.wait(timeout) or pending.value is None:
                raise BrowserError("The browser did not confirm the operation.", delivered=True)
            return pending.value
        except OSError as exc:
            raise BrowserError("The extension connection was interrupted.", delivered=True) from exc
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
        self.changed = threading.Condition(self.lock)
        self.revision = uuid.uuid4().hex
        self.sources = {}
        self.activity = {source: threading.Lock() for source in ("teams", "outlook")}
        self.retired_peers = {source: set() for source in self.activity}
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
            mode, context, binding, search, covered = snapshot_context(message)
            with self.lock:
                previous = self.sources.get(source)
                if peer in self.retired_peers[source]:
                    return
                if previous and previous.peer and previous.peer is not peer and previous.status == "ready":
                    return
                last_snapshot = previous.last_snapshot if previous else None
                previous_binding = previous.binding if previous else None
                if previous is None and (mode is not None or binding is not None):
                    previous_binding, last_snapshot = self.state.source_identity(source)
                if mode is None and binding is None:
                    if previous and previous.binding:
                        return
                    if status == "ready":
                        accepted = self.state.record_snapshot(source, items)
                        if accepted is False:
                            return
                        last_snapshot = accepted or now_ms()
                elif status == "ready":
                    continuous = bool(
                        previous and previous.peer is peer and previous.status == "ready"
                        and previous.mode in ("baseline", "monitor") and previous.binding == binding
                        and context and previous.context == context
                    )
                    last_snapshot = self.state.record_snapshot(
                        source, items, mode=mode, context=context, binding=binding, arrival_allowed=continuous,
                        covered=covered,
                    )
                    if last_snapshot is False:
                        return
                else:
                    if not self.state.report_source(source, status, binding):
                        return
                    if status == "signed_out" or binding != previous_binding:
                        last_snapshot = None
                if previous and previous.peer and previous.peer is not peer:
                    self.retired_peers[source].add(previous.peer)
                search_allowed = status == "ready" and search is True
                if status == "frozen" and binding and last_snapshot and search is not False:
                    if previous and previous.peer is peer:
                        search_allowed = (
                            previous.binding == binding and previous.state in ("ready", "frozen") and previous.search
                        )
                    elif search is True and (previous is None or previous.peer is None):
                        stored_binding, stored_snapshot = self.state.source_identity(source)
                        search_allowed = stored_binding == binding and bool(stored_snapshot)
                self.sources[source] = BrowserSource(
                    peer, status, last_snapshot, binding, context, mode, search_allowed, time.monotonic(),
                )
                self._notify_change()
        elif kind != "hello":
            raise InvalidMessage("Unknown browser message")

    def disconnect(self, peer):
        peer.close()
        with self.lock:
            for retired in self.retired_peers.values():
                retired.discard(peer)
            for source in list(self.sources):
                endpoint = self.sources[source]
                if endpoint.peer is peer:
                    self.sources[source] = BrowserSource(None, "unavailable", endpoint.last_snapshot, endpoint.binding)
                    self._notify_change()

    def _notify_change(self):
        # Unlike the notification cursor this covers edits, reads and disconnects.
        self.revision = uuid.uuid4().hex
        self.changed.notify_all()

    def wait_for_change(self, revision, timeout):
        with self.changed:
            return self.changed.wait_for(lambda: self.revision != revision, timeout)

    def statuses(self):
        with self.lock:
            return {source: self.sources.get(source, BrowserSource(None, "unavailable")).status
                    for source in self.activity}

    def inbox(self, after):
        with self.lock:
            result = self.state.inbox(after)
            result["revision"] = self.revision
            details = self._details()
        result["sources"] = {source: view["state"] for source, view in details.items()}
        result["sourceDetails"] = details
        result["capabilities"] = ["items", "search", "refresh"]
        return result

    def _details(self):
        results = {}
        for source in self.activity:
            endpoint = self.sources.get(source)
            if endpoint is None:
                binding, observed = self.state.source_identity(source)
                endpoint = BrowserSource(None, "unavailable", observed, binding)
            status = endpoint.status
            results[source] = {
                "state": status,
                "lastSnapshot": endpoint.last_snapshot,
                "search": endpoint.can_search(status),
            }
            if endpoint.binding:
                results[source]["binding"] = endpoint.binding
        return results

    def can_use(self, source):
        return self.statuses()[source] == "ready"

    def command(self, source, action, *, binding=None, **extra):
        activity = self.activity[source]
        # Leaving a chat cancels the phone request, but the tab can still be
        # finishing that read. Give the next read a short, bounded turn.
        wait = 2 if source == "teams" and action == "history" else 0
        if not activity.acquire(timeout=wait):
            raise BrowserError("The browser is already handling another action for this source.")
        try:
            with self.lock:
                endpoint = self.sources.get(source, BrowserSource(None, "unavailable"))
                status = endpoint.status
                request_id = f"bridge-{next(self.ids)}"
            if status == "signed_out":
                raise BrowserError("Sign in again in the desktop browser.")
            if action == "search":
                if not endpoint.can_search(status):
                    raise BrowserError("Search is unavailable for this source.")
            elif action == "refresh" or action == "history" and binding and extra.get("probe") is None:
                # Opening an item may wake its page. Periodic checks need a live one.
                if not endpoint.peer or not binding or status not in ("ready", "frozen", "stale", "unavailable", "discarded"):
                    raise BrowserError("The linked tab is unavailable.")
            elif not endpoint.peer or status != "ready":
                raise BrowserError("The extension or the selected tab is unavailable.")
            if endpoint.binding != binding:
                raise BrowserError("The linked tab changed. Refresh this item in Central.")
            request = {"type": "command", "requestId": request_id, "action": action, **extra}
            if action in ("search", "refresh"):
                request["source"] = source
            if endpoint.binding:
                request["binding"] = endpoint.binding
            timeout = REFRESH_TIMEOUT_SECONDS if action == "refresh" else 25
            response = endpoint.peer.call(request, timeout)
            with self.lock:
                latest = self.sources.get(source)
                if not latest or latest.peer is not endpoint.peer or latest.binding != endpoint.binding:
                    raise BrowserError("The binding changed during the operation.", delivered=True)
                if action == "refresh" and (
                    latest.status != "ready" or latest.reported <= endpoint.reported
                ):
                    raise BrowserError("The tab did not confirm new data.", delivered=True)
            return response
        finally:
            activity.release()

    def history(self, item_id, before, binding=None, probe=None):
        extras = {"before": before} if before is not None else {}
        if probe is not None:
            extras["probe"] = probe
        response = self.command(item_source(item_id), "history", binding=binding, id=item_id, **extras)
        if response.get("ok") is True:
            return history_result(response.get("result"))
        raise BrowserError("The browser could not open this item.")

    def image(self, item_id, binding, message_id, index, edge):
        response = self.command("teams", "image", binding=binding, id=item_id,
                                messageId=message_id, index=index, edge=edge)
        result = response.get("result")
        if response.get("ok") is True and isinstance(result, dict):
            return {"image": jpeg_field(result.get("image"), 480000)}
        raise BrowserError("The image is unavailable in this conversation.")

    def search(self, source, query, binding=None):
        response = self.command(source, "search", binding=binding, query=query)
        if response.get("ok") is True:
            return native_search_result(source, response.get("result"))
        raise BrowserError("The browser could not search this source.")

    def refresh(self, bindings, automatic=False):
        def refresh_source(source, binding):
            try:
                result = self.command(source, "refresh", binding=binding, automatic=automatic)
                return {"ok": result.get("ok") is True}
            except BrowserError:
                return {"ok": False}

        if len(bindings) == 1:
            source, binding = next(iter(bindings.items()))
            return {source: refresh_source(source, binding)}
        with ThreadPoolExecutor(max_workers=len(bindings)) as pool:
            requests = {source: pool.submit(refresh_source, source, binding) for source, binding in bindings.items()}
            return {source: request.result() for source, request in requests.items()}

    def send_reply(self, request_id, item_id, text, binding=None):
        try:
            response = self.command(item_source(item_id), "reply", binding=binding, id=item_id, text=text)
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
            self.state.finish_reply(request_id, "uncertain", "Teams did not confirm delivery. Check the conversation.")
        except BrowserError as exc:
            self.state.finish_reply(request_id, "uncertain" if exc.delivered else "failed", str(exc))
        except (InvalidMessage, OSError):
            self.state.finish_reply(request_id, "uncertain", "Teams did not confirm delivery. Check the conversation.")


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


if hasattr(socketserver, "ThreadingUnixStreamServer"):
    class BrowserServer(socketserver.ThreadingUnixStreamServer):
        daemon_threads = True

        def __init__(self, path, router):
            self.router = router
            super().__init__(str(path), BrowserHandler)
