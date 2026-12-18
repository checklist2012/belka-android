# Belka Android

<img src="docs/logo.png" width="140" alt="Belka">

Belka is a self-hosted messenger and voice chat: the server runs on your VPS or router, the client is native Android or a browser. Registration needs only a nickname and password.

## Features
- Three themes: brown Belka UI (default), OLED with a fully white accent, green. Square geometry and Belka-styled checkboxes.
- Messages: stacking of consecutive posts, emoji avatar chips beside bubbles, time inside, reactions and replies with jump-to-original.
- Calls: voice, camera and screen sharing with audio; WebSocket relay by default, WebRTC optional.
- Nickname changes once per hour; login stays the same. Dense public account numbers.
- The first registered user becomes admin. Admin installs all GitHub updates with one button in settings.

## Install
Download `belka.apk` from the v2.39 release and install on Android 8+.

## Build
JDK 17, Go, Android SDK 35/build-tools 36/NDK 27.2:
```sh
sh android/build.sh "$PWD/belka.apk"
```
Signing: `BELKA_ANDROID_KEYSTORE` and `BELKA_ANDROID_KEY_PASSWORD`.

## Layout
- `android/native/` — Kotlin client
- `android/build.sh` — APK build
- `instances.json` — instance list

## License
MIT. Belka logo belongs to the project.
