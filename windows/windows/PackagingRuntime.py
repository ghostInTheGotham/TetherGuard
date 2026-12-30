"""Source/frozen launch paths and bounded, compatible child process creation."""
from contextlib import contextmanager
from pathlib import Path
import os
import subprocess
import sys
import threading

_launch_lock = threading.RLock()

def frozen():
    return bool(getattr(sys, "frozen", False))

def application_dir(script, *, bundled=None, executable=None):
    bundled = frozen() if bundled is None else bundled
    return Path(executable or sys.executable).resolve().parent if bundled else Path(script).resolve().parent

def pairing_path(root, *, bundled=None):
    bundled = frozen() if bundled is None else bundled
    return root / "pairing" / "TetherGuardPairing.exe" if bundled else root / "PrivatePairing.py"

def pairing_available(root, *, bundled=None):
    bundled = frozen() if bundled is None else bundled
    return pairing_path(root, bundled=bundled).is_file() and (
        bundled or (root / "qr_encoder.py").is_file())

def pairing_command(root, *, bundled=None):
    from StartupControl import console_python
    bundled = frozen() if bundled is None else bundled
    path = pairing_path(root, bundled=bundled)
    if not pairing_available(root, bundled=bundled):
        raise OSError("Private pairing files are missing.")
    return [str(path), "--from-companion"] if bundled else [
        console_python(), "-I", str(path), "--from-companion"]

def child_env(*, pairing=False):
    # Do not let an external Windows system program use frozen app DLL paths.
    env = os.environ.copy()
    if frozen():
        bundle = Path(sys._MEIPASS).resolve()
        def outside(path):
            try:
                return not Path(path.strip('"')).resolve().is_relative_to(bundle)
            except (OSError, ValueError):
                return False
        env["PATH"] = os.pathsep.join(p for p in env.get("PATH", "").split(os.pathsep) if p and outside(p))
        if pairing:
            # Pairing is an independent, separately bundled console program.
            env["PYINSTALLER_RESET_ENVIRONMENT"] = "1"
            env.pop("TCL_LIBRARY", None)
            env.pop("TK_LIBRARY", None)
    return env

@contextmanager
def child_dll_search():
    # PyInstaller changes the Windows DLL search directory process-wide.
    # Reset only during a subprocess launch and restore even on errors.
    if os.name != "nt" or not frozen():
        yield
        return
    import ctypes
    with _launch_lock:
        set_dir = ctypes.WinDLL("kernel32", use_last_error=True).SetDllDirectoryW
        set_dir.argtypes = [ctypes.c_wchar_p]
        set_dir.restype = ctypes.c_int
        if not set_dir(None):
            raise OSError("Could not reset bundled DLL search path.")
        try:
            yield
        finally:
            if not set_dir(str(sys._MEIPASS)):
                raise OSError("Could not restore bundled DLL search path.")

def launch_child(args, *, pairing=False, **kwargs):
    if not frozen():
        return subprocess.Popen(args, **kwargs)
    with child_dll_search():
        return subprocess.Popen(args, env=child_env(pairing=pairing), **kwargs)

def run_system(args, *, timeout, check, **kwargs):
    if not frozen():
        return subprocess.run(args, timeout=timeout, check=check, **kwargs)
    # System commands must not see the bundle DLL search directory. Release
    # the process-wide lock as soon as Popen returns, before waiting for I/O.
    capture = kwargs.pop("capture_output", False)
    if capture:
        kwargs["stdout"] = kwargs["stderr"] = subprocess.PIPE
    with launch_child(args, **kwargs) as child:
        try:
            out, err = child.communicate(timeout=timeout)
        except subprocess.TimeoutExpired as exc:
            child.kill()
            exc.stdout, exc.stderr = child.communicate()
            raise
        result = subprocess.CompletedProcess(args, child.returncode, out, err)
        if check:
            result.check_returncode()
        return result
