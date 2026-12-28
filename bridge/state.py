import hashlib
import hmac
import json
import secrets
import sqlite3
import threading
import time

from .inbox_items import ItemQuery, sort_key, view

RETENTION_MS = 24 * 60 * 60 * 1000
REVISION_RETENTION_MS = 30 * RETENTION_MS
PAIR_TTL_SECONDS = 10 * 60
MAX_PAIR_ATTEMPTS = 8

SCHEMA = """
CREATE TABLE IF NOT EXISTS devices (digest TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS pairing (
    slot INTEGER PRIMARY KEY CHECK(slot = 1), digest TEXT NOT NULL,
    expires INTEGER NOT NULL, attempts INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS items (
    id TEXT PRIMARY KEY, source TEXT NOT NULL, title TEXT NOT NULL, preview TEXT NOT NULL,
    timestamp INTEGER NOT NULL, event_key TEXT NOT NULL, seen INTEGER NOT NULL,
    metadata TEXT NOT NULL DEFAULT '{}', context TEXT, observed INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS events (
    seq INTEGER PRIMARY KEY AUTOINCREMENT, source TEXT NOT NULL, seen INTEGER NOT NULL, item_id TEXT
);
CREATE TABLE IF NOT EXISTS observed_revisions (
    source TEXT NOT NULL, fingerprint TEXT NOT NULL, seen INTEGER NOT NULL,
    PRIMARY KEY(source, fingerprint)
);
CREATE TABLE IF NOT EXISTS replies (
    id TEXT PRIMARY KEY, item_id TEXT NOT NULL, digest TEXT NOT NULL,
    state TEXT NOT NULL, error TEXT, created INTEGER NOT NULL, binding TEXT
);
"""


def now_ms():
    return time.time_ns() // 1_000_000


def digest(value):
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def issue_pairing_code(db):
    code = f"{secrets.randbelow(100_000_000):08d}"
    with db:
        db.execute(
            "INSERT OR REPLACE INTO pairing VALUES (1, ?, ?, 0)",
            (digest(code), now_ms() + PAIR_TTL_SECONDS * 1000),
        )
    return code


def revoke_all(db):
    with db:
        db.execute("DELETE FROM pairing")
        return db.execute("DELETE FROM devices").rowcount


class State:
    def __init__(self, path):
        self.lock = threading.RLock()
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        with self.db:
            self.db.executescript(SCHEMA)
            self._migrate()
            self.db.execute(
                "UPDATE replies SET state='uncertain', error=? WHERE state='pending'",
                ("The service restarted before confirming delivery.",),
            )

    def _migrate(self):
        self.db.execute("BEGIN IMMEDIATE")
        for table, additions in {
            "items": {"metadata": "TEXT NOT NULL DEFAULT '{}'", "context": "TEXT",
                      "observed": "INTEGER NOT NULL DEFAULT 0"},
            "events": {"item_id": "TEXT"},
            "replies": {"binding": "TEXT"},
        }.items():
            columns = {column["name"] for column in self.db.execute(f"PRAGMA table_info({table})")}
            for name, definition in additions.items():
                if name not in columns:
                    self.db.execute(f"ALTER TABLE {table} ADD COLUMN {name} {definition}")
            if table == "items" and "observed" not in columns:
                self.db.execute("UPDATE items SET observed=seen")

    def issue_pairing_code(self):
        with self.lock:
            return issue_pairing_code(self.db)

    def pair(self, candidate):
        with self.lock, self.db:
            # The desktop setup command can replace the code from another process.
            self.db.execute("BEGIN IMMEDIATE")
            code = self.db.execute("SELECT digest, expires, attempts FROM pairing WHERE slot = 1").fetchone()
            if code is None:
                return None
            if code["expires"] <= now_ms():
                self.db.execute("DELETE FROM pairing WHERE slot = 1")
                return None
            if not hmac.compare_digest(code["digest"], digest(candidate)):
                if code["attempts"] + 1 >= MAX_PAIR_ATTEMPTS:
                    self.db.execute("DELETE FROM pairing WHERE slot = 1")
                else:
                    self.db.execute("UPDATE pairing SET attempts = attempts + 1 WHERE slot = 1")
                return None
            token = secrets.token_urlsafe(32)
            self.db.execute("INSERT INTO devices VALUES (?)", (digest(token),))
            self.db.execute("DELETE FROM pairing WHERE slot = 1")
            return token

    def is_device(self, token):
        if not token or len(token) > 128 or not token.isascii():
            return False
        with self.lock:
            return self.db.execute("SELECT 1 FROM devices WHERE digest=?", (digest(token),)).fetchone() is not None

    def revoke_devices(self):
        with self.lock:
            return revoke_all(self.db)

    def source_identity(self, source):
        with self.lock:
            observed = self._setting(f"snapshot:{source}")
            return self._setting(f"binding:{source}"), int(observed) if observed is not None else None

    def _setting(self, key):
        value = self.db.execute("SELECT value FROM settings WHERE key=?", (key,)).fetchone()
        return value["value"] if value else None

    def _save_setting(self, key, value):
        self.db.execute(
            "INSERT INTO settings VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
            (key, value),
        )

    def _clear_source(self, source):
        self.db.execute("DELETE FROM items WHERE source=?", (source,))
        self.db.execute("DELETE FROM events WHERE source=?", (source,))
        self.db.execute("DELETE FROM observed_revisions WHERE source=?", (source,))
        self.db.execute("DELETE FROM settings WHERE key IN (?, ?)", (source, f"snapshot:{source}"))

    def report_source(self, source, status, binding):
        with self.lock, self.db:
            if not binding and self._setting(f"binding:{source}"):
                return False
            self._apply_binding(source, binding)
            if status == "signed_out":
                self._clear_source(source)
            return True

    def _apply_binding(self, source, binding):
        if binding and binding != self._setting(f"binding:{source}"):
            self._clear_source(source)
            self._save_setting(f"binding:{source}", binding)
            return True
        return False

    def record_snapshot(self, source, items, *, mode=None, context=None, binding=None, arrival_allowed=False, covered=None):
        now = now_ms()
        with self.lock, self.db:
            if not binding and self._setting(f"binding:{source}"):
                # A legacy unscoped producer cannot overwrite data from a verified source binding.
                return False
            binding_changed = self._apply_binding(source, binding)
            baseline = self._setting(source) is None
            for item in items:
                self._record_item(
                    source, item, now, context,
                    legacy=mode is None and binding is None, baseline=baseline,
                    allow_explicit_arrival=mode == "monitor" and arrival_allowed and not binding_changed,
                )
            if covered and context and binding:
                self._drop_missing(source, context, covered, {item["id"] for item in items})
            if source == "teams":
                self._keep_list_order([item["id"] for item in items], now)
            # An empty filtered tab is still a valid initial snapshot.
            self.db.execute("INSERT OR IGNORE INTO settings VALUES (?, '1')", (source,))
            self._save_setting(f"snapshot:{source}", str(now))
            self._prune(now)
            return now

    def _drop_missing(self, source, context, covered, present):
        """The browser read this folder without gaps down to [covered]. What is absent was deleted or moved."""
        rows = self.db.execute("SELECT id,metadata FROM items WHERE source=? AND context=?", (source, context)).fetchall()
        gone = [(row["id"],) for row in rows
                if row["id"] not in present and (json.loads(row["metadata"]).get("civilTime") or "") > covered]
        self.db.executemany("DELETE FROM items WHERE id=?", gone)

    def _keep_list_order(self, ids, now):
        """Teams lists recent chats first but may hide their time. Those chats keep the order of its list."""
        marks = ",".join("?" * len(ids))
        observed = dict(self.db.execute(f"SELECT id,observed FROM items WHERE timestamp=0 AND id IN ({marks})", ids))
        order = [key for key in ids if key in observed]
        if any(observed[above] <= observed[below] for above, below in zip(order, order[1:])):
            self.db.executemany("UPDATE items SET observed=? WHERE id=?", [(now - index, key) for index, key in enumerate(order)])

    def _record_item(self, source, item, now, context, *, legacy, baseline, allow_explicit_arrival):
        previous = self.db.execute("SELECT * FROM items WHERE id=?", (item["id"],)).fetchone()
        event_key = item["eventKey"]
        if not event_key:
            if legacy:
                event_key = digest(json.dumps([item["preview"], item["timestamp"]]))
            else:
                event_key = previous["event_key"] if previous else ""
        changed = previous is None or previous["event_key"] != event_key
        metadata = json.loads(previous["metadata"]) if previous else {}
        incoming = item.get("metadata", {})
        different_folder = (
            source == "outlook" and "folder" in incoming and "folder" in metadata
            and incoming["folder"] != metadata["folder"]
        )
        different_meaning = (
            incoming.get("timeMeaning") not in (None, "unknown") and metadata.get("timeMeaning") not in (None, "unknown")
            and incoming["timeMeaning"] != metadata["timeMeaning"]
        )
        same_time_domain = not (different_folder or different_meaning)
        item_time = item["timestamp"]
        if previous and same_time_domain and 0 < item_time < previous["timestamp"]:
            # A partial browser snapshot can reveal an older revision again.
            return
        if not changed and same_time_domain and item_time == 0:
            item_time = previous["timestamp"]
        unseen = False
        if event_key:
            fingerprint = digest(json.dumps([item["id"], event_key]))
            known = self.db.execute(
                "SELECT 1 FROM observed_revisions WHERE source=? AND fingerprint=?", (source, fingerprint),
            ).fetchone()
            unseen = known is None
            self.db.execute(
                """INSERT INTO observed_revisions VALUES (?, ?, ?)
                   ON CONFLICT(source,fingerprint) DO UPDATE SET seen=excluded.seen""",
                (source, fingerprint, now),
            )
        recent = item_time == 0 or item_time >= now - RETENTION_MS
        proven_arrival = allow_explicit_arrival and item.get("arrival") is True and bool(item["eventKey"])
        if not baseline and recent and changed and unseen and (legacy or proven_arrival):
            self.db.execute(
                "INSERT INTO events(source, seen, item_id) VALUES (?, ?, ?)", (source, now, item["id"]),
            )

        if previous and (changed or not same_time_domain):
            for key in ("civilTime", "timeMeaning"):
                metadata.pop(key, None)
        if previous and changed:
            metadata.pop("sender", None)
        metadata.update({
            key: value for key, value in incoming.items()
            if not (key in metadata and value == "unknown" and key in ("readState", "timeMeaning"))
        })
        preview = item["preview"] or (previous["preview"] if previous and not changed and not legacy else "")
        observed = previous["observed"] if previous and not changed else now
        self.db.execute(
            """INSERT INTO items(id,source,title,preview,timestamp,event_key,seen,metadata,context,observed)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(id) DO UPDATE SET title=excluded.title, preview=excluded.preview,
                 timestamp=excluded.timestamp, event_key=excluded.event_key, seen=excluded.seen,
                 metadata=excluded.metadata, context=COALESCE(excluded.context,items.context),
                 observed=excluded.observed""",
            (item["id"], source, item["title"], preview, item_time, event_key, now,
             json.dumps(metadata), context, observed),
        )

    def _prune(self, now):
        cutoff = now - RETENTION_MS
        self.db.execute("DELETE FROM events WHERE seen < ?", (cutoff,))
        self.db.execute("DELETE FROM items WHERE seen < ?", (cutoff,))
        self.db.execute("DELETE FROM observed_revisions WHERE seen < ?", (now - REVISION_RETENTION_MS,))
        self.db.execute("DELETE FROM replies WHERE created < ? AND state != 'pending'", (now - 7 * RETENTION_MS,))

    def inbox(self, after):
        with self.lock, self.db:
            self._prune(now_ms())
            last = self.db.execute("SELECT seq FROM sqlite_sequence WHERE name='events'").fetchone()
            # Reserve zero as the initial app sync, even before there are events.
            cursor = 1 + (last["seq"] if last else 0)
            counts = {"teams": 0, "outlook": 0}
            result = {"cursor": cursor, "updates": counts}
            if 0 < after < cursor:
                for row in self.db.execute(
                    "SELECT source, COUNT(*) AS count FROM events WHERE seq > ? GROUP BY source",
                    (after - 1,),
                ):
                    counts[row["source"]] = row["count"]
                if sum(counts.values()) == 1:
                    target = self.db.execute(
                        "SELECT source, item_id FROM events WHERE seq > ?", (after - 1,),
                    ).fetchone()
                    if target and target["item_id"]:
                        result["itemId"] = target["item_id"]
                        if binding := self._setting(f"binding:{target['source']}"):
                            result["itemBinding"] = binding
            result["items"] = sorted(self._items(), key=sort_key)[:150]
            return result

    def _items(self, source=None):
        sql = "SELECT * FROM items"
        rows = self.db.execute(sql) if source is None else self.db.execute(sql + " WHERE source=?", (source,))
        bindings = {
            row["key"].removeprefix("binding:"): row["value"]
            for row in self.db.execute("SELECT key,value FROM settings WHERE key IN ('binding:teams','binding:outlook')")
        }
        for row in rows:
            item = view(row)
            if binding := bindings.get(item["source"]):
                item["binding"] = binding
            yield item

    def query_items(self, data):
        with self.lock, self.db:
            self._prune(now_ms())
            bindings = [self._setting(f"binding:{source}") for source in ("outlook", "teams")]
            query = ItemQuery(data, bindings)
            items = list(self._items(query.source))
        return query.page(items)

    def has_item(self, item_id):
        with self.lock:
            return self.db.execute("SELECT 1 FROM items WHERE id=?", (item_id,)).fetchone() is not None

    def claim_reply(self, request_id, item_id, text, binding=None):
        with self.lock, self.db:
            if self._setting("binding:teams") != binding:
                return "binding_changed", None
            fingerprint = digest(text)
            row = self.db.execute("SELECT * FROM replies WHERE id=?", (request_id,)).fetchone()
            if row:
                if row["item_id"] != item_id or row["digest"] != fingerprint or row["binding"] != binding:
                    return "conflict", None
                return "existing", self._reply_view(row)
            self.db.execute(
                """INSERT INTO replies(id,item_id,digest,state,error,created,binding)
                   VALUES (?, ?, ?, 'pending', NULL, ?, ?)""",
                (request_id, item_id, fingerprint, now_ms(), binding),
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
