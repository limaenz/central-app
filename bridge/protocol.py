import base64
import json
import re
import struct
from datetime import datetime

MAX_FRAME = 1024 * 1024
SOURCES = ("teams", "outlook")
SOURCE_STATES = ("ready", "unavailable", "signed_out", "frozen", "discarded")
SNAPSHOT_MODES = ("baseline", "monitor", "backfill")
READ_STATES = ("read", "unread", "unknown")
TIME_MEANINGS = ("mail_received", "message_sent", "last_activity", "unknown")
ITEM_FLAGS = ("flagged", "muted", "hasAttachment")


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


def item_source(item_id, *, search_result=False):
    item_id = field(item_id, "id", 1500)
    source, _, key = item_id.partition(":")
    if source not in SOURCES or not key or any(c.isspace() or ord(c) < 32 for c in key):
        raise InvalidMessage("Identificador inválido.")
    if source == "teams" and key.startswith("search:"):
        if not search_result or not re.fullmatch(r"search:[0-9]{1,3}", key):
            raise InvalidMessage("Identificador de resultado inválido.")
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


def enum(value, name, values):
    if value not in values:
        raise InvalidMessage(f"Campo inválido: {name}.")
    return value


def optional_bool(value, name):
    if value is not None and type(value) is not bool:
        raise InvalidMessage(f"Campo inválido: {name}.")
    return value


def civil_time(value):
    civil = field(value, "civilTime", 16)
    if not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}", civil):
        raise InvalidMessage("Horário local inválido.")
    try:
        datetime.fromisoformat(civil)
    except ValueError as exc:
        raise InvalidMessage("Horário local inválido.") from exc
    return civil


def metadata_result(value):
    if not isinstance(value, dict):
        raise InvalidMessage("Metadados inválidos.")
    clean = {}
    for name in ("sender", "folder", "section", "importance"):
        if value.get(name) is not None:
            clean[name] = field(value[name], name, 500)
    for name in ITEM_FLAGS:
        if value.get(name) is not None:
            clean[name] = optional_bool(value[name], name)
    for name, values in (("readState", READ_STATES), ("timeMeaning", TIME_MEANINGS)):
        if value.get(name) is not None:
            clean[name] = enum(value[name], name, values)
    if value.get("civilTime") is not None:
        clean["civilTime"] = civil_time(value["civilTime"])
    if value.get("categories") is not None:
        categories = value["categories"]
        if not isinstance(categories, list) or len(categories) > 40:
            raise InvalidMessage("Lista de categorias inválida.")
        clean["categories"] = list(dict.fromkeys(field(tag, "category", 200) for tag in categories))
    return clean


def snapshot_context(message):
    mode = message.get("mode")
    if mode is not None:
        enum(mode, "mode", SNAPSHOT_MODES)
    covered = message.get("covered")
    return (
        mode,
        field(message.get("context"), "context", 500, optional=True),
        field(message.get("binding"), "binding", 200, optional=True),
        optional_bool(message.get("search"), "search"),
        civil_time(covered) if covered is not None else None,
    )


def snapshot_items(source, items, *, search_result=False):
    if not isinstance(items, list) or len(items) > 250:
        raise InvalidMessage("Lista de itens inválida.")
    seen = set()
    clean = []
    for item in items:
        if not isinstance(item, dict):
            raise InvalidMessage("Item inválido.")
        item_id = item.get("id")
        if item_source(item_id, search_result=search_result) != source or item.get("source", source) != source:
            raise InvalidMessage("Origem do item inválida.")
        if item_id in seen:
            raise InvalidMessage("Item repetido.")
        seen.add(item_id)
        entry = {
            "id": item_id,
            "source": source,
            "title": field(item.get("title"), "title", 500),
            "preview": field(item.get("preview"), "preview", 2000),
            "timestamp": timestamp(item.get("timestamp")),
            "eventKey": field(item.get("eventKey"), "eventKey", 2000, optional=True),
        }
        if item.get("metadata") is not None:
            entry["metadata"] = metadata_result(item["metadata"])
        if optional_bool(item.get("arrival"), "arrival") is True:
            entry["arrival"] = True
        clean.append(entry)
    return clean


def native_search_result(source, value):
    if not isinstance(value, dict) or type(value.get("partial")) is not bool:
        raise InvalidMessage("Resultado de busca inválido.")
    items = snapshot_items(source, value.get("items"), search_result=True)
    return {
        "items": [
            {key: item[key] for key in ("id", "source", "title", "preview", "timestamp", "metadata") if key in item}
            for item in items
        ],
        "partial": value["partial"],
    }


def jpeg_field(value, limit):
    field(value, "image", limit)
    if value:
        try:
            jpeg = base64.b64decode(value, validate=True)
        except ValueError as exc:
            raise InvalidMessage("Imagem inválida.") from exc
        if not jpeg.startswith(b"\xff\xd8\xff") or not jpeg.endswith(b"\xff\xd9"):
            raise InvalidMessage("Imagem inválida.")
    return value


def history_result(value):
    if not isinstance(value, dict):
        raise InvalidMessage("Histórico inválido.")
    messages = value.get("messages")
    if not isinstance(messages, list) or len(messages) > 250:
        raise InvalidMessage("Histórico inválido.")
    clean = []
    seen = set()
    remaining = 240000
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
        if "images" in entry:
            images = entry["images"]
            if not isinstance(images, list) or len(images) > 4:
                raise InvalidMessage("Imagens inválidas.")
            for image in images:
                # Empty slots preserve image-only messages when pixels are unavailable.
                jpeg_field(image, min(64000, remaining))
                remaining -= len(image)
            if entry.get("inlineOnly") is True:
                clean[-1].update(images=images, inlineOnly=True)
                if entry.get("expandable") is True:
                    clean[-1]["expandable"] = True
            elif not re.search(r"(?:https?://|www\.)\S+", clean[-1]["text"], re.IGNORECASE):
                # Older adapters cannot distinguish sent photos from link artwork.
                clean[-1]["images"] = images
    result = {"messages": clean, "before": field(value.get("before"), "before", 3000, optional=True)}
    if value.get("monitored") is True:
        result["monitored"] = True
    return result
