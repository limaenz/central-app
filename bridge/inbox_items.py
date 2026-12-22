import base64
import binascii
import json
import re
import unicodedata
from datetime import date, datetime, timedelta, timezone
from hashlib import sha256
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .protocol import ITEM_FLAGS, READ_STATES, SOURCES, InvalidMessage, enum, field, optional_bool, timestamp


EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
FACETS = {
    "contexts": "context",
    "folders": "folder",
    "sections": "section",
    "senders": "sender",
    "categories": "categories",
    "importances": "importance",
}
FILTER_FIELDS = ("context", "sender", "readState", "importance", "category", *ITEM_FLAGS)


def normalized(text):
    return "".join(
        char for char in unicodedata.normalize("NFD", text.casefold())
        if unicodedata.category(char) != "Mn"
    )


def view(row):
    return {
        "id": row["id"],
        "source": row["source"],
        "title": row["title"],
        "preview": row["preview"],
        "timestamp": row["timestamp"],
        "observedAt": row["observed"],
        "context": row["context"],
        "metadata": json.loads(row["metadata"]),
    }


def moment(item):
    """Milliseconds since 1970. A civil time comes from the browser on this computer, so it uses the local zone."""
    if item["timestamp"]:
        return item["timestamp"]
    civil = item["metadata"].get("civilTime")
    if not civil:
        return None
    local = datetime.fromisoformat(civil)
    try:
        return int(local.timestamp() * 1000)
    except (OverflowError, ValueError, OSError):
        return int((local.replace(tzinfo=timezone.utc) - EPOCH).total_seconds() * 1000)


def sort_key(item, sorting="recent"):
    """Newest first across sources and folders. Items without a known time come last."""
    if sorting == "observed":
        return 0, "", -item["observedAt"], item["id"]
    when = moment(item)
    if when is None:
        return 1, "", -item["observedAt"], item["id"]
    return 0, "", -when, item["id"]


def parse_date(value, name):
    if value is None:
        return None
    literal = field(value, name, 10)
    if not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", literal):
        raise InvalidMessage("Data inválida.")
    return date.fromisoformat(literal)


class DateRange:
    def __init__(self, data):
        self.start = parse_date(data.get("from"), "from")
        self.end = parse_date(data.get("to"), "to")
        self.start_instant = self.instant(data, "fromInstant", self.start)
        self.end_instant = self.instant(data, "toInstant", self.end)
        if self.start and self.end and self.start >= self.end:
            raise InvalidMessage("Intervalo de datas inválido.")
        if (self.start_instant is not None and self.end_instant is not None
                and self.start_instant >= self.end_instant):
            raise InvalidMessage("Intervalo de instantes inválido.")
        self.zone_name = field(data.get("timeZone"), "timeZone", 120, optional=True) or "UTC"
        self.zone = timezone.utc
        if (self.start and self.start_instant is None) or (self.end and self.end_instant is None):
            try:
                if self.zone_name != "UTC":
                    self.zone = ZoneInfo(self.zone_name)
            except ZoneInfoNotFoundError as exc:
                raise InvalidMessage("Fuso horário indisponível.") from exc

    @staticmethod
    def instant(data, name, associated_date):
        value = data.get(name)
        if value is None:
            return None
        if associated_date is None or type(value) is not int or not -62135596800000 <= value <= 253402300799000:
            raise InvalidMessage("Limite temporal inválido.")
        return value

    def matches(self, item):
        if self.start is None and self.end is None:
            return True
        absolute = item["timestamp"]
        if absolute:
            if self.start_instant is not None and absolute < self.start_instant:
                return False
            if self.end_instant is not None and absolute >= self.end_instant:
                return False
            start = self.start if self.start_instant is None else None
            end = self.end if self.end_instant is None else None
            if start is None and end is None:
                return True
            try:
                day = (EPOCH + timedelta(milliseconds=timestamp(absolute))).astimezone(self.zone).date()
            except OverflowError:
                return False
        else:
            civil = item["metadata"].get("civilTime")
            if not civil:
                return False
            day = date.fromisoformat(civil[:10])
            start, end = self.start, self.end
        return (start is None or day >= start) and (end is None or day < end)


def cursor_key(token, signature):
    if token is None:
        return None
    try:
        saved_signature, key = json.loads(base64.b64decode(token, altchars=b"-_", validate=True))
        if (
            saved_signature != signature or not isinstance(key, list) or len(key) != 4
            or type(key[0]) is not int or not isinstance(key[1], str)
            or type(key[2]) is not int or not isinstance(key[3], str)
        ):
            raise ValueError
    except (ValueError, TypeError, binascii.Error) as exc:
        raise InvalidMessage("Cursor inválido.") from exc
    return tuple(key)


class ItemQuery:
    def __init__(self, data, bindings):
        self.source = data.get("source")
        if self.source is not None:
            enum(self.source, "source", SOURCES)
        self.words = normalized(field(data.get("query"), "query", 500, optional=True) or "").split()
        self.filters = {
            name: (
                optional_bool(data.get(name), name) if name in ITEM_FLAGS
                else field(data.get(name), name, 500, optional=True)
            )
            for name in FILTER_FIELDS if data.get(name) is not None
        }
        if "readState" in self.filters:
            enum(self.filters["readState"], "readState", READ_STATES)
        self.dates = DateRange(data)
        self.sorting = enum(data.get("sort", "recent"), "sort", ("recent", "observed"))
        self.limit = data.get("limit", 50)
        if type(self.limit) is not int or not 1 <= self.limit <= 150:
            raise InvalidMessage("Tamanho de página inválido.")
        selector = [bindings, self.source, self.words, self.filters, self.sorting, *(
            data.get(name) for name in ("from", "to", "timeZone", "fromInstant", "toInstant")
        )]
        self.signature = sha256(json.dumps(selector, sort_keys=True).encode()).hexdigest()
        self.after = cursor_key(field(data.get("cursor"), "cursor", 16000, optional=True), self.signature)

    def matches(self, item):
        metadata = item["metadata"]
        for name, value in self.filters.items():
            if name == "context":
                if value not in (item["context"], metadata.get("folder"), metadata.get("section")):
                    return False
            elif name == "category":
                if value not in metadata.get("categories", []):
                    return False
            elif name == "readState":
                if value != metadata.get(name, "unknown"):
                    return False
            elif metadata.get(name) != value:
                return False
        if self.words:
            terms = [item["title"], item["preview"], *(
                metadata.get(name, "") for name in ("sender", "folder", "section")
            ), *metadata.get("categories", [])]
            haystack = normalized(" ".join(terms))
            if any(word not in haystack for word in self.words):
                return False
        return self.dates.matches(item)

    def page(self, source_items):
        options = {name: set() for name in FACETS}
        matching = []
        for item in source_items:
            for facet, name in FACETS.items():
                value = item["context"] if name == "context" else item["metadata"].get(name)
                if value:
                    options[facet].update(value if name == "categories" else [value])
            if self.matches(item):
                matching.append((sort_key(item, self.sorting), item))
        matching.sort(key=lambda entry: entry[0])
        page = [entry for entry in matching if self.after is None or entry[0] > self.after][:self.limit + 1]
        next_token = None
        if len(page) > self.limit:
            page.pop()
            next_token = base64.urlsafe_b64encode(
                json.dumps([self.signature, page[-1][0]], ensure_ascii=False, separators=(",", ":")).encode(),
            ).decode("ascii")
        return {
            "items": [entry[1] for entry in page],
            "next": next_token,
            "total": len(matching),
            "facets": {
                name: sorted(values, key=lambda value: (normalized(value), value))[:150]
                for name, values in options.items()
            },
        }
