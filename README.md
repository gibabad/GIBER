# GIBER — Local media & remote control

[Español](README.es.md) · [Architecture](docs/ARCHITECTURE.md) · [Security](SECURITY.md) · [Release checklist](docs/RELEASE_CHECKLIST.md)

GIBER turns a basic Android tablet into a local video player controlled from a phone browser. It is designed to work over a private Android hotspot, without a cloud account or subscription. An optional camera preview is available with explicit permission on the tablet.

**Version:** 1.0.0 — first source release. Based on the physically tested v0.9.2 release candidate; no new runtime functionality. Other hardware and Android builds require independent validation.

## Features

- Local library from internal storage and microSD via Android's file/folder picker.
- Search, thumbnails, favorites, previous/next, seek, pause, stop and playback timer.
- Browser dashboard with persistent playback/camera controls, media volume and app brightness.
- Optional front/rear camera preview (no audio or recording), subject to available hardware and local authorization.
- HTTPS-only control with a per-installation local CA, QR pairing and revocable URL credentials.
- Setup wizard, selectable local interface, optional startup notification/home app and session kiosk.
- English/Spanish and automatic language; light/dark/automatic appearance and custom device name.

No cloud storage, remote Internet access, automatic next-video playback, shuffle, playlists or viewing history are part of this release.

## Requirements

- Android tablet running Android 13 (API 33) or later, with a native hotspot that exposes a selectable interface.
- Android or iOS phone capable of joining that hotspot and trusting an installed local CA.
- Media files you have rights to use; playback depends on device codec support.
- To build from source: Android Studio, required SDK and a JDK compatible with the project's Gradle configuration.

Validated on the original Android 15 tablet and connected iOS/Android phones. Other tablets, OS builds and browsers must be tested individually.

## Build

Open the repository root in Android Studio, sync Gradle and install the required SDK. Or use the checked-in Gradle wrapper:

```sh
./gradlew assembleDebug
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.giber.mediasystem/.MainActivity
```

On Windows use `gradlew.bat`. Enable USB debugging only if installing through ADB. Do not distribute a debug APK as a production release.

## First setup

1. Open GIBER and follow the setup wizard.
2. Enable the tablet's native hotspot in Android Settings. Use a strong, private Wi-Fi password; connect the phone to it.
3. Select the local hotspot interface in GIBER. Its IP must match the gateway shown on the connected phone. Do not choose the upstream Wi-Fi or VPN.
4. Start HTTPS. The app creates or reuses a private installation identity. Export **only** the public CA, normally named `Giber-Local-CA.cer`.
5. Transfer the public certificate directly from your own tablet by a trusted method. Confirm you are installing the certificate from your own installation; never trust an unrelated CA.
6. Install/trust that CA on the phone (see below), then scan the platform-specific private QR on the tablet.
7. Select a video folder and grant read access. Files stay where they are.
8. To use camera preview, explicitly enable the monitor on the tablet and grant the Android camera permission.

### iPhone

Install the certificate profile from the trusted local file in Settings, then enable full trust under Settings > General > About > Certificate Trust Settings. Open the iOS QR in Safari or Brave. That QR uses a local hostname on port 8443 (mDNS is required).

### Android

Install the file as a **CA certificate** under the phone's security/credential installation settings; labels vary by OS/vendor. Open the Android QR in a compatible browser; it uses the tablet hotspot IP on port 8444. If the hotspot IP changes, scan a fresh QR. If HTTPS shows a warning, stop and diagnose the certificate, hostname/IP and network. Do not bypass the warning.

The CA is unique to each installation. Remove it when you no longer use that installation. Keep QR codes and full URLs private; they contain access credentials.

## Troubleshooting

- **No candidate interface:** confirm the phone is connected to the tablet hotspot and retry local network selection. Some Android builds may not expose a usable interface.
- **HTTPS doesn't open:** confirm the server status, correct QR, CA trust, hotspot connection and gateway IP. Use direct-IP QR for Android; hostname resolution depends on mDNS.
- **SD card unavailable/video doesn't load:** verify Android detects the card; refresh/re-authorize the folder; try a known-good file in internal storage. Codec/SD issues are device dependent.
- **Camera unavailable:** confirm local authorization and OS camera permission, then try the other available camera. The preview shuts down when the client stops requesting frames; test this behavior on your device.
- **Kiosk:** the GIBER session PIN is not an OS security boundary. If desired, configure native screen pinning and its unlock requirement separately; restore the original home app through Android Settings.

## Privacy and safety

Use only on a trusted private network; do not expose ports to the Internet. The optional camera is a supplementary viewing aid, not a certified baby monitor, emergency alert or replacement for direct supervision. Avoid capturing other people without permission. Never upload real QR codes, private certificates/keys, credentials or personal video footage.

## License

GIBER's own code is provided under the [MIT License](LICENSE). Third-party libraries and media remain subject to their respective terms; see [dependency review](docs/THIRD_PARTY.md).
