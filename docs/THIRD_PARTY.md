# Third-party dependencies and notices

MIT applies to GIBER's original code only. It does not relicense bundled third-party code, Gradle wrapper, libraries, fonts, icons, images or media. Preserve applicable third-party copyright notices and license texts.

Before publishing, generate the resolved dependency inventory with the local Gradle wrapper:

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

Review versions and transitive dependencies against authoritative project licenses and current advisories. Check dependencies including AndroidX, Bouncy Castle, QR generation and mDNS if present in the resolved tree, and any Gradle plugins/wrapper. These are review candidates, not a complete or verified dependency list. Inspect any packaging exclusions under META-INF, especially license and notice files: if duplicates were excluded, make sure required notices are retained in the distribution.

Record each resolved component, exact version, SPDX license identifier, upstream source, notice obligations and vulnerability review result. Do not mark this checklist complete based solely on a successful Gradle build. If multimedia examples are needed, use separately licensed original or redistribution-authorized samples.

Status: Gradle release-runtime and buildscript graphs were reviewed. After toolchain updates, OSV reported no matches for 195 exact package/version coordinates on 2026-12-17. See [third-party notices](../THIRD_PARTY_NOTICES.md) for the license inventory and collected source-distribution notices. Binary redistribution and remaining asset-specific review are separate.
