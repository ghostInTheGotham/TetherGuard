"""Private QR pairing process for TetherGuard 15.2. Uses per-user DPAPI."""
import ctypes as c
from ctypes import wintypes as w
import importlib.util
import os
from pathlib import Path
import re
import sys
import threading
from contextlib import contextmanager
import tempfile
from time import monotonic

DEMO = bytes(range(32))


def valid_id(device):
    return (isinstance(device, str)
            and bool(re.fullmatch(r"[a-z][a-z0-9]{2,7}", device))
            and not re.fullmatch(r"con|prn|aux|nul|com[1-9]|lpt[1-9]", device))


def valid_key(key):
    return len(key) == 32 and key != DEMO and len(set(key)) > 1


class Blob(c.Structure):
    _fields_ = [("size", w.DWORD), ("ptr", c.c_void_p)]


def dpapi(data, protect):
    if os.name != "nt":
        raise OSError("Windows required")
    if not data:
        raise ValueError("Empty data")
    buf = (c.c_ubyte * len(data)).from_buffer(data)
    source, output = Blob(len(data), c.addressof(buf)), Blob()
    crypt32 = c.WinDLL("crypt32", use_last_error=True)
    release = c.WinDLL("kernel32").LocalFree
    release.argtypes, release.restype = [c.c_void_p], c.c_void_p
    if protect:
        fn = crypt32.CryptProtectData
        fn.argtypes = [c.POINTER(Blob), w.LPCWSTR, c.POINTER(Blob), c.c_void_p,
                       c.c_void_p, w.DWORD, c.POINTER(Blob)]
        description = "TetherGuard device key"
    else:
        fn = crypt32.CryptUnprotectData
        fn.argtypes = [c.POINTER(Blob), c.c_void_p, c.POINTER(Blob), c.c_void_p,
                       c.c_void_p, w.DWORD, c.POINTER(Blob)]
        description = None
    fn.restype = w.BOOL
    if not fn(c.byref(source), description, None, None, None, 1, c.byref(output)):
        raise c.WinError(c.get_last_error())
    try:
        if not output.ptr or not 0 < output.size <= 65536:
            raise ValueError("Invalid protected data")
        result = bytearray(output.size)
        c.memmove((c.c_ubyte * output.size).from_buffer(result), output.ptr, output.size)
        return result
    finally:
        if output.ptr:
            c.memset(output.ptr, 0, output.size)
            release(output.ptr)


def key_path(device):
    if os.name != "nt" or not valid_id(device):
        raise ValueError("Unsupported device ID or OS")
    return Path(os.environ["LOCALAPPDATA"]) / "TetherGuard" / (device + ".key")


def read_key(path):
    if path.is_symlink() or not path.is_file():
        raise ValueError("Expected a regular protected key file")
    with path.open("rb") as stream:
        protected = bytearray(stream.read(65537))
    if not 0 < len(protected) <= 65536:
        raise ValueError("Invalid protected file")
    result = dpapi(protected, False)
    if not valid_key(result):
        result[:] = bytes(len(result))
        raise ValueError("Invalid key")
    return result


def create_key(device):
    """Create exactly one new identity; never overwrite or reuse an existing one."""
    path = key_path(device)
    if path.exists() or path.is_symlink():
        raise FileExistsError("A local key already exists. Use Show saved QR instead.")
    path.parent.mkdir(parents=True, exist_ok=True)
    key = bytearray(os.urandom(32))
    temp = None
    try:
        if not valid_key(key):
            raise ValueError("Unexpected random generator output")
        protected = dpapi(key, True)
        # Write a temp file completely, then use Windows rename, which
        # refuses to replace an existing destination. Never overwrite keys.
        with tempfile.NamedTemporaryFile(dir=path.parent, prefix="tg-stage-",
                                         suffix=".tmp", delete=False) as stream:
            temp = Path(stream.name)
            stream.write(protected)
            stream.flush()
            os.fsync(stream.fileno())
        os.rename(temp, path)
        temp = None
        # Verify the actual stored credential can be read by this account.
        checked = read_key(path)
        try:
            if checked != key:
                raise ValueError("Stored key verification failed")
        finally:
            checked[:] = bytes(len(checked))
        return key
    except BaseException:
        key[:] = bytes(len(key))
        raise
    finally:
        if temp is not None:
            try:
                temp.unlink(missing_ok=True)
            except OSError:
                pass


def make_matrix(device, key):
    if not valid_id(device) or not valid_key(key):
        raise ValueError("Invalid device or key")
    if getattr(sys, "frozen", False):
        # Bundled import from the private executable; no external source file.
        import qr_encoder as module
    else:
        # Source mode still uses an explicit sibling path under python -I.
        spec = importlib.util.spec_from_file_location(
            "qr_encoder", Path(__file__).with_name("qr_encoder.py"))
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
    qr = module.QRCode()
    qr.setTypeNumber(5)
    qr.setErrorCorrectLevel(module.ErrorCorrectLevel.M)
    qr.addData("TGPAIR1|" + device + "|" + key.hex())
    qr.make()
    n = qr.getModuleCount()
    return [[bool(qr.isDark(y, x)) for x in range(n)] for y in range(n)]


def acquire_key(device, action):
    if not valid_id(device):
        raise ValueError("Invalid device ID")
    if action == "create":
        return create_key(device)
    if action == "show":
        return read_key(key_path(device))
    raise ValueError("Unknown pairing action")


@contextmanager
def instance_guard(name):
    """Same per-ID guard as the 15.1 sender. Second process fails closed."""
    if os.name != "nt":
        raise OSError("Windows required")
    kernel = c.WinDLL("kernel32", use_last_error=True)
    create = kernel.CreateMutexW
    create.argtypes = [c.c_void_p, w.BOOL, w.LPCWSTR]
    create.restype = w.HANDLE
    close = kernel.CloseHandle
    close.argtypes = [w.HANDLE]
    close.restype = w.BOOL
    c.set_last_error(0)
    handle = create(None, False, name)
    error = c.get_last_error()
    if not handle:
        raise c.WinError(error)
    try:
        if error == 183:
            raise RuntimeError("The pairing window or sender is already running.")
        yield
    finally:
        close(handle)


def scanner_hint(device):
    return ("On the phone, open Settings > Pair primary device, then Scan private pairing QR. In beta.3, use the primary pairing screen."
            if device == "laptop01" else
            "On the phone, open Devices > Pair another device (Trusted devices in beta.3) to scan this private QR.")


def available_ids():
    folder = Path(os.environ["LOCALAPPDATA"]) / "TetherGuard"
    return sorted(p.stem for p in folder.glob("*.key")
                  if p.is_file() and not p.is_symlink() and valid_id(p.stem))


def show_window():
    import tkinter as tk
    from tkinter import ttk, messagebox

    root = tk.Tk()
    root.title("TetherGuard | Private device pairing")
    # Source mode uses -I, so resolve the companion asset without importing anything.
    asset_dir = Path(sys.executable if getattr(sys, "frozen", False) else __file__).resolve().parent
    try:
        root.iconbitmap(default=str(asset_dir / "TetherGuard.ico"))
    except tk.TclError:
        pass
    root.configure(bg="#151515")
    root.resizable(False, False)
    style = ttk.Style(root)
    style.theme_use("clam")
    style.configure("TFrame", background="#151515")
    style.configure("TLabel", background="#151515", foreground="#f1f1f1", font=("Segoe UI", 10))
    style.configure("TButton", font=("Segoe UI", 10), padding=(12, 9),
                    background="#2c2c2c", foreground="#f1f1f1", bordercolor="#484848",
                    lightcolor="#2c2c2c", darkcolor="#2c2c2c", focuscolor="#f1f1f1", focusthickness=2)
    style.map("TButton", background=[("active", "#383838")], bordercolor=[("focus", "#f1f1f1")])
    style.configure("TCombobox", padding=7, fieldbackground="#2c2c2c",
                    foreground="#f1f1f1", background="#2c2c2c", arrowcolor="#f1f1f1",
                    bordercolor="#484848", insertcolor="#f1f1f1")
    root.option_add("*TCombobox*Listbox.background", "#2c2c2c")
    root.option_add("*TCombobox*Listbox.foreground", "#f1f1f1")
    root.option_add("*TCombobox*Listbox.selectBackground", "#f1f1f1")
    root.option_add("*TCombobox*Listbox.selectForeground", "#151515")
    style.configure("Title.TLabel", font=("Segoe UI", 18, "bold"))
    style.configure("Warn.TLabel", foreground="#f1f1f1", font=("Segoe UI", 10, "bold"))
    content = ttk.Frame(root, padding=22)
    content.pack(fill="both", expand=True)
    picked = tk.StringVar(value="")
    output = {"status": 1}
    attempted = False

    ttk.Label(content, text="Private device pairing", style="Title.TLabel").pack(anchor="w")
    ttk.Label(content, text="Stop all monitoring on the phone and every companion first.",
              wraplength=440).pack(anchor="w", pady=(5, 12))
    ttk.Label(content, text="Device ID (3–8 lowercase letters/digits, begins with a letter)").pack(anchor="w")
    field = ttk.Combobox(content, textvariable=picked, values=available_ids(), width=36)
    field.pack(fill="x", pady=(5, 12))
    ttk.Label(content, text="Examples: laptop01, laptop03, phone01", wraplength=440).pack(anchor="w")
    ttk.Label(content, text="A private QR contains a reusable secret. Never share, photograph, or record it.",
              style="Warn.TLabel", wraplength=440).pack(anchor="w", pady=(10, 8))
    buttons = ttk.Frame(content)
    buttons.pack(fill="x", pady=(6, 0))
    buttons.columnconfigure((0, 1), weight=1)

    def close():
        root.destroy()

    def display_qr(device, matrix):
        # Each private QR is rendered in a single-use process. No image files
        # or clipboard entries. Clear the matrix after populating the canvas.
        for widget in content.winfo_children():
            widget.destroy()
        ttk.Label(content, text="PRIVATE KEY — DO NOT SHARE", style="Warn.TLabel").pack(anchor="center")
        ttk.Label(content, text=device, style="Title.TLabel").pack(anchor="center", pady=4)
        n = len(matrix)
        scale = max(3, min(9, (root.winfo_screenheight() - 320) // (n + 8),
                           (root.winfo_screenwidth() - 60) // (n + 8)))
        canvas = tk.Canvas(content, width=(n + 8) * scale, height=(n + 8) * scale,
                           bg="white", highlightthickness=0)
        canvas.pack(pady=8)
        for y, row in enumerate(matrix):
            for x, dark in enumerate(row):
                if dark:
                    x0, y0 = (x + 4) * scale, (y + 4) * scale
                    canvas.create_rectangle(x0, y0, x0 + scale, y0 + scale,
                                            fill="black", outline="")
        for row in matrix:
            row[:] = [False] * len(row)
        matrix.clear()
        ttk.Label(content, text=scanner_hint(device), wraplength=440, justify="center").pack(pady=4)
        ttk.Label(content, text="The phone must confirm the import. Closing this window does not revoke the secret.",
                  wraplength=440, justify="center").pack(pady=(2, 4))
        timer = ttk.Label(content, text="")
        timer.pack()
        ttk.Button(content, text="Close private QR", command=close).pack(pady=(8, 0))
        output["status"] = 0
        end = monotonic() + 60

        def tick():
            left = end - monotonic()
            if left <= 0:
                close()
            else:
                timer.configure(text="Window closes in %d s" % int(left + 0.999))
                root.after(200, tick)
        tick()

    def begin(action):
        nonlocal attempted
        if attempted:
            return
        device = picked.get()
        if not valid_id(device):
            messagebox.showerror("Invalid device ID", "Use 3–8 lowercase letters/digits, starting with a letter. Reserved Windows names are not allowed.", parent=root)
            return
        path = key_path(device)
        present = path.exists() or path.is_symlink()
        if action == "create" and present:
            messagebox.showinfo("Saved identity", "A local key already exists. Nothing was replaced. Use Show saved QR if you need to pair again.", parent=root)
            return
        if action == "show" and not present:
            messagebox.showinfo("No local key", "This identity has no local key. Use Create new identity only if you intend to create one.", parent=root)
            return
        effect = ("Create a new random key for " if action == "create" else "Display the existing key for ") + device + "."
        if not messagebox.askyesno("Authorize private QR",
                effect + "\n\nStop all phone and PC monitoring first. Use only your own phone and computer. "
                "Turn off screen sharing, recording and remote viewing. The QR contains a reusable secret; "
                "do not copy, photograph or send it. Closing the window does not revoke it. "
                "An existing Android key is not replaced.\n\n" + scanner_hint(device) + "\n\nContinue?",
                default="no", parent=root):
            return
        attempted = True
        try:
            # Hold the per-identity sender mutex until the QR process exits.
            # Keep the guard alive across the Tk event loop.
            guard = instance_guard("Local\\TetherGuardCompanion_" + device)
            guard.__enter__()
        except Exception:
            messagebox.showerror("Pairing unavailable", "This identity may be running or the Windows guard could not be opened. Stop monitoring and reopen the pairing window.", parent=root)
            close()
            return
        guards.append(guard)
        key = None
        try:
            key = acquire_key(device, action)
            matrix = make_matrix(device, key)
        except Exception as exc:
            # Only the error type is exposed. A failed display can leave a new
            # protected key already saved. Never delete or replace it implicitly.
            messagebox.showerror("Pairing unavailable", "Could not prepare the private QR (" + type(exc).__name__ +
                                 "). Existing keys were not replaced. If a new local key was saved, use Show saved QR later.", parent=root)
            close()
            return
        finally:
            if key is not None:
                key[:] = bytes(len(key))
        display_qr(device, matrix)

    ttk.Button(buttons, text="Create new identity", command=lambda: begin("create")).grid(row=0, column=0, sticky="ew", padx=(0, 5))
    ttk.Button(buttons, text="Show saved QR", command=lambda: begin("show")).grid(row=0, column=1, sticky="ew", padx=(5, 0))
    ttk.Button(content, text="Cancel", command=close).pack(fill="x", pady=(10, 0))
    def callback_failed(_type, _value, _trace):
        # Do not leave a private QR on screen after any Tk callback failure.
        output["status"] = 2
        close()

    root.report_callback_exception = callback_failed
    root.protocol("WM_DELETE_WINDOW", close)
    root.bind("<Escape>", lambda _e: close())
    guards = []
    try:
        root.mainloop()
    finally:
        for guard in reversed(guards):
            guard.__exit__(None, None, None)
    return output["status"]


def parent_watch():
    # Parent holds a private stdin pipe. Parent death/close kills this isolated
    # process, including an already displayed QR. No plaintext goes via the pipe.
    try:
        sys.stdin.buffer.read(1)
    except Exception:
        pass
    os._exit(3)


def packaging_check():
    # Fixed synthetic fixture, never read/create a real key or show a QR.
    if not getattr(sys, "frozen", False) or sys.stdin is None:
        return 2
    try:
        # The build sends a fixed sentinel over redirected stdin, then EOF.
        # This proves the console-mode worker really has a usable binary pipe.
        if sys.stdin.buffer.read(2) != b"T":
            return 2
        import tkinter as tk
        matrix = make_matrix("fixture", bytes([33, 44] * 16))
        if not matrix or len(matrix) != 37:
            return 2
        root = tk.Tk()
        root.withdraw()
        try:
            root.iconbitmap(default=str(Path(sys.executable).resolve().parent / "TetherGuard.ico"))
            root.update_idletasks()
        finally:
            root.destroy()
        return 0
    except Exception:
        return 2

def main():
    if sys.argv[1:] == ["--packaging-check"]:
        return packaging_check()
    if os.name != "nt" or sys.argv[1:] != ["--from-companion"]:
        return 2
    threading.Thread(target=parent_watch, daemon=True).start()
    try:
        with instance_guard("Local\\TetherGuardPrivatePairing"):
            return show_window()
    except Exception:
        # Never emit QR payloads or key bytes in an error or traceback.
        return 2


if __name__ == "__main__":
    sys.exit(main())
