"""Tray policy, thread and GUI dispatch fixtures; no Windows shell required."""
from pathlib import Path
import queue
import sys
import threading
import time
from unittest.mock import MagicMock, patch
from PIL import Image, ImageDraw
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "windows"))
import TrayControl as t
import TetherGuardCompanion as g

n = 0
def check(value):
    global n
    assert value
    n += 1

class FakeItem:
    def __init__(self, text, action, **kwargs):
        self.text, self.action, self.kwargs = text, action, kwargs
class FakeMenu:
    SEPARATOR = object()
    def __init__(self, *items):
        self.items = items
class FakeIcon:
    def __init__(self, name, icon, title, menu):
        self.name, self.icon, self.title, self.menu = name, icon, title, menu
        self.visible = False
        self.stop_event = threading.Event()
        self.updates = 0
    def run(self, setup):
        setup(self)
        self.stop_event.wait(5)
    def update_menu(self):
        self.updates += 1
    def stop(self):
        self.stop_event.set()
class FakeBackend:
    Icon = FakeIcon
    Menu = FakeMenu
    MenuItem = FakeItem
class FailingIcon(FakeIcon):
    def run(self, setup):
        raise RuntimeError("simulated tray failure")
class FailingBackend(FakeBackend):
    Icon = FailingIcon

for mode in ("checking", "pairing", "pausing", "resuming", "stopping"):
    check(not t.TrayState("laptop01", mode, True).can_hide)
check(t.TrayState("laptop01", "idle", False).can_hide)
check(t.TrayState("laptop01", "sending", True).can_pause)
check(t.TrayState("laptop01", "waiting", True).can_pause)
check(not t.TrayState("laptop01", "paused", True).can_pause)
check(t.TrayState("laptop01", "paused", True).can_resume)
check(not t.TrayState("laptop01", "idle", False).can_resume)
check(not t.TrayState("laptop01", "sending", True, True).can_pause)
check(not t.TrayState("laptop01", "stopping", True).can_stop)
check("laptop01" in t.TrayState("laptop01", "sending", True).title)
check("Paused" in t.TrayState("laptop02", "paused", True).title)
img = t.draw_icon(Image, ImageDraw, t.TrayState())
check(img.size == (64, 64) and img.mode == "RGBA")

tray = t.TrayController(t.TrayState("laptop01", "sending", True), (FakeBackend, Image, ImageDraw))
tray.start()
check(tray.events.get(timeout=2) == ("ready", None))
check(tray.ready.is_set() and tray.icon.visible)
check(tray.icon.menu.items[2].kwargs["default"])
check(tray.icon.menu.items[3].kwargs["enabled"](None))
check(not tray.icon.menu.items[4].kwargs["enabled"](None))
tray.icon.menu.items[3].action(None, None)
check(tray.events.get(timeout=2) == ("pause", None))
tray.publish(t.TrayState("laptop01", "paused", True))
check("Paused" in tray.icon.title)
check(not tray.icon.menu.items[3].kwargs["enabled"](None))
check(tray.icon.menu.items[4].kwargs["enabled"](None))
check(tray.icon.updates == 1)
tray.publish(t.TrayState("laptop01", "paused", True))
check(tray.icon.updates == 1)
tray.icon.menu.items[4].action(None, None)
check(tray.events.get(timeout=2) == ("resume", None))
tray.close(wait=True)
check(tray.closed.is_set() and not tray.thread.is_alive())
tray.icon.menu.items[4].action(None, None)
check(tray.events.empty())
failed = t.TrayController(t.TrayState(), (FailingBackend, Image, ImageDraw))
failed.start()
check(failed.events.get(timeout=2)[0] == "failed")
check(failed.failed.is_set() and not failed.ready.is_set())
failed.close(wait=True)

# Tk integration fixtures: tray commands are dispatched only from Tk polling.
def fixture():
    app = g.Companion.__new__(g.Companion)
    app.tray = None
    app.tray_hidden = False
    app.hide_pending = False
    app.tray_deadline = 0
    app.mode = "idle"
    app.sender = None
    app.closing = False
    app.pairing_process = None
    app.root = MagicMock()
    app.device = MagicMock()
    app.device.get.return_value = "laptop01"
    app.tray_hint = MagicMock()
    app.controls = MagicMock()
    return app
app = fixture()
candidate = MagicMock()
candidate.ready = threading.Event()
candidate.failed = threading.Event()
candidate.events = queue.Queue()
with patch.object(g, "TrayController", return_value=candidate):
    app.hide_to_tray()
    check(candidate.start.call_count == 1 and app.hide_pending)
    check(not app.root.withdraw.called)
    # A ready report never hides by itself.
    candidate.ready.set()
    candidate.events.put(("ready", None))
    app.tray_poll()
    check(not app.hide_pending and not app.root.withdraw.called)
    app.hide_to_tray()
    check(app.root.withdraw.call_count == 1 and app.tray_hidden)
    candidate.events.put(("open", None))
    app.tray_poll()
    check(app.root.deiconify.call_count == 1 and not app.tray_hidden)
    app.hide_to_tray()
    check(app.tray_hidden)
    candidate.failed.set()
    app.tray_poll()
    check(app.root.deiconify.call_count == 2 and not app.tray_hidden and app.tray is None)
    check(candidate.close.call_count == 1)

# Missing optional modules or icon startup failure must leave the window visible.
app = fixture()
with patch.object(g, "TrayController", side_effect=ImportError("fixture")):
    app.hide_to_tray()
    check(app.tray is None and not app.hide_pending and not app.root.withdraw.called)

# Refuse hiding while private pairing is open.
app = fixture()
app.mode = "pairing"
app.pairing_process = object()
with patch.object(g, "TrayController") as factory:
    app.hide_to_tray()
    check(not factory.called and not app.root.withdraw.called)

# Validate pause/resume/stop commands again against current state, even if
# a previously displayed menu item is stale.
app = fixture()
candidate = MagicMock()
candidate.ready = threading.Event()
candidate.ready.set()
candidate.failed = threading.Event()
candidate.events = queue.Queue()
app.tray = candidate
app.sender = object()
app.mode = "sending"
app.pause_resume = MagicMock()
app.stop = MagicMock()
candidate.events.put(("resume", None))
candidate.events.put(("pause", None))
app.tray_poll()
check(app.pause_resume.call_count == 1)
app.mode = "paused"
candidate.events.put(("pause", None))
candidate.events.put(("resume", None))
app.tray_poll()
check(app.pause_resume.call_count == 2)
candidate.events.put(("stop", None))
app.tray_poll()
check(app.stop.call_count == 1)
app.mode = "stopping"
candidate.events.put(("stop", None))
app.tray_poll()
check(app.stop.call_count == 1)
app.on_close = MagicMock()
candidate.events.put(("exit", None))
app.tray_poll()
check(app.on_close.call_count == 1)

# Exit idle closes pairing pipe and tray, exit active requests sender stop.
app = fixture()
app.close_pairing_pipe = MagicMock()
app.finish_ui = MagicMock()
app.on_close()
check(app.closing and app.finish_ui.call_count == 1)
app = fixture()
app.sender = object()
app.mode = "sending"
app.close_pairing_pipe = MagicMock()
app.stop = MagicMock()
app.on_close()
check(app.closing and app.stop.call_count == 1)
check(app.root.destroy.call_count == 0)
# Tray readiness timeout restores visibility, no auto-hide.
app = fixture()
app.tray = candidate = MagicMock()
candidate.ready = threading.Event()
candidate.failed = threading.Event()
candidate.events = queue.Queue()
app.hide_pending = True
app.tray_deadline = time.monotonic() - 1
app.tray_poll()
check(app.tray is None and not app.hide_pending and not app.root.withdraw.called)
print(f"PASS: {n} system tray policy, fake backend and GUI dispatch assertions.")
