# Release checklist

## Evidence already provided for app baseline 0.9.0

- [x] Compilation and installation.
- [x] Direct-IP security smoke test: 16/16 PASS.
- [x] Functional regression checklist: 16/16 PASS, including playback, cameras, QR, kiosk, persistence, language and theme.
- [x] Earlier physical validation of iPhone and Android control on this installation.

## Evidence for v0.9.2 (2026-12-17)

- [x] Debug and release compilation; update installed on original tablet.
- [x] Physical regression including HTTPS on iOS/Android, playback from microSD, both cameras, camera timeout, kiosk and state persistence.
- [x] 15-minute simultaneous playback/monitoring and security smoke test (16/16 PASS).
- [x] Independent Pixel Tablet emulator installation and initial setup/interface checks; actual video playback intentionally omitted.
- [x] Gitleaks scanned the staged v0.9.2 source snapshot and reported no findings; this is not proof of absence of secrets.
- [x] Runtime POM license inventory (87 coordinates) and collected third-party source notices.
- [ ] Second physical device as GIBER host (available spare phone was Android 10, below minimum API 33).
- [x] Build 25 compiled from a clean source snapshot and passed tablet functional regression, but two display labels still showed 0.8.1.
- [x] Verify build 26 reports v1.0.0 in the tablet header, About and web dashboard; confirm signed update, HTTPS smoke and media/camera regression.
- [ ] Final staged-source audit and publication approval.

## Before publishing a release candidate

- [ ] Run the local release preparation audit; resolve each finding.
- [ ] Verify index, untracked files, all reachable Git refs/history, ignored-but-tracked files; confirm no private material.
- [ ] Rotate any access tokens that have been shared. Do not publish real QR screenshots or logs.
- [ ] Review backups outside the repository; do not add them to Git.
- [x] Review resolved dependency graph and re-run OSV after toolchain fixes (195 queried versions, zero matches on 2026-12-17).
- [ ] Verify complete licenses/notices, APK contents, manual reachability and advisory status before publication (see THIRD_PARTY.md).
- [ ] Confirm copyright holder and ownership of code, artwork and assets; remove personal/proprietary media.
- [ ] Check a clean checkout builds with the documented toolchain.
- [ ] Validate a fresh install independently from the existing tablet install; do not erase the working device to do so.
- [ ] Test QR enrollment and TLS certificate trust on iOS and Android, IP change, hotspot stop/restart, camera disconnect and denied permissions.
- [ ] Test SD card removal/reinsert and playback cancellation, plus repeated playback/camera sessions.
- [ ] Configure private vulnerability reporting and sanitize screenshots.
- [ ] Decide release signing/distribution method separately; keep signing keys and passwords outside Git.
- [ ] Verify a clean public candidate before granting publication approval. No public repo, commit, tag or push is performed by the preparation script.

A clean heuristic scan does not prove absence of secrets. It complements manual review and dedicated scanners. Any findings in history require review before publication; adding a path to .gitignore only affects future untracked files.
