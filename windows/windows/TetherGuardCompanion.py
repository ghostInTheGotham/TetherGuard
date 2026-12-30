"""TetherGuard Windows companion 19.7 — unified branding."""
import ipaddress
import json
import os
from pathlib import Path
import queue
import re
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
import tkinter as tk
from tkinter import ttk, messagebox
from TrayControl import TrayController, TrayState
from StartupControl import StartupControl, build_command
from PackagingRuntime import application_dir, pairing_available, pairing_command, launch_child, run_system, frozen

VERSION = "0.1.0-beta.4"
SCAN_TIMEOUT = 8
WATCH_INTERVAL = 3
ROOT = application_dir(__file__)
HELPER = ROOT / "PresenceSenderCompanion.exe"
ID_PATTERN = re.compile(r"[a-z][a-z0-9]{2,7}\Z")
RESERVED = re.compile(r"con|prn|aux|nul|com[1-9]|lpt[1-9]")
PRIVATE = [ipaddress.IPv4Network(x) for x in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")]

def valid_device(s):
    return isinstance(s, str) and bool(ID_PATTERN.fullmatch(s)) and not RESERVED.fullmatch(s)

def saved_devices(folder):
    # Inspect names only. DPAPI access is isolated in the C++ sender or private QR process.
    if not folder.is_dir():
        return []
    return sorted(p.stem for p in folder.glob("*.key")
                  if p.is_file() and not p.is_symlink() and valid_device(p.stem))

@dataclass(frozen=True)
class Route:
    index: int
    alias: str
    profile: str
    local: str
    gateway: str
    prefix: int
    @property
    def label(self):
        return f"{self.alias}  |  {self.profile or 'Unnamed network'}  |  {self.gateway}"

def private(ip):
    return any(ip in subnet for subnet in PRIVATE)

def parse_routes(raw):
    if isinstance(raw, dict):
        raw = [raw]
    if not isinstance(raw, list):
        raise ValueError("Unexpected network configuration")
    routes = []
    for row in raw:
        try:
            if not isinstance(row, dict):
                continue
            if row.get("status") != "Up":
                continue
            local = ipaddress.IPv4Address(row["local"])
            gateway = ipaddress.IPv4Address(row["gateway"])
            prefix = int(row["prefix"])
            if not 1 <= prefix <= 30:
                continue
            subnet = ipaddress.IPv4Network((local, prefix), strict=False)
            if not (private(local) and private(gateway) and gateway in subnet and
                    local != gateway and local not in (subnet.network_address, subnet.broadcast_address) and
                    gateway not in (subnet.network_address, subnet.broadcast_address)):
                continue
            index = int(row["index"])
            alias = str(row["alias"])
            profile = str(row.get("profile") or "")
            if index <= 0 or not alias.strip() or not profile.strip():
                continue
            route = Route(index, alias, profile, str(local), str(gateway), prefix)
            if route not in routes:
                routes.append(route)
        except (ValueError, TypeError, KeyError, OverflowError):
            continue
    # Do not accept conflicting rows for one interface.
    routes = [r for r in routes if sum(x.index == r.index for x in routes) == 1]
    # Sort Wi-Fi-looking names first; selection remains manual.
    return sorted(routes, key=lambda r: (
        not any(x in r.alias.lower() for x in ("wifi", "wi-fi", "wireless", "wlan")), r.alias, r.index, r.local))

# Use only local, supported WinRT and .NET networking APIs. No CIM
# Get-NetIPConfiguration, no localized text parsing, no fixed gateway.
# Require an active profile mapped to the same adapter GUID.
NETWORK_QUERY = r"""
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
$info = [Windows.Networking.Connectivity.NetworkInformation,Windows.Networking.Connectivity,ContentType=WindowsRuntime]
$profiles = @($info::GetConnectionProfiles())
$preferred = $info::GetInternetConnectionProfile()
if ($null -ne $preferred) { $profiles += $preferred }
$profileById = @{}
foreach ($p in $profiles) {
    if ($null -eq $p -or $null -eq $p.NetworkAdapter) { continue }
    if ($p.GetNetworkConnectivityLevel().ToString() -eq 'None') { continue }
    $name = [string]$p.ProfileName
    if ([string]::IsNullOrWhiteSpace($name)) { continue }
    $id = ([guid]$p.NetworkAdapter.NetworkAdapterId).ToString('D')
    if (-not $profileById.ContainsKey($id)) { $profileById[$id] = @() }
    if ($profileById[$id] -cnotcontains $name) { $profileById[$id] += $name }
}
$items = @()
foreach ($n in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
    if ($n.OperationalStatus.ToString() -ne 'Up') { continue }
    if (-not $n.Supports([System.Net.NetworkInformation.NetworkInterfaceComponent]::IPv4)) { continue }
    try { $id = ([guid]$n.Id).ToString('D') } catch { continue }
    if (-not $profileById.ContainsKey($id) -or $profileById[$id].Count -ne 1) { continue }
    $props = $n.GetIPProperties()
    $addr = @($props.UnicastAddresses | Where-Object {
        $_.Address.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork
    })
    $gate = @($props.GatewayAddresses | Where-Object {
        $_.Address.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork
    })
    if ($addr.Count -ne 1 -or $gate.Count -ne 1) { continue }
    $v4 = $props.GetIPv4Properties()
    if ($null -eq $v4 -or $null -eq $addr[0].IPv4Mask) { continue }
    $bits = -join @($addr[0].IPv4Mask.GetAddressBytes() | ForEach-Object {
        [Convert]::ToString([int]$_, 2).PadLeft(8, '0')
    })
    if ($bits -notmatch '^1+0+$') { continue }
    $prefix = $bits.IndexOf('0')
    $items += [pscustomobject]@{
        index = [int]$v4.Index
        alias = [string]$n.Name
        profile = [string]($profileById[$id][0])
        status = 'Up'
        local = $addr[0].Address.ToString()
        prefix = [int]$prefix
        gateway = $gate[0].Address.ToString()
    }
}
ConvertTo-Json -InputObject @($items) -Compress -Depth 3
"""

def windows_no_window():
    return getattr(subprocess, "CREATE_NO_WINDOW", 0)

def network_routes():
    # Use the inbox Windows PowerShell executable; never evaluate a network name.
    ps = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "WindowsPowerShell" / "v1.0" / "powershell.exe"
    try:
        result = run_system([str(ps), "-NoProfile", "-NonInteractive", "-Command", NETWORK_QUERY],
                                capture_output=True, timeout=SCAN_TIMEOUT, check=True, creationflags=windows_no_window())
    except subprocess.CalledProcessError as exc:
        detail = (exc.stderr or b"").decode("utf-8", errors="replace").strip()
        raise ValueError(f"Windows network query failed (exit {exc.returncode}): {detail[:600]}") from None
    return parse_routes(json.loads(result.stdout.decode("utf-8-sig")))

def helper_event(line):
    """Only fixed status tokens may drive GUI state; all other text is diagnostic."""
    if line in ("TGSTATUS|waiting", "TGSTATUS|challenge", "TGSTATUS|paused",
                "TGSTATUS|resuming", "TGSTATUS|stopped"):
        return line.split("|")[1], None
    match = re.fullmatch(r"TGSTATUS\|sent\|([0-9]{1,20})", line)
    if match:
        return "sent", int(match[1])
    if line.startswith("[FAIL] "):
        return "error", line[7:][:200]
    return "log", None

class Sender:
    def __init__(self, binary, device, route):
        if not valid_device(device):
            raise ValueError("Invalid device ID")
        self.events = queue.Queue()
        self.process = launch_child(
            [str(binary), "--companion", device, route.gateway, route.local],
            cwd=str(binary.parent), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, creationflags=windows_no_window(),
            bufsize=0)
        self.thread = threading.Thread(target=self._read, daemon=True)
        self.thread.start()

    def _read(self):
        try:
            for raw in iter(self.process.stdout.readline, b""):
                line = raw.decode("utf-8", errors="replace").strip()
                event, value = helper_event(line)
                if event != "log":
                    self.events.put((event, value))
        finally:
            self.process.stdout.close()
            self.events.put(("exit", self.process.wait()))

    def command(self, value):
        if value not in (b"P", b"R", b"Q"):
            raise ValueError("Unknown control")
        if self.process.poll() is not None:
            return False
        try:
            self.process.stdin.write(value)
            self.process.stdin.flush()
            return True
        except (OSError, ValueError):
            return False

    def close_input(self):
        if self.process.stdin and not self.process.stdin.closed:
            self.process.stdin.close()

class Companion:
    BG = "#151515"
    PANEL = "#202020"
    PANEL2 = "#2c2c2c"
    TEXT = "#f1f1f1"
    MUTED = "#bdbdbd"
    LINE = "#484848"

    def __init__(self, root):
        self.root = root
        self.root.title("TetherGuard | Windows companion")
        # The OS owns the title bar; a real ICO replaces Tk's default feather.
        try:
            self.root.iconbitmap(default=str(ROOT / "TetherGuard.ico"))
        except tk.TclError:
            pass  # A damaged/missing cosmetic asset must not affect monitoring.
        self.brand_photo = None
        try:
            self.brand_photo = tk.PhotoImage(master=self.root, file=str(ROOT / "TetherGuard-Mark.png"))
        except tk.TclError:
            pass
        self.root.geometry("1000x660")
        self.root.minsize(640, 460)
        self.root.configure(bg=self.BG)
        self.root.protocol("WM_DELETE_WINDOW", self.on_close)
        self.sender = None
        self.pairing_process = None
        self.tray = None
        self.tray_hidden = False
        self.hide_pending = False
        self.tray_deadline = 0
        self.running_route = None
        self.routes = []
        self.mail = queue.Queue()
        self.scan_kind = None
        self.stop_at = 0
        self.next_watch = 0
        self.mode = "idle"
        self.sent = 0
        self.closing = False
        self.exit_reason = ""
        self.device = tk.StringVar()
        self.adapter = tk.StringVar()
        self.own = tk.BooleanVar(value=False)
        self.status_text = tk.StringVar(value="Not monitoring")
        self.status_detail = tk.StringVar(value="Connect to your phone’s hotspot and select a saved identity.")
        self.network_info = tk.StringVar(value="Scan connected networks to continue.")
        self.sent_text = tk.StringVar(value="0")
        self.challenge_text = tk.StringVar(value="Not verified")
        self.tray_hint = tk.StringVar(value="")
        self.style()
        self.build()
        self.load_devices()
        self.scan("refresh")
        self.root.after(100, self.tick)

    def style(self):
        s = ttk.Style(self.root)
        s.theme_use("clam")
        s.configure(".", background=self.BG, foreground=self.TEXT, font=("Segoe UI", 10))
        s.configure("TFrame", background=self.BG)
        s.configure("Panel.TFrame", background=self.PANEL, relief="flat")
        s.configure("TLabel", background=self.BG, foreground=self.TEXT)
        s.configure("Title.TLabel", font=("Segoe UI", 23, "bold"))
        s.configure("Muted.TLabel", foreground=self.MUTED, background=self.BG)
        s.configure("Small.TLabel", foreground=self.MUTED, background=self.BG, font=("Segoe UI", 9))
        s.configure("Panel.TLabel", background=self.PANEL, foreground=self.TEXT)
        s.configure("PanelMuted.TLabel", background=self.PANEL, foreground=self.MUTED)
        s.configure("Section.TLabel", background=self.PANEL, foreground=self.TEXT, font=("Segoe UI", 15, "bold"))
        s.configure("PanelStatus.TLabel", background=self.PANEL, foreground=self.TEXT, font=("Segoe UI", 22, "bold"))
        s.configure("Metric.TLabel", background=self.PANEL, foreground=self.TEXT, font=("Segoe UI", 18, "bold"))
        s.configure("TSeparator", background=self.LINE)
        s.configure("TButton", padding=(13, 9), background=self.PANEL2, foreground=self.TEXT,
                    bordercolor=self.LINE, lightcolor=self.PANEL2, darkcolor=self.PANEL2, borderwidth=1,
                    focusthickness=2, focuscolor=self.TEXT)
        s.map("TButton", background=[("pressed", "#454545"), ("active", "#383838"), ("disabled", "#222222")],
              foreground=[("disabled", "#949494")], bordercolor=[("focus", self.TEXT), ("disabled", "#333333")])
        s.configure("Accent.TButton", background=self.TEXT, foreground=self.BG,
                    lightcolor=self.TEXT, darkcolor=self.TEXT, font=("Segoe UI", 11, "bold"), focuscolor="#1b1b1b")
        s.map("Accent.TButton", background=[("pressed", "#c7c7c7"), ("active", "#dddddd"), ("disabled", "#303030")],
              foreground=[("disabled", "#a3a3a3"), ("!disabled", self.BG)],
              bordercolor=[("focus", "#aaaaaa"), ("disabled", "#414141")])
        s.configure("TCombobox", padding=8, fieldbackground=self.PANEL2, foreground=self.TEXT,
                    background=self.PANEL2, arrowcolor=self.TEXT, bordercolor=self.LINE,
                    lightcolor=self.PANEL2, darkcolor=self.PANEL2, selectbackground=self.PANEL2,
                    selectforeground=self.TEXT, insertcolor=self.TEXT)
        s.map("TCombobox", fieldbackground=[("readonly", self.PANEL2), ("disabled", self.PANEL)],
              foreground=[("readonly", self.TEXT), ("disabled", self.MUTED)],
              selectbackground=[("readonly", self.PANEL2)], selectforeground=[("readonly", self.TEXT)],
              bordercolor=[("focus", self.TEXT)])
        self.root.option_add("*TCombobox*Listbox.background", self.PANEL2)
        self.root.option_add("*TCombobox*Listbox.foreground", self.TEXT)
        self.root.option_add("*TCombobox*Listbox.selectBackground", self.TEXT)
        self.root.option_add("*TCombobox*Listbox.selectForeground", self.BG)
        s.configure("Panel.TCheckbutton", background=self.PANEL, foreground=self.TEXT,
                    indicatorcolor=self.PANEL2, indicatorforeground=self.TEXT, focuscolor=self.TEXT,
                    padding=(0, 4))
        s.map("Panel.TCheckbutton", background=[("active", self.PANEL)],
              foreground=[("disabled", self.MUTED)], indicatorcolor=[("selected", self.TEXT)],
              indicatorforeground=[("selected", self.BG)])
        s.configure("Vertical.TScrollbar", background=self.PANEL2, troughcolor=self.BG,
                    bordercolor=self.BG, arrowcolor=self.MUTED, lightcolor=self.PANEL2, darkcolor=self.PANEL2)

    def build(self):
        # Keep one instance of every control; responsive layout only moves
        # containers, never resets the device, route, authorization or sender.
        self.root.grid_columnconfigure(0, weight=1)
        self.root.grid_rowconfigure(1, weight=1)
        header = ttk.Frame(self.root, padding=(24, 18, 24, 12))
        header.grid(row=0, column=0, sticky="ew")
        header.columnconfigure(0, weight=1)
        brand = ttk.Frame(header)
        brand.grid(row=0, column=0, rowspan=2, sticky="w")
        if self.brand_photo is not None:
            ttk.Label(brand, image=self.brand_photo).grid(row=0, column=0, rowspan=2, sticky="w", padx=(0, 10))
        ttk.Label(brand, text="TetherGuard", style="Title.TLabel").grid(row=0, column=1, sticky="w")
        ttk.Label(brand, text="Windows companion  ·  " + VERSION, style="Small.TLabel").grid(row=1, column=1, sticky="w")
        header_actions = ttk.Frame(header)
        header_actions.grid(row=0, column=1, rowspan=2, sticky="e", padx=(8, 0))
        self.startup_button = ttk.Button(header_actions, text="Startup settings", command=self.open_startup)
        self.startup_button.pack(side="left", padx=(0, 8))
        self.hide_button = ttk.Button(header_actions, text="Hide to tray", command=self.hide_to_tray)
        self.hide_button.pack(side="left")
        header_layout = {"narrow": None}
        def arrange_header(event):
            if event.widget is not header:
                return
            # Keep long tray-ready text and title readable at large font scales.
            narrow = event.width < max(680, int(float(self.root.tk.call("tk", "scaling")) * 430))
            if header_layout["narrow"] == narrow:
                return
            header_layout["narrow"] = narrow
            if narrow:
                header_actions.grid(row=2, column=0, columnspan=2, rowspan=1, sticky="w", padx=0, pady=(10, 0))
            else:
                header_actions.grid(row=0, column=1, columnspan=1, rowspan=2, sticky="e", padx=(8, 0), pady=0)
        header.bind("<Configure>", arrange_header)

        # Keep actions and content usable on shorter/high-DPI displays.
        viewport = ttk.Frame(self.root, padding=(24, 0, 12, 0))
        viewport.grid(row=1, column=0, sticky="nsew")
        viewport.columnconfigure(0, weight=1)
        viewport.rowconfigure(0, weight=1)
        canvas = tk.Canvas(viewport, background=self.BG, highlightthickness=0, borderwidth=0)
        canvas.grid(row=0, column=0, sticky="nsew")
        scrollbar = ttk.Scrollbar(viewport, orient="vertical", command=canvas.yview, takefocus=True)
        scrollbar.grid(row=0, column=1, sticky="ns", padx=(7, 0))
        canvas.configure(yscrollcommand=scrollbar.set)
        body = ttk.Frame(canvas, padding=(0, 0, 2, 12))
        window = canvas.create_window(0, 0, window=body, anchor="nw")
        body.columnconfigure(0, weight=1)
        body.columnconfigure(1, weight=1)

        tray_label = ttk.Label(body, textvariable=self.tray_hint, style="Small.TLabel", wraplength=650)
        tray_label.grid(row=0, column=0, columnspan=2, sticky="ew", pady=(0, 8))
        def card():
            outline = tk.Frame(body, bg=self.LINE, padx=1, pady=1)
            content = ttk.Frame(outline, padding=18, style="Panel.TFrame")
            content.pack(fill="both", expand=True)
            content.columnconfigure(0, weight=1)
            return outline, content

        status_card, status = card()
        ttk.Label(status, text="Monitoring", style="Section.TLabel").grid(row=0, column=0, sticky="w")
        ttk.Separator(status).grid(row=1, column=0, sticky="ew", pady=(11, 14))
        title = ttk.Label(status, textvariable=self.status_text, style="PanelStatus.TLabel")
        title.grid(row=2, column=0, sticky="ew")
        self.detail = ttk.Label(status, textvariable=self.status_detail, style="PanelMuted.TLabel", wraplength=360)
        self.detail.grid(row=3, column=0, sticky="ew", pady=(6, 17))
        metrics = ttk.Frame(status, style="Panel.TFrame")
        metrics.grid(row=4, column=0, sticky="ew", pady=(0, 14))
        metrics.columnconfigure(0, weight=1)
        metrics.columnconfigure(1, weight=1)
        ttk.Label(metrics, text="Heartbeats sent", style="PanelMuted.TLabel").grid(row=0, column=0, sticky="w")
        ttk.Label(metrics, text="Phone challenge", style="PanelMuted.TLabel").grid(row=0, column=1, sticky="w", padx=(8, 0))
        ttk.Label(metrics, textvariable=self.sent_text, style="Metric.TLabel").grid(row=1, column=0, sticky="w")
        ttk.Label(metrics, textvariable=self.challenge_text, style="Metric.TLabel").grid(row=1, column=1, sticky="w", padx=(8, 0))
        ttk.Separator(status).grid(row=5, column=0, sticky="ew", pady=(0, 14))
        self.start_button = ttk.Button(status, text="Start monitoring", style="Accent.TButton", command=self.start)
        self.start_button.grid(row=6, column=0, sticky="ew", pady=(0, 8))
        actions = ttk.Frame(status, style="Panel.TFrame")
        actions.grid(row=7, column=0, sticky="ew")
        actions.columnconfigure((0, 1), weight=1)
        self.pause_button = ttk.Button(actions, text="Pause", command=self.pause_resume)
        self.pause_button.grid(row=0, column=0, sticky="ew", padx=(0, 4))
        self.stop_button = ttk.Button(actions, text="Stop", command=self.stop)
        self.stop_button.grid(row=0, column=1, sticky="ew", padx=(4, 0))
        evidence = ttk.Label(status, text="Sent heartbeats do not prove receipt. Check active presence on your phone.",
                             style="PanelMuted.TLabel", wraplength=360)
        evidence.grid(row=8, column=0, sticky="ew", pady=(14, 0))

        connection_card, connection = card()
        ttk.Label(connection, text="Connection", style="Section.TLabel").grid(row=0, column=0, sticky="w")
        ttk.Separator(connection).grid(row=1, column=0, sticky="ew", pady=(11, 14))
        ttk.Label(connection, text="Local device identity", style="Panel.TLabel").grid(row=2, column=0, sticky="w")
        self.device_box = ttk.Combobox(connection, state="readonly", textvariable=self.device, width=12)
        self.device_box.grid(row=3, column=0, sticky="ew", pady=(5, 8))
        device_actions = ttk.Frame(connection, style="Panel.TFrame")
        device_actions.grid(row=4, column=0, sticky="ew", pady=(0, 16))
        device_actions.columnconfigure(0, weight=1)
        pair_note = ttk.Label(device_actions, text="Manage private identities", style="PanelMuted.TLabel")
        pair_note.grid(row=0, column=0, sticky="w")
        self.pair_button = ttk.Button(device_actions, text="Device pairing", command=self.open_pairing)
        self.pair_button.grid(row=1, column=0, sticky="ew", pady=(4, 0))
        ttk.Label(connection, text="Hotspot network / gateway", style="Panel.TLabel").grid(row=5, column=0, sticky="w")
        row = ttk.Frame(connection, style="Panel.TFrame")
        row.grid(row=6, column=0, sticky="ew", pady=(5, 6))
        row.columnconfigure(0, weight=1)
        self.adapter_box = ttk.Combobox(row, state="readonly", textvariable=self.adapter, width=12)
        self.adapter_box.grid(row=0, column=0, sticky="ew", padx=(0, 6))
        self.refresh_button = ttk.Button(row, text="Refresh", command=self.refresh)
        self.refresh_button.grid(row=0, column=1, sticky="e")
        network = ttk.Label(connection, textvariable=self.network_info, style="PanelMuted.TLabel", wraplength=360)
        network.grid(row=7, column=0, sticky="ew", pady=(0, 12))
        ttk.Separator(connection).grid(row=8, column=0, sticky="ew", pady=(0, 10))
        self.confirm_box = ttk.Checkbutton(connection, text="I own this hotspot and authorize\nsending authenticated heartbeats.",
                                           style="Panel.TCheckbutton", variable=self.own, command=self.controls)
        self.confirm_box.grid(row=9, column=0, sticky="w")
        consent = ttk.Label(connection, text="Only the selected gateway receives heartbeats. Changing the device or network clears authorization.",
                            style="PanelMuted.TLabel", wraplength=360)
        consent.grid(row=10, column=0, sticky="ew", pady=(2, 0))

        notice_card, notice = card()
        ttk.Label(notice, text="Manual hotspot shutdown", style="Section.TLabel").grid(row=0, column=0, sticky="w")
        notice_text = ttk.Label(notice,
            text="Pausing or stopping may trigger a reminder on your phone. TetherGuard never switches off the hotspot in the consumer Android build.",
            style="PanelMuted.TLabel", wraplength=700)
        notice_text.grid(row=1, column=0, sticky="ew", pady=(5, 0))
        notice_card.grid(row=3, column=0, columnspan=2, sticky="ew", pady=(12, 0))

        layout = {"wide": None}
        def arrange(event):
            width = max(1, event.width)
            canvas.itemconfigure(window, width=width)
            # Account for scaled fonts rather than relying on a fixed resolution.
            # A narrow viewport uses a single column, and remains scrollable.
            wide = width >= max(790, int(float(self.root.tk.call("tk", "scaling")) * 530))
            if layout["wide"] != wide:
                layout["wide"] = wide
                if wide:
                    body.columnconfigure(0, weight=1, uniform="cards")
                    body.columnconfigure(1, weight=1, uniform="cards")
                    connection_card.grid(row=1, column=0, columnspan=1, sticky="nsew", padx=(0, 6), pady=(0, 4))
                    status_card.grid(row=1, column=1, columnspan=1, sticky="nsew", padx=(6, 0), pady=(0, 4))
                else:
                    body.columnconfigure(0, weight=1, uniform="")
                    body.columnconfigure(1, weight=0, uniform="")
                    connection_card.grid(row=2, column=0, columnspan=2, sticky="ew", padx=0, pady=(8, 0))
                    status_card.grid(row=1, column=0, columnspan=2, sticky="ew", padx=0, pady=(0, 4))
            wrap = max(220, (width - 12) // 2 - 40 if wide else width - 42)
            for label in (title, self.detail, evidence, network, consent):
                label.configure(wraplength=wrap)
            tray_label.configure(wraplength=max(200, width - 8))
            notice_text.configure(wraplength=max(200, width - 42))

        def content_changed(_event):
            canvas.configure(scrollregion=canvas.bbox("all"))

        def wheel(event):
            if not isinstance(event.widget, tk.Misc) or event.widget.winfo_toplevel() != self.root or event.widget.winfo_class() == "TCombobox":
                return
            if getattr(event, "num", None) == 4:
                step = -1
            elif getattr(event, "num", None) == 5:
                step = 1
            else:
                delta = event.delta
                step = (-max(1, abs(delta) // 120) if delta > 0 else max(1, abs(delta) // 120)) if delta else 0
            canvas.yview_scroll(step, "units")
            return "break"

        def reveal_focus(event):
            # Keyboard navigation brings an off-screen control into view.
            widget = event.widget
            if not isinstance(widget, tk.Misc) or widget.winfo_toplevel() != self.root or not str(widget).startswith(str(body) + "."):
                return
            self.root.update_idletasks()
            total = body.winfo_height()
            if total <= canvas.winfo_height():
                return
            top = widget.winfo_rooty() - body.winfo_rooty()
            bottom = top + widget.winfo_height()
            first = canvas.canvasy(0)
            if top < first:
                canvas.yview_moveto(max(0, top - 8) / total)
            elif bottom > first + canvas.winfo_height():
                canvas.yview_moveto(max(0, bottom + 8 - canvas.winfo_height()) / total)

        body.bind("<Configure>", content_changed)
        canvas.bind("<Configure>", arrange)
        self.root.bind("<MouseWheel>", wheel, add="+")
        self.root.bind("<Button-4>", wheel, add="+")
        self.root.bind("<Button-5>", wheel, add="+")
        self.root.bind("<FocusIn>", reveal_focus, add="+")
        self.device_box.bind("<<ComboboxSelected>>", self.selection_changed)
        self.adapter_box.bind("<<ComboboxSelected>>", self.selection_changed)
        self.controls()

    def set_state(self, mode, title, detail):
        self.mode = mode
        self.status_text.set(title)
        self.status_detail.set(detail)
        self.controls()

    def controls(self):
        if not hasattr(self, "start_button"):
            return
        idle = self.sender is None and self.pairing_process is None and self.mode == "idle" and not self.closing
        self.device_box.configure(state="readonly" if idle else "disabled")
        self.adapter_box.configure(state="readonly" if idle else "disabled")
        self.refresh_button.configure(state="normal" if idle and self.scan_kind is None else "disabled")
        self.pair_button.configure(state="normal" if idle and self.scan_kind is None and pairing_available(ROOT) else "disabled")
        self.startup_button.configure(state="normal" if idle and self.scan_kind is None
                                      and not self.hide_pending else "disabled")
        self.confirm_box.configure(state="normal" if idle else "disabled")
        start_allowed = (idle and self.scan_kind is None and self.own.get() and valid_device(self.device.get()) and
                         self.selected_route() is not None and HELPER.is_file())
        self.start_button.configure(state="normal" if start_allowed else "disabled")
        self.pause_button.configure(text="Resume" if self.mode=="paused" else "Pause",
                                    state="normal" if self.sender is not None and self.mode in ("sending","waiting","paused") else "disabled")
        self.stop_button.configure(state="normal" if self.sender is not None and self.mode != "stopping" else "disabled")
        state = self.tray_state()
        tray_ready = self.tray is not None and self.tray.ready.is_set() and not self.tray.failed.is_set()
        self.hide_button.configure(
            text="Icon visible — Hide" if tray_ready else "Preparing tray…" if self.hide_pending else "Hide to tray",
            state="normal" if state.can_hide and not self.hide_pending and self.pairing_process is None else "disabled")
        if self.tray is not None:
            self.tray.publish(state)

    def tray_state(self):
        return TrayState(device=self.device.get(), mode=self.mode,
                         has_sender=self.sender is not None, closing=self.closing)

    def hide_to_tray(self):
        if self.hide_pending or self.pairing_process is not None or not self.tray_state().can_hide:
            return
        if self.tray is not None and self.tray.ready.is_set() and not self.tray.failed.is_set():
            self.confirm_hide()
            return
        if self.tray is not None:
            self.release_tray()
        try:
            self.tray = TrayController(self.tray_state())
            self.hide_pending = True
            self.tray_deadline = time.monotonic() + 8
            self.tray_hint.set("Creating a notification-area icon…")
            self.tray.start()
            self.controls()
        except Exception as exc:
            self.release_tray()
            self.tray_hint.set("Tray unavailable (" + type(exc).__name__ + "). Install the tray requirements. The window remains visible.")
            self.controls()

    def confirm_hide(self):
        # The second button press confirms that the user located the icon.
        # No modal dialog: Tk's periodic network checks must keep running.
        target = self.tray
        if (target is None or not target.ready.is_set() or target.failed.is_set()
                or not self.tray_state().can_hide or self.pairing_process is not None
                or self.closing or self.hide_pending):
            self.controls()
            return
        self.root.withdraw()
        self.tray_hidden = True

    def restore_window(self):
        self.root.deiconify()
        self.root.lift()
        self.tray_hidden = False
        self.tray_hint.set("Tray icon available. Click Icon visible — Hide after locating it.")

    def release_tray(self, wait=False):
        tray = self.tray
        self.tray = None
        self.hide_pending = False
        if tray is not None:
            tray.close(wait=wait)

    def finish_ui(self):
        self.close_pairing_pipe()
        self.release_tray(wait=True)
        self.root.destroy()

    def tray_poll(self):
        tray = self.tray
        if tray is None:
            return
        if (tray.failed.is_set() or (self.hide_pending and time.monotonic() >= self.tray_deadline
                                   and not tray.ready.is_set())):
            if self.tray_hidden and not self.closing:
                self.restore_window()
            self.release_tray()
            self.controls()
            if not self.closing:
                self.tray_hint.set("Tray unavailable. Window restored; monitoring was not changed. Try again.")
            return
        while self.tray is tray:
            try:
                action, _ = tray.events.get_nowait()
            except queue.Empty:
                break
            if action in ("failed", "ended"):
                if self.tray_hidden and not self.closing:
                    self.restore_window()
                self.release_tray()
                self.controls()
                if not self.closing:
                    self.tray_hint.set("Tray closed. Window restored; monitoring was not changed.")
                return
            if self.closing:
                continue
            if action == "ready":
                tray.publish(self.tray_state(), force=True)
                self.hide_pending = False
                self.tray_hint.set("Find the TetherGuard icon (also check the hidden-icons arrow). Then click Icon visible — Hide.")
                self.controls()
            elif action == "open":
                self.restore_window()
            elif action == "pause" and self.tray_state().can_pause:
                self.pause_resume()
            elif action == "resume" and self.tray_state().can_resume:
                self.pause_resume()
            elif action == "stop" and self.tray_state().can_stop:
                self.stop("Stopped from notification area. No automatic restart.")
            elif action == "exit":
                self.on_close()
                return

    def selected_route(self):
        i = self.adapter_box.current()
        return self.routes[i] if 0 <= i < len(self.routes) else None

    def selection_changed(self, _event=None):
        self.own.set(False)
        route = self.selected_route()
        self.network_info.set(f"Source {route.local}  →  gateway {route.gateway}:45679" if route else "Select your phone's hotspot network.")
        self.controls()

    def load_devices(self):
        root = os.environ.get("LOCALAPPDATA")
        devices = saved_devices(Path(root) / "TetherGuard") if root else []
        old = self.device.get()
        self.device_box["values"] = devices
        self.device.set(old if old in devices else devices[0] if devices else "")
        if not devices:
            self.status_detail.set("No saved device keys found. Open Device pairing to create an identity.")
        elif not HELPER.is_file():
            self.status_detail.set("Heartbeat helper missing. Extract the full portable package again." if frozen() else "Build the companion helper first.")

    def open_startup(self):
        # Registry operations never start, stop, or authorize monitoring.
        if (self.sender is not None or self.pairing_process is not None
                or self.mode != "idle" or self.scan_kind is not None
                or self.closing or self.hide_pending):
            return
        self.mode = "startup_settings"
        self.own.set(False)
        self.controls()
        dialog = tk.Toplevel(self.root)
        dialog.title("Windows startup")
        dialog.configure(bg=self.BG)
        dialog.transient(self.root)
        dialog.resizable(False, False)
        frame = ttk.Frame(dialog, padding=22)
        frame.pack(fill="both", expand=True)
        ttk.Label(frame, text="Launch at Windows sign-in", font=("Segoe UI", 16, "bold")).pack(anchor="w")
        ttk.Label(frame, text="Optional for this Windows account. Launch opens the companion visibly, idle. No heartbeats or automatic monitoring.",
                  wraplength=450).pack(anchor="w", pady=(8, 12))
        status = tk.StringVar(master=dialog)
        ttk.Label(frame, textvariable=status, wraplength=450, style="Muted.TLabel").pack(anchor="w", pady=(0, 10))
        entry = None
        command = None
        backend = StartupControl()

        def refresh():
            nonlocal entry, command
            enable.configure(state="disabled")
            disable.configure(state="disabled")
            try:
                entry = backend.read()
            except OSError:
                status.set("Could not read your Windows startup registration.")
                return
            try:
                command = build_command(Path(__file__))
                reason = ""
            except (ValueError, OSError) as exc:
                command = None
                reason = "\nCannot enable: " + str(exc)
            if entry is None:
                status.set("Not registered for Windows sign-in." + reason)
                if command is not None:
                    enable.configure(state="normal")
            elif command is not None and backend.matches(entry, command):
                status.set("Registered for this installation. Windows Startup Apps settings may still disable the launch.")
                disable.configure(state="normal")
            else:
                status.set("A different or outdated TetherGuard startup entry exists. Disable the old entry before enabling this installation." + reason)
                disable.configure(state="normal")

        def change(register):
            try:
                if register:
                    if command is None:
                        return
                    backend.enable(command)
                else:
                    if entry is None:
                        return
                    if not messagebox.askyesno("Disable startup?", "Remove the TetherGuard sign-in entry for this Windows account?", parent=dialog):
                        return
                    backend.disable(entry)
            except (OSError, ValueError) as exc:
                messagebox.showerror("Windows startup", str(exc), parent=dialog)
            refresh()

        def close():
            dialog.destroy()
            if not self.closing:
                self.mode = "idle"
                self.controls()

        enable = ttk.Button(frame, text="Enable launch at sign-in", command=lambda: change(True))
        enable.pack(fill="x", pady=(0, 6))
        disable = ttk.Button(frame, text="Disable launch at sign-in", command=lambda: change(False))
        disable.pack(fill="x", pady=(0, 6))
        ttk.Label(frame, text="If you move the companion folder or Python installation, disable and re-enable this setting. Closing the companion always stops monitoring.",
                  wraplength=450, style="Small.TLabel").pack(anchor="w", pady=(4, 12))
        ttk.Button(frame, text="Done", command=close).pack(anchor="e")
        dialog.protocol("WM_DELETE_WINDOW", close)
        refresh()
        dialog.grab_set()

    def open_pairing(self):
        if (self.sender is not None or self.pairing_process is not None or self.mode != "idle"
                or self.scan_kind is not None or self.closing):
            return
        if not pairing_available(ROOT):
            messagebox.showerror("Missing pairing files", "Extract the complete companion package; private pairing files are missing.", parent=self.root)
            return
        self.own.set(False)
        try:
            # Only fixed arguments; no key, device ID, or QR in process output.
            # The private process owns its window and all plaintext key handling.
            self.pairing_process = launch_child(
                pairing_command(ROOT), pairing=True,
                cwd=str(ROOT), stdin=subprocess.PIPE, stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL, creationflags=windows_no_window())
        except OSError:
            self.set_state("idle", "Pairing unavailable", "Could not open the private pairing window.")
            return
        self.set_state("pairing", "Private pairing open", "Finish or cancel the private QR window. No monitoring starts automatically.")

    def close_pairing_pipe(self):
        child = self.pairing_process
        if child is not None and child.stdin is not None and not child.stdin.closed:
            try:
                child.stdin.close()
            except OSError:
                pass

    def pairing_finished(self):
        child = self.pairing_process
        if child is None or child.poll() is None:
            return
        status = child.returncode
        self.close_pairing_pipe()
        self.pairing_process = None
        self.own.set(False)
        self.load_devices()
        detail = ("Private QR closed. Local keys refreshed; verify pairing on your phone."
                  if status == 0 else
                  "Pairing closed or unavailable. Local keys refreshed; no monitoring started.")
        self.set_state("idle", "Not monitoring", detail)

    def refresh(self):
        self.load_devices()
        self.own.set(False)
        self.scan("refresh")

    def scan(self, kind):
        if self.scan_kind is not None:
            return
        self.scan_kind = kind
        if kind == "refresh":
            self.network_info.set("Scanning connected network adapters…")
        self.controls()
        def run():
            try:
                routes = network_routes()
                self.mail.put((kind, routes, None))
            except (OSError, subprocess.SubprocessError, ValueError) as e:
                self.mail.put((kind, [], type(e).__name__))
        threading.Thread(target=run, daemon=True).start()

    def start(self):
        route = self.selected_route()
        if self.sender is not None or self.pairing_process is not None or self.mode != "idle" or self.scan_kind is not None or route is None or not self.own.get():
            return
        if not valid_device(self.device.get()) or not HELPER.is_file():
            return
        self.running_route = route
        self.requested_device = self.device.get()
        self.exit_reason = ""
        self.set_state("checking", "Checking network", "Verifying that the selected adapter and gateway still match.")
        self.scan("start")

    def handle_scan(self, kind, routes, error):
        self.scan_kind = None
        if self.closing:
            return
        if kind == "refresh":
            old = self.selected_route()
            self.routes = routes
            self.adapter_box["values"] = [r.label for r in routes]
            self.adapter.set("")
            if old in routes:
                self.adapter_box.current(routes.index(old))
            # Never auto-choose a potentially unrelated gateway.
            self.selection_changed()
            if error:
                self.network_info.set(f"Network scan failed ({error}). Reconnect to your own hotspot and refresh.")
            elif not routes:
                self.network_info.set("No unambiguous active profile and private IPv4 gateway found. Connect to the hotspot and refresh.")
        elif kind == "start" and self.mode == "checking":
            if error or self.running_route not in routes:
                self.running_route = None
                self.own.set(False)
                self.set_state("idle", "Network changed", "Refresh the network list and explicitly select your hotspot again.")
                return
            try:
                self.sender = Sender(HELPER, self.requested_device, self.running_route)
            except (OSError, ValueError) as e:
                self.running_route = None
                self.own.set(False)
                self.set_state("idle", "Unable to start", f"Could not launch sender: {type(e).__name__}.")
                return
            self.sent = 0
            self.sent_text.set("0")
            self.challenge_text.set("Waiting")
            self.next_watch = time.monotonic() + WATCH_INTERVAL
            self.set_state("waiting", "Waiting for phone", "Start monitoring or Safe Preview in the Android app. The phone must verify this device.")
        elif kind == "watch" and self.sender is not None and self.mode != "stopping":
            if error or self.running_route not in routes:
                self.stop("Selected network changed or could not be verified. No automatic restart.")
            self.next_watch = time.monotonic() + WATCH_INTERVAL
        self.controls()

    def pause_resume(self):
        if self.sender is None:
            return
        if self.mode == "paused":
            if self.sender.command(b"R"):
                self.challenge_text.set("Waiting")
                self.set_state("resuming", "Resuming…", "Requesting a fresh authenticated challenge.")
        elif self.mode in ("sending","waiting"):
            if self.sender.command(b"P"):
                self.set_state("pausing", "Pause requested", "Waiting for the sender to confirm pause.")
    def stop(self, detail=None):
        if self.sender is None or self.mode=="stopping":
            return
        self.exit_reason = detail or "Monitoring stopped. Start again explicitly to send heartbeats."
        self.sender.command(b"Q")
        self.sender.close_input()
        self.stop_at = time.monotonic() + 4
        self.set_state("stopping", "Stopping…", self.exit_reason)
    def event(self, event, value):
        if event == "exit":
            if self.sender is not None:
                self.sender.close_input()
            self.sender = None
            self.running_route = None
            self.challenge_text.set("Not active")
            self.own.set(False)
            detail = self.exit_reason or ("Sender ended." if value==0 else "Sender failed. Check the selected network and pairing.")
            self.set_state("idle", "Not monitoring" if value==0 else "Monitoring stopped", detail)
            if self.closing:
                self.finish_ui()
            elif self.tray_hidden:
                self.restore_window()
            return
        if self.mode == "stopping":
            return
        if event == "error":
            self.exit_reason = value
        elif event == "waiting":
            self.challenge_text.set("Waiting")
            if self.mode not in ("pausing","resuming","paused"):
                self.set_state("waiting", "Waiting for phone", "No authenticated reply yet. Check the phone's monitoring session.")
        elif event == "challenge":
            self.challenge_text.set("Verified")
            if self.mode not in ("pausing", "paused"):
                self.set_state("sending", "Phone authenticated", "Sending only signed heartbeats. Verify presence on the Android app.")
        elif event == "sent":
            self.sent = max(self.sent, value)
            self.sent_text.set(str(self.sent))
            if self.mode not in ("pausing","paused","resuming"):
                self.set_state("sending", "Monitoring", "Signed heartbeats sent. The Android receiver determines active presence.")
        elif event == "paused":
            self.challenge_text.set("Paused")
            self.set_state("paused", "Paused", "No heartbeats are being sent. Resume requests a fresh authenticated challenge.")
        elif event == "resuming":
            self.challenge_text.set("Waiting")
            self.set_state("resuming", "Resuming…", "Waiting for a fresh authenticated challenge.")
    def tick(self):
        self.tray_poll()
        # Exit with no sender may have destroyed the root during tray_poll.
        if self.closing and self.sender is None:
            return
        self.pairing_finished()
        try:
            while True:
                self.handle_scan(*self.mail.get_nowait())
        except queue.Empty:
            pass
        child = self.sender
        if child is not None:
            try:
                while self.sender is child:
                    self.event(*child.events.get_nowait())
            except queue.Empty:
                pass
            if self.closing and self.sender is None:
                return
            if self.sender is child:
                if self.mode == "stopping" and time.monotonic() >= self.stop_at and child.process.poll() is None:
                    self.exit_reason += " Sender was force-stopped after timeout."
                    try:
                        child.process.kill()
                    except OSError:
                        pass
                    self.stop_at = time.monotonic() + 4
                elif self.mode != "stopping" and time.monotonic() >= self.next_watch and self.scan_kind is None:
                    self.scan("watch")
        self.root.after(100, self.tick)
    def on_close(self):
        if self.closing:
            return
        self.closing = True
        self.close_pairing_pipe()
        if self.sender is None:
            self.finish_ui()
            return
        self.stop("Companion exited. Monitoring stopped; no automatic restart.")

def packaging_check():
    if not frozen() or not HELPER.is_file() or not pairing_available(ROOT):
        return 2
    try:
        import pystray
        from PIL import Image, ImageDraw
        import TrayControl
        TrayControl.draw_icon(Image, ImageDraw, TrayState())
        root = tk.Tk()
        root.withdraw()
        try:
            # Exercise the actual redesigned dashboard. Override only this test
            # instance's external reads; no keys, network, registry or sender.
            fixture = Companion.__new__(Companion)
            fixture.load_devices = lambda: None
            fixture.scan = lambda _kind: None
            Companion.__init__(fixture, root)
            root.update_idletasks()
            if (fixture.brand_photo is None or fixture.mode != "idle" or fixture.sender is not None
                    or fixture.own.get() or str(fixture.start_button.cget("state")) != "disabled"
                    or str(fixture.stop_button.cget("state")) != "disabled"):
                return 2
        finally:
            root.destroy()
        build_command(Path(__file__))
        return 0
    except Exception:
        return 2

def main():
    if sys.argv[1:] == ["--packaging-check"]:
        return packaging_check()
    if sys.argv[1:] not in ([], ["--startup"]):
        return 2
    if os.name != "nt":
        print("This desktop application requires Windows. The tests use separate loopback fixtures.")
        return
    root = tk.Tk()
    try:
        app = Companion(root)
        def callback_failed(exc_type, exc_value, trace):
            # If a GUI callback fails, close the helper's control pipe so
            # monitoring cannot continue invisibly after the UI has failed.
            app.close_pairing_pipe()
            if app.tray_hidden:
                app.restore_window()
            app.release_tray(wait=True)
            child = app.sender
            if child is not None:
                child.command(b"Q")
                child.close_input()
            messagebox.showerror("TetherGuard", f"Companion stopped after a UI error: {exc_type.__name__}. Run from a terminal for diagnostics.", parent=root)
            root.destroy()
        root.report_callback_exception = callback_failed
        root.mainloop()
    except Exception as e:
        messagebox.showerror("TetherGuard", f"Unable to open companion: {type(e).__name__}. Run the Python file from a terminal for diagnostics.", parent=root)
        root.destroy()
        raise

if __name__ == "__main__":
    sys.exit(main())
