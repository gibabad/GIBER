# Changelog

## 1.0.0 — First source release

- Promote validated v0.9.2 to versionName 1.0.0 and versionCode 26. Both the tablet and web header display the installed app version; no playback, camera, HTTPS policy or dependency changes.
- Include third-party license and notice inventory; publish source rather than an unsigned or debug APK.
- Record the scope and limits of the security, physical-device and independent emulator checks in the release checklist.

## 0.9.2 — Release candidate (unreleased)

- Keep stable Android Gradle Plugin 9.5.3 and update eight buildscript modules identified during vulnerability review (including aligned Bouncy Castle modules).
- Kotlin Gradle plugin and runtime standard library resolved to 2.4.21. Debug and release toolchain trial compiled successfully.
- OSV check on 2026-12-17 returned no advisory matches for 195 exact package/version coordinates across the resolved buildscript and release-runtime reports. This is not a complete security assessment.
- Display the installed APK version dynamically; app versionName is 0.9.2.
- Physical-device regression passed, including a 15-minute playback/camera run and direct-IP security smoke 16/16. Independent Pixel Tablet emulator installation/setup passed; video playback was intentionally not tested in the emulator.

## 0.9.1 — Release preparation (unreleased)

- English and Spanish documentation, architecture, security notes, installation and release checklist.
- MIT license for original GIBER code.
- Local repository hygiene audit and third-party review instructions.
- No changes to runtime source or app version; app baseline remains 0.9.0.

## 0.9.0 — HTTP security and refactor

- Extracted remote HTTP handling/policy; strict request, host/origin and authentication checks.
- Per-page CSP nonce; HTTPS smoke test reported 16/16 PASS on the tablet.
- Existing player, camera, TLS, interface setup and personalization behavior retained.

## 0.8.1 — Personalization

- Device name, English/Spanish/automatic language, theme options and system information.

## 0.8.0 — Automation and kiosk

- Optional HTTPS on app open, boot notification and home app selection; session PIN and optional native screen pinning.

## 0.7.x — Autonomous security, setup and hardware

- Per-installation HTTPS identity with public CA export and revocable QR credentials.
- First-run setup wizard, local interface confirmation and hardware camera detection.
- Async playback work and SAF recovery improvements addressing observed freezes.

## 0.6.x — Library and mobile dashboard

- Folder import, search, thumbnail grid, favorites and persistent playback controls.
- iOS hostname and Android direct-IP HTTPS, tab navigation.

## Earlier development

- Prototype local media playback and remote camera/control; responsive UI and QR setup.
