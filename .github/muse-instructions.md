# Belka Android — instructions for Copilot

Native Kotlin Android client for Belka (no WebView). Talks to the server
over HTTPS/WebSocket (Clearnet) or through a built-in Go Yggdrasil node +
local SOCKS5 (Yggdrasil). Shared server codebase lives in the
`belka-clearnet` / `belka-yggdrasil` repos; this repo publishes the APK
that those servers hand out for self-updates.

## Build & test (must pass before any PR)

```sh
# Requires: JDK 17+, Go (not older than android/yggsocks/go.mod),
# Android SDK with: platforms;android-35, build-tools;36.0.0, ndk;27.2.12479018
export ANDROID_HOME=$HOME/Android/Sdk
export BELKA_ANDROID_KEYSTORE=/path/to/belka-signing.p12
export BELKA_ANDROID_KEY_PASSWORD='...'
sh android/build.sh /tmp/belka.apk
#   -> gomobile builds the Go node (.aar), kotlinc compiles Kotlin,
#      aapt2 packs resources, d8 dexes, APK is signed and
#      android-latest.json (versionCode/versionName/sha256) is written beside it.
# CI (.github/workflows/build.yml, on v* tags) does the same with secrets:
#   BELKA_ANDROID_KEYSTORE_BASE64, BELKA_ANDROID_KEY_PASSWORD.
```

The signing key is sacred: updates install in-place only with the same key.
Never commit keystores or passwords. Losing the key forces every user to
uninstall manually.

## Versions

Bump BOTH places together on every release:
`android/version.properties` (VERSION_CODE +1, VERSION_NAME) and
`android/AndroidManifest.xml` (versionCode/versionName).
Release cycle: bump → commit → tag `v<versionName>` → CI publishes the APK.
Tag this repo BEFORE `belka-clearnet` / `belka-yggdrasil` so their builds
can pull the new APK release.

## i18n (important)

UI strings are Android resources, four locales:

- `android/res/values/strings.xml` — English (**default**)
- `android/res/values-ru/strings.xml` — Russian
- `android/res/values-zh/strings.xml` — Chinese
- `android/res/values-hi/strings.xml` — Hindi

Code accesses them via `L10n.t(R.string.belka_str_NNN)` /
`L10n.t(R.string.belka_fmt_NNN, args...)` (helper in `native/L10n.kt`).
Locale is applied in `attachBaseContext` (explicit setting wins, otherwise
the system locale; non-ru/zh/hi systems fall back to English `values/`).

Rules for new UI text:
1. Add the string to **all four** `strings.xml` files with the same key.
   Format placeholders `%1$s` etc. must match across locales;
   argument order follows the Russian source order (see belka_fmt entries).
2. Use `L10n.t(R.string.…)` in code — do not hardcode display strings in
   Kotlin. (Log tags, JSON keys, intent actions are not display strings.)
3. Keys are append-mostly: `belka_str_NNN` / `belka_fmt_NNN` numbering is
   historical; take the next free number, don't renumber existing keys.

## Architecture facts

- `native/NativeActivity.kt` is the whole UI (programmatic views, no XML
  layouts for screens). `native/Connection.kt` owns transport:
  OkHttp over Clearnet HTTPS or SOCKS5 to the built-in node.
- Ygg node: Go side in `android/yggsocks/proxy.go` (yggdrasil-go +
  yggstack; own SOCKS5 with atyp=1). Peers:
  `android/assets/ygg-peers.json` (TLS peers, `sni=vk.ru`).
- Calls: signaling over the app WebSocket; media defaults to the server
  binary relay (PCM 24 kHz mic, JPEG camera/screen frames), WebRTC when
  the server says so. `CallService` is a foreground service with
  WakeLock/WifiLock while a call is active — do not weaken this.
- Messages are E2E-encrypted (ECDH P-256 + AES-GCM) in `Identity.kt`;
  sessions/pins are stored per instance URL (`SavedSession.kt`).
  Default-instance keys intentionally keep historical names so existing
  logins survive updates — do not rename them.
- File uploads go to external hosts (GoFile primary, Filebin fallback)
  via `FileShare.kt`; the server never stores attachments.

## Rules

- Keep PRs focused; protocol changes must stay compatible with the
  servers in the sibling repos.
- Never commit secrets, signing keys, tokens or generated APKs
  (`.gitignore` covers `*.apk`; `android-latest.json` next to a local
  build is a build artifact too).
- README files exist in four languages (`README.md` RU, `.en`, `.zh`, `.hi`).
  Update all four when you change install/build steps or features.
- Comments/docs in code: Russian is fine (project convention), be concise.
- No watch-together (joint viewing) in Android — it was removed on
  purpose. No WebView anywhere. No VPN service for Yggdrasil: the node
  goes through the local SOCKS5 only.
