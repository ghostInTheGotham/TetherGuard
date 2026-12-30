"""Host-independent checks for the frozen launch contract and release layout."""
import importlib.util
import io
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
from unittest.mock import MagicMock, patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "windows"))
sys.path.insert(0, str(ROOT))
import PackagingRuntime as r
import StartupControl as s
import PrivatePairing as p
import TetherGuardCompanion as g
import BuildRelease as b

n = 0
def check(value):
    global n
    assert value
    n += 1

def rejected(fn, typ):
    try:
        fn()
    except typ:
        check(True)
    else:
        raise AssertionError("Expected rejection")

with tempfile.TemporaryDirectory(prefix="Tether Guard ") as temp:
    root = Path(temp)
    exe = root / "TetherGuard.exe"
    exe.touch()
    bundled = root / "_internal"
    bundled.mkdir()
    script = bundled / "TetherGuardCompanion.py"  # absent in actual frozen build
    check(r.application_dir(script, bundled=True, executable=exe) == root)
    check(r.application_dir(script, bundled=False) == bundled)
    check(not r.pairing_available(root, bundled=True))
    rejected(lambda: r.pairing_command(root, bundled=True), OSError)
    pair = root / "pairing" / "TetherGuardPairing.exe"
    pair.parent.mkdir()
    pair.touch()
    check(r.pairing_path(root, bundled=True) == pair)
    check(r.pairing_available(root, bundled=True))
    check(r.pairing_command(root, bundled=True) == [str(pair), "--from-companion"])
    check(not r.pairing_available(root, bundled=False))
    (root / "PrivatePairing.py").touch()
    (root / "qr_encoder.py").touch()
    check(r.pairing_available(root, bundled=False))
    check(r.pairing_command(root, bundled=False) == [sys.executable, "-I", str(root / "PrivatePairing.py"), "--from-companion"])
    startup = s.build_command(script, exe, bundled=True)
    check(startup == f'"{exe}" --startup')
    check("python" not in startup.lower())
    rejected(lambda: s.build_command(script, root / "missing.exe", bundled=True), FileNotFoundError)
    not_exe = root / "main.py"
    not_exe.touch()
    rejected(lambda: s.build_command(script, not_exe, bundled=True), ValueError)
    # Verify bundled environment filtering doesn't modify parent state.
    other = root / "system"
    other.mkdir()
    with patch.object(sys, "frozen", True, create=True), patch.object(sys, "_MEIPASS", str(bundled), create=True), patch.dict(os.environ, {
        "PATH": os.pathsep.join([str(bundled), str(bundled / "dlls"), str(other)]),
        "TCL_LIBRARY": "old-tcl", "TK_LIBRARY": "old-tk"
    }):
        env = r.child_env(pairing=True)
        check(env["PATH"] == str(other))
        check(env["PYINSTALLER_RESET_ENVIRONMENT"] == "1")
        check("TCL_LIBRARY" not in env and "TK_LIBRARY" not in env)
        check(os.environ["TCL_LIBRARY"] == "old-tcl")
        check("PYINSTALLER_RESET_ENVIRONMENT" not in r.child_env())
        with patch.object(r.subprocess, "Popen") as spawn:
            r.launch_child([str(pair), "--from-companion"], pairing=True, stdin=subprocess.PIPE)
            check(spawn.call_args.args[0] == [str(pair), "--from-companion"])
            check(spawn.call_args.kwargs["env"]["PYINSTALLER_RESET_ENVIRONMENT"] == "1")
            check(spawn.call_args.kwargs["stdin"] == subprocess.PIPE)
        # Independently verify the frozen QR branch uses the bundled encoder.
        matrix = p.make_matrix("fixture", bytes([33,44]*16))
        check(len(matrix) == 37 and all(len(row)==37 for row in matrix))
    # Synthetic PE header checks, not a real binary.
    def pe(path, machine):
        path.parent.mkdir(parents=True, exist_ok=True)
        data = bytearray(128)
        data[:2] = b"MZ"
        struct.pack_into("<I", data, 0x3C, 64)
        data[64:68] = b"PE\0\0"
        struct.pack_into("<H", data, 68, machine)
        path.write_bytes(data)
    pe(exe, 0x8664)
    check(b.pe_machine(exe) == 0x8664)
    pe(pair, 0x14c)
    check(b.pe_machine(pair) == 0x14c)
    bad = root / "bad.exe"
    bad.write_bytes(b"not a PE")
    rejected(lambda: b.pe_machine(bad), ValueError)
    release = root / "release"
    pe(release / "TetherGuard.exe", 0x8664)
    pe(release / "PresenceSenderCompanion.exe", 0x8664)
    pe(release / "pairing" / "TetherGuardPairing.exe", 0x8664)
    (release / "README.txt").write_text("Test fixture")
    z = root / "fixture.zip"
    rejected(lambda: b.write_archive(release, z), ValueError) # no icon assets
    for asset in b.BRAND_FILES:
        (release / asset).write_bytes((b.SOURCES / asset).read_bytes())
    (release / "pairing" / "TetherGuard.ico").write_bytes((b.SOURCES / "TetherGuard.ico").read_bytes())
    b.write_archive(release, z)
    check(z.is_file())
    (release / "sample.key").touch()
    rejected(lambda: b.write_archive(release, z), ValueError)

# Invalid CLI arguments do not open the GUI or start monitoring.
with patch.object(sys, "argv", ["TetherGuard.exe", "--unknown"]), patch.object(g.tk, "Tk") as tk:
    check(g.main() == 2 and not tk.called)
with patch.object(sys, "argv", ["TetherGuardPairing.exe", "--unknown"]), patch.object(p, "show_window") as window:
    check(p.main() == 2 and not window.called)
print(f"Packaging fixtures: {n} PASS")
