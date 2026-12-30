# Testing and verification — beta.4

## Evidence recorded before repository preparation

| Evidence | Reported status | Scope |
| --- | --- | --- |
| Stage 19.7 Android source integrity | 49/49 source files matched the promotion manifest | Consumer app/src tree |
| Stage 20.3 Android promotion | Version 0.1.0-beta.4, code 10; source unchanged | Maintainer's local promotion log |
| Android clean build, debug/release assembly and lintRelease | Build succeeded | Maintainer's Windows/Android Studio environment; warning output is not equivalent to a warning-free build |
| Android APK signature | APK Signature Scheme v2 verified | Maintainer's apksigner output |
| Android manifest restricted-mechanism filter | No Accessibility, Shizuku, WRITE_SETTINGS or TETHER_PRIVILEGED matches | Maintainer's signed APK manifest filter |
| APK permission dump | Six expected source permissions plus one app-scoped dynamic receiver permission | See PERMISSIONS.md; compiled protection level remains a release check |
| Windows host-independent fixture checks | 258 assertions reported passed | Stage 20.3 source kit; synthetic/loopback and mocked environments, not all real Windows behavior |
| Windows portable build | Native helper, GUI and pairing worker packaged; smoke checks passed | Maintainer's local build logs |
| Stage 20.2 A/B/C | 47/47 criteria reported passed | Stage 19.7 maintainer acceptance tests |
| Stage 20.4 A/B | 24/24 criteria reported passed | Beta.4 maintainer acceptance tests |
| External beta | 5 testers reported passed, 5 pending at the latest provided tally | Device models and precise scenarios were not all recorded; not universal compatibility |

Evidence excerpts: [Android JVM check results from Stage 19.7](android-jvm-results-stage19.7.txt) and [Windows beta.4 fixture results](../windows/checks/RESULTS.txt). These are historical results, not new test runs during GitHub preparation.

## Source-level checks

The optional JVM tests under android/checks exercise consumer policy, multi-device authentication, enrollment, session review and display metadata without a phone. Only synthetic fixtures are used. They require a JDK with javac and java.

From repository root:

```powershell
python android/checks/RunConsumerChecks.py
```

The Windows checks live under windows/checks. Some require platform services, GUI dependencies or an appropriately compiled synthetic-key loopback helper; check each script's prerequisites before invoking it. The packaged Windows builder's smoke checks are separate from the 258 source fixture assertions.

Run Android Gradle assembly and lint and real-device acceptance again on a clean repository checkout before asserting that this staged repository can reproduce the build. Run the Windows build in a clean x64 Windows environment. Do not install or replace the known-good beta merely to test the repository's build process.

## Original beta.4 component hashes

These SHA-256 values were recorded from the maintainer's already tested artifacts and reconciled by the Stage 20.5A packager.

| File | SHA-256 |
| --- | --- |
| TetherGuard-Android-0.1.0-beta.4.apk | 4E371111D118BEA519DA230CD8D09AC6591CF2EA6F3ED044C92E1828A18745FE |
| TetherGuard-0.1.0-beta.4-Windows-x64.zip | 16CD5235AFDC9970A49EF906EBC9C5D2144DC9CEAEBF81872D29758BFCFB94CD |

The prior combined distribution staging archive (without these new documents) had SHA-256 E32E97058B9E1DC326C1CC83C1B61C83E834986964F312E4100A17C22DF0B452. Preserve that snapshot; a later final distribution archive will have a different digest.

The release Android signer SHA-256: 6F2CA610E00AD5BD01C30F5CADC663A6A2A496E7E8EBBC3B5D597C17E75DD172.

These digests are reference evidence, not source files, a signing key, independent proof of security or a promise of reproducible binaries.

## Remaining release tests

- Verify that the dependency-generated dynamic receiver permission has the expected signature protection level in the exact distribution APK.
- Confirm external testers' device/OS matrix, normal clean installation and functional monitoring/recovery where available.
- Confirm behavior on a clean Windows x64 PC without development tools; respect system warnings.
- Obtain final user manual, privacy/security notice and release/license review.
- Verify that final release files match the trusted component checksums, including the new documentation archive verification.
- No public release or LinkedIn launch until the maintainer explicitly approves the go/no-go.

Do not record private QR codes, credentials, identifiers, signing files, private network details or financial information while testing.
