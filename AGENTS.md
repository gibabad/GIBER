# GIBER repository instructions

GIBER is a local-first Android media player with browser control and optional camera preview. Read README.md, docs/ARCHITECTURE.md, SECURITY.md, and docs/RELEASE_CHECKLIST.md before changing relevant behavior.

## Scope and workflow
- Work only in this repository, `gibabad/GIBER`. Make focused branches and pull requests; do not delete other repositories, force-push, rewrite released tags, or merge unvalidated changes.
- Keep `main` and published releases stable. Never change versionName, versionCode, signing, dependency versions, applicationId (`com.giber.mediasystem`), minSdk (33), targetSdk, or compileSdk without maintainer approval.
- Do not reintroduce Android Studio example screens, placeholder graphics, unrelated applications, or generated build artifacts. Keep original GIBER branding and the English/Spanish interface and documentation.
- Keep the Gradle wrapper, build configuration, license texts, dependency notices and meaningful tests. Refresh dependency/advisory/license inventories when dependency changes are approved.

## Privacy and behavior invariants
- GIBER runs on a confirmed private hotspot; no public exposure, cloud service, credential sharing or insecure transport. Maintain per-installation CA identity, revocable URL tokens, HTTP policy, CSP and explicit camera authorization.
- Never commit private certificates/keys, tokens, QR screenshots, personal media, device-specific settings, local.properties, build outputs, or signing passwords.
- Keep media local via Android SAF, avoid blocking the main thread, and preserve playback, library/favorites, preferences, kiosk and camera-disconnect behavior. Use platform capability checks rather than hardcoded model/interface names.
- Do not start recording or monitoring automatically. Do not present the camera preview as a certified or safety-critical monitor.

## Validation
- Use the checked-in Gradle wrapper and the SDK/toolchain specified in the build files.
- Run `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --console=plain` for code/resource changes. Run `git diff --check` and a redacted secret scan before release.
- For changes affecting runtime behavior, verify on the real tablet when available: HTTPS QR enrollment on iOS/Android, the 16-case security smoke test, media playback plus both cameras, persistence and kiosk behavior. Never clear app data or uninstall the working tablet to test an upgrade.
- If a build, test, or hardware check cannot be performed, state that explicitly. Do not mark a check passed based only on inspection or an emulator.
- Keep public releases source-only until separate signing and binary distribution approval. The maintainer approves merges and release/publication actions.
