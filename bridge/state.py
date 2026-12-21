import hashlib
import hmac
import json
import secrets
import sqlite3
import threading
import time

RETENTION_MS = 24 * 60 * 60 * 1000
PAIR_TTL_SECONDS = 10 * 60
MAX_PAIR_ATTEMPTS = 8

SCHEMA = """
CREATE TABLE IF NOT EXISTS devices (digest TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS items (
    id TEXT PRIMARY KEY, source TEXT NOT NULL, title TEXT NOT NULL, preview TEXT NOT NULL,
    timestamp INTEGER NOT NULL, event_key TEXT NOT NULL, seen INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS events (
    seq INTEGER PRIMARY KEY AUTOINCREMENT, source TEXT NOT NULL, seen INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS replies (
    id TEXT PRIMARY KEY, item_id TEXT NOT NULL, digest TEXT NOT NULL,
    state TEXT NOT NULL, error TEXT, created INTEGER NOT NULL
);
"""


def now_ms():
    return time.time_ns() // 1_000_000


def digest(value):
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


class State:
    def __init__(self, path):
        self.lock = threading.RLock()
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        with self.db:
            self.db.executescript(SCHEMA)
            self.db.execute(
                "UPDATE replies SET state='uncertain', error=? WHERE state='pending'",
                ("O serviço reiniciou antes de confirmar o envio.",),
            )
        self.code = None
        self.code_expires = 0
        self.attempts = 0

    def issue_pairing_code(self):
        with self.lock:
            self.code = f"{secrets.randbelow(100_000_000):08d}"
            self.code_expires = time.monotonic() + PAIR_TTL_SECONDS
            self.attempts = 0
            return self.code

    def pair(self, candidate):
        with self.lock, self.db:
            if not self.code or time.monotonic() >= self.code_expires:
                return None
            self.attempts += 1
            if not hmac.compare_digest(self.code, candidate):
                if self.attempts >= MAX_PAIR_ATTEMPTS:
                    self.code = None
                return None
            token = secrets.token_urlsafe(32)
            self.db.execute("INSERT INTO devices VALUES (?)", (digest(token),))
            self.code = None
            return token

    def is_device(self, token):
        if not token or len(token) > 128 or not token.isascii():
            return False
        with self.lock:
            return self.db.execute("SELECT 1 FROM devices WHERE digest=?", (digest(token),)).fetchone() is not None

    def revoke_devices(self):
        with self.lock, self.db:
            result = self.db.execute("DELETE FROM devices")
            return result.rowcount

    def record_snapshot(self, source, items):
        now = now_ms()
        with self.lock, self.db:
            baseline = self.db.execute("SELECT 1 FROM settings WHERE key=?", (source,)).fetchone() is None
            for item in items:
                previous = self.db.execute(
                    "SELECT event_key, timestamp FROM items WHERE id=?", (item["id"],),
                ).fetchone()
                event_key = item["eventKey"]
                if event_key is None:
                    event_key = digest(json.dumps([item["preview"], item["timestamp"]]))

                item_time = item["timestamp"]
                recent = item_time == 0 or item_time >= now - RETENTION_MS
                # A partial browser snapshot can reveal an older revision again.
                if previous and 0 < item_time < previous["timestamp"]:
                    continue
                changed = previous is None or previous["event_key"] != event_key
                if not baseline and recent and changed:
                    self.db.execute("INSERT INTO events(source, seen) VALUES (?, ?)", (source, now))
                self.db.execute(
                    """INSERT INTO items VALUES (?, ?, ?, ?, ?, ?, ?)
                       ON CONFLICT(id) DO UPDATE SET title=excluded.title, preview=excluded.preview,
                         timestamp=excluded.timestamp, event_key=excluded.event_key, seen=excluded.seen""",
                    (item["id"], source, item["title"], item["preview"], item_time, event_key, now),
                )
            # An empty filtered tab is still a valid initial snapshot.
            self.db.execute("INSERT OR IGNORE INTO settings VALUES (?, '1')", (source,))
            self._prune(now)

    def _prune(self, now):
        cutoff = now - RETENTION_MS
        self.db.execute("DELETE FROM events WHERE seen < ?", (cutoff,))
        self.db.execute("DELETE FROM items WHERE seen < ? OR (timestamp > 0 AND timestamp < ?)", (cutoff, cutoff))
        self.db.execute("DELETE FROM replies WHERE created < ? AND state != 'pending'", (now - 7 * RETENTION_MS,))

    def inbox(self, after):
        with self.lock, self.db:
            self._prune(now_ms())
            last = self.db.execute("SELECT seq FROM sqlite_sequence WHERE name='events'").fetchone()
            # Reserve zero as the initial app sync, even before there are events.
            cursor = 1 + (last["seq"] if last else 0)
            counts = {"teams": 0, "outlook": 0}
            if 0 < after < cursor:
                for row in self.db.execute(
                    "SELECT source, COUNT(*) AS count FROM events WHERE seq > ? GROUP BY source",
                    (after - 1,),
                ):
                    counts[row["source"]] = row["count"]
            items = self.db.execute(
                "SELECT id, source, title, preview, timestamp FROM items "
                "ORDER BY CASE WHEN timestamp > 0 THEN timestamp ELSE seen END DESC, id LIMIT 150",
            ).fetchall()
            return {"cursor": cursor, "items": [dict(row) for row in items], "updates": counts}

    def has_item(self, item_id):
        with self.lock:
            return self.db.execute("SELECT 1 FROM items WHERE id=?", (item_id,)).fetchone() is not None

    def claim_reply(self, request_id, item_id, text):
        with self.lock, self.db:
            fingerprint = digest(text)
            row = self.db.execute("SELECT * FROM replies WHERE id=?", (request_id,)).fetchone()
            if row:
                if row["item_id"] != item_id or row["digest"] != fingerprint:
                    return "conflict", None
                return "existing", self._reply_view(row)
            self.db.execute(
                "INSERT INTO replies VALUES (?, ?, ?, 'pending', NULL, ?)",
                (request_id, item_id, fingerprint, now_ms()),
            )
            return "claimed", {"state": "pending"}

    def finish_reply(self, request_id, state, error=None):
        with self.lock, self.db:
            self.db.execute(
                "UPDATE replies SET state=?, error=? WHERE id=? AND state='pending'",
                (state, error, request_id),
            )

    def reply(self, request_id):
        with self.lock:
            row = self.db.execute("SELECT * FROM replies WHERE id=?", (request_id,)).fetchone()
            return self._reply_view(row) if row else None

    @staticmethod
    def _reply_view(row):
        value = {"state": row["state"]}
        if row["error"]:
            value["error"] = row["error"]
        return value
