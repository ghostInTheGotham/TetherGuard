"""Windows-only tray adapter. All Tk and sender operations remain on Tk's thread."""
from dataclasses import dataclass
import queue
import threading
import os
import sys
from pathlib import Path

@dataclass(frozen=True)
class TrayState:
    device: str = ""
    mode: str = "idle"
    has_sender: bool = False
    closing: bool = False

    @property
    def can_pause(self):
        return self.has_sender and not self.closing and self.mode in ("sending", "waiting")
    @property
    def can_resume(self):
        return self.has_sender and not self.closing and self.mode == "paused"
    @property
    def can_stop(self):
        return self.has_sender and not self.closing and self.mode != "stopping"
    @property
    def can_hide(self):
        return not self.closing and self.mode in ("idle", "sending", "waiting", "paused")
    @property
    def title(self):
        label = {
            "idle": "Not monitoring", "waiting": "Waiting for phone",
            "sending": "Monitoring", "paused": "Paused",
            "pausing": "Pausing", "resuming": "Resuming",
            "stopping": "Stopping", "pairing": "Private pairing",
            "checking": "Checking network",
        }.get(self.mode, "Not monitoring")
        return "TetherGuard | " + (self.device or "No identity") + " | " + label


def draw_icon(image_module, draw_module, state):
    """Small original shield glyph; status is also spelled out in tooltip/menu."""
    variant = "Active" if state.mode == "sending" else "Waiting" if state.mode in (
        "paused", "pausing", "resuming", "waiting", "checking") else "Idle"
    root = Path(sys.executable if getattr(sys, "frozen", False) else __file__).resolve().parent
    try:
        with image_module.open(root / ("TetherGuard-Tray-" + variant + ".png")) as icon:
            if icon.size == (64, 64):
                return icon.convert("RGBA")
    except (OSError, ValueError):
        pass
    # Preserve the tested fallback if only a cosmetic file is unavailable.
    image = image_module.new("RGBA", (64, 64), (0, 0, 0, 0))
    d = draw_module.Draw(image)
    fill = "#39c6af" if state.mode == "sending" else "#ffcc80" if state.mode in (
        "paused", "pausing", "resuming", "waiting", "checking") else "#98a7bd"
    d.polygon([(32, 3), (57, 12), (55, 35), (49, 48), (32, 61), (15, 48),
               (9, 35), (7, 12)], fill=fill)
    d.line([(18, 29), (28, 39), (45, 21)], fill="#101827", width=7, joint="curve")
    return image


class TrayController:
    """A pystray event loop in a daemon thread; callbacks only queue commands."""
    def __init__(self, initial, backend=None):
        if backend is None:
            if os.name != "nt":
                raise OSError("Windows tray is required")
            import pystray
            from PIL import Image, ImageDraw
            backend = (pystray, Image, ImageDraw)
        self.backend, self.image_module, self.draw_module = backend
        self.events = queue.Queue()
        self.state = initial
        self.lock = threading.Lock()
        self.closed = threading.Event()
        self.ready = threading.Event()
        self.failed = threading.Event()
        self.thread = None
        self.icon = None

    def snapshot(self):
        with self.lock:
            return self.state

    def command(self, action):
        # Menu action is never a Tk callback. Revalidate on the UI thread too.
        def clicked(_icon, _item):
            if not self.closed.is_set():
                self.events.put((action, None))
        return clicked

    def start(self):
        if self.thread is not None or self.closed.is_set():
            raise RuntimeError("Tray instance already started or closed")
        b = self.backend
        menu = b.Menu(
            b.MenuItem(lambda _: self.snapshot().title, lambda _i, _m: None, enabled=False),
            b.Menu.SEPARATOR,
            b.MenuItem("Open TetherGuard", self.command("open"), default=True),
            b.MenuItem("Pause heartbeats", self.command("pause"), enabled=lambda _: self.snapshot().can_pause),
            b.MenuItem("Resume heartbeats", self.command("resume"), enabled=lambda _: self.snapshot().can_resume),
            b.MenuItem("Stop monitoring", self.command("stop"), enabled=lambda _: self.snapshot().can_stop),
            b.Menu.SEPARATOR,
            b.MenuItem("Exit TetherGuard", self.command("exit")),
        )
        state = self.snapshot()
        self.icon = b.Icon("TetherGuard-" + str(os.getpid()), icon=draw_icon(
            self.image_module, self.draw_module, state), title=state.title, menu=menu)
        self.thread = threading.Thread(target=self._run, daemon=True, name="TetherGuard tray")
        self.thread.start()

    def _setup(self, icon):
        try:
            if self.closed.is_set():
                icon.stop()
                return
            icon.visible = True
            if not icon.visible:
                raise RuntimeError("Tray icon unavailable")
            if self.closed.is_set():
                icon.stop()
                return
            self.ready.set()
            self.events.put(("ready", None))
        except Exception as exc:
            self.failed.set()
            self.events.put(("failed", type(exc).__name__))
            try:
                icon.stop()
            except Exception:
                pass

    def _run(self):
        try:
            self.icon.run(setup=self._setup)
        except Exception as exc:
            if not self.closed.is_set():
                self.failed.set()
                self.events.put(("failed", type(exc).__name__))
        finally:
            self.ready.clear()
            if not self.closed.is_set():
                self.events.put(("ended", None))

    def publish(self, state, force=False):
        with self.lock:
            old, self.state = self.state, state
        if (state == old and not force) or self.closed.is_set() or not self.ready.is_set():
            return
        try:
            self.icon.title = state.title
            if force or state.mode != old.mode:
                self.icon.icon = draw_icon(self.image_module, self.draw_module, state)
            self.icon.update_menu()
        except Exception as exc:
            self.failed.set()
            self.events.put(("failed", type(exc).__name__))

    def close(self, wait=False):
        if self.closed.is_set():
            return
        self.closed.set()
        if self.icon is None:
            return
        def shutdown():
            try:
                self.icon.stop()
            except Exception:
                pass
        closer = threading.Thread(target=shutdown, daemon=True, name="TetherGuard tray close")
        closer.start()
        if wait:
            closer.join(timeout=1.0)
            if self.thread is not None:
                self.thread.join(timeout=0.5)
