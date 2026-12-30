<div align="center">
  <img src="assets/TetherGuard-Logo.png" width="108" alt="TetherGuard shield and Wi-Fi mark" />
  <h1>TetherGuard</h1>
  <p><strong>Trusted-device monitoring for your hotspot.</strong></p>
  <p>
    <strong>0.1.0-beta.4</strong> · Android 16+ · Windows x64 · Private beta
  </p>
</div>

TetherGuard is a two-platform utility that helps you identify when your own laptop or other trusted computers no longer need your Android phone's Wi-Fi hotspot. It pairs devices using private QR credentials, verifies authenticated heartbeats locally, and prompts you to review the hotspot after enrolled trusted devices become quiet.

**The consumer beta never switches off your hotspot automatically.** You decide whether to turn it off using Android's settings. Switching off the hotspot disconnects every connected client, including untrusted devices.

## The problem

A phone hotspot may remain on after a laptop sleeps, disconnects or stops using it. Other clients can keep the hotspot connected, which makes ordinary inactivity behavior insufficient for this particular use case.

TetherGuard takes a different approach: use positive cryptographic evidence of trusted-device presence instead of assuming that every connected client should keep the hotspot alive. Missing heartbeats are a signal to review the connection, not proof that a laptop has shut down or that no client needs internet access.

## What it does

- Pair a primary Windows identity and up to eight additional trusted identities.
- Verify HMAC-SHA256 challenge-response heartbeats over the local network.
- Track enrolled devices individually within a timed monitoring session.
- Detect silence, apply a configurable grace period, and withdraw a recommendation when authenticated presence recovers or another trusted participant enrolls.
- Offer Safe Preview: a fixed five-minute dry run with no hotspot action or external Settings navigation.
- Support Android foreground monitoring with visible notifications and a Stop action, subject to platform availability.
- Provide Windows device pairing, monitoring, pause/resume, tray controls and opt-in idle startup.
- Store Android credentials in Android Keystore and Windows credentials with per-user DPAPI.

## How it works

```mermaid
flowchart LR
    subgraph PC["Windows companion"]
        W["Select identity and hotspot"]
        H["Authenticated heartbeat sender"]
        W --> H
    end
    subgraph Phone["Android app"]
        V["Verify challenge and HMAC"]
        E["Enroll verified devices"]
        D{"All enrolled devices quiet<br/>after grace?"}
        N["Recommend manual review"]
        M["Keep monitoring"]
        V --> E --> D
        D -->|Yes| N
        D -->|No| M
        M --> V
    end
    H <-->|Local UDP| V
    N --> U["User reviews and operates<br/>the hotspot switch"]
```

Pairing is a separate user-confirmed step. A private QR carries a reusable shared secret; never publish it. Only a verified heartbeat enrolls an identity for the current session.

[Architecture and state model](docs/ARCHITECTURE.md) · [Security model](SECURITY.md) · [Privacy notice](PRIVACY.md) · [Permissions](PERMISSIONS.md)

## Getting started

### Requirements

| Android | Windows |
| --- | --- |
| Android 16 or newer (min API 36) | Windows x64 with Wi-Fi |
| Device exposes tethering status to the app | Full extracted companion folder |
| Google Play services code scanner for pairing | Own phone hotspot and explicit network authorization |
| Monitoring notifications enabled | No automatic monitoring on launch |

Compatibility depends on device implementation and OS/network configuration. The Windows executables in beta.4 are unsigned. If a security product or payment app blocks use, stop and report the warning; do not bypass safeguards.

### Installation and first session

The beta distribution is not yet publicly published. Use the exact verified artifacts supplied privately by the maintainer.

1. Install or update the Android release APK normally, preserving existing pairings when the signature matches.
2. Extract the entire Windows portable ZIP and launch the companion.
3. On Windows, open **Device pairing**; create or select `laptop01`, then show its private QR. Keep it off screenshots and recordings.
4. On Android, open **Settings → Pair primary device**, scan the QR and confirm that it came from your own Windows computer.
5. Enable monitoring notifications. Turn on your own phone hotspot, connect the laptop, and select the matching Windows route and identity.
6. Run **Safe Preview** on Android and explicitly authorize and start Windows monitoring. Confirm verified presence on Android, then pause/resume to see absence and recovery.
7. Stop both monitors. For real reminders, use normal monitoring and independently decide whether to switch off the hotspot.

Read the [installation guide and user manual](docs/TetherGuard-Beta4-User-Manual.pdf) for full instructions.

## Technology stack

| Layer | Implementation |
| --- | --- |
| Android UI | Kotlin, Jetpack Compose, Material 3 |
| Monitoring and policy | Java protocol, enrollment and decision engines; Kotlin foreground-service integration |
| Android platform | TetheringManager status callbacks, Android Keystore, Android notifications |
| Windows UI | Python, Tkinter/ttk, pystray, Pillow |
| Windows native sender | C++17, Winsock, Windows CNG HMAC, DPAPI |
| Pairing | Private QR, Google Code Scanner, explicit import confirmation |
| Transport and authentication | Local UDP, HMAC-SHA256, fresh challenges and monotonic sequence checks |
| Build tools | Android Studio / Gradle; Python / PyInstaller and MSVC |

## Repository layout

```text
TetherGuard/
├── android/                Android Gradle project
│   ├── app/src/            Verified consumer app source and resources
│   ├── gradle/             Version catalog and Gradle wrapper
│   └── checks/             Host JVM protocol/policy checks
├── windows/                Windows companion source/build kit
│   ├── windows/            Python GUI, native helper and resources
│   └── checks/             Windows companion fixture tests
├── assets/                 Original branding
├── docs/                   Manual, architecture and verification notes
├── PRIVACY.md
├── SECURITY.md
├── PERMISSIONS.md
└── THIRD_PARTY_NOTICES.md
```

## Build from source

### Android

Open the `android/` project in Android Studio with its compatible SDK 37, Gradle 9.6.0 and Java 25 daemon toolchain environment. Configure the local SDK path on your own machine; do not commit `local.properties`.

From Windows PowerShell:

```powershell
Set-Location android
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:lintRelease
```

A release artifact must be signed through an authorized local release process. No release signing keystore or credentials are distributed in this repository. A locally generated debug APK is not the exact signed beta.4 release or an in-place upgrade for a differently signed installation.

### Windows

Use an x64 Windows Python environment and Microsoft C++ Build Tools. From the repository root:

```powershell
Set-Location windows
python -m pip install -r requirements-build.txt
python BuildRelease.py
```

The builder runs smoke checks and writes the portable package under `windows/dist/`. Keep the entire extracted runtime folder together. A rebuild may not be byte-identical to the maintainer's original beta artifacts.

## Validation and current status

The beta.4 Android runtime source was promoted from the tested Stage 19.7 source tree without runtime changes. For the source repository, two unused legacy debug-only Shizuku dependencies were removed and the local Gradle ZIP reference was replaced with an official checksum-pinned distribution URL. The separately staged Android and Windows source builds succeeded on the maintainer’s development PC; the rebuilt executables are not substitutes for the tested distribution artifacts. The Windows runtime was preserved except for the version value. The maintainer reported successful Android builds/lint, signing, on-device monitoring tests, external and background behavior checks, and Windows release tests. Host fixture results and the exact release artifact hashes are recorded in the documentation.

- [Beta.4 release notes](docs/RELEASE-NOTES.md)
- [Testing and evidence](docs/TESTING.md)
- [Release checklist](docs/RELEASE-CHECKLIST.md)
- [Known limitations and security reporting](SECURITY.md)

External beta compatibility testing is still in progress. Do not interpret the acceptance-test results as a guarantee for all manufacturers, Windows installations or payment applications.

## Engineering decision: why manual shutdown?

Early prototypes explored the Android hotspot shutdown capability. An Accessibility-based implementation could operate on one test phone but created security and payment-app compatibility concerns. The consumer architecture was redesigned to separate presence detection from the shutdown action and to remove Accessibility-dependent automation. The current release retains authenticated monitoring and adds explicit, user-operated shutdown recommendations.

This project prioritizes a transparent, supported consumer workflow rather than circumventing system security restrictions.

## Maintainer

Developed by **Nikhil Kumar** as a cross-platform engineering project.

The maintainer has selected the [MIT License](LICENSE) for TetherGuard's original code and project documentation to which the maintainer holds rights. Third-party code, libraries, bundled runtimes and assets retain their own applicable terms and notices. See [third-party notices](THIRD_PARTY_NOTICES.md). The repository and beta distribution remain private pending final approval; selecting a license does not establish that redistribution obligations for bundled dependencies have been fully reviewed.

The maintainer has reviewed a 76-second product demonstration using real beta.4 captures, including Safe Preview and separately captured recovery. Network identifiers and unrelated status-bar information were removed. See the [demonstration record](docs/DEMO-SCRIPT.md). The approved video will be shared separately or as a release asset after the publication decision.

For security issues, use the private contact instructions in [SECURITY.md](SECURITY.md). Never publish pairing secrets, payment information, full unredacted logs or signing material in an issue.
