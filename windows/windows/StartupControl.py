"""Explicit, current-user Windows sign-in registration. No monitoring control."""
from dataclasses import dataclass
from pathlib import Path
import subprocess
import sys

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
VALUE = "TetherGuardCompanion"

@dataclass(frozen=True)
class Entry:
    data: object
    kind: int

def build_command(script, executable=None, *, bundled=None):
    bundled = bool(getattr(sys, "frozen", False)) if bundled is None else bundled
    exe = Path(executable or sys.executable).resolve(strict=True)
    if bundled:
        if not exe.is_file() or exe.suffix.lower() != ".exe":
            raise ValueError("The packaged TetherGuard executable is missing.")
        args = [str(exe), "--startup"]
    else:
        script = Path(script).resolve(strict=True)
        pythonw = exe.with_name("pythonw.exe")
        if not pythonw.is_file() or not script.is_file():
            raise ValueError("The current Python installation must include pythonw.exe.")
        args = [str(pythonw), str(script), "--startup"]
    # Absolute paths; no shell, no environment expansion, no device/key arguments.
    command = subprocess.list2cmdline(args)
    if len(command.encode("utf-16-le")) // 2 > 260:
        raise ValueError("The startup command exceeds Windows' 260-character limit. Use a shorter installation path.")
    return command

def console_python(executable=None):
    exe = Path(executable or sys.executable)
    if exe.name.lower() == "pythonw.exe":
        console = exe.with_name("python.exe")
        if not console.is_file():
            raise OSError("python.exe missing beside pythonw.exe")
        return str(console)
    return str(exe)

class StartupControl:
    def __init__(self, registry=None):
        if registry is None:
            import winreg
            registry = winreg
        self.reg = registry

    def _read(self, handle):
        try:
            data, kind = self.reg.QueryValueEx(handle, VALUE)
            return Entry(data, kind)
        except FileNotFoundError:
            return None

    def read(self):
        try:
            with self.reg.OpenKey(self.reg.HKEY_CURRENT_USER, RUN_KEY, 0, self.reg.KEY_QUERY_VALUE) as handle:
                return self._read(handle)
        except FileNotFoundError:
            return None

    def matches(self, entry, command):
        return entry == Entry(command, self.reg.REG_SZ)

    def enable(self, command):
        if not isinstance(command, str) or not command or len(command.encode("utf-16-le")) // 2 > 260:
            raise ValueError("Invalid startup command.")
        with self.reg.CreateKeyEx(self.reg.HKEY_CURRENT_USER, RUN_KEY, 0,
                                  self.reg.KEY_QUERY_VALUE | self.reg.KEY_SET_VALUE) as handle:
            current = self._read(handle)
            if current is not None and not self.matches(current, command):
                raise ValueError("A different TetherGuard startup entry exists. Disable it explicitly first.")
            if current is None:
                self.reg.SetValueEx(handle, VALUE, 0, self.reg.REG_SZ, command)
        if not self.matches(self.read(), command):
            raise OSError("Registration could not be verified.")

    def disable(self, expected):
        if expected is None:
            return
        try:
            with self.reg.OpenKey(self.reg.HKEY_CURRENT_USER, RUN_KEY, 0,
                                  self.reg.KEY_QUERY_VALUE | self.reg.KEY_SET_VALUE) as handle:
                current = self._read(handle)
                if current is not None:
                    if current != expected:
                        raise ValueError("The entry changed. Refresh and confirm again.")
                    self.reg.DeleteValue(handle, VALUE)
        except FileNotFoundError:
            pass
        if self.read() is not None:
            raise OSError("Removal could not be verified.")
