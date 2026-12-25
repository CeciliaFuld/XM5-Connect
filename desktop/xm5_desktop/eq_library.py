"""Per-preset merge for a paired phone and PC. No headset writes during sync."""
import json
import re
import time
import uuid

from .v2_protocol import EqPreset, Xm5V2Protocol as Sony

_CUSTOM = re.compile(r"[0-9a-f]{32}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
_REVISION = re.compile(r"[0-9]{13}-[0-9a-f]{32}")
_BUILTINS = {preset.name: Sony.encode_eq_preset(preset) for preset in EqPreset}
_ACTIVE = "@active"


def _valid(record):
    if not isinstance(record, dict):
        return False
    key, name, revision = (record.get(k) for k in ("id", "name", "rev"))
    if not all(isinstance(value, str) for value in (key, name, revision)):
        return False
    if not _REVISION.fullmatch(revision) or int(revision[:13]) > int(time.time() * 1000) + 86400000:
        return False
    if type(record.get("hidden", False)) is not bool or type(record.get("deleted", False)) is not bool:
        return False
    if key == _ACTIVE:
        return not name or bool(_CUSTOM.fullmatch(name))
    if any(0xD800 <= ord(c) <= 0xDFFF for c in name):
        return False
    if len(name.encode("utf-16-le")) > 32 or any(ord(c) < 32 or 127 <= ord(c) < 160 for c in name):
        return False
    if key in _BUILTINS:
        return not record.get("deleted") and isinstance(record.get("hidden", False), bool)
    if not _CUSTOM.fullmatch(key):
        return False
    if record.get("deleted") is True:
        return True
    values = record.get("curve")
    return bool(name.strip()) and isinstance(values, list) and len(values) == 6 and all(
        type(n) is int and -10 <= n <= 10 for n in values
    )


class EqLibrary:
    def __init__(self, prefs, send):
        self.prefs = prefs
        self.send = send
        self.linked = False
        self.records = {}
        try:
            data = json.loads(prefs.value("eq/library", "{}"))
        except (ValueError, TypeError):
            data = {}
        if not isinstance(data, dict):
            data = {}
        if "records" in data:
            items = data["records"]
            for record in items if isinstance(items, list) else []:
                if _valid(record):
                    self.records[record["id"]] = record
        else:
            self._import(data)
        self._refresh()

    def _import(self, data):
        aliases = data.get("aliases", {})
        for key, code in _BUILTINS.items():
            name = aliases.get(str(code), "")
            hidden = code in data.get("hidden", [])
            if name or hidden:
                self._change(key, name, legacy=True, hidden=hidden)
        for key, item in data.get("local", {}).items():
            self._change(key, item.get("name"), legacy=True, curve=item.get("values"))
        if data.get("active") in self.records:
            self._change(_ACTIVE, data["active"], legacy=True)

    def _refresh(self):
        self.aliases = {}
        self.hidden = []
        self.local = {}
        self.active = self.records.get(_ACTIVE, {}).get("name") or None
        for key, record in self.records.items():
            if key in _BUILTINS:
                code = _BUILTINS[key]
                if record["name"]:
                    self.aliases[str(code)] = record["name"]
                if record.get("hidden"):
                    self.hidden.append(code)
            elif key != _ACTIVE and not record.get("deleted"):
                self.local[key] = {"name": record["name"], "values": record["curve"]}
        self.prefs.setValue("eq/library", json.dumps({
            "aliases": self.aliases, "hidden": self.hidden, "local": self.local,
            "active": self.active, "records": list(self.records.values()),
        }, ensure_ascii=False))

    def _change(self, key, name, legacy=False, **fields):
        previous = int(self.records.get(key, {}).get("rev", "0")[:13])
        ms = 1 if legacy else max(previous + 1, int(time.time() * 1000))
        item = dict(id=key, name=name, rev=f"{ms:013d}-{uuid.uuid4().hex}", **fields)
        if not _valid(item):
            return
        self.records[key] = item
        if not legacy:
            self._refresh()
            if self.linked:
                self.send("eqEntry", item=item)

    def select(self, key):
        if key != self.active:
            self._change(_ACTIVE, key or "")

    def put(self, key, name, values):
        self._change(key, name, curve=list(values))

    def remove(self, key):
        if self.active == key:
            self.select(None)
        self._change(key, "", deleted=True)

    def builtin(self, code, name, hidden=False):
        self._change(Sony.decode_eq_preset(code).name, name, hidden=hidden)

    def restore(self):
        for code in _BUILTINS.values():
            if str(code) in self.aliases or code in self.hidden:
                self.builtin(code, "")

    def network(self, op, data):
        if op in ("offline", "mismatch", "ready"):
            self.linked = False
            if op == "ready":
                self.send("eqOpen")
        elif op == "eqReady":
            self.linked = True
            for item in self.records.values():
                self.send("eqEntry", item=item)
        elif op == "eqEntry":
            item = data.get("item")
            if _valid(item) and len(json.dumps(item, ensure_ascii=False)) <= 512 and item["rev"] > self.records.get(item["id"], {}).get("rev", ""):
                self.records[item["id"]] = item
                self._refresh()
                return True
        return False
