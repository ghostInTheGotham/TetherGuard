"""Headless Stage 19.6 presentation/interaction fixtures; not a Windows rendering test."""
from contextlib import ExitStack
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch
import queue
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "windows"))
import TetherGuardCompanion as g

count = 0
def check(condition, description):
    global count
    assert condition, description
    count += 1
    print(f"PASS {count}: {description}")

class Variable:
    def __init__(self, value="", **_kwargs):
        self.value = value
    def get(self):
        return self.value
    def set(self, value):
        self.value = value

class Widget:
    items = []
    def __init__(self, parent=None, **kw):
        self.parent = parent
        self.options = dict(kw)
        self.geometry = {}
        self.bindings = {}
        self.index = -1
        self.tk = MagicMock()
        self.tk.call.return_value = 1.33
        Widget.items.append(self)
    def configure(self, **kw):
        self.options.update(kw)
    def cget(self, key):
        return self.options.get(key)
    def __setitem__(self, key, value):
        self.options[key] = value
    def __getitem__(self, key):
        return self.options[key]
    def grid(self, **kw):
        self.geometry.update(kw)
    def pack(self, **kw):
        self.geometry.update(kw)
    def bind(self, event, callback, **_kw):
        self.bindings[event] = callback
    def current(self, index=None):
        if index is None:
            return self.index
        self.index = index
        self.options["textvariable"].set(self.options["values"][index])
    def create_window(self, *_args, **kw):
        self.options["window"] = kw["window"]
        return 1
    def itemconfigure(self, _item, **kw):
        self.options.update(kw)
    def __getattr__(self, key):
        # Non-semantic geometry and style calls, not application callbacks.
        if key in {"title", "geometry", "minsize", "protocol", "after", "grid_columnconfigure",
                   "grid_rowconfigure", "columnconfigure", "rowconfigure", "option_add", "yview", "set"}:
            return MagicMock()
        raise AttributeError(key)

# Widget.geometry is a record, so the root supplies a real callable here.
root = Widget()
root.geometry = MagicMock()
root.iconbitmap = MagicMock()

route = g.Route(1, "Wi-Fi", "Test hotspot", "192.168.43.2", "192.168.43.1", 24)
helper = MagicMock()
helper.is_file.return_value = True
with ExitStack() as stack:
    for name in ["Frame", "Canvas"]:
        stack.enter_context(patch.object(g.tk, name, side_effect=Widget))
    for name in ["Frame", "Label", "Button", "Combobox", "Checkbutton", "Separator", "Scrollbar"]:
        stack.enter_context(patch.object(g.ttk, name, side_effect=Widget))
    stack.enter_context(patch.object(g.ttk, "Style"))
    stack.enter_context(patch.object(g.tk, "StringVar", side_effect=Variable))
    photo = stack.enter_context(patch.object(g.tk, "PhotoImage"))
    stack.enter_context(patch.object(g.tk, "BooleanVar", side_effect=Variable))
    stack.enter_context(patch.object(g, "HELPER", helper))
    stack.enter_context(patch.object(g, "pairing_available", return_value=True))
    scan = stack.enter_context(patch.object(g.Companion, "scan"))
    stack.enter_context(patch.object(g.Companion, "load_devices"))
    sender = stack.enter_context(patch.object(g, "Sender"))
    app = g.Companion(root)
    check(root.iconbitmap.call_args.kwargs["default"].endswith("TetherGuard.ico"), "Branded Windows title icon requested")
    check(photo.call_args.kwargs["file"].endswith("TetherGuard-Mark.png") and app.brand_photo is photo.return_value,
          "Header logo loaded and retained")
    check(app.mode == "idle" and not app.own.get() and not sender.called, "Fresh dashboard does not start the sender or authorize ownership")
    scan.assert_called_once_with("refresh")
    check(app.start_button.cget("state") == "disabled", "Start disabled initially")
    check(app.pause_button.cget("state") == app.stop_button.cget("state") == "disabled", "Pause/stop disabled initially")
    expected = {
        "start_button": "start", "pause_button": "pause_resume", "stop_button": "stop",
        "pair_button": "open_pairing", "refresh_button": "refresh", "startup_button": "open_startup",
        "hide_button": "hide_to_tray", "confirm_box": "controls",
    }
    for widget, method in expected.items():
        # Original control handlers are bound directly (no mock-only UI state).
        check(getattr(app, widget).cget("command") == getattr(app, method), f"{widget} invokes the existing {method} handler")
    check(app.device_box.bindings["<<ComboboxSelected>>"] == app.selection_changed, "Device changes use existing consent reset")
    check(app.adapter_box.bindings["<<ComboboxSelected>>"] == app.selection_changed, "Network changes use existing consent reset")
    app.device_box["values"] = ["laptop01"]
    app.device_box.current(0)
    app.routes = [route]
    app.adapter_box["values"] = [route.label]
    app.adapter_box.current(0)
    app.selection_changed()
    check(not app.own.get() and app.start_button.cget("state") == "disabled", "Route selection alone cannot start")
    app.own.set(True)
    app.controls()
    check(app.start_button.cget("state") == "normal", "Valid explicit selection and authorization enable Start")
    check(not sender.called, "Enabling the button does not start monitoring")
    canvas = next(w for w in Widget.items if "window" in w.options)
    arrange = canvas.bindings["<Configure>"]
    device_box, adapter_box, start_button = app.device_box, app.adapter_box, app.start_button
    for width in (960, 560, 960):
        arrange(SimpleNamespace(width=width))
        check(canvas.options["width"] == width, f"Responsive canvas uses viewport width {width}")
        check(app.device_box is device_box and app.adapter_box is adapter_box and app.start_button is start_button,
              "Resize preserves widget instances")
        check(app.device.get() == "laptop01" and app.selected_route() == route and app.own.get(),
              "Resize preserves selection and current authorization")
    app.selection_changed()
    check(not app.own.get() and app.start_button.cget("state") == "disabled", "Changing selection clears authorization")
    app.own.set(True)
    app.scan_kind = "refresh"
    app.controls()
    check(app.start_button.cget("state") == "disabled", "Start disabled during network scan")
    app.scan_kind = None
    app.sender = sender.return_value
    app.mode = "sending"
    app.controls()
    check(app.start_button.cget("state") == "disabled" and app.pause_button.cget("state") == "normal" and app.stop_button.cget("state") == "normal",
          "Active monitoring shows the original pause/stop controls")
    check(all(w.cget("state") == "disabled" for w in (app.pair_button, app.startup_button, app.device_box, app.adapter_box)),
          "Identity, route, pairing and startup locked while active")
    app.mode = "paused"
    app.controls()
    check(app.pause_button.cget("text") == "Resume", "Paused mode shows Resume")
    app.mode = "stopping"
    app.controls()
    check(app.pause_button.cget("state") == app.stop_button.cget("state") == "disabled", "Stopping locks repeated control requests")
    app.event("exit", 0)
    check(app.mode == "idle" and app.sender is None and not app.own.get(), "Sender exit restores idle and revokes authorization")
    check(app.start_button.cget("state") == "disabled", "No automatic restart after sender exit")
    check(any("never switches off" in w.options.get("text", "") for w in Widget.items), "Consumer manual-only shutdown disclosure present")
    check(all(color[1:3] == color[3:5] == color[5:7] for color in
              [app.BG, app.PANEL, app.PANEL2, app.TEXT, app.MUTED, app.LINE]), "Matching monochrome dashboard palette")
    check(g.VERSION == "0.1.0-beta.4", "Beta candidate version is correct")
print(f"Beta.4 UI contract: {count} PASS (headless widget fixtures).")
