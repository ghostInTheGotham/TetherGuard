Stage 20.3 | Windows beta.4 source build
======================================
Monitoring, pairing, startup, tray, native helper, branding, and dependencies
are unchanged from Stage 19.7. Only version, build archive naming, and docs
are updated. This source kit is not an executable distribution.

1. Stop Android monitoring and exit all Windows companion instances.
2. Open PowerShell in this Windows folder. Use the same x64 Python and MSVC
   build environment as in the successful Stage 19.7 build.
       python -m pip install -r requirements-build.txt
       python BuildRelease.py
3. Wait for [5/5] Build succeeded, including both frozen-app smoke checks.
   The release folder is dist\TetherGuard and the archive is
   dist\TetherGuard-0.1.0-beta.4-Windows-x64.zip.
4. Launch from the release folder and check the displayed version.
   Authorize no monitoring for this initial smoke check.
5. Preserve the archive and record its SHA-256. Do not distribute until
   Stage 20.4 acceptance on these exact builds is complete.
6. Keep the Stage 19.7 archive unchanged for reference. Exit beta.4 and remove
   any beta.4 startup registration before running the old Windows package.
   Never delete %LOCALAPPDATA%\TetherGuard or replace existing keys.
