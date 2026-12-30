"""Linux-compatible fixture checks. DPAPI and Windows mutexes require real Windows."""
from pathlib import Path
from unittest.mock import patch, MagicMock
import ctypes as c
import io
import os
import subprocess
import sys
import tempfile

WINDOWS = Path(__file__).resolve().parents[1] / "windows"
sys.path.insert(0, str(WINDOWS))
import PrivatePairing as pair
import TetherGuardCompanion as companion

count = 0
def check(value):
    global count
    assert value
    count += 1

def rejects(fn, error):
    try:
        fn()
    except error:
        check(True)
    else:
        raise AssertionError("Expected rejection")

for value in ("laptop01", "laptop02", "laptop03", "phone01", "abc"):
    check(pair.valid_id(value))
for value in ("a", "laptop001", "CON", "con", "nul", "com1", "lpt9", "../a", "A123", "a b", "", None):
    check(not pair.valid_id(value))
check(not pair.valid_key(bytes(range(32))))
check(not pair.valid_key(bytes(32)))
check(not pair.valid_key(bytes(31)))

# Simulated protected storage and Windows no-replace rename. No real keys.
with tempfile.TemporaryDirectory() as tmp:
    folder = Path(tmp)
    def key_path(device):
        if not pair.valid_id(device):
            raise ValueError
        return folder / (device + ".key")
    def dpapi(data, protect):
        # A reversible fixture only to test storage control flow (NOT encryption).
        if protect:
            return bytearray(b"FIXTURE" + bytes(x ^ 0xA5 for x in data))
        if not data.startswith(b"FIXTURE"):
            raise ValueError
        return bytearray(x ^ 0xA5 for x in data[7:])
    def rename_no_replace(src, dest):
        os.link(src, dest)
        os.unlink(src)

    with patch.object(pair, "key_path", key_path), patch.object(pair, "dpapi", dpapi), patch.object(pair.os, "rename", rename_no_replace):
        rejects(lambda: pair.acquire_key("laptop03", "show"), ValueError)
        check(not key_path("laptop03").exists())
        a = pair.acquire_key("laptop01", "create")
        b = pair.acquire_key("laptop03", "create")
        path = key_path("laptop01")
        before = path.read_bytes()
        check(len(a) == 32 and len(b) == 32 and a != b)
        check(before != a and key_path("laptop03").read_bytes() != b)
        rejects(lambda: pair.acquire_key("laptop01", "create"), FileExistsError)
        check(path.read_bytes() == before)
        check(pair.acquire_key("laptop01", "show") == a)
        check(pair.acquire_key("laptop03", "show") == b)
        check(path.read_bytes() == before)
        # A concurrent creation wins; preserve that credential.
        def race(src, dest):
            Path(dest).write_bytes(b"OTHER")
            rename_no_replace(src, dest)
        with patch.object(pair.os, "rename", race):
            rejects(lambda: pair.acquire_key("phone01", "create"), FileExistsError)
        check(key_path("phone01").read_bytes() == b"OTHER")
        check(not list(folder.glob("tg-stage-*.tmp")))
        rejects(lambda: pair.acquire_key("../a", "create"), ValueError)
        rejects(lambda: pair.acquire_key("laptop03", "invalid"), ValueError)
        check(companion.saved_devices(folder) == ["laptop01", "laptop03", "phone01"])

# Independent QR decode through ZBar. No private QR files saved.
z = c.CDLL("libzbar.so.0")
P = c.c_void_p
U = c.c_uint
def fn(name, rt, *args):
    f = getattr(z, "zbar_" + name)
    f.restype = rt
    f.argtypes = args
    return f

scanner = fn("image_scanner_create", P)()
try:
    for device in ("laptop01", "laptop03", "abc", "phone01", "a1234567"):
        key = bytearray(os.urandom(32))
        m = pair.make_matrix(device, key)
        check(len(m) == 37 and all(len(row) == 37 for row in m))
        n = len(m)
        side = (n + 8) * 6
        pixels = bytes(0 if 4 <= x//6 < n+4 and 4 <= y//6 < n+4 and m[y//6-4][x//6-4] else 255
                       for y in range(side) for x in range(side))
        image = fn("image_create", P)()
        try:
            fn("image_set_format", None, P, c.c_ulong)(image, int.from_bytes(b"Y800", "little"))
            fn("image_set_size", None, P, U, U)(image, side, side)
            fn("image_set_data", None, P, c.c_char_p, c.c_ulong, P)(image, pixels, len(pixels), None)
            check(fn("scan_image", c.c_int, P, P)(scanner, image) == 1)
            sym = fn("image_first_symbol", P, P)(image)
            decoded = fn("symbol_get_data", c.c_char_p, P)(sym).decode()
            check(decoded == "TGPAIR1|" + device + "|" + key.hex())
        finally:
            fn("image_destroy", None, P)(image)
            key[:] = bytes(len(key))
finally:
    fn("image_scanner_destroy", None, P)(scanner)
rejects(lambda: pair.make_matrix("laptop03", bytes(range(32))), ValueError)

# The actual child watchdog terminates on parent pipe EOF.
child = subprocess.Popen([sys.executable, "-c", "import PrivatePairing as p; p.parent_watch()"],
                         cwd=WINDOWS, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
check(child.poll() is None)
child.stdin.close()
check(child.wait(timeout=5) == 3)
check(child.stdout.read() == b"" and child.stderr.read() == b"")

# Main companion blocks pairing outside idle and does not auto-start after exit.
app = companion.Companion.__new__(companion.Companion)
app.sender = object()
app.pairing_process = None
app.mode = "sending"
app.scan_kind = None
app.closing = False
app.own = MagicMock()
app.set_state = MagicMock()
app.load_devices = MagicMock()
with patch.object(companion.subprocess, "Popen") as launch:
    app.open_pairing()
    check(not launch.called)
    app.sender = None
    app.mode = "idle"
    app.scan_kind = "refresh"
    app.open_pairing()
    check(not launch.called)
    app.scan_kind = None
    proc = MagicMock()
    proc.stdin = io.BytesIO()
    proc.poll.return_value = None
    launch.return_value = proc
    app.open_pairing()
    check(launch.call_count == 1)
    check(launch.call_args.args[0][-1] == "--from-companion")
    check(launch.call_args.kwargs["stdout"] == subprocess.DEVNULL)
    check(launch.call_args.kwargs["stdin"] == subprocess.PIPE)
    app.open_pairing()
    check(launch.call_count == 1)
    proc.returncode = 0
    proc.poll.return_value = 0
    app.pairing_finished()
    check(app.pairing_process is None and app.sender is None)
    check(proc.stdin.closed and app.load_devices.call_count == 1)
    check(app.set_state.call_args.args[0] == "idle")

print(f"PASS: {count} checks; includes independent QR decode, local key preservation, mocked storage, watchdog EOF and companion launch gating.")
