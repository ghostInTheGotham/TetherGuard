# TetherGuard — Security design and vulnerability reporting

**Version:** 0.1.0-beta.4  
**Date:** 30 December 2026  
**Maintainer:** Nikhil Kumar  
**Status:** Beta; source-reviewed design, not an independent security audit or certification.

## Supported version and security scope

This document describes the consumer Android app (package dev.smarthotspot.lab, versionCode 10, min API 36, target API 37) and the Windows x64 companion. The Android version monitors authenticated device presence and recommends a manual review. It does not automatically toggle tethering, disconnect individual clients, block traffic or guarantee that an absent heartbeat means a laptop is physically disconnected.

Earlier Accessibility-based and privileged experiments are not the supported consumer security architecture. Do not install them as substitutes.

## 1. Architecture and trust boundary

```text
Windows companion                   Android phone
-----------------                   -------------
Private QR (owner confirms) ------> Android Keystore
Current-user DPAPI key              Imported shared key
Explicit identity + route + consent
        Authenticated UDP hello --> Session challenge
        Verify phone challenge  <-- Authenticated reply
        Signed heartbeats       --> Verify + enroll
                                    Silence + grace
                                    Current recommendation
                                    User reviews it
                                    User operates hotspot switch
```

The trust basis is possession of a shared pairing key, not an IP address, MAC address, hardware identity, Windows username or proof of physical device ownership. Choose your own hotspot and protect the paired computers and phone. There is no cloud identity provider, certificate-based client identity or hardware attestation in this beta.

## 2. Pairing and key management

- The Windows pairing worker generates 32 random bytes with the OS-backed random source. Each logical device should have its own key. Known demo values and invalid formats are rejected; existing identities are not silently overwritten. Android prevents reuse of an already-stored credential when adding an additional identity.
- The QR contains the device ID and **reusable 256-bit secret in clear form**, encoded as a QR image. Use it in person, outside recordings, screenshots, screen sharing and remote-viewing sessions. The pairing worker renders it without intentionally writing QR image files or placing the raw value on the clipboard. Its display expires after 60 seconds.
- Android validates a scan, shows a confirmation that expires after 30 seconds, and imports the secret into Android Keystore using HMAC-SHA256 signing authorization. Pairing is gated by idle/unlocked readiness. The key import is checked with a cryptographic operation. A stored key is not evidence of live presence.
- Primary ID: laptop01. Additional IDs use validated short labels and separate local keys; up to eight additional identities (nine total) are supported by the reviewed monitor.
- Windows stores protected files in %LOCALAPPDATA%\TetherGuard. DPAPI is used with current-user scope, not machine-wide scope; decryption normally requires the originating account and computer. The native C++ sender and the separate pairing worker access decrypted keys. The main GUI enumerates identity filenames rather than decoding keys itself.
- Key buffers are cleared where implemented and pending Android scan data is not saved in a UI state bundle. These are best-effort hygiene measures, not proof that every transient string, OS memory copy, screenshot, paging file or crash dump has been erased.
- Android Keystore protects stored key material against direct export in normal operation. Hardware-backed storage is not verified or required by this release. QR import necessarily exposes the secret temporarily before import; a compromised app or OS can still misuse keys. Windows DPAPI likewise cannot protect against arbitrary code acting under a compromised user account.
- Local deletion on one device does not delete or revoke copies elsewhere. Additional identities can be removed through the phone's Devices screen while idle. There is no first-class primary rekey/revocation UI in this version. For a leaked or compromised identity, stop both monitors, remove or reset affected keys on both sides, then pair a newly generated identity/key before resuming. Seek maintainer assistance for primary-key reset; do not delete working credentials simply to update or troubleshoot.

Platform references: [Android Keystore](https://developer.android.com/privacy-and-security/keystore), [Windows CryptProtectData](https://learn.microsoft.com/windows/win32/api/dpapi/nf-dpapi-cryptprotectdata).

## 3. Authenticated presence protocol

- The live consumer monitor uses UDP port 45679. Windows selects a private IPv4 gateway and local interface address, validates its local route, and explicitly requests monitoring only after the user authorizes it. The companion checks for route changes and stops on mismatch or failed revalidation; it does not automatically restart.
- The sender authenticates its hello with HMAC-SHA256; the receiver issues a fresh random 128-bit challenge correlated with the sender's random nonce. The sender validates the authenticated challenge before sending signed heartbeat messages.
- Receiver checks include strict message fields, recognized device identity, full HMAC verification, fresh challenge state, endpoint matching, and an increasing sequence number within a short-lived exchange. The tag comparison on Android uses MessageDigest.isEqual. Invalid tags, unexpected device IDs, malformed or duplicate/out-of-order heartbeats do not grant new verified presence. Authenticated hello messages alone do not enroll a participant.
- Pending exchanges expire after four seconds; active exchanges have a 20-second lifetime and are retired after ten seconds without verified activity. New exchanges use fresh random challenges. These protocol freshness controls are separate from the user-selected decision silence and grace durations.
- The sender uses a private control pipe for pause/resume/stop under GUI operation. A closed parent control pipe causes the native companion to stop; resuming requests a fresh challenge.
- HMAC supplies message authentication and integrity, not payload confidentiality, forward secrecy or non-repudiation. Device IDs and protocol metadata can be observed by an on-path party. The shared secret is not included in normal monitor packets. A verified tag shows knowledge of the secret; it does not establish that the device is uncompromised.
- A Windows "sent" count means the sender transmitted packets; it is not a delivery acknowledgment. The Android app's verified status is the relevant presence evidence.

## 4. Recommendation safety model

The monitor uses a fixed snapshot of saved trusted identities at session start, but only identities with a verified heartbeat during that session become enrolled participants.

1. Before the first verified heartbeat, no recommendation is available.
2. A ten-second discovery period begins after the first verified heartbeat. Later verified identities can still join without extending the original session deadline.
3. Any active enrolled trusted identity prevents the all-quiet recommendation.
4. Once all enrolled identities have exceeded the selected silence threshold, the grace period begins. Authenticated recovery or late enrollment cancels the recommendation and resets the grace state.
5. After the grace period, the normal consumer session may issue a revocable notification prompting manual review. The app checks current evidence, the verified hotspot state and notification availability.
6. Safe Preview uses five minutes, ten seconds of silence and a twenty-second grace period. It shows simulated recommendation state only, not the normal separate recommendation alert or an external Settings action.
7. The normal-session Settings action requires a visible, resumed, unlocked activity, an active non-preview session and a fresh current recommendation. It opens ordinary Android wireless settings only. The user must switch off the hotspot independently. A recommendation may become stale while the user is in Settings; review connected clients before acting.
8. Session expiry, user stop, verified hotspot OFF, loss of required notifications or stale/unavailable receiver evidence end or invalidate monitoring. The service is non-exported, uses a non-sticky start policy and removes live notifications when finished. Optional Windows startup opens idle.

Saved but unenrolled devices and untrusted clients do not prevent a recommendation. **Manual hotspot shutdown disconnects every connected client**, including those that the app cannot see. Silence can mean sleep, packet loss, sender failure, or network changes; no recommendation is proof that nobody needs the hotspot.

## 5. Threat model and residual risks

| Scenario | Implemented mitigation | Remaining limitation |
| --- | --- | --- |
| Unknown device attempts presence | Pre-saved key inventory, strict identity and HMAC checks | A party with a copied key can impersonate that identity. |
| Replay or tampering | Fresh challenges, short exchange lifetimes, endpoint binding, increasing sequence numbers, authentication tags | No claim of formal replay-proof security; active relays, delay, packet loss and compromised peers are not eliminated. |
| Leaked private QR | Explicit owner confirmation, short display/confirmation windows, protected storage and no intentional raw QR logging | The underlying key is reusable and does not expire with the display. No automatic rotation after exposure. |
| Wrong destination | Explicit network selection, private address/subnet checks, route revalidation and phone challenge authentication | A matching address/private network alone is not a trusted network; routing, network interception and relays remain possible. |
| Packet flooding or interference | Bounded packet parsing, known identities, short state lifetimes, evidence expiry | No formal denial-of-service resistance, interface isolation, rate limit for arbitrary traffic or availability guarantee. Android's listener uses a wildcard bind, not a hotspot-only bind. |
| Key theft or malware | Android Keystore, current-user DPAPI, separate pairing process, no intentional credential upload | Privileged malware, a compromised device/account, raw QR capture or memory access can undermine trust. No claim of hardware attestation or complete secure erasure. |
| Unsafe shutdown recommendation | Session enrollment, grace period, revocation, fresh evidence, Safe Preview, manual-only operation | Inactivity is not physical disconnection; untrusted or unenrolled clients may still need access. |
| Supply chain or modified package | Android release signing and published artifact digests; keep portable folder intact | Windows package is not Authenticode-signed; hashes rely on a trusted reference. No independently verified reproducible build or full dependency audit is claimed. |

This application is not a firewall, intrusion-detection system, access-control gateway or a replacement for a strong hotspot password. It is not designed for adversarial critical networks, payment protection or unattended safety-critical decisions.

## 6. Installation and artifact integrity

Use only the maintainer's verified files via a trusted distribution channel. Keep Android Play Protect and Windows security protections enabled; respect any payment-app warning or organizational restriction.

The Android beta.4 APK was reported by the maintainer's local verification to be signed with APK Signature Scheme v2 and the same development release certificate as earlier betas. The Windows portable executable package is unsigned; do not bypass a system block to run it. The Android signing certificate is separate from the per-device HMAC keys. Keep the signing keystore and passwords private.

Verified component hashes recorded during Stage 20.3–20.5A:

| Artifact | SHA-256 |
| --- | --- |
| TetherGuard-Android-0.1.0-beta.4.apk | 4E371111D118BEA519DA230CD8D09AC6591CF2EA6F3ED044C92E1828A18745FE |
| TetherGuard-0.1.0-beta.4-Windows-x64.zip | 16CD5235AFDC9970A49EF906EBC9C5D2144DC9CEAEBF81872D29758BFCFB94CD |

Android release signer SHA-256 fingerprint reported by apksigner:

```text
6F2CA610E00AD5BD01C30F5CADC663A6A2A496E7E8EBBC3B5D597C17E75DD172
```

Compare file digests against a trusted copy of the release checksums before installing. A match establishes byte equality against that reference, not the absence of vulnerabilities or malicious code. Final distribution archive hashes are issued separately after packaging; the component hashes above do not change when documentation is added.

## 7. Report a security issue

During private beta testing, report privately using the established contact through which you received TetherGuard. Include the version, OS/device model, affected component, description, observed impact, minimal reproduction steps using your own devices, and a redacted screenshot if useful. Do not include keys, QR codes, signing files, credentials, private network identifiers, personal or financial information, or unredacted logs. Test only on systems you own or are authorized to test. Never disable system protections to reproduce an issue.

Stop using the affected identity or feature if you suspect compromise. If Android, Windows or a payment application blocks an operation, stop and report the warning. Do not treat prior successful device tests as a universal guarantee. Avoid public disclosure of sensitive exploit details while the issue is awaiting investigation. For the public beta, the selected channel is GitHub private vulnerability reporting. After the repository becomes public with the maintainer's approval and private reporting is enabled, use the [repository Security advisories page](https://github.com/ghostInTheGotham/TetherGuard/security/advisories) and select **Report a vulnerability**. This channel must be enabled and verified before distributing public release artifacts or announcing the project. Until it is available, use the existing private beta contact. If no such contact is available, ask the maintainer for a private contact without including vulnerability details. Do not file a public issue containing security details or secrets.

## 8. Verification scope

This document reflects the reviewed Stage 19.7 Android source tree that was promoted to beta.4 without runtime changes, and the beta.4 Windows source kit. The maintainer supplied build, signing, hash and staged acceptance-test results, including the signed APK permission dump. The dump confirms six platform permission requests and one app-scoped dynamic receiver permission matching AndroidX Core’s manifest. A subsequent `aapt2 dump xmltree` result from the signed distribution APK confirms the receiver permission is declared and requested with `android:protectionLevel=0x00000002` (signature). See [PERMISSIONS.md](PERMISSIONS.md) for the verified inventory. The GitHub source candidate retains the 49 verified runtime source files but removes two old debug-only Shizuku dependencies and replaces the machine-local Gradle distribution path with the official checksum-pinned Gradle 9.6.0 URL. Independent clean builds from the staged source succeeded on the maintainer’s development PC; this is not a byte-identical rebuild of the release artifacts. This review did not independently run the distributed real binaries, inspect an entire merged APK manifest, validate every OEM, conduct penetration testing, or audit all transitive dependencies. Do not interpret the document as an external security assessment or a guarantee of security.
