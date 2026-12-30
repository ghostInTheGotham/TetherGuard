# TetherGuard beta.4 — demonstration plan

**Status:** The maintainer reviewed and approved the 76-second 1080×1350 silent beta.4 product demonstration. The original recording ends at simulated recommendation; recovery is shown from a separate real screenshot, explicitly labeled. Original audio was omitted. Network identifiers were covered by opaque redactions, unrelated status bars cropped, and 1.5× playback of the grace-period segment labeled. No claim of automatic hotspot shutdown. The raw footage remains private.

The table below is the original capture plan, retained for reference (not exact final edit timestamps).

| Time | Capture | Suggested narration / caption |
| --- | --- | --- |
| 0–8 s | App overview and Windows companion, both current beta.4 branding | “TetherGuard monitors trusted devices on my Android hotspot using a Windows companion.” |
| 8–18 s | Android readiness and already-paired, non-sensitive identity; Windows selected route (crop network details) and explicit ownership/start authorization | “Devices are paired privately, and monitoring begins only after explicit authorization.” |
| 18–30 s | Start Android Safe Preview; start Windows monitoring; show Android authenticated active presence | “Authenticated local heartbeats establish verified device presence.” |
| 30–47 s | Pause Windows monitoring; show silence/grace and simulated recommendation; use a clearly labeled time cut if the real interval is compressed | “If enrolled devices become quiet, TetherGuard waits through a grace period before recommending review.” |
| 47–63 s | Resume Windows monitoring; show Android verified recovery and recommendation withdrawal | “Authenticated recovery cancels the recommendation.” |
| 63–77 s | Stop both monitors; show idle state, hotspot remains on | “The consumer version never turns the hotspot off automatically. You stay in control.” |
| 77–85 s | Optional end card: TetherGuard • Android 16+ • Windows x64 • beta.4 | “Built to respect operating-system security boundaries.” |

## Capture checklist

- [ ] Android Overview, idle/ready (show beta.4 identification if visible).
- [ ] Android live session with verified presence, using only non-sensitive labels.
- [ ] Android Safe Preview simulated recommendation and recovered state.
- [ ] Windows branded companion with non-sensitive routing/identity details cropped.
- [ ] Record the sequence with current beta.4 binaries; do not use historical automatic-shutdown screenshots.
- [ ] Close private QR pairing windows before capture. Do not show any QR, pairing secret, credentials, signing paths, payment screens, private SSIDs/IPs, phone numbers, messages or other private identifiers.
- [ ] Inspect each frame at full size; crop/blur sensitive data before sharing. Void any capture that exposed a reusable pairing secret; follow private key-reset guidance if necessary.
- [ ] Keep the original hotspot on throughout Safe Preview. Label time cuts honestly. Stop both monitors after capture.

If a security product or payment app blocks an operation, stop rather than bypassing protections. Do not show the private repository URL as a public download or promise broad compatibility before the release decision.


## Final edit record

| Time | Material |
| --- | --- |
| 0–6 s | Branding and product description |
| 6–13 s | Problem and Android ready state |
| 13–21 s | Windows companion (network fields redacted) |
| 21–29 s | Safe Preview discovery and enrollment |
| 29–36 s | Verified presence |
| 36–48 s | Quiet state and grace period (1.5× playback) |
| 48–56 s | Simulated recommendation |
| 56–61 s | Dry-run session details |
| 61–68 s | Recovery (separate still) |
| 68–76 s | Technology stack and manual-shutdown limitation |

Approved demonstration SHA-256: `90FB3C85C2B9DE09C20FF2AF7D17B630542C0BDFF9D057FFE0B4ABDE82C81B33`.

The approved video is a separate distribution deliverable rather than an application source file. Its approval does not imply approval to publish the repository or beta binaries.
