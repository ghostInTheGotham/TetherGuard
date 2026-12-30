# Architecture

TetherGuard beta.4 splits evidence gathering, decision policy and the user-operated hotspot action. The phone and Windows companion exchange authenticated presence messages; neither the sender nor the presence engine receives authority to operate the hotspot.

## Android components

| Source | Responsibility |
| --- | --- |
| app/src/main/java/dev/smarthotspot/lab/MainActivity.kt | Compose application entry point and screen/state integration |
| MonochromeDashboard.kt, OverviewNavigation.kt, LiveSessionPanel.kt | Overview, navigation, readiness and typed live-session presentation |
| PairingPanel.kt, PairingCode.java, TrustedDeviceRegistry.kt | Explicit QR pairing, key validation/import, stored identity inventory |
| BackgroundPresenceService.kt | User-started connected-device foreground service, Android notification lifecycle, receiver-control boundary |
| HotspotProbe.kt | Android Wi-Fi tethering state callback |
| ConsumerPresenceMonitor.java, MultiDeviceMonitor.java | Authenticated UDP listener, per-device challenge state, verified heartbeats, enrollment and policy evidence |
| LiveSessionSnapshot.java | Typed immutable live-session presentation data |
| ConsumerRecommendationPolicy.java, ManualShutdownController.kt | Recommendation display/withdrawal and explicit ordinary Settings navigation gate |
| SessionPreferences.kt | Persisted duration/silence/grace preferences |

Some class names are inherited from experimental development stages. Name alone is not authority: the consumer service exposes a narrow recommendation interface and does not invoke an automatic tethering actuator.

## Windows components

| Source under windows/windows/ | Responsibility |
| --- | --- |
| TetherGuardCompanion.py | Local network enumeration, device/network selection, control and authorization, GUI |
| PresenceSenderCompanion.cpp | Native HMAC challenge verification and heartbeat sender using Winsock, Windows CNG and DPAPI |
| PrivatePairing.py, qr_encoder.py | Private QR display and protected key creation/readback |
| StartupControl.py | Optional current-user sign-in entry; launch idle |
| TrayControl.py | Tray state, restore and user controls |
| PackagingRuntime.py, BuildNative.cmd, ../BuildRelease.py | Portable build and runtime packaging |

## Decision flow

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Waiting: user starts ready session
    Waiting --> Discovering: first verified heartbeat
    Discovering --> Active: discovery complete and active device
    Discovering --> Grace: discovery complete and all enrolled quiet
    Active --> Grace: all enrolled devices exceed silence
    Grace --> Active: recovery or late enrollment
    Grace --> Review: grace expires with fresh evidence
    Review --> Active: recovery or late enrollment
    Waiting --> Idle: stop or expiry / unavailable evidence
    Discovering --> Idle: stop or expiry / unavailable evidence
    Active --> Idle: stop or expiry / unavailable evidence
    Grace --> Idle: stop or expiry / unavailable evidence
    Review --> Idle: stop or expiry / verified hotspot OFF
```

The diagram summarizes the consumer decision state, not the full foreground-service state machine. Discovery is ten seconds beginning with the first verified heartbeat; additional trusted identities may enroll later. The original session deadline never extends because of enrollment. Before any verified heartbeat, no recommendation is allowed. During Safe Preview, the Review state is a dry-run display: no separate normal recommendation alert or external Settings action.

A saved credential is not a currently enrolled or active device. Network silence is not proof of physical device disconnection. Android decides presence based on verified receiver-side evidence, not Windows send counts.

## Security boundary

- Windows uses the explicitly selected private local source/gateway and authenticated messages over UDP port 45679.
- Android verifies message integrity/authenticity with HMAC-SHA256 and tracks fresh challenges, endpoint association and increasing sequence numbers. The protocol does not encrypt payload metadata.
- Windows keys use current-user DPAPI; Android imports local shared keys into Android Keystore. Private QR values are reusable secrets.
- User-initiated foreground monitoring can end on expiry, stop, verified hotspot OFF, or unavailable/stale evidence. The consumer action boundary opens ordinary wireless settings only after a current recommendation and explicit visible/unlocked user action.
- The hotspot switch itself always belongs to the user. There is no independent all-client visibility, firewall or automatic tethering control.

See [SECURITY.md](../SECURITY.md) for residual risks, [PRIVACY.md](../PRIVACY.md) for data handling and [PERMISSIONS.md](../PERMISSIONS.md) for permission declarations.
