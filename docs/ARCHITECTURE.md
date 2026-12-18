# Architecture / Arquitectura

GIBER is an Android application plus a browser control panel. The tablet plays the media locally; the phone sends control commands and can request camera preview frames. The video library is not a remote video-streaming service.

```mermaid
flowchart LR
    PHONE["iOS / Android browser"]
    HOT["Private Android hotspot"]
    IOS["HTTPS hostname :8443"]
    AND["HTTPS direct IP :8444"]
    POLICY["Remote server / HTTP policy"]
    APP["Android activity / UI"]
    MEDIA["Async MediaPlayer + display"]
    SAF["Android file access / microSD"]
    CAM["Camera preview / explicit authorization"]
    CA["Installation identity / Android Keystore"]
    PHONE <-->|TLS| HOT
    HOT --> IOS
    HOT --> AND
    IOS --> POLICY
    AND --> POLICY
    CA --> IOS
    CA --> AND
    POLICY --> APP
    APP --> MEDIA
    MEDIA --> SAF
    APP --> CAM
```

## Components

| Component | Responsibility |
| --- | --- |
| MainActivity | Native UI, setup flow and control coordination |
| GiberRemoteServer / GiberHttpPolicy | HTTPS request handling, policy and browser dashboard |
| Network selection and mDNS | Confirm local interface; advertise local hostname where supported |
| TLS/identity | Per-installation CA and TLS identity; public CA export; distinct revocable access tokens |
| Media library and player | SAF authorization, indexing, thumbnails/favorites, asynchronous playback |
| Camera | Explicit tablet-side authorization, available front/rear camera selection, preview lifecycle |
| Appearance / automation | Local preferences, startup options, optional session kiosk |

The diagram is conceptual, not a file-level call graph. Native hardware support and hotspot behavior depend on Android/vendor implementation.

## Trust boundary

The selected hotspot is the intended network boundary. TLS establishes a protected connection when the phone trusts its own tablet CA. Private URL tokens authenticate remote access; they are bearer credentials, not a multiuser account system. The HTTP policy validates requests, including host/origin and required control headers, and the page uses a per-response CSP nonce. Camera access additionally requires local authorization.

The app must not listen on unconfirmed networks. A hotspot IP change can require a new direct-IP QR and leaf identity. Neither camera nor video should start automatically on restart.

## Data

- Media: stays in its existing folder; the OS supplies file access via SAF.
- Local configuration: app preferences, library and favorites retained by the app.
- Private TLS material: managed locally for that installation, not committed to Git.
- Remote preview: no audio or recording; frames are supplied while requested.
- Browser access: private QR URLs may remain in browser history, screenshots or logs outside the app. Treat them as sensitive.

Validate disconnect behavior, device rebinding, permission revocation and storage recovery on hardware before claiming support.
