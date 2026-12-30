# Maintainer release checklist

**Channel: private beta.** Repository staging is not release publication.

- [x] Tested Stage 19.7 source checkpoint preserved.
- [x] Beta.4 component hashes recorded and signed Android release verified by maintainer.
- [x] Beta distribution staging archive created and exact component bytes checked.
- [x] Installation guide, privacy, security and permission documents prepared.
- [ ] Confirm signature protection level of the merged APK dynamic receiver permission.
- [ ] Inspect staged repository file inventory, review all Gradle/build files for secrets and verify clean-checkout builds/lint.
- [ ] Complete remaining compatibility beta feedback and record models/OS separately without identifying testers.
- [ ] Review third-party licensing and choose the original project licensing/distribution terms. No default license is selected by this staging kit.
- [ ] Configure a private vulnerability reporting/contact channel before making the repository public.
- [ ] Add current beta.4 screenshots only after redaction and review, not screenshots of historical experiments.
- [ ] Complete final release notes and demonstration materials.
- [ ] Reassemble the final documentation-inclusive distribution from unchanged component artifacts and calculate a new archive SHA-256.
- [ ] Obtain maintainer's final public-release GO before changing repository visibility, uploading public releases or announcing on LinkedIn.

If a scope, credential, dependency, permission or security warning differs from the reviewed build, stop and investigate rather than bypassing a control. Keep prior checkpoints and the real signing key outside the repository.

The project is a beta and is not independently security-audited. It never promises automatic hotspot shutdown in the consumer release.
