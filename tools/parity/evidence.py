"""Replay a completed evidence window. All inputs are saved observations."""

import binascii
import re
import zlib

from catalog import require

FIRMWARE_REJECTS = re.compile(
    r"unknown (?:command|cmd)|unsupported .*command|handler failed|FrameDataProcess failed|"
    r"result=-1|ret: -1|decode failed|action execution failed|no match action|No callback found|"
    r"ignore stale|ignored|req matches failed|dropped: note_id|not allow to|(?:COMM_RESP|RX CONTROL).*err=[1-9]",
    re.IGNORECASE,
)
FIRMWARE_NOISE = re.compile(
    r"navigation_ui_reflash_page_handler: receive unknown cmd|lv_draw_buf_init: Data is not aligned, ignored"
)
ANSI_COLOR = re.compile(r"\x1b\[[0-9;]*m")
HEX = re.compile(r"(?:[0-9a-fA-F]{2})*")
MISSING = object()


def r1_frame(data):
    require(len(data) >= 17 and data[0] == 0, "not an R1 v2 frame")
    model = data[5:]
    require(int.from_bytes(model[8:10], "little") == len(model), "R1 declared length mismatch")
    crc16 = 0xffff
    for byte in model[:10] + b"\x00\x00" + model[12:]:
        crc16 ^= byte
        for _ in range(8):
            crc16 = (crc16 >> 1) ^ (0xa001 if crc16 & 1 else 0)
    require(crc16 == int.from_bytes(model[10:12], "little"), "R1 CRC-16 mismatch")
    variant = "app"
    if zlib.crc32(model) != int.from_bytes(data[1:5], "big"):
        variant = "firmware"
        crc32c = 0
        for byte in model:
            crc32c ^= byte << 24
            for _ in range(8):
                crc32c = ((crc32c << 1) ^ (0x1edc6f41 if crc32c & 0x80000000 else 0)) & 0xffffffff
        require(crc32c == int.from_bytes(data[1:5], "little"), "R1 CRC-32 mismatch")
    return dict(kind="r1", module=model[1], cmd=model[6], sub=model[7], variant=variant)


def _g2_fragment(data, pending, peer):
    require(len(data) >= 8 and data[0] == 0xaa, "invalid G2 frame magic")
    sync, size, total, serial, service = data[2:7]
    require(0 < serial <= total, "invalid G2 frame numbering")
    key = (peer, sync, service)
    try:
        require(len(data) == 8 + size and (serial < total or size >= 2), "invalid G2 frame length")
        count, chunks = pending.setdefault(key, (total, {}))
        require(count == total and serial not in chunks, "conflicting G2 fragments")
        chunks[serial] = data[8:]
        if len(chunks) != total:
            return None
        del pending[key]
        payload = b"".join(chunks[i] for i in range(1, total)) + chunks[total][:-2]
        crc = int.from_bytes(chunks[total][-2:], "little")
        require(binascii.crc_hqx(payload, 0xffff) == crc, "G2 payload CRC-16 mismatch")
        return dict(kind="g2", service=service, payload=payload)
    except ValueError:
        pending.pop(key, None)
        raise


def decode_wire(events, direction="wire_in"):
    g2, r1 = ("5401", "BAE80012") if direction == "wire_in" else ("5402", "BAE80013")
    pending = {}
    result = []
    for event in events:
        if event["kind"] != direction:
            continue
        data = event["data"]
        peer, hex_text = data["peer"], data["hex"]
        characteristic = data["characteristic"].upper()
        base = dict(seq=event["seq"], peer=peer, characteristic=characteristic, hex=hex_text)
        try:
            require(isinstance(hex_text, str) and HEX.fullmatch(hex_text),
                    "invalid hex payload")
            raw = bytes.fromhex(hex_text)
            if peer in ("g2_r", "g2_l") and characteristic == g2:
                frame = _g2_fragment(raw, pending, peer)
                if frame is None:
                    continue
            elif peer == "r1" and characteristic == r1:
                frame = r1_frame(raw)
            else:
                frame = {"kind": "raw"}
        except ValueError as error:
            frame = dict(kind="undecoded", error=str(error))
        result.append({**base, **frame})
    for peer, _, _ in pending:
        result.append(dict(kind="undecoded", peer=peer, characteristic=g2, error="incomplete G2 message"))
    return result


def _varint(payload, offset):
    value = 0
    for shift in range(0, 64, 7):
        require(offset < len(payload), "truncated varint")
        byte = payload[offset]
        offset += 1
        value |= (byte & 127) << shift
        if byte < 128:
            require(value < 2**64, "varint overflow")
            return value, offset
    raise ValueError("varint overflow")


def _fields(payload):
    fields = {}
    offset = 0
    while offset < len(payload):
        key, offset = _varint(payload, offset)
        field, wire = divmod(key, 8)
        require(field > 0 and wire in (0, 1, 2, 5), "invalid protobuf field")
        if wire == 0:
            value, offset = _varint(payload, offset)
        else:
            if wire == 2:
                size, offset = _varint(payload, offset)
            else:
                size = 8 if wire == 1 else 4
            require(offset + size <= len(payload), "truncated protobuf field")
            value = payload[offset:offset + size]
            offset += size
        fields.setdefault(field, (wire, value))
    return fields


def _proto_at(payload, path):
    try:
        field = None
        for i, number in enumerate(path):
            field = _fields(payload).get(number)
            if field is None or (i < len(path) - 1 and field[0] != 2):
                return None
            payload = field[1]
        return field
    except ValueError:
        return None


def _g2_matches(frame, expect):
    if (frame["kind"], frame["peer"], frame.get("service")) != (
        "g2", expect.get("peer", "g2_r"), expect["g2"]
    ):
        return False
    payload = frame["payload"]
    if "command" in expect:
        try:
            wire, command = _fields(payload).get(1, (0, 0))
        except ValueError:
            return False
        if (command if wire == 0 else 0) != expect["command"]:
            return False
    if "field" in expect and _proto_at(payload, [expect["field"]]) is None:
        return False
    if "path" in expect:
        value = _proto_at(payload, expect["path"])
        if value is None:
            return False
        if "equals" in expect and value != (0, int(expect["equals"])):
            return False
        if "text" in expect and (value[0] != 2 or expect["text"] not in value[1].decode(errors="replace")):
            return False
    return True


def _matches(text, pattern):
    if isinstance(pattern, str):
        return pattern in text
    flags = 0
    for flag in pattern["flags"]:
        require(flag in "ims", f"Unsupported expectation regex flag {flag!r}")
        flags |= {"i": re.I, "m": re.M, "s": re.S}[flag]
    return re.search(pattern["regex"], text, flags) is not None


def _value(obj, path):
    for name in path.split("."):
        if not isinstance(obj, dict):
            return MISSING
        obj = obj.get(name, MISSING)
    return obj


def _pointer(frame):
    return f"{frame['peer']}/{frame['characteristic']}#{frame['seq']}"


class Window:
    def __init__(self, capture, heartbeats):
        self.heartbeats = heartbeats
        marker = capture["marker"]
        seq = marker["seq"]
        index = marker["commandIndex"]
        require(type(seq) is int and seq >= 0 and type(index) is int and index >= -1,
                "Invalid capture marker")
        events = capture["events"]
        commands = capture["commands"]
        for rows, key in ((events, "seq"), (commands, "index")):
            numbers = [row[key] for row in rows]
            require(all(type(n) is int and n >= 0 for n in numbers) and numbers == sorted(set(numbers)),
                    f"Capture {key} values must increase")
        self.events = [e for e in events if e["seq"] > seq]
        self.commands = [c for c in commands if c["index"] > index]
        self.last_scan = next((c for c in reversed(commands) if c["type"] in ("scan_start", "scan_stop")), {})
        self.writes = decode_wire(self.events)
        self.replies = decode_wire(self.events, "wire_out")
        self.snapshot = capture["snapshot"]
        self.frame_before = marker.get("frame")
        self.ui = capture["ui"]
        self.rejects = []
        for event in self.events:
            if event.get("device") == "g2" and event["kind"] == "uart1":
                line = ANSI_COLOR.sub("", event["data"].get("line", ""))
                if FIRMWARE_REJECTS.search(line) and not FIRMWARE_NOISE.search(line):
                    self.rejects.append(line)

    def _wire(self, e):
        if "raw" in e:
            # A raw-send action can deliberately write bytes that the protocol decoder rejects.
            write = next((f for f in self.writes if isinstance(f.get("hex"), str) and HEX.fullmatch(f["hex"])
                          and f["peer"] == e["peer"] and f["characteristic"] == e["characteristic"].upper()
                          and (e["raw"] is None or f["hex"].lower() == e["raw"].lower())), None)
            return f"wire_in {_pointer(write)} hex={write['hex']}" if write else None
        if "g2" in e:
            write = next((f for f in self.writes if _g2_matches(f, e)), None)
            if not write or not e.get("answered"):
                return f"wire_in {_pointer(write)}" if write else None
            magic = _proto_at(write["payload"], [2])
            answer = next((f for f in self.replies if f["kind"] == "g2" and f["seq"] > write["seq"]
                           and f["peer"] == write["peer"] and f["service"] == write["service"]
                           and magic is not None and _proto_at(f["payload"], [2]) == magic), None)
        else:
            def matches(frame):
                return frame["kind"] == "r1" and [frame[k] for k in ("module", "cmd", "sub")] == e["r1"]

            match_text = e.get("text", "").encode().hex()
            write = next((f for f in self.writes if matches(f) and match_text in f["hex"].lower()), None)
            if not write:
                return None
            if e.get("silent"):
                needle = f"ble proto rx:cmd:0x{bytes(e['r1']).hex()}"
                event = next((event for event in self.events if event["seq"] > write["seq"]
                              and event.get("device") == "r1" and event["kind"] == "r1logs"
                              and needle in event["data"].get("line", "")), None)
                return f"wire_in {_pointer(write)} taken by the ring at event seq {event['seq']}" if event else None
            answer = next((f for f in self.replies if f["seq"] > write["seq"] and matches(f)), None)
        return f"wire_in {_pointer(write)} answered by wire_out {_pointer(answer)}" if answer else None

    def _shown(self, e):
        name = e["ui"]
        if name not in self.ui:
            return None
        observation = self.ui[name]
        text = observation["text"]
        if e.get("absent"):
            return f"ui {name} absent" if text is None else None
        if e.get("disabled"):
            return f"ui {name} disabled" if text is not None and observation.get("enabled") is False else None
        if not isinstance(text, str) or not _matches(text, e["contains"]):
            return None
        if e.get("matchesAiReply"):
            replies = [f for f in self.writes if _g2_matches(f, {"g2": 7, "command": 5, "field": 7})]
            parts = [_proto_at(f["payload"], [7, 4]) for f in replies]
            answer = "".join(part[1].decode(errors="replace") for part in parts if part and part[0] == 2)
            if not answer or _proto_at(replies[-1]["payload"], [7, 6]) != (0, 1):
                return None
            if text not in (answer, f"Reply: {answer}"):
                return None
        return f"ui {name}={text!r}"

    def check(self, e):
        if e.keys() & {"g2", "r1", "raw"}:
            return self._wire(e)
        if "ui" in e:
            return self._shown(e)
        if "bridge" in e:
            command = next((c for c in self.commands if c["type"] == e["bridge"]
                            and ("peer" not in e or c.get("peer") == e["peer"])
                            and (c["type"] != "subscribe" or c.get("enable") is True)), None)
            return f"bridge {command['type']} at command index {command['index']}" if command else None
        if "scanStopped" in e:
            return "bridge latest scan command is scan_stop" if self.last_scan.get("type") == "scan_stop" else None
        if "state" in e:
            value = _value(self.snapshot, e["state"])
            equals = e["equals"]
            return f"snapshot {e['state']}={value!r}" if type(value) is type(equals) and value == equals else None
        if "drew" in e:
            frame = _value(self.snapshot, "g2.frame_seq")
            lit = _value(self.snapshot, "g2.executor.capture.frame.nonzero_bytes")
            if (_value(self.snapshot, "g2.display_on") is True and type(lit) is int and lit > 0
                    and type(frame) is int and type(self.frame_before) is int and frame > self.frame_before):
                return f"lens frame {frame} after {self.frame_before}"
            return None
        if "restarted" in e:
            event = next((event for event in self.events if event.get("device") == e["restarted"]
                          and event["kind"] == "reboot"), None)
            return f"{e['restarted']} firmware restart at event seq {event['seq']}" if event else None
        if "quiet" in e:
            quiet = not self.commands and all(
                any(_g2_matches(f, {**h, "peer": f["peer"]}) for h in self.heartbeats) for f in self.writes
            )
            return "no wire_in or bridge command since tap" if quiet else None
        raise ValueError(f"Unknown expectation {e!r}")

    def evaluate(self, plan):
        evidence, missing = [], []
        for expect in plan["expect"]:
            pointer = self.check(expect)
            if pointer is None:
                missing.append(expect)
            else:
                evidence.append(pointer)

        expected = plan.get("rejects")
        unexpected = [line for line in self.rejects if expected is None or not _matches(line, expected)]
        errors = []
        if missing:
            errors.append("Missing expected observations")
        if unexpected:
            errors.append("Unexpected firmware rejection")
        if expected is not None and not any(_matches(line, expected) for line in self.rejects):
            errors.append("Expected firmware rejection was absent")
        return dict(evidence=evidence, missing=missing, errors=errors, firmware_rejects=self.rejects)
