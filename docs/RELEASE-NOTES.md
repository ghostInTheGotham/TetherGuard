# TetherGuard 0.1.0-beta.4 — release notes

**Channel:** Private beta · **Prepared:** 30 December 2026 · **Status:** Awaiting final public-release approval

TetherGuard is a two-platform utility that monitors authenticated trusted-device presence on a user-owned Android phone hotspot and prompts the user to review the hotspot when enrolled devices become quiet. The consumer version never turns off a hotspot automatically.

## Highlights since beta.3

- Minimal monochrome Android and Windows interfaces; unified shield-and-Wi-Fi branding.
- Clearer Android readiness, trusted-device inventory, configurable session timings, live session state and manual review guidance.
- Windows identity and route selection, explicit start authorization, pause/resume, separate private pairing, tray controls and optional idle-only sign-in startup.
- Existing HMAC-SHA256 challenge-response heartbeat authentication, session enrollment, grace periods and recommendation withdrawal are retained.
- Safe Preview simulates recommendation state for five minutes without automatic shutdown or external Settings navigation.
- Android consumer release does not declare an Accessibility service or Shizuku provider; no privileged tethering shutdown workflow.
- Source-only private GitHub repository, user manual, permissions, privacy and security documentation prepared. The repository's Gradle distribution is portable and checksum-pinned.

## Requirements

- Android 16+ (min API 36); app package `dev.smarthotspot.lab`, version code 10, target API 37.
- Windows x64; extract the entire portable companion folder. Its executables are unsigned.
- A user-owned hotspot, compatible tethering status reporting, enabled required monitoring notifications and Google Play services Code Scanner for pairing.
- Use only locally authorized trusted devices. Keep system protections enabled and respect platform warnings.

## Tested release components

| File | SHA-256 |
| --- | --- |
| TetherGuard-Android-0.1.0-beta.4.apk | `4E371111D118BEA519DA230CD8D09AC6591CF2EA6F3ED044C92E1828A18745FE` |
| TetherGuard-0.1.0-beta.4-Windows-x64.zip | `16CD5235AFDC9970A49EF906EBC9C5D2144DC9CEAEBF81872D29758BFCFB94CD` |

The original Android release APK is scheme-v2 signed, with the established release certificate. The two component hashes are the maintainer's tested reference values; the final documentation-inclusive distribution archive will have a separate checksum. Do not substitute later source-build verification packages.

## Verification and limitations

- Maintainer-reported Stage 20.2 A/B/C (47/47 criteria) validated the earlier Stage 19.7 checkpoint; Stage 20.4 A/B (24/24 criteria) validated beta.4 locally. These are scoped acceptance criteria, not an independent audit.
- Separate staged Android builds/lint and the Windows build/smoke checks passed on the maintainer's PC. The original private repository snapshot was checked for all 111 approved files. This does not establish reproducible bit-identical release binaries.
- The signed APK permission dump contains six expected platform requests and one AndroidX-generated app-scoped receiver permission. Its compiled protection-level value is `0x00000002` (signature).
- At the latest recorded external beta tally, five testers reported passes and five were pending; the devices and scenarios were not fully documented. No universal compatibility claim.
- Missing heartbeats are not evidence of physical disconnection. The app does not enumerate every hotspot client or independently block untrusted clients. Manual hotspot shutdown disconnects every connected client.
- HMAC authenticates messages but does not encrypt them. The private QR contains a reusable shared key; do not share or record it.
- Windows executables are unsigned. Respect security warnings and report compatibility issues privately. This project is not independently security audited.

## Getting started

Read the [user manual](TetherGuard-Beta4-User-Manual.pdf) and [security guidance](../SECURITY.md). Pair in private, enable monitoring notifications, start with Safe Preview and stop both monitors after verifying recovery. The user must manually operate the hotspot switch when appropriate.

The maintainer selected MIT for original project code and documentation (see [LICENSE](../LICENSE)); third-party terms still apply. GitHub private vulnerability reporting is the selected public-beta security channel, to be enabled and verified at the approved public visibility transition. The 76-second redacted product demonstration has been reviewed by the maintainer. No public release or full third-party license audit is implied. Complete the [release checklist](RELEASE-CHECKLIST.md) before changing visibility or publishing binaries.
