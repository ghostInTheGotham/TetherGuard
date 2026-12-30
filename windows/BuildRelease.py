"""Build an unsigned Windows x64 portable beta locally. Never reads pairing keys."""
from pathlib import Path
import hashlib
import importlib.metadata as metadata
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent
SOURCES = ROOT / "windows"
VERSION = "0.1.0-beta.4"
ARCHIVE = f"TetherGuard-{VERSION}-Windows-x64.zip"
BRAND_FILES = (
    "TetherGuard.ico", "TetherGuard-Mark.png",
    "TetherGuard-Tray-Idle.png", "TetherGuard-Tray-Active.png", "TetherGuard-Tray-Waiting.png",
)
BUILD_FILES = (
    "TetherGuardCompanion.py", "PrivatePairing.py", "PackagingRuntime.py",
    "StartupControl.py", "TrayControl.py", "qr_encoder.py", "LICENSE-QR.txt",
    "PresenceSenderCompanion.cpp", "BuildNative.cmd",
) + BRAND_FILES
PACKAGES = ("pyinstaller", "pyinstaller-hooks-contrib", "pystray", "Pillow", "six",
            "altgraph", "packaging", "pefile", "pywin32-ctypes", "setuptools")

def pe_machine(binary):
    with binary.open("rb") as stream:
        if stream.read(2) != b"MZ":
            raise ValueError(f"Not a Windows executable: {binary.name}")
        stream.seek(0x3C)
        raw = stream.read(4)
        if len(raw) != 4:
            raise ValueError("Truncated executable header")
        stream.seek(struct.unpack("<I", raw)[0])
        if stream.read(4) != b"PE\0\0":
            raise ValueError(f"Invalid PE signature: {binary.name}")
        return struct.unpack("<H", stream.read(2))[0]

def run(args, *, cwd, **kwargs):
    subprocess.run([str(a) for a in args], cwd=str(cwd), check=True, **kwargs)

def freeze(src, stage, name, script, console):
    dist = stage / "app-dist"
    work = stage / ("work-" + name)
    spec = stage / ("spec-" + name)
    spec.mkdir()
    args = [
        sys.executable, "-m", "PyInstaller", "--noconfirm", "--clean",
        "--onedir", "--noupx", "--console" if console else "--windowed",
        "--name", name, "--icon", str(src / "TetherGuard.ico"), "--distpath", dist, "--workpath", work,
        "--specpath", spec,
    ]
    if not console:
        args.extend(["--hidden-import", "pystray._win32"])
    else:
        args.extend(["--hidden-import", "qr_encoder"])
    args.append(src / script)
    run(args, cwd=src)
    return dist / name

def copy_notices(release):
    # Copy installed component notices (not personal data) and record versions.
    notices = release / "ThirdPartyNotices"
    notices.mkdir()
    shutil.copyfile(SOURCES / "LICENSE-QR.txt", notices / "LICENSE-QR.txt")
    versions = [f"Python {sys.version.split()[0]}"]
    for name in PACKAGES:
        try:
            dist = metadata.distribution(name)
        except metadata.PackageNotFoundError:
            continue
        versions.append(f"{name} {dist.version}")
        for item in dist.files or ():
            base = Path(str(item)).name.upper()
            if not base.startswith(("LICENSE", "COPYING", "NOTICE", "AUTHORS")):
                continue
            source = Path(dist.locate_file(item))
            if not source.is_file():
                continue
            target = notices / name / str(item).replace("\\", "/").replace("/", "_")
            target.parent.mkdir(exist_ok=True)
            shutil.copyfile(source, target)
    for name in ("LICENSE.txt", "LICENSE"):
        license_path = Path(sys.base_prefix) / name
        if license_path.is_file():
            shutil.copyfile(license_path, notices / ("Python-" + name))
            break
    for tcl_root in (Path(sys.base_prefix) / "tcl", Path(sys.base_prefix) / "Library" / "lib"):
        if tcl_root.is_dir():
            for item in tcl_root.glob("*/license.terms"):
                shutil.copyfile(item, notices / (item.parent.name + "-license.terms"))
    (notices / "BUILD-VERSIONS.txt").write_text("\n".join(versions) + "\n", encoding="utf-8")

def write_archive(release, target):
    files = sorted(p for p in release.rglob("*") if p.is_file())
    with zipfile.ZipFile(target, "w", compression=zipfile.ZIP_DEFLATED) as z:
        for p in files:
            z.write(p, "TetherGuard/" + p.relative_to(release).as_posix())
    with zipfile.ZipFile(target) as z:
        if z.testzip() is not None:
            raise ValueError("ZIP verification failed")
        expected = {
            "TetherGuard/TetherGuard.exe",
            "TetherGuard/PresenceSenderCompanion.exe",
            "TetherGuard/pairing/TetherGuardPairing.exe",
            "TetherGuard/README.txt", "TetherGuard/pairing/TetherGuard.ico",
            *("TetherGuard/" + asset for asset in BRAND_FILES),
        }
        if not expected.issubset(z.namelist()):
            raise ValueError("ZIP missing required executable or instructions")
        if any(Path(n).suffix.lower() == ".key" for n in z.namelist()):
            raise ValueError("Unexpected key file in package")

def build():
    if os.name != "nt" or struct.calcsize("P") != 8:
        raise RuntimeError("Run on Windows using 64-bit Python for the x64 beta.")
    if os.environ.get("PROCESSOR_ARCHITECTURE", "").upper() not in ("AMD64", ""):
        raise RuntimeError("Use Windows x64 on an AMD64/Intel x64 system for this build.")
    # Explicit local checks; installation of packages is a separate user step.
    for dep in ("pyinstaller", "pystray", "Pillow"):
        metadata.version(dep)
    import tkinter
    root = tkinter.Tk()
    root.withdraw()
    root.destroy()
    dest = ROOT / "dist"
    dest.mkdir(exist_ok=True)
    release_dir = dest / "TetherGuard"
    target_zip = dest / ARCHIVE
    if release_dir.exists() or target_zip.exists():
        raise FileExistsError("A previous release exists. Move the whole dist folder elsewhere before rebuilding.")
    with tempfile.TemporaryDirectory(prefix="tg-beta4-build-", dir=ROOT) as tmp:
        stage = Path(tmp)
        src = stage / "windows"
        src.mkdir()
        for file in BUILD_FILES:
            shutil.copyfile(SOURCES / file, src / file)
        print("[1/5] Compiling the native helper with a static C++ runtime.", flush=True)
        cmd = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "cmd.exe"
        run([cmd, "/d", "/c", "BuildNative.cmd"], cwd=src)
        helper = src / "PresenceSenderCompanion.exe"
        if pe_machine(helper) != 0x8664:
            raise ValueError("Native compiler did not produce an x64 helper.")
        print("[2/5] Freezing the GUI and the separate private pairing worker.", flush=True)
        main_dir = freeze(src, stage, "TetherGuard", "TetherGuardCompanion.py", False)
        pair_dir = freeze(src, stage, "TetherGuardPairing", "PrivatePairing.py", True)
        shutil.move(str(pair_dir), str(main_dir / "pairing"))
        for asset in BRAND_FILES:
            shutil.copyfile(src / asset, main_dir / asset)
        shutil.copyfile(src / "TetherGuard.ico", main_dir / "pairing" / "TetherGuard.ico")
        shutil.copyfile(helper, main_dir / helper.name)
        copy_notices(main_dir)
        shutil.copyfile(ROOT / "BETA-README.txt", main_dir / "README.txt")
        main_exe = main_dir / "TetherGuard.exe"
        pair_exe = main_dir / "pairing" / "TetherGuardPairing.exe"
        for exe in (main_exe, pair_exe):
            if pe_machine(exe) != 0x8664:
                raise ValueError(f"{exe.name} is not a Windows x64 executable.")
            if not (exe.parent / "_internal").is_dir():
                raise ValueError(f"{exe.name} runtime folder missing.")
        print("[3/5] Running frozen-app smoke checks (no monitoring or real key access).", flush=True)
        for exe in (main_exe, pair_exe):
            pipe = {"input": b"T"} if exe == pair_exe else {"stdin": subprocess.DEVNULL}
            run([exe, "--packaging-check"], cwd=exe.parent,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=45,
                creationflags=subprocess.CREATE_NO_WINDOW, **pipe)
        print("[4/5] Creating and checking the portable archive.", flush=True)
        temp_zip = stage / ARCHIVE
        write_archive(main_dir, temp_zip)
        # Publish only after both executables and the archive pass validation.
        shutil.move(str(main_dir), str(release_dir))
        shutil.move(str(temp_zip), str(target_zip))
    print("[5/5] Build succeeded.")
    print(f"Launch: {release_dir / 'TetherGuard.exe'}")
    print(f"Portable archive: {target_zip}")
    print("SHA-256:", hashlib.sha256(target_zip.read_bytes()).hexdigest())

if __name__ == "__main__":
    try:
        build()
    except Exception as exc:
        print(f"BUILD FAILED: {type(exc).__name__}: {exc}", file=sys.stderr)
        print("No successful release should be distributed until all five stages pass.", file=sys.stderr)
        sys.exit(1)
