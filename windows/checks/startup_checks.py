"""Simulated registry tests and startup/GUI invariants; no real registry changes."""
from pathlib import Path
import sys
import tempfile
from unittest.mock import MagicMock, patch
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "windows"))
import StartupControl as s
import TetherGuardCompanion as g
import TrayControl as t

class Registry:
    HKEY_CURRENT_USER = object()
    KEY_QUERY_VALUE, KEY_SET_VALUE, REG_SZ, REG_EXPAND_SZ = 1, 2, 3, 4
    def __init__(self):
        self.values = {"OtherApp": ("unrelated", self.REG_SZ)}
        self.calls = []
        self.exists = True
    def OpenKey(self, root, path, reserved, access):
        assert root is self.HKEY_CURRENT_USER and path == s.RUN_KEY
        if not self.exists:
            raise FileNotFoundError()
        self.calls.append(("open", access))
        return self
    def CreateKeyEx(self, root, path, reserved, access):
        self.exists = True
        return self.OpenKey(root, path, reserved, access)
    def QueryValueEx(self, handle, name):
        if name not in self.values:
            raise FileNotFoundError()
        return self.values[name]
    def SetValueEx(self, handle, name, reserved, kind, data):
        self.calls.append(("write", name))
        self.values[name] = (data, kind)
    def DeleteValue(self, handle, name):
        self.calls.append(("delete", name))
        del self.values[name]
    def __enter__(self): return self
    def __exit__(self, *args): pass

n = 0
def check(condition):
    global n
    assert condition
    n += 1
def rejects(fn, exc):
    try:
        fn()
    except exc:
        check(True)
    else:
        raise AssertionError("Expected rejection")

r = Registry()
c = s.StartupControl(r)
check(c.read() is None)
check(not any(x[0] in ("write", "delete") for x in r.calls))
r.exists = False
check(c.read() is None)
with tempfile.TemporaryDirectory(prefix="Tether Guard ") as temp:
    folder = Path(temp)
    exe = folder / "python.exe"
    exe.touch()
    script = folder / "TetherGuardCompanion.py"
    script.touch()
    rejects(lambda: s.build_command(script, exe), ValueError)
    pythonw = folder / "pythonw.exe"
    pythonw.touch()
    command = s.build_command(script, exe)
    check(command == f'"{pythonw}" "{script}" --startup')
    check(s.build_command(script, pythonw) == command)
    check(s.console_python(pythonw) == str(exe))
    check(s.console_python(exe) == str(exe))
    rejects(lambda: s.build_command(folder / "missing.py", exe), FileNotFoundError)
    long_dir = folder / ("x" * 220)
    long_dir.mkdir()
    long_script = long_dir / "TetherGuardCompanion.py"
    long_script.touch()
    rejects(lambda: s.build_command(long_script, exe), ValueError)
    c.enable(command)
    check(c.matches(c.read(), command))
    check(r.values["OtherApp"] == ("unrelated", r.REG_SZ))
    before = len([x for x in r.calls if x[0] == "write"])
    c.enable(command)
    check(len([x for x in r.calls if x[0] == "write"]) == before)
    rejects(lambda: c.enable("different install"), ValueError)
    check(c.matches(c.read(), command))
    observed = c.read()
    r.values[s.VALUE] = ("different", r.REG_SZ)
    rejects(lambda: c.disable(observed), ValueError)
    check(c.read() == s.Entry("different", r.REG_SZ))
    r.values[s.VALUE] = (command, r.REG_EXPAND_SZ)
    check(not c.matches(c.read(), command))
    rejects(lambda: c.enable(command), ValueError)
    c.disable(c.read())
    check(c.read() is None)
    check(r.values == {"OtherApp": ("unrelated", r.REG_SZ)})
    c.disable(None)
    check(c.read() is None)
    rejects(lambda: c.enable("x" * 261), ValueError)
    exe.unlink()
    rejects(lambda: s.console_python(pythonw), OSError)

# Refuse to enter the startup settings during an active or changing session.
for mode in ("sending", "waiting", "paused", "checking", "pairing", "stopping"):
    fixture = MagicMock()
    fixture.sender = fixture.pairing_process = fixture.scan_kind = None
    fixture.mode = mode
    fixture.closing = fixture.hide_pending = False
    with patch.object(g.tk, "Toplevel") as window:
        g.Companion.open_startup(fixture)
        check(not window.called)
check(not t.TrayState("laptop01", "startup_settings", False).can_hide)

# Constructor starts only idle UI/setup and a read-only refresh.
with patch.object(g.tk, "PhotoImage"), \
     patch.object(g.tk, "StringVar", side_effect=lambda **kw: MagicMock()), \
     patch.object(g.tk, "BooleanVar", side_effect=lambda **kw: MagicMock()), \
     patch.object(g.Companion, "style"), patch.object(g.Companion, "build"), \
     patch.object(g.Companion, "load_devices"), patch.object(g.Companion, "scan") as scan, \
     patch.object(g, "Sender") as sender, patch.object(g, "StartupControl") as registry:
    app = g.Companion(MagicMock())
    check(app.mode == "idle" and app.sender is None and app.sent == 0)
    check(not sender.called and not registry.called)
    scan.assert_called_once_with("refresh")
    check(True)

print(f"Startup and fail-closed UI fixtures: {n} PASS")
