# TetherGuard — Privacy notice

**Version:** 0.1.0-beta.4 (Android and Windows)  
**Document date:** 30 December 2026  
**Maintainer:** Nikhil Kumar  
**Scope:** Consumer beta distributed by the maintainer. This notice describes this version of the applications, not earlier experimental builds or a future release.

## 1. Overview

TetherGuard helps you review whether your own Android phone's Wi-Fi hotspot is still needed by your trusted Windows devices. It uses locally authenticated presence messages. It recommends reviewing hotspot shutdown; it never turns the hotspot off automatically in this consumer version.

There is no TetherGuard account, required cloud account with the developer, advertising feature, developer-operated monitoring server, or developer analytics upload implemented in the reviewed application source. The monitoring protocol is designed to operate over your local network. The Android QR scanner uses Google Play services, which has its own data processing described below.

## 2. Information handled and why

| Information | Purpose | Where it is handled |
| --- | --- | --- |
| User-selected device ID, e.g. laptop01 | Identify a saved trusted identity and associate authenticated messages with it. This is not a hardware serial number. | Android Keystore alias; Windows protected key filename; local protocol and UI. |
| Random 256-bit shared pairing key | Establish cryptographic trust between your phone and Windows companion. | Windows generates the key and protects its stored copy with current-user Windows DPAPI. Android imports the key into Android Keystore after explicit confirmation. Temporarily visible in a private QR and held in memory during pairing/use. |
| QR scan result | Obtain the selected identity and its pairing secret. | Google Code Scanner performs scanning on the phone, then the app receives the decoded value. The app validates it and stages a short-lived confirmation. It does not intentionally save raw QR images or raw scan text to files or logs. |
| Network adapter index/name, network profile name, private IPv4 address, gateway and subnet prefix | Help you identify your own hotspot connection; verify the selected route and detect changes. | Queried locally using Windows networking APIs; used in memory and shown as needed in the companion. No developer-server upload is implemented. |
| UDP peer IP address and port, device ID, random challenge values, sequence numbers and authentication tags | Authenticate local heartbeat messages and associate them with a current protocol exchange. | Exchanged between selected Windows companion and listening Android app over UDP. The Android receiver keeps transient session state and counters in memory. |
| Hotspot on/off/unknown status | Display verified Android tethering status and stop monitoring when appropriate. | Android tethering status callback and local UI/service state. |
| Enrolled device status, last verified heartbeat age, session counters and recommendation state | Display presence, detect silence and grace periods, and withdraw stale recommendations. | Android live session state; local Windows sender status; generic Android notification messages. No historical session database is implemented. |
| Selected session duration, silence threshold and grace period | Restore your monitoring preferences. | Android app-private SharedPreferences. These are ordinary preferences, not secret-key storage. |
| Optional Windows sign-in registration | If you explicitly enable it, launch the companion idle at Windows sign-in. | Current user's Windows Run registry entry containing the executable path and startup flag. It contains no pairing key; no monitoring is started merely by signing in. |

The code scanner's camera experience is provided by Google Play services. TetherGuard itself does not request direct camera access in its source manifest. It does not implement collection of contacts, SMS, call history, microphone audio, location coordinates, payment credentials, UPI PINs, browser history, or the contents of other apps. It does not inspect hotspot clients' web traffic, capture arbitrary packets or maintain a comprehensive list of connected clients. The custom UDP protocol reads its own received datagrams; it ignores invalid or unrecognized identities.

## 3. Local communication

When you explicitly start monitoring, the Android app opens a UDP listener (port 45679). The authorized Windows companion sends its signed messages to the selected private IPv4 gateway using the selected local source address. Device IDs, nonces, sequence numbers and tags are authenticated, **not encrypted** by the TetherGuard protocol. A party able to observe the network may see this metadata and infer activity patterns. The raw shared pairing key is not transmitted in heartbeat messages.

The listener is not explicitly bound to a hotspot-only interface; network reachability depends on Android and your network configuration. The app authenticates messages rather than treating a source address as proof of identity. Only use the software on networks and devices you own or are authorized to administer.

## 4. Third-party processing and platform services

The Android app uses the Google Code Scanner API (Google Play services) for QR pairing. Google states that scanner image processing is local to the device and that Google does not retain scan images or results. Google also explains that ML Kit may contact its servers for updates and send performance and utilization metrics. Consequently, the developer cannot promise that all platform/SDK activity is offline or that no third-party metrics are processed.

See Google's [Code Scanner documentation](https://developers.google.com/ml-kit/vision/barcode-scanning/code-scanner), [ML Kit terms and privacy information](https://developers.google.com/ml-kit/terms) and [Google Privacy Policy](https://policies.google.com/privacy). A scanner module download may be needed before pairing works.

Android and Windows also provide notifications, system networking, key storage and normal security services. Their independent diagnostics, security checks, backups, crash reports and privacy settings are governed by the platform provider, your device configuration and any applicable organizational policies. This notice does not purport to control those services.

The reviewed TetherGuard code does not implement sale of user information, advertising profiles, or sharing monitoring records with a TetherGuard backend.

## 5. Retention and deletion

- Pairing keys and their IDs remain stored until removed or their corresponding local app/account data is cleared. Closing a QR window, pausing traffic or ending a session does not revoke a shared key.
- Android keeps your timing preferences across normal restarts and compatible updates. The manifest disables application backup and the supplied backup/transfer rules exclude application data. Device- or system-level behavior is outside our control.
- Live protocol state is not written to a dedicated persistent history database. Stopping a session removes the current live display, closes its receiver and clears its monitoring/recommendation notifications. Some status messages can remain in memory until the app is closed; the OS may retain its own notification history, diagnostic records or crash data.
- While idle, use **Devices** to remove an additional trusted identity from Android. This removes that phone's saved key only; it does not delete the Windows copy. The primary identity has no ordinary in-app removal/rotation control in beta.4. Contact the maintainer privately before resetting it.
- On Windows, stop monitoring, close the companion and any pairing window, disable optional startup registration, then deliberately remove the intended protected .key file from %LOCALAPPDATA%\TetherGuard if you mean to discard that identity. Removing the portable application folder alone does not remove keys or the optional sign-in entry. Deleting keys may require pairing again; it is not a routine troubleshooting step.
- If you intend to discard all Android app data, use Android's app storage controls or uninstall the app. This destroys local preferences/pairings or may make saved keys inaccessible, so expect to pair again. Verify removal before treating an identity as revoked. OS backups and external copies are not necessarily erased by deletion.
- If you share a private pairing QR or suspect key exposure, stop monitoring on both devices, discontinue that identity and arrange replacement keys on both devices. Do not rely on the QR countdown, app update or Windows-only file deletion as revocation.

See the security documentation for the limitations of protected key storage.

## 6. User control

You choose which devices to pair, when to start/stop monitoring, and whether to review a recommendation. Windows requires explicit confirmation of hotspot ownership before sending heartbeats. The phone's notifications can be disabled in Settings; monitoring is designed to stop when required notifications are no longer available. The Safe Preview is a dry run. Only you operate the hotspot switch.

Android and Windows provide their own permission, notification and security controls. Never disable Play Protect, antivirus, payment-app protections or organization-managed security policies to install or use TetherGuard.

## 7. Voluntary testing and issue reports

If you choose to contact the developer, a support report may include app and OS versions, phone model, steps to reproduce a problem, relevant status and an optional redacted screenshot. Use the private contact through which you received the beta. When the public-release private vulnerability reporting channel is enabled, security reports may be submitted through GitHub as described in [SECURITY.md](SECURITY.md). GitHub handles those submitted reports under its own service terms and privacy policies; this is a voluntary external contact channel, not application telemetry. This information is supplied voluntarily for investigating and resolving the reported issue rather than automatically collected by the app.

Do not send private pairing QR images, keys, signing files, passwords, payment information, phone numbers, unique hardware identifiers, private network details or unredacted logs. Only provide the minimum necessary information. Contact the maintainer through the same channel for questions about information you submitted or to request its deletion; handling of that report may also be subject to the messaging platform's retention rules.

## 8. Changes and contact

This is a version-specific beta notice; it is not a certification, a statement of universal platform compatibility or a claim of compliance with any particular privacy law. A new version that changes permissions, data handling, SDKs or distribution should have its notice reviewed and revised before release. For questions during private testing, contact the maintainer via your existing private beta contact.

For technical details, see [SECURITY.md](SECURITY.md) and [PERMISSIONS.md](PERMISSIONS.md).
