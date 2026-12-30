# Maintainer release checklist

**Channel: private beta.** Repository staging is not release publication.

- [x] Tested Stage 19.7 source checkpoint preserved.
- [x] Beta.4 component hashes recorded and signed Android release verified by maintainer.
- [x] Beta distribution staging archive created and exact component bytes checked.
- [x] Installation guide, privacy, security and permission documents prepared.
- [x] Confirm signature protection level of the merged APK dynamic receiver permission (`0x00000002`).
- [x] Inspect staged and remote file inventory; verify clean staged Android builds/lint and Windows build/smoke checks on the maintainer's PC.
- [x] Push verified source snapshot to a private GitHub repository; original component artifacts unchanged.
- [ ] Obtain maintainer’s final manual source/dependency/secret review sign-off before public publication.
- [ ] Complete remaining compatibility beta feedback and record models/OS separately without identifying testers.
- [x] Maintainer selected MIT for original code and eligible project documentation.
- [x] Compare the 128-entry Gradle graph with cached license metadata and inspect 170 native Windows file records.
- [x] Prepare supplementary notices, the Windows and upstream pystray source archive, both GNU license texts and rebuild instructions.
- [ ] Review pystray source correspondence and confirm the modified-library build path. Keep source, notices and instructions available alongside the binary.
- [ ] Verify applicable Visual C++ and Windows SDK redistribution terms, including the NumPy-supplied MSVCP runtime. Review actual package channel terms and any component-specific notices.
- [ ] Check Android-specific notices and Google SDK terms, including how recipients can access the notices. Verify the final combined distribution before external release.
- [x] Maintainer selected GitHub private vulnerability reporting; policy prepared.
- [ ] At the authorized public visibility transition, enable and verify GitHub private vulnerability reporting before binary publication or announcement.
- [x] Actual beta.4 captures reviewed as part of the redacted demonstration video; original unredacted captures remain private. Standalone screenshots are optional and require their own privacy review.
- [x] Prepare beta.4 release notes and demonstration capture plan (draft, private).
- [x] Maintainer approved the 76-second redacted product demonstration.
- [ ] Review final notes, license and security policy before publication.
- [ ] Reassemble the final documentation-inclusive distribution from unchanged component artifacts and calculate a new archive SHA-256.
- [ ] Obtain maintainer's final public-release GO before changing repository visibility, uploading public releases or announcing on LinkedIn.

If a scope, credential, dependency, permission or security warning differs from the reviewed build, stop and investigate rather than bypassing a control. Keep prior checkpoints and the real signing key outside the repository.

The project is a beta and is not independently security-audited. It never promises automatic hotspot shutdown in the consumer release.
