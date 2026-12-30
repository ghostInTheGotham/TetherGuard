"""Deterministic GUI-core and live loopback pipe-control tests; no real keys."""
import hashlib
import hmac
import importlib.util
import os
from pathlib import Path
import queue
import secrets
import socket
import sys
import tempfile
import threading
import time

root = Path(__file__).resolve().parents[1] / "windows"
spec = importlib.util.spec_from_file_location("tg_gui", root / "TetherGuardCompanion.py")
gui = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = gui
spec.loader.exec_module(gui)
binary = Path(sys.argv[1]).resolve()
n = 0

def check(ok, name):
    global n
    assert ok, name
    n += 1
    print(f"PASS {n} {name}", flush=True)

base = dict(index=7, alias="Wi-Fi", profile="My hotspot", status="Up",
            local="192.168.45.2", gateway="192.168.45.1", prefix=24)
check(gui.valid_device("laptop01") and gui.valid_device("phone01"), "Supported IDs")
for bad in ("", "LAPTOP01", "x", "a/../../", "con", "lpt1", "laptop001", "a b"):
    check(not gui.valid_device(bad), "Rejected unsafe device ID " + repr(bad))
with tempfile.TemporaryDirectory() as path:
    p = Path(path)
    for name in ("laptop01.key", "laptop02.key", "bad id.key", "LAPTOP01.key", "README.txt"):
        (p/name).write_bytes(b"synthetic encrypted data")
    check(gui.saved_devices(p) == ["laptop01","laptop02"],"Only valid key filenames listed")
route = gui.parse_routes([base])
check(len(route)==1 and route[0].gateway=="192.168.45.1","Valid private hotspot route")
check(gui.parse_routes(base)==route,"Single network object accepted")
for name, changes in [
    ("public gateway",{"gateway":"8.8.8.8"}),
    ("public source",{"local":"8.8.8.8"}),
    ("different subnet",{"gateway":"192.168.46.1"}),
    ("same source/gateway",{"gateway":"192.168.45.2"}),
    ("network address",{"gateway":"192.168.45.0"}),
    ("broadcast",{"gateway":"192.168.45.255"}),
    ("invalid prefix",{"prefix":0}),
    ("down adapter",{"status":"Down"}),
    ("missing index",{"index":0}),
    ("invalid local",{"local":"xyz"}),
]:
    check(gui.parse_routes([dict(base,**changes)])==[], "Rejected "+name)
check(gui.parse_routes([dict(base,profile="Other")])[0] != route[0], "Network profile change invalidates selection")
check(gui.parse_routes([dict(base,local="192.168.45.3")])[0] != route[0], "IP change invalidates selection")
check(gui.helper_event("TGSTATUS|sent|17")==("sent",17),"Structured heartbeat count")
check(gui.helper_event("TGSTATUS|challenge")==("challenge",None),"Challenge event distinguished")
check(gui.helper_event("TGSTATUS|paused")==("paused",None),"Pause acknowledgment")
check(gui.helper_event("TGSTATUS|sent|-1")==("log",None),"Malformed count ignored")
check(gui.helper_event("something TGSTATUS|challenge")==("log",None),"Untrusted log does not drive control state")

def sign(key, body):
    return (body+"|"+hmac.new(key,body.encode("ascii"),hashlib.sha256).hexdigest()).encode("ascii")
def verify(key, data):
    try:
        body, tag = data.decode("ascii").rsplit("|",1)
        return body.split("|") if hmac.compare_digest(sign(key,body),data) else []
    except ValueError:
        return []
class Phone:
    def __init__(self,bad=False):
        self.sock=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
        self.sock.bind(("127.0.0.1",45679))
        self.sock.settimeout(.1)
        self.key=b"A"*32
        self.sessions={}
        self.hellos=0
        self.beats=0
        self.rejected=0
        self.closed=False
        self.bad=bad
        self.thread=threading.Thread(target=self.loop,daemon=True)
        self.thread.start()
    def loop(self):
        while not self.closed:
            try:
                data,peer=self.sock.recvfrom(512)
            except socket.timeout:
                continue
            except OSError:
                return
            f=verify(self.key,data)
            if len(f)==3 and f[0]=="TGHELLO1" and f[1]=="laptop01":
                self.hellos += 1
                challenge=secrets.token_hex(16)
                self.sessions[(peer,challenge)]=0
                k=b"B"*32 if self.bad else self.key
                self.sock.sendto(sign(k,f"TGCHALLENGE1|{f[1]}|{f[2]}|{challenge}"),peer)
            elif len(f)==4 and f[:2]==["TG1","laptop01"]:
                key=(peer,f[2])
                seq=int(f[3])
                if key in self.sessions and 1<=seq<=5 and seq>self.sessions[key]:
                    self.sessions[key]=seq
                    self.beats+=1
                else:
                    self.rejected+=1
            else:
                self.rejected+=1
    def close(self):
        self.closed=True
        self.sock.close()
        self.thread.join(2)
def wait_event(child,kind,timeout=12):
    deadline=time.monotonic()+timeout
    while time.monotonic()<deadline:
        try:
            event,value=child.events.get(timeout=.25)
        except queue.Empty:
            continue
        if event==kind:
            return value
        if event=="exit":
            raise AssertionError(f"Sender exited {value} before {kind}")
    raise AssertionError(f"Timeout waiting for {kind}")
def child_on_loopback():
    return gui.Sender(binary,"laptop01",gui.Route(1,"loopback","test","127.0.0.1","127.0.0.1",8))
def cleanup(child, phone):
    if child.process.poll() is None:
        child.command(b"Q")
        child.close_input()
        try:
            child.process.wait(timeout=5)
        except Exception:
            child.process.kill()
            child.process.wait()
    child.close_input()
    phone.close()

phone=Phone()
child=child_on_loopback()
try:
    wait_event(child,"challenge")
    value=wait_event(child,"sent")
    check(value==1 and phone.hellos>=1,"Companion verifies authenticated UDP challenge")
    deadline=time.monotonic()+2
    while phone.beats<1 and time.monotonic()<deadline: time.sleep(.01)
    check(phone.beats>=1 and phone.rejected==0,"Receiver verifies actual heartbeat HMAC")
    check(child.command(b"P"),"Pause delivered over private pipe")
    wait_event(child,"paused")
    time.sleep(.15)
    previous=phone.beats
    hellos=phone.hellos
    time.sleep(3)
    check(phone.beats==previous and phone.hellos==hellos,"Pause sends no heartbeat or new hello")
    check(child.command(b"R"),"Resume delivered over private pipe")
    wait_event(child,"resuming")
    wait_event(child,"challenge")
    wait_event(child,"sent")
    deadline=time.monotonic()+2
    while phone.beats<=previous and time.monotonic()<deadline: time.sleep(.01)
    check(phone.hellos>hellos and phone.beats>previous,"Resume creates new authenticated challenge")
    check(child.command(b"Q"),"Stop delivered over private pipe")
    wait_event(child,"stopped")
    check(child.process.wait(timeout=5)==0,"Stop exits cleanly")
finally:
    cleanup(child,phone)

phone=Phone()
child=child_on_loopback()
try:
    wait_event(child,"sent")
    child.command(b"P"); wait_event(child,"paused")
    child.close_input()
    wait_event(child,"stopped")
    check(child.process.wait(timeout=5)==0,"Closed parent pipe stops even while paused")
finally:
    cleanup(child,phone)

phone=Phone(bad=True)
child=child_on_loopback()
try:
    error=wait_event(child,"error")
    check("Could not verify" in error,"Wrong-key phone challenge rejected")
    check(child.process.wait(timeout=5)!=0 and phone.beats==0,"Bad challenge never sends heartbeat")
finally:
    cleanup(child,phone)

print(f"All {n} companion assertions passed.")
