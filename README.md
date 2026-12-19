# PhoneCam

Use your Android phone as a webcam on Linux. It shows up as a camera named **Phone Cam** in Google Meet, Zoom, OBS and any other app that uses a webcam.

> **Work in progress.** The phone app and the laptop app are built, but video does not travel from the phone to the laptop yet. Follow along or try the parts that work.

Website: https://phonecam.lusansapkota.com.np

## Features

- Front and back camera, switch with one tap
- Background blur, studio backdrops, your own photo as a background, and color filters
- Pinch to zoom, tap to focus, flashlight
- Brightness, mirror, stabilization, anti-flicker, white balance and 720p or 1080p
- Keeps running in the background, with a Stop button in the notification
- Every setting is remembered
- Wi-Fi, or a USB cable for a steadier picture
- Laptop window with status, setup checks and a one-click fix

## Install

### On the laptop (Ubuntu, Debian and similar)

Download `phonecam_<version>_amd64.deb` and open it, or run:

```sh
sudo apt install ./phonecam_0.1.0-1_amd64.deb
```

That is all. The package sets up Phone Cam, starts PhoneCam at every login and adds it to the app menu.

If your computer uses Secure Boot, the install asks you to pick a password. Restart, choose **Enroll MOK** on the blue screen and type that password. Phone Cam works after that restart. The PhoneCam window explains this if it happens.

### On the phone (Android 12 or newer)

Download one APK:

| File | For |
|---|---|
| `PhoneCam-arm64.apk` | Almost every phone from 2017 on. Pick this one. |
| `PhoneCam-armv7.apk` | Very old phones |
| `PhoneCam-universal.apk` | Not sure? This one works on all of them. It is just bigger. |

Open it, allow installing from your browser or file manager when Android asks, then allow the camera.

## Use

- **Wi-Fi:** phone and laptop on the same network. Open PhoneCam on the phone. It finds the laptop by itself.
- **USB:** tap the USB icon in the app and follow its one-screen guide to turn on USB debugging. Then plug in the cable.

Then pick **Phone Cam** as the camera in your video call app.

## Remove

```sh
sudo apt remove phonecam
```

This stops PhoneCam right away, turns off Phone Cam and removes everything PhoneCam added. To also remove the camera driver it installed, run `sudo apt autoremove`.

## Build from source

Phone app (JDK 17):

```sh
cd android
./gradlew assembleDebug
# add -Pabis=arm64-v8a,x86_64 to also build for the emulator
```

Laptop app:

```sh
sudo apt install libgstreamer1.0-dev libgstreamer-plugins-base1.0-dev \
  gstreamer1.0-plugins-good gstreamer1.0-plugins-bad gstreamer1.0-libav v4l2loopback-dkms
cd linux
cargo build --release
cargo deb   # makes the .deb in target/debian/ (cargo install cargo-deb)
```

- `android/`: the phone app (Kotlin, Jetpack Compose, CameraX)
- `linux/`: the laptop app and background service (Rust, GStreamer, egui)

## License

Copyright (C) 2026 Lusan Sapkota

[GNU GPL v3](LICENSE)

SPDX-License-Identifier: GPL-3.0-only
