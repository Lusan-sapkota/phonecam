<p align="center">
  <img src="docs/favicon.svg" width="72" height="72" alt="PhoneCam logo">
</p>

<h1 align="center">PhoneCam</h1>

<p align="center">
  Use your Android phone as a webcam on Linux.<br>
  <a href="https://phonecam.lusansapkota.com.np">Website</a> ·
  <a href="https://phonecam.lusansapkota.com.np/docs/">Docs</a> ·
  <a href="https://phonecam.lusansapkota.com.np/docs/privacy/">Privacy</a>
</p>

Pick **Phone Cam** as the camera in Meet, Zoom, OBS or any app. Over Wi-Fi or a USB cable, encrypted, with no account and no internet needed.

- Front or back camera, zoom, focus, flashlight, 720p or 1080p
- Background blur, backdrops and color filters
- Mac-style reactions, also set off by hand gestures
- Control every phone setting from the laptop window

## Install

**Laptop** (Ubuntu, Debian and similar):

```sh
sudo apt install ./phonecam_*_amd64.deb
```

That is all. The package sets up Phone Cam, starts PhoneCam at every login and adds it to the app menu. It also adds the PhoneCam package repository, so updates arrive with your normal system updates.

**Phone** (Android 12 or newer): install `PhoneCam-arm64.apk` (or `PhoneCam-universal.apk` if unsure) and allow the camera.

Open the app on the phone. It finds the laptop on Wi-Fi by itself; for USB, tap the USB icon and follow its guide. Secure Boot, pairing and troubleshooting are covered in the [docs](https://phonecam.lusansapkota.com.np/docs/).

## Build

```sh
(cd android && ./gradlew assembleDebug)               # phone app, JDK 17
(cd linux && cargo build --release && cargo deb)      # laptop app
```

The laptop build needs GStreamer and v4l2loopback; see [Build from source](https://phonecam.lusansapkota.com.np/docs/#source).

- `android/`: phone app (Kotlin, Jetpack Compose, CameraX, LiteRT)
- `linux/`: laptop app and service (Rust, GStreamer, egui)
- `docs/`: the docs site

## License

Copyright (C) 2026 Lusan Sapkota. [GNU GPL v3](LICENSE).
