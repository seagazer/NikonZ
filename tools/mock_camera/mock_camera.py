#!/usr/bin/env python3
"""Mock Nikon PTP/IP camera for NikonST development and end-to-end tests.

Default mode emulates the main NikonST flow: the camera is its own Wi-Fi access point
("Connect to smart device -> Wi-Fi connection" on the camera) and serves the standard PTP object model.
No host pairing is required; on a real camera the phone joins the SSID/password shown on the camera screen,
then NikonST scans TCP 15740 (typically 192.168.1.1) and connects.

Compatibility modes reproduce the "Connect to PC" STA path:
  * --mode direct --pairing digits : locked standard ops + vendor direct-read 0x9434/0x9421/0x9431/0x9530 + 0x952B/0x935A pairing
  * --mode standard --pairing digits / text : pairing gate in standard mode

Examples:
  # Camera Wi-Fi AP style (primary): standard object model, no pairing, 4 MB/s throttle + one injected link drop
  python3 tools/mock_camera/mock_camera.py --throttle-bps 4000000 --fail-first-range-after 2500000 --verbose
  # Compatibility: phone-hotspot / STA "Connect to PC" direct-read mode with 4-digit pairing (code 4821)
  python3 tools/mock_camera/mock_camera.py --mode direct --pairing digits --reset-pairing --verbose
"""
from __future__ import annotations

import argparse
import json
import socket
import struct
import sys
import threading
import time
from fractions import Fraction
from pathlib import Path

ROOT = Path(__file__).resolve().parent

INIT_CMD_REQ, INIT_CMD_ACK, INIT_EVT_REQ, INIT_EVT_ACK, INIT_FAIL = 1, 2, 3, 4, 5
CMD_REQ, CMD_RESP, EVENT, START_DATA, DATA, CANCEL, END_DATA, PING, PONG = 6, 7, 8, 9, 10, 11, 12, 13, 14

OP_GET_DEVICE_INFO = 0x1001
OP_OPEN_SESSION = 0x1002
OP_CLOSE_SESSION = 0x1003
OP_GET_STORAGE_IDS = 0x1004
OP_GET_OBJECT_HANDLES = 0x1007
OP_GET_OBJECT_INFO = 0x1008
OP_GET_OBJECT = 0x1009
OP_GET_THUMB = 0x100A
OP_GET_PARTIAL_OBJECT = 0x101B
OP_INITIATE_CAPTURE = 0x100E
OP_GET_DEVICE_PROP_DESC = 0x1014
OP_GET_DEVICE_PROP_VALUE = 0x1015
OP_SET_DEVICE_PROP_VALUE = 0x1016
OP_GET_OBJECT_PROP_LIST = 0x9805
OP_NIKON_AF_DRIVE = 0x90C1
OP_NIKON_LARGE_THUMB = 0x90C4
OP_NIKON_START_LIVE_VIEW = 0x9201
OP_NIKON_END_LIVE_VIEW = 0x9202
OP_NIKON_GET_LIVE_VIEW_IMAGE = 0x9203
OP_NIKON_CHANGE_AF_AREA = 0x9205
OP_NIKON_AF_DRIVE_CANCEL = 0x9206
OP_NIKON_INITIATE_CAPTURE_REC_IN_MEDIA = 0x9207
OP_NIKON_START_MOVIE_REC_IN_CARD = 0x920A
OP_NIKON_END_MOVIE_REC = 0x920B
OP_NIKON_OBJECT_SIZE = 0x9421
OP_NIKON_PARTIAL_EX = 0x9431
OP_NIKON_OBJECTS_METADATA = 0x9434
OP_NIKON_CHANGE_APPLICATION_MODE = 0x9435
OP_NIKON_HOST_PREPARE = 0x952B
OP_NIKON_HOST_CONFIRM = 0x935A
OP_NIKON_PARTIAL_IMAGE = 0x9530

REMOTE_OPS = {
    OP_GET_DEVICE_PROP_DESC, OP_GET_DEVICE_PROP_VALUE, OP_SET_DEVICE_PROP_VALUE, OP_INITIATE_CAPTURE,
    OP_NIKON_AF_DRIVE, OP_NIKON_AF_DRIVE_CANCEL, OP_NIKON_START_LIVE_VIEW, OP_NIKON_END_LIVE_VIEW,
    OP_NIKON_GET_LIVE_VIEW_IMAGE, OP_NIKON_CHANGE_AF_AREA, OP_NIKON_INITIATE_CAPTURE_REC_IN_MEDIA,
    OP_NIKON_START_MOVIE_REC_IN_CARD, OP_NIKON_END_MOVIE_REC, OP_NIKON_CHANGE_APPLICATION_MODE,
}

# Shutter stops in 1/10000 s units (Nikon 1/3-stop rounded values): 1/4000 .. 1/2.5 then 0.5s .. 30s.
SHUTTER_STOPS = [
    2, 3, 4, 5, 6, 8, 10, 13, 15, 20, 25, 30, 40, 50, 60, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800,
    1000, 1250, 1600, 2000, 2500, 3200, 4000,
    5000, 6250, 8000, 10000, 13000, 16000, 20000, 25000, 32000, 40000,
    50000, 64000, 80000, 100000, 130000, 160000, 200000, 250000, 300000,
]

OK = 0x2001
ACCESS_DENIED = 0x200F
INVALID_HANDLE = 0x2009
OPERATION_NOT_SUPPORTED = 0x2005
INVALID_PARAMETER = 0x201D
PARAMETER_NOT_SUPPORTED = 0x2006
INVALID_STORAGE = 0x2008
DEVICE_PROP_NOT_SUPPORTED = 0x200A
TRANSACTION_CANCELLED = 0x201F
INVALID_DEVICE_PROP_VALUE = 0x201C
NOT_LIVE_VIEW = 0xA00B

OP_NAMES = {
    OP_GET_DEVICE_INFO: "GetDeviceInfo", OP_OPEN_SESSION: "OpenSession", OP_CLOSE_SESSION: "CloseSession",
    OP_GET_STORAGE_IDS: "GetStorageIDs", OP_GET_OBJECT_HANDLES: "GetObjectHandles", OP_GET_OBJECT_INFO: "GetObjectInfo",
    OP_GET_OBJECT: "GetObject", OP_GET_THUMB: "GetThumb", OP_GET_PARTIAL_OBJECT: "GetPartialObject",
    OP_GET_OBJECT_PROP_LIST: "GetObjectPropList", OP_NIKON_LARGE_THUMB: "NikonGetLargeThumb",
    OP_NIKON_OBJECT_SIZE: "NikonGetObjectSize", OP_NIKON_PARTIAL_EX: "NikonGetPartialObjectEx",
    OP_NIKON_OBJECTS_METADATA: "NikonGetObjectsMetaData", OP_NIKON_HOST_PREPARE: "NikonHostPrepare",
    OP_NIKON_HOST_CONFIRM: "NikonHostConfirm", OP_NIKON_PARTIAL_IMAGE: "NikonGetPartialImage",
    OP_INITIATE_CAPTURE: "InitiateCapture", OP_GET_DEVICE_PROP_DESC: "GetDevicePropDesc",
    OP_GET_DEVICE_PROP_VALUE: "GetDevicePropValue", OP_SET_DEVICE_PROP_VALUE: "SetDevicePropValue",
    OP_NIKON_AF_DRIVE: "NikonAfDrive", OP_NIKON_AF_DRIVE_CANCEL: "NikonAfDriveCancel",
    OP_NIKON_START_LIVE_VIEW: "NikonStartLiveView", OP_NIKON_END_LIVE_VIEW: "NikonEndLiveView",
    OP_NIKON_GET_LIVE_VIEW_IMAGE: "NikonGetLiveViewImage", OP_NIKON_CHANGE_AF_AREA: "NikonChangeAfArea",
    OP_NIKON_INITIATE_CAPTURE_REC_IN_MEDIA: "NikonInitiateCaptureRecInMedia",
    OP_NIKON_START_MOVIE_REC_IN_CARD: "NikonStartMovieRecInCard", OP_NIKON_END_MOVIE_REC: "NikonEndMovieRec",
    OP_NIKON_CHANGE_APPLICATION_MODE: "NikonChangeApplicationMode",
}

PROP_WIDTHS = {1: 1, 2: 1, 3: 2, 4: 2, 5: 4, 6: 4}


def mode_lock_reason(code: int, program_mode) -> str | None:
    """Mirror of protocol/RemoteControl.kt ExposureModeRules: slots auto-controlled by the shooting mode.

    Nikon bodies reject writes to those slots with AccessDenied (0x200F); the app locks them up front.
    """
    if program_mode is None:
        return None
    shutter = code in (0x500D, 0xD100)
    aperture = code == 0x5007
    locked = (
        (program_mode in (2, 0x8010) and (shutter or aperture))
        or (program_mode == 3 and shutter)
        or (program_mode == 4 and aperture)
    )
    if not locked:
        return None
    label = {2: "P", 3: "A", 4: "S", 0x8010: "AUTO"}.get(program_mode, "current")
    return f"{label} mode"


def encode_scalar(value: int, dtype: int) -> bytes:
    width = PROP_WIDTHS[dtype]
    mask = (1 << (width * 8)) - 1
    return (value & mask).to_bytes(width, "little")


def decode_scalar(data: bytes, dtype: int) -> int:
    width = PROP_WIDTHS[dtype]
    return int.from_bytes(data[:width], "little", signed=(dtype % 2 == 1))


def pack_shutter(raw_x10000: int):
    if raw_x10000 <= 0 or raw_x10000 > 600000:
        return None
    frac = Fraction(raw_x10000, 10000)
    if not (1 <= frac.numerator <= 0xFFFF and 1 <= frac.denominator <= 0xFFFF):
        return None
    return (frac.numerator << 16) | frac.denominator


def unpack_shutter(packed: int):
    numerator = (packed >> 16) & 0xFFFF
    denominator = packed & 0xFFFF
    if numerator <= 0 or denominator <= 0:
        return None
    seconds = numerator / denominator
    if not (1.0 / 8000.0 <= seconds <= 64.0):
        return None
    return seconds


def match_shutter_raw(seconds: float) -> int:
    import math
    target = math.log(seconds)
    return min(SHUTTER_STOPS, key=lambda raw: abs(math.log(raw / 10000.0) - target))

FORMAT_JPEG = 0x3801
FORMAT_NEF = 0xB103
FORMAT_ASSOC = 0x3001

MTP_PROTECTION, MTP_FORMAT, MTP_SIZE, MTP_FILENAME, MTP_DATE, MTP_PARENT, MTP_STORAGE = 0xDC03, 0xDC02, 0xDC04, 0xDC07, 0xDC08, 0xDC0B, 0xDC01


def log(*args):
    print(time.strftime("[%H:%M:%S]"), *args, flush=True)


def p16(v):
    return struct.pack("<H", v & 0xFFFF)


def p32(v):
    return struct.pack("<I", v & 0xFFFFFFFF)


def ptp_string(text: str) -> bytes:
    chars = text + "\x00"
    return bytes([len(chars) & 0xFF]) + chars.encode("utf-16-le")


def mtp_string(text: str) -> bytes:
    chars = text + "\x00"
    return bytes([len(chars) & 0xFF]) + chars.encode("utf-16-le")


def recv_exact(conn: socket.socket, n: int):
    buf = bytearray()
    while len(buf) < n:
        chunk = conn.recv(n - len(buf))
        if not chunk:
            return None
        buf.extend(chunk)
    return bytes(buf)


def read_frame(conn: socket.socket):
    header = recv_exact(conn, 8)
    if header is None:
        return None, None
    length, ptype = struct.unpack("<II", header)
    if length < 8 or length > 512 * 1024 * 1024:
        raise ValueError(f"bad frame length {length}")
    payload = recv_exact(conn, length - 8) if length > 8 else b""
    if payload is None:
        return None, None
    return ptype, payload


def frame(ptype: int, payload: bytes = b"") -> bytes:
    return struct.pack("<II", 8 + len(payload), ptype) + payload


class MediaItem:
    def __init__(self, media_dir: Path, raw: dict):
        self.handle = int(raw["handle"])
        self.number = int(raw["number"])
        self.kind = raw["kind"]
        self.name = raw["name"]
        self.size = int(raw["size"])
        self.capture = raw["capture"]
        self.width = int(raw.get("orig_width", 0))
        self.height = int(raw.get("orig_height", 0))
        self.format_code = FORMAT_NEF if self.kind == "NEF" else FORMAT_JPEG
        self.base = (media_dir / raw["file"]).read_bytes()
        self.preview = (media_dir / raw["preview"]).read_bytes()
        self.thumb = (media_dir / raw["thumb"]).read_bytes()
        assert len(self.base) <= self.size, (self.name, len(self.base), self.size)

    def read_range(self, offset: int, length: int) -> bytes:
        if offset < 0 or offset >= self.size or length <= 0:
            return b""
        end = min(self.size, offset + length)
        base_len = len(self.base)
        out = bytearray()
        if offset < base_len:
            head_end = min(end, base_len)
            out.extend(self.base[offset:head_end])
        if offset + len(out) < end:
            out.extend(b"\x00" * (end - (offset + len(out))))
        return bytes(out)


class Conn:
    def __init__(self, cid: int, guid: str, paired: bool):
        self.id = cid
        self.guid = guid
        self.paired = paired
        self.pending_pair = False
        self.cmd = None
        self.evt = None
        self.cmd_lock = threading.Lock()
        self.evt_lock = threading.Lock()
        self.closed = False

    def close(self):
        self.closed = True
        for s in (self.cmd, self.evt):
            if s is not None:
                try:
                    s.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
                try:
                    s.close()
                except OSError:
                    pass


class MockCamera:
    def __init__(self, args):
        self.args = args
        self.media_dir = Path(args.media_dir)
        manifest_path = self.media_dir / "manifest.json"
        if not manifest_path.exists():
            manifest_path = self.media_dir.parent / "manifest.json"
        self.manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        self.items = [MediaItem(self.media_dir, raw) for raw in self.manifest["items"]]
        self.raw_by_handle = {int(raw["handle"]): raw for raw in self.manifest["items"]}
        self.by_handle = {it.handle: it for it in self.items}
        self.dir_handle = int(self.manifest["dir_handle"])
        self.storage_id = int(self.manifest["storage_id"])
        self.mode = args.mode
        self.pairing = args.pairing
        self.code = args.code
        self.state_file = Path(args.state_file)
        self.paired_guid = None
        self.lock = threading.Lock()
        self.next_conn_id = 100
        self.conns = {}
        self.drop_budget = args.fail_first_range_after
        self.drop_done = False
        self.rate = args.throttle_bps
        self.props = {
            0x500E: {"type": 4, "writable": True, "current": 3, "values": [1, 2, 3, 4, 0x8010]},
            0x500D: {"type": 6, "writable": True, "current": 80, "values": list(SHUTTER_STOPS)},
            0x5007: {"type": 4, "writable": True, "current": 400, "values": [140, 200, 280, 400, 560, 800, 1100, 1600, 2200]},
            0x500F: {"type": 4, "writable": True, "current": 800, "values": [100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200, 0xFFFF]},
            0x5010: {"type": 3, "writable": True, "current": 0, "values": [-3000, -2000, -1667, -1333, -1000, -667, -333, 0, 333, 667, 1000, 1333, 1667, 2000, 3000]},
            0x5005: {"type": 4, "writable": True, "current": 2, "values": [1, 2, 4, 5, 6, 7, 0x8010, 0x8011, 0x8012]},
            0xD100: {"type": 6, "writable": True, "current": pack_shutter(80) or 0, "values": []},
        }
        self.live_view_on = False
        self.live_view_index = 0
        self.af_area = None
        self.captures = 0
        self.movie_recording = False
        self.application_mode = 0
        self.live_view_images = [it.preview for it in self.items] or [it.thumb for it in self.items]
        self._load_state()

    def _load_state(self):
        if self.args.reset_pairing:
            try:
                self.state_file.unlink()
            except FileNotFoundError:
                pass
        elif self.state_file.exists():
            try:
                data = json.loads(self.state_file.read_text())
                self.paired_guid = data.get("paired_guid")
            except Exception:
                self.paired_guid = None

    def _save_state(self):
        self.state_file.write_text(json.dumps({"paired_guid": self.paired_guid}), encoding="utf-8")

    # ---------------------------------------------------------------- socket server

    def serve(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind((self.args.host, self.args.port))
        srv.listen(16)
        log(f"Mock Nikon camera listening on {self.args.host}:{self.args.port} mode={self.mode} pairing={self.pairing} code={self.code}" + (" (camera Wi-Fi AP style)" if self.mode == "standard" and self.pairing == "off" else ""))
        if self.paired_guid:
            log(f"Paired host GUID (state): {self.paired_guid[:12]}…")
        while True:
            try:
                sock, addr = srv.accept()
            except KeyboardInterrupt:
                break
            threading.Thread(target=self._handle_socket, args=(sock, addr), daemon=True).start()

    def _handle_socket(self, sock: socket.socket, addr):
        try:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            ptype, payload = read_frame(sock)
            if ptype == INIT_CMD_REQ:
                self._init_command(sock, payload)
            elif ptype == INIT_EVT_REQ:
                self._init_event(sock, payload)
            else:
                sock.close()
        except Exception as exc:
            log(f"socket handler error from {addr}: {exc!r}")
            try:
                sock.close()
            except OSError:
                pass

    def _init_command(self, sock, payload):
        guid = payload[:16].hex()
        name = payload[16:].decode("utf-16-le", errors="ignore").split("\x00")[0]
        with self.lock:
            if self.pairing != "off" and self.paired_guid and self.paired_guid != guid:
                log(f"InitCommand REJECTED guid={guid[:12]}… (paired to {self.paired_guid[:12]}…)")
                sock.sendall(frame(INIT_FAIL, p32(1)))
                sock.close()
                return
            self.next_conn_id += 1
            cid = self.next_conn_id
            paired = (self.pairing == "off") or (self.paired_guid == guid)
            conn = Conn(cid, guid, paired)
        conn.cmd = sock
        self.conns[cid] = conn
        log(f"InitCommand from {name!r} guid={guid[:12]}… -> conn={cid} paired={paired}")
        ack = p32(cid) + bytes(range(0xA0, 0xB0)) + (self.manifest["camera_name"] + "\x00").encode("utf-16-le")
        sock.sendall(frame(INIT_CMD_ACK, ack))
        try:
            self._command_loop(conn)
        finally:
            conn.close()

    def _init_event(self, sock, payload):
        cid = struct.unpack_from("<I", payload, 0)[0] if len(payload) >= 4 else -1
        conn = self._find_conn(cid)
        if conn is None:
            sock.close()
            return
        conn.evt = sock
        with conn.evt_lock:
            sock.sendall(frame(INIT_EVT_ACK))
        log(f"Event channel established conn={cid}")
        try:
            while not conn.closed:
                ptype, _ = read_frame(sock)
                if ptype is None:
                    break
                if ptype == PING:
                    with conn.evt_lock:
                        sock.sendall(frame(PONG))
        except OSError:
            pass
        log(f"Event channel closed conn={cid}")

    def _find_conn(self, cid):
        return self.conns.get(cid)

    # ---------------------------------------------------------------- command loop

    def _command_loop(self, conn: Conn):
        sock = conn.cmd
        try:
            while not conn.closed:
                ptype, payload = read_frame(sock)
                if ptype is None:
                    break
                if ptype == CMD_REQ:
                    if len(payload) < 10:
                        break
                    phase = struct.unpack_from("<I", payload, 0)[0]
                    opcode = struct.unpack_from("<H", payload, 4)[0]
                    tx = struct.unpack_from("<I", payload, 6)[0]
                    params = list(struct.unpack_from("<%dI" % ((len(payload) - 10) // 4), payload, 10))
                    data_out = None
                    if phase == 2:
                        data_out = self._read_data_out(conn, tx)
                        if data_out is None:
                            break
                    self._handle_op(conn, opcode, tx, params, data_out)
                elif ptype == PING:
                    with conn.cmd_lock:
                        sock.sendall(frame(PONG))
        except (OSError, ValueError) as exc:
            log(f"command loop ended conn={conn.id}: {exc!r}")
        finally:
            self.conns.pop(conn.id, None)

    def _send_event(self, conn: Conn, code: int):
        if conn.evt is None:
            return
        try:
            with conn.evt_lock:
                conn.evt.sendall(frame(EVENT, p16(code) + p32(0)))
        except OSError:
            pass

    def _respond(self, conn: Conn, tx: int, code: int, params=()):
        payload = p16(code) + p32(tx) + b"".join(p32(p) for p in params)
        with conn.cmd_lock:
            conn.cmd.sendall(frame(CMD_RESP, payload))

    def _send_data(self, conn: Conn, tx: int, data: bytes, pace: bool = False, response_params=()):
        if pace and self.rate > 0 and len(data) >= 512 * 1024:
            start = time.monotonic()
            sent = 0
        with conn.cmd_lock:
            conn.cmd.sendall(frame(START_DATA, p32(tx) + struct.pack("<Q", len(data))))
            offset = 0
            chunk = 64 * 1024
            if not data:
                conn.cmd.sendall(frame(END_DATA, p32(tx)))
            while offset < len(data):
                part = data[offset:offset + chunk]
                last = offset + len(part) >= len(data)
                conn.cmd.sendall(frame(END_DATA if last else DATA, p32(tx) + part))
                offset += len(part)
                if pace and self.rate > 0 and len(data) >= 512 * 1024:
                    sent += len(part)
                    wait = sent / self.rate - (time.monotonic() - start)
                    if wait > 0:
                        time.sleep(min(wait, 0.5))
            conn.cmd.sendall(frame(CMD_RESP, p16(OK) + p32(tx) + b"".join(p32(p) for p in response_params)))

    def _maybe_drop_large(self, conn: Conn, tx: int, data: bytes):
        """If configured, drops the link after sending part of the first large payload. Returns True if dropped."""
        with self.lock:
            if self.drop_done or self.drop_budget is None or self.drop_budget < 0 or len(data) < 512 * 1024:
                return False
            self.drop_done = True
            cut = min(self.drop_budget, len(data) - 1)
        log(f"!! injecting link drop after {cut} bytes of a {len(data)} byte payload (conn={conn.id})")
        with conn.cmd_lock:
            conn.cmd.sendall(frame(START_DATA, p32(tx) + struct.pack("<Q", len(data))))
            offset = 0
            chunk = 64 * 1024
            while offset < cut:
                n = min(chunk, cut - offset)
                conn.cmd.sendall(frame(DATA, p32(tx) + data[offset:offset + n]))
                offset += n
                if self.rate > 0:
                    wait = offset / self.rate - 0  # light pacing for the injected segment
                    if wait > 0.25:
                        time.sleep(0.02)
            log(f"!! dropping sockets conn={conn.id} after {offset} bytes")
        conn.close()
        return True

    # ---------------------------------------------------------------- operations

    def _read_data_out(self, conn: Conn, tx: int):
        """Reads StartData/Data/EndData frames of a PTP/IP data-out phase (e.g. SetDevicePropValue)."""
        buf = bytearray()
        try:
            while True:
                ptype, payload = read_frame(conn.cmd)
                if ptype is None:
                    return None
                if ptype == START_DATA:
                    continue
                if ptype in (DATA, END_DATA):
                    data_tx = struct.unpack_from("<I", payload, 0)[0]
                    if data_tx != tx:
                        return None
                    buf.extend(payload[4:])
                    if ptype == END_DATA:
                        return bytes(buf)
                elif ptype == PING:
                    with conn.cmd_lock:
                        conn.cmd.sendall(frame(PONG))
                else:
                    return None
        except (OSError, struct.error):
            return None

    def _handle_op(self, conn: Conn, op: int, tx: int, params, data_out=None):
        name = OP_NAMES.get(op, hex(op))
        if op not in (OP_GET_DEVICE_INFO, OP_OPEN_SESSION, OP_CLOSE_SESSION, OP_NIKON_HOST_PREPARE, OP_NIKON_HOST_CONFIRM) or self.args.verbose:
            log(f"  op {name} tx={tx} params={[hex(p) for p in params]} conn={conn.id}")

        if op == OP_OPEN_SESSION or op == OP_CLOSE_SESSION:
            self._respond(conn, tx, OK)
            return
        if op == OP_GET_DEVICE_INFO:
            self._send_data(conn, tx, self._device_info())
            return

        # pairing gate for everything else
        if self.pairing != "off" and not conn.paired:
            if op == OP_NIKON_HOST_PREPARE:
                if self.paired_guid == conn.guid:
                    self._respond(conn, tx, TRANSACTION_CANCELLED)
                    return
                conn.pending_pair = True
                if self.pairing == "digits":
                    code_bytes = bytes(int(c) for c in self.code)
                    self._send_data(conn, tx, p32(len(code_bytes)) + code_bytes)
                else:
                    text = ("Confirm on camera\x00").encode("utf-16-le")
                    self._send_data(conn, tx, p32(0) + p32(0) + text)
                log(f"  pairing code requested; camera shows: {self.code if self.pairing == 'digits' else 'Confirm on camera'}")
                return
            if op == OP_NIKON_HOST_CONFIRM:
                if not conn.pending_pair or not params or params[0] != OK:
                    self._respond(conn, tx, TRANSACTION_CANCELLED)
                    return
                with self.lock:
                    self.paired_guid = conn.guid
                    self._save_state()
                conn.pending_pair = False
                conn.paired = True
                log(f"  pairing confirmed for GUID {conn.guid[:12]}…; camera now remembers this host")
                self._respond(conn, tx, OK)
                threading.Thread(target=self._delayed_pair_event, args=(conn,), daemon=True).start()
                return
            self._respond(conn, tx, ACCESS_DENIED)
            return

        if op == OP_NIKON_HOST_PREPARE:
            self._respond(conn, tx, TRANSACTION_CANCELLED if self.paired_guid == conn.guid else OPERATION_NOT_SUPPORTED)
            return
        if op == OP_NIKON_HOST_CONFIRM:
            self._respond(conn, tx, TRANSACTION_CANCELLED)
            return
        if op in REMOTE_OPS:
            self._handle_remote_op(conn, op, tx, params, data_out)
            return
        if op == OP_GET_STORAGE_IDS:
            self._send_data(conn, tx, p32(1) + p32(self.storage_id))
            return
        if op == OP_GET_OBJECT_HANDLES:
            sid = params[0] if len(params) > 0 else 0
            assoc = params[2] if len(params) > 2 else 0
            if sid not in (0, 0xFFFFFFFF, self.storage_id):
                self._respond(conn, tx, INVALID_STORAGE)
                return
            handles = [it.handle for it in self.items] if assoc == self.dir_handle else [self.dir_handle] + [it.handle for it in self.items]
            self._send_data(conn, tx, p32(len(handles)) + b"".join(p32(h) for h in handles))
            return

        if self.mode == "direct":
            self._handle_direct_op(conn, op, tx, params)
        else:
            self._handle_standard_op(conn, op, tx, params)

    def _delayed_pair_event(self, conn: Conn):
        time.sleep(0.05)
        self._send_event(conn, 0x4008)
        log("  event 0x4008 sent to host; waiting for host to close and reconnect")

    # ---------------------------------------------------------------- remote control

    def _prop_desc(self, code: int, prop: dict) -> bytes:
        dtype = prop["type"]
        values = prop.get("values") or []
        out = bytearray()
        out += p16(code) + p16(dtype) + bytes([1 if prop.get("writable", True) else 0])
        factory = values[0] if values else prop["current"]
        out += encode_scalar(factory, dtype) + encode_scalar(prop["current"], dtype)
        if values:
            out += bytes([2]) + p16(len(values))
            for v in values:
                out += encode_scalar(v, dtype)
        else:
            out += bytes([0])
        return bytes(out)

    def _apply_prop(self, code: int, prop: dict, value: int) -> bool:
        if code == 0x500D:
            packed = pack_shutter(value)
            if packed is None:
                return False
            prop["current"] = value
            self.props[0xD100]["current"] = packed
        elif code == 0xD100:
            seconds = unpack_shutter(value)
            if seconds is None:
                return False
            prop["current"] = value
            self.props[0x500D]["current"] = match_shutter_raw(seconds)
        else:
            prop["current"] = value
        return True

    def _handle_remote_op(self, conn: Conn, op: int, tx: int, params, data_out):
        if op == OP_GET_DEVICE_PROP_DESC:
            code = params[0] if params else 0
            prop = self.props.get(code)
            if prop is None:
                self._respond(conn, tx, DEVICE_PROP_NOT_SUPPORTED)
            else:
                self._send_data(conn, tx, self._prop_desc(code, prop))
            return
        if op == OP_GET_DEVICE_PROP_VALUE:
            code = params[0] if params else 0
            prop = self.props.get(code)
            if prop is None:
                self._respond(conn, tx, DEVICE_PROP_NOT_SUPPORTED)
            else:
                self._send_data(conn, tx, encode_scalar(prop["current"], prop["type"]))
            return
        if op == OP_SET_DEVICE_PROP_VALUE:
            code = params[0] if params else 0
            prop = self.props.get(code)
            if prop is None:
                self._respond(conn, tx, DEVICE_PROP_NOT_SUPPORTED)
                return
            if not prop.get("writable", True):
                self._respond(conn, tx, ACCESS_DENIED)
                return
            if mode_lock_reason(code, self.props.get(0x500E, {}).get("current")) is not None:
                self._respond(conn, tx, ACCESS_DENIED)
                return
            if data_out is None or len(data_out) < PROP_WIDTHS[prop["type"]]:
                self._respond(conn, tx, INVALID_DEVICE_PROP_VALUE)
                return
            value = decode_scalar(data_out, prop["type"])
            values = prop.get("values") or []
            if values and value not in values:
                self._respond(conn, tx, INVALID_DEVICE_PROP_VALUE)
                return
            if not self._apply_prop(code, prop, value):
                self._respond(conn, tx, INVALID_DEVICE_PROP_VALUE)
                return
            self._respond(conn, tx, OK)
            log(f"  remote prop 0x{code:04x} -> {value}")
            return
        if op == OP_NIKON_START_LIVE_VIEW:
            self.live_view_on = True
            self._respond(conn, tx, OK)
            log("  remote live view ON")
            return
        if op == OP_NIKON_END_LIVE_VIEW:
            self.live_view_on = False
            self._respond(conn, tx, OK)
            log("  remote live view OFF")
            return
        if op == OP_NIKON_GET_LIVE_VIEW_IMAGE:
            if not self.live_view_on:
                self._respond(conn, tx, NOT_LIVE_VIEW)
                return
            self.live_view_index += 1
            if self.args.verbose and (self.live_view_index == 1 or self.live_view_index % 30 == 0):
                log(f"  remote live view frame #{self.live_view_index}")
            self._send_data(conn, tx, self._live_view_frame(self.live_view_index))
            return
        if op == OP_NIKON_AF_DRIVE:
            if self.args.verbose:
                log(f"  remote AF drive params={[hex(p) for p in params]}")
            self._respond(conn, tx, OK)
            return
        if op == OP_NIKON_AF_DRIVE_CANCEL:
            self._respond(conn, tx, OK)
            return
        if op == OP_NIKON_CHANGE_AF_AREA:
            if len(params) < 2:
                self._respond(conn, tx, PARAMETER_NOT_SUPPORTED)
            else:
                self.af_area = (int(params[0]), int(params[1]))
                log(f"  remote AF area -> ({params[0]}, {params[1]})")
                self._respond(conn, tx, OK)
            return
        if op in (OP_NIKON_INITIATE_CAPTURE_REC_IN_MEDIA, OP_INITIATE_CAPTURE):
            self._add_capture()
            self._respond(conn, tx, OK)
            threading.Thread(target=self._delayed_capture_event, args=(conn,), daemon=True).start()
            return
        if op == OP_NIKON_START_MOVIE_REC_IN_CARD:
            self.movie_recording = True
            self._respond(conn, tx, OK)
            log("  remote movie recording ON")
            return
        if op == OP_NIKON_END_MOVIE_REC:
            self.movie_recording = False
            self._respond(conn, tx, OK)
            log("  remote movie recording OFF")
            return
        if op == OP_NIKON_CHANGE_APPLICATION_MODE:
            self.application_mode = params[0] if params else 0
            self._respond(conn, tx, OK)
            return
        self._respond(conn, tx, OPERATION_NOT_SUPPORTED)

    def _live_view_frame(self, index: int) -> bytes:
        jpeg = self.live_view_images[(index - 1) % len(self.live_view_images)]
        header = bytearray(512)
        struct.pack_into(">H", header, 0, 1)
        struct.pack_into(">H", header, 2, 0)
        struct.pack_into(">I", header, 8, 512)
        struct.pack_into(">I", header, 12, len(jpeg))
        struct.pack_into(">HHHHHH", header, 16, 4000, 3000, 4000, 3000, 2000, 1500)
        struct.pack_into(">HH", header, 28, 1620, 1080)
        # Echo the last ChangeAfArea as the camera's active AF area:
        # 42 focusState, 43 afMode, 44 count, 45 selected, 46 tracking, 48+ (w, h, cx, cy).
        if self.af_area is not None:
            ax, ay = self.af_area
            header[42] = 2
            header[44] = 1
            struct.pack_into(">HHHH", header, 48, 300, 240, ax, ay)
        return bytes(header) + jpeg

    def _add_capture(self):
        self.captures += 1
        template = self.items[0]
        next_number = max(it.number for it in self.items) + 1
        handle = 0x29000000 + next_number
        raw = dict(self.raw_by_handle[template.handle])
        raw.update({
            "handle": handle,
            "number": next_number,
            "name": f"DSC_{next_number:04d}.JPG",
            "capture": time.strftime("%Y%m%dT%H%M%S"),
        })
        item = MediaItem(self.media_dir, raw)
        self.items.append(item)
        self.by_handle[item.handle] = item
        self.raw_by_handle[item.handle] = raw
        log(f"  remote capture #{self.captures} -> {item.name} handle=0x{handle:x}")

    def _delayed_capture_event(self, conn: Conn):
        time.sleep(0.05)
        self._send_event(conn, 0x400D)

    def _handle_direct_op(self, conn: Conn, op: int, tx: int, params):
        if op == OP_NIKON_OBJECTS_METADATA:
            self._send_data(conn, tx, self._direct_metadata())
        elif op == OP_NIKON_OBJECT_SIZE:
            item = self.by_handle.get(params[0] if params else 0)
            if item is None:
                self._respond(conn, tx, INVALID_HANDLE)
            else:
                self._send_data(conn, tx, struct.pack("<Q", item.size))
        elif op == OP_NIKON_PARTIAL_EX:
            if len(params) < 5:
                self._respond(conn, tx, INVALID_PARAMETER)
                return
            item = self.by_handle.get(params[0])
            if item is None:
                self._respond(conn, tx, INVALID_HANDLE)
                return
            offset = params[1] | (params[2] << 32)
            length = params[3] | (params[4] << 32)
            if length > 64 * 1024 * 1024:
                self._respond(conn, tx, INVALID_PARAMETER)
                return
            data = item.read_range(offset, length)
            if self._maybe_drop_large(conn, tx, data):
                return
            self._send_data(conn, tx, data, pace=True)
        elif op == OP_NIKON_PARTIAL_IMAGE:
            item = self.by_handle.get(params[0] if params else 0)
            ptype = params[1] if len(params) > 1 else 0
            offset = params[2] if len(params) > 2 else 0
            max_bytes = params[3] if len(params) > 3 else 10240
            if item is None:
                self._respond(conn, tx, INVALID_HANDLE)
                return
            if ptype != 0:
                self._respond(conn, tx, OPERATION_NOT_SUPPORTED)
                return
            preview = item.preview
            chunk = preview[offset:offset + max_bytes]
            self._send_data(conn, tx, chunk, response_params=(0, len(preview)))
        elif op in (OP_GET_OBJECT, OP_GET_THUMB, OP_GET_PARTIAL_OBJECT, OP_GET_OBJECT_INFO, OP_GET_OBJECT_PROP_LIST, OP_NIKON_LARGE_THUMB):
            self._respond(conn, tx, ACCESS_DENIED)
        else:
            self._respond(conn, tx, OPERATION_NOT_SUPPORTED)

    def _handle_standard_op(self, conn: Conn, op: int, tx: int, params):
        if op == OP_GET_OBJECT_INFO:
            handle = params[0] if params else 0
            if handle == self.dir_handle:
                self._send_data(conn, tx, self._object_info(None))
            elif handle in self.by_handle:
                self._send_data(conn, tx, self._object_info(self.by_handle[handle]))
            else:
                self._respond(conn, tx, INVALID_HANDLE)
        elif op == OP_GET_OBJECT_PROP_LIST:
            prop = params[2] if len(params) > 2 else 0xFFFFFFFF
            self._send_data(conn, tx, self._prop_list(prop))
        elif op == OP_GET_THUMB:
            item = self.by_handle.get(params[0] if params else 0)
            if item is None:
                self._respond(conn, tx, INVALID_HANDLE)
            else:
                self._send_data(conn, tx, item.thumb)
        elif op == OP_NIKON_LARGE_THUMB:
            item = self.by_handle.get(params[0] if params else 0)
            if item is None:
                self._respond(conn, tx, INVALID_HANDLE)
            else:
                self._send_data(conn, tx, item.preview)
        elif op == OP_GET_PARTIAL_OBJECT:
            item = self.by_handle.get(params[0] if params else 0)
            if item is None:
                self._respond(conn, tx, INVALID_HANDLE)
                return
            offset = params[1] if len(params) > 1 else 0
            length = min(params[2] if len(params) > 2 else 0, 64 * 1024 * 1024)
            data = item.read_range(offset, length)
            if self._maybe_drop_large(conn, tx, data):
                return
            self._send_data(conn, tx, data, pace=True)
        elif op == OP_GET_OBJECT:
            item = self.by_handle.get(params[0] if params else 0)
            if item is None:
                self._respond(conn, tx, INVALID_HANDLE)
                return
            data = item.read_range(0, item.size)
            if self._maybe_drop_large(conn, tx, data):
                return
            self._send_data(conn, tx, data, pace=True)
        elif op in (OP_NIKON_OBJECT_SIZE, OP_NIKON_PARTIAL_EX, OP_NIKON_OBJECTS_METADATA, OP_NIKON_PARTIAL_IMAGE):
            self._respond(conn, tx, OPERATION_NOT_SUPPORTED)
        else:
            self._respond(conn, tx, OPERATION_NOT_SUPPORTED)

    # ---------------------------------------------------------------- datasets

    def _device_info(self) -> bytes:
        if self.mode == "direct":
            ops = [OP_GET_DEVICE_INFO, OP_OPEN_SESSION, OP_CLOSE_SESSION, OP_NIKON_HOST_CONFIRM, 0x9439, 0x9440, 0x9441, 0x9442,
                   OP_NIKON_HOST_PREPARE, OP_NIKON_OBJECT_SIZE, OP_NIKON_PARTIAL_EX, OP_NIKON_OBJECTS_METADATA, OP_NIKON_PARTIAL_IMAGE]
        else:
            ops = [OP_GET_DEVICE_INFO, OP_OPEN_SESSION, OP_CLOSE_SESSION, OP_GET_STORAGE_IDS, OP_GET_OBJECT_HANDLES, OP_GET_OBJECT_INFO,
                   OP_GET_OBJECT, OP_GET_THUMB, OP_GET_PARTIAL_OBJECT, OP_GET_OBJECT_PROP_LIST, OP_NIKON_LARGE_THUMB]
        ops = ops + sorted(REMOTE_OPS - set(ops))
        out = bytearray()
        out += p16(100) + p32(6) + p16(100) + ptp_string("microsoft.com: 1.0") + p16(0)

        def arr(values):
            out.extend(p32(len(values)))
            for v in values:
                out.extend(p16(v))

        arr(ops)
        arr([0x4002, 0x4006, 0x4008, 0x400D])
        arr([0x5001, 0x5005, 0x5007, 0x500D, 0x500E, 0x500F, 0x5010, 0x5013])
        arr([])
        arr([FORMAT_JPEG, FORMAT_NEF, 0x300D])
        out += ptp_string(self.manifest["manufacturer"]) + ptp_string(self.manifest["model"]) + ptp_string(self.manifest["firmware"]) + ptp_string("00000000000000000000000000001001")
        return bytes(out)

    def _object_info(self, item):
        out = bytearray()
        out += p32(self.storage_id)
        out += p16(FORMAT_ASSOC if item is None else item.format_code)
        out += p16(0)  # protection
        out += p32(0 if item is None else item.size)
        out += p16(0 if item is None else FORMAT_JPEG)  # thumb format
        out += p32(0 if item is None else len(item.thumb))
        out += p32(0 if item is None else 160) + p32(0 if item is None else 120)
        out += p32(0 if item is None else item.width) + p32(0 if item is None else item.height)
        out += p32(24)  # ImageBitDepth
        out += p32(0 if item is None else self.dir_handle)  # ParentObject
        out += p16(1 if item is None else 0)  # AssociationType
        out += p32(0) + p32(0 if item is None else item.number)
        name = "DCIM" if item is None else item.name
        capture = "20260101T000000" if item is None else item.capture
        out += ptp_string(name) + ptp_string(capture) + ptp_string(capture) + ptp_string("")
        return bytes(out)

    def _prop_list(self, prop_filter: int) -> bytes:
        out = bytearray()

        def entry(handle, prop, dtype, value):
            out.extend(p32(handle) + p16(prop) + p16(dtype) + value)

        def want(prop):
            return prop_filter in (0xFFFFFFFF, 0) or prop_filter == prop

        rows = [(self.dir_handle, FORMAT_ASSOC, 0, "DCIM", "20260101T000000", 0)]
        rows += [(it.handle, it.format_code, it.size, it.name, it.capture, self.dir_handle) for it in self.items]
        for handle, fmt, size, name, capture, parent in rows:
            if want(MTP_FORMAT):
                entry(handle, MTP_FORMAT, 0x0004, p16(fmt))
            if want(MTP_SIZE):
                entry(handle, MTP_SIZE, 0x0006, p32(size))
            if want(MTP_FILENAME):
                entry(handle, MTP_FILENAME, 0xFFFF, mtp_string(name))
            if want(MTP_DATE):
                entry(handle, MTP_DATE, 0xFFFF, mtp_string(capture))
            if want(MTP_PROTECTION):
                entry(handle, MTP_PROTECTION, 0x0004, p16(0))
            if want(MTP_PARENT):
                entry(handle, MTP_PARENT, 0x0006, p32(parent))
            if want(MTP_STORAGE):
                entry(handle, MTP_STORAGE, 0x0006, p32(self.storage_id))
        return bytes(out)

    def _direct_metadata(self) -> bytes:
        out = bytearray(p32(1) + p32(len(self.items)))
        for it in self.items:
            cap = it.capture
            year, month, day = int(cap[0:4]), int(cap[4:6]), int(cap[6:8])
            hour, minute, second = int(cap[9:11]), int(cap[11:13]), int(cap[13:15])
            out += p32(it.handle) + p32(it.size) + bytes([0, second, minute, hour, day, month]) + p16(year)
        return bytes(out)


def main():
    parser = argparse.ArgumentParser(description="Mock Nikon PTP/IP camera for NikonST")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=15740)
    parser.add_argument("--media-dir", default=str(ROOT / "media"))
    parser.add_argument("--mode", choices=["direct", "standard"], default="standard", help="standard = camera Wi-Fi AP object model (default); direct = Nikon PC/STA direct-read ops")
    parser.add_argument("--pairing", choices=["digits", "text", "off"], default="off", help="off = camera AP flow (default); digits/text = host pairing for STA/PC modes")
    parser.add_argument("--code", default="4821")
    parser.add_argument("--state-file", default="/tmp/nikonst_mock_state.json")
    parser.add_argument("--reset-pairing", action="store_true")
    parser.add_argument("--throttle-bps", type=int, default=0, help="simulated payload rate in bytes/sec (0 = unlimited)")
    parser.add_argument("--fail-first-range-after", type=int, default=-1, help="drop the link once after N bytes of the first large read")
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()
    media_dir = Path(args.media_dir)
    if not (media_dir / "manifest.json").exists() and not (media_dir.parent / "manifest.json").exists():
        log("manifest.json missing; run prepare_media.py first")
        sys.exit(1)
    camera = MockCamera(args)
    try:
        camera.serve()
    except KeyboardInterrupt:
        log("bye")


if __name__ == "__main__":
    main()
