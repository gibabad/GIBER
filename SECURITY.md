# Security

## Scope

GIBER is intended for a trusted private hotspot only. It is not designed for public Internet exposure, port forwarding or use as a critical monitoring system.

## Local identity and access

- Each installation creates its own CA / TLS identity; export only its public CA certificate.
- Install that CA only on authorized phones, after confirming it came from your tablet. Removing an app may not remove the phone's trusted CA; remove obsolete CAs manually.
- Use only HTTPS with valid certificate verification; don't bypass browser warnings.
- Keep the full URL and QR private. They contain a bearer token.
- If an access URL/QR is disclosed, use Security / Regenerate access for all phones in GIBER and re-pair authorized devices. This invalidates earlier URLs but does not change the CA.
- If private TLS material or the CA key itself is compromised, token rotation alone is insufficient. Stop using the compromised installation and remove its CA trust from phones; establish a fresh trusted identity before reuse.
- Enable the camera only when you intend to use it; keep the tablet and hotspot physically controlled.
- Session kiosk is not equivalent to device-owner enforcement or a security sandbox.

## Report an issue

Report suspected security vulnerabilities privately through [GitHub's vulnerability report form](https://github.com/gibabad/GIBER/security/advisories/new). If the form is unavailable, contact the maintainer privately rather than opening a public issue. Do not include real access URLs, QR codes, private keys, child images, personal media filenames or other personal information in public issues. Include the app version, device/OS, sanitized steps, impact and expected vs observed behavior.

## Validation status

The v0.9.0 direct-IP HTTPS smoke run reported 16/16 PASS (valid TLS, CSP nonce freshness and request handling, denied invalid tokens/hosts/origins/headers and methods). User functional regression results also passed. These are limited checks on one installation, not a comprehensive security assessment. Dependency vulnerabilities, complete repository history and additional devices still require review.

The v0.9.2 regression on the original tablet also reported 16/16 PASS for the direct-IP HTTPS smoke test. On 2026-12-17 the resolved dependency advisory query returned no OSV matches for 195 queried coordinates, and Gitleaks reported no findings in the reviewed v0.9.2 source snapshot. These scoped results are not a guarantee of security. Version 1.0.0 changes release metadata, documentation and display-only version labels, not the HTTPS policy, playback/camera logic or dependencies.

For release 1.0.0 (versionCode 26), the original tablet passed the reported signed-update, HTTPS, media/camera, persistence and direct-IP smoke regression checks (16/16 PASS). The clean source candidate also passed a Gitleaks scan. These results do not certify security or compatibility on other hardware.
