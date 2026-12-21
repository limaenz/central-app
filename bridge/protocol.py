import json
import struct

MAX_FRAME = 1024 * 1024
SOURCES = ("teams", "outlook")
SOURCE_STATES = ("ready", "unavailable", "signed_out")


class InvalidMessage(ValueError):
    pass


def read_exact(stream, size):
    chunks = []
    remaining = size
    while remaining:
        chunk = stream.read(remaining)
        if not chunk:
            if remaining == size:
                return None
            raise InvalidMessage("Incomplete native message")
        chunks.append(chunk)
        remaining -= len(chunk)
    return b"".join(chunks)


def read_frame(stream):
    header = read_exact(stream, 4)
    if header is None:
        return None
    size = struct.unpack("<I", header)[0]
    if not 0 < size <= MAX_FRAME:
        raise InvalidMessage("Invalid native message size")
    body = read_exact(stream, size)
    try:
        value = json.loads(body if body is not None else "")
    except (ValueError, UnicodeError) as exc:
        raise InvalidMessage("Invalid native JSON") from exc
    if not isinstance(value, dict):
        raise InvalidMessage("Native message must be an object")
    return value


def write_frame(stream, value):
    body = json.dumps(value, ensure_ascii=True, separators=(",", ":")).encode()
    if not 0 < len(body) <= MAX_FRAME:
        raise InvalidMessage("Invalid native message size")
    stream.write(struct.pack("<I", len(body)))
    stream.write(body)
    stream.flush()


def item_source(item_id):
    item_id = field(item_id, "id", 1500)
    source, _, key = item_id.partition(":")
    if source not in SOURCES or not key or any(c.isspace() or ord(c) < 32 for c in key):
        raise InvalidMessage("Identificador inválido.")
    return source


def field(value, name, limit, *, optional=False):
    if value is None and optional:
        return None
    if not isinstance(value, str) or len(value) > limit:
        raise InvalidMessage(f"Campo inválido: {name}.")
    try:
        value.encode("utf-8")
    except UnicodeError as exc:
        raise InvalidMessage(f"Campo inválido: {name}.") from exc
    return value


def timestamp(value):
    if type(value) is not int or not 0 <= value <= 253402300799000:
        raise InvalidMessage("Horário inválido.")
    return value


def snapshot_items(source, items):
    if not isinstance(items, list) or len(items) > 250:
        raise InvalidMessage("Lista de itens inválida.")
    seen = set()
    clean = []
    for item in items:
        if not isinstance(item, dict):
            raise InvalidMessage("Item inválido.")
        item_id = item.get("id")
        if item_source(item_id) != source or item.get("source", source) != source:
            raise InvalidMessage("Origem do item inválida.")
        if item_id in seen:
            raise InvalidMessage("Item repetido.")
        seen.add(item_id)
        clean.append({
            "id": item_id,
            "source": source,
            "title": field(item.get("title"), "title", 500),
            "preview": field(item.get("preview"), "preview", 2000),
            "timestamp": timestamp(item.get("timestamp")),
            "eventKey": field(item.get("eventKey"), "eventKey", 2000, optional=True),
        })
    return clean


def history_result(value):
    if not isinstance(value, dict):
        raise InvalidMessage("Histórico inválido.")
    messages = value.get("messages")
    if not isinstance(messages, list) or len(messages) > 250:
        raise InvalidMessage("Histórico inválido.")
    clean = []
    seen = set()
    for entry in messages:
        if not isinstance(entry, dict) or type(entry.get("own")) is not bool:
            raise InvalidMessage("Mensagem inválida.")
        message_id = field(entry.get("id"), "id", 1500)
        if not message_id or message_id in seen:
            raise InvalidMessage("Identificador de mensagem inválido.")
        seen.add(message_id)
        clean.append({
            "id": message_id,
            "author": field(entry.get("author"), "author", 500),
            "text": field(entry.get("text"), "text", 12000),
            "timestamp": timestamp(entry.get("timestamp")),
            "own": entry["own"],
        })
    return {"messages": clean, "before": field(value.get("before"), "before", 3000, optional=True)}
