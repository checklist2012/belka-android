<p align="center">
  <img src="docs/logo.png" width="140" alt="Belka">
</p>

<h1 align="center">Belka Android</h1>

<p align="center">
  <strong>The native Android client for Belka — an open-source Discord alternative you run yourself.</strong><br>
  End-to-end encrypted chats, calls with camera and screen sharing, voice messages —
  and access to the closed Yggdrasil network without a VPN or installing anything else.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Kotlin-native%20%E2%80%94%20no%20WebView-7f54b3?style=flat-square" alt="Kotlin native">
  <img src="https://img.shields.io/badge/minSdk-26%20(Android%208)-3c873a?style=flat-square" alt="minSdk 26">
  <img src="https://img.shields.io/badge/Yggdrasil-built--in%20node%20%2B%20SOCKS5-718096?style=flat-square" alt="Yggdrasil">
  <img src="https://img.shields.io/badge/E2E-ECDH%20%2B%20AES--GCM-276749?style=flat-square" alt="E2E">
</p>

<p align="center"><a href="README.md">Русский</a> · <strong>English</strong> · <a href="README.zh.md">中文</a> · <a href="README.hi.md">हिन्दी</a></p>

> **Can't install it manually?** Just ask your AI agent to do the installation following this README.
> This document is written as a literal step-by-step instruction: commands, expected results and checks —
> an agent should be able to understand it and bring the build/installation to a working app.

Belka is a messenger and voice chat on par with Discord, but fully yours:
the server runs on your hardware (a VPS or a home router), and the Android
client is a native app without WebView that handles both the regular internet
(Clearnet) and the closed Yggdrasil network out of the box.

## Features
- **UI in four languages** — Russian, English, Chinese and Hindi; the language follows your system locale or can be picked in settings.
- **Server call invitations** — invite a friend from a server voice channel; they get an accept/decline prompt and joining puts them straight into the server and that voice call. Group invites now honestly say “Invitation sent to the group!”.
- **Three interface themes** — brown Belka (default), green and blue; square geometry and Belka-styled checkboxes. Pick the theme in settings; it applies instantly.
- **A cleaner chat** — reactions and replies with jump-to-original, emoji avatar chips beside bubbles, date and time (`18.12.26 10:12`) inside the bubble, consecutive posts from one author stacked without repeating the nickname.
- **Instance protections** — at most two accounts per IP (IPv4 on Clearnet, IPv6 on Yggdrasil), the first registered user becomes admin with no code, and the nickname can change once an hour. The “Invisible” status hides your presence from others.
- **One-click updates** — the admin presses “Install updates from GitHub” in the web or Android settings and the server upgrades itself; no manual VPS scripts.
- **Web hardening** — Content-Security-Policy, cookies with HttpOnly/SameSite=Strict, Origin validation and protection against open redirects on the HTTP port.
- **Admin limits & cleanup** — a Belka administrator tunes instance limits (message length, messages per chat before wipe, channels, voice, groups), toggles weekly auto-cleanup and can wipe all messages now; same in Android.
- **WebRTC (experimental)** — an administrator enables P2P media with one checkbox; Android and web connect directly, and the websocket relay remains an automatic fallback.
- **Server auto-updates**: the VPS and router check GitHub daily and install fresh releases themselves; the administrator sees an update reminder and can press "Check GitHub updates now".

- **A full native Kotlin client, no WebView**: correspondence (E2E), friends,
  servers with channels and roles, groups, profiles with badges, 2FA.
- **Calls in both directions with the browser**: voice, camera, screen sharing
  **with sound**, a loudspeaker/earpiece switch. A call holds a foreground service,
  WakeLock and WifiLock — it won't die in the background or lose the Ygg connection
  until the app is force-closed.
- **Yggdrasil out of the box**: the app raises its own node (Go, yggstack),
  finds peers and talks to the router server through a local SOCKS5 —
  censorship and allow-lists don't matter, no VPN required.
- **Instance selection after connecting**: first the transport (the Ygg node or a
  Clearnet probe), then a separate screen with all servers of both networks.
  Sessions and E2E keys are stored per instance — accounts never mix.
- **Voice messages** up to 30 seconds in direct chats (deleted after listening).
- **Files**: upload to GoFile only, with progress, cards from
  strangers carry a warning. Works in both networks.
- **Self-updating from the app**: the client checks with its server, downloads
  the new APK with a SHA-256 check and installs it through the system installer.
- **Thrifty in the Ygg network**: a VAD silence gate and skipping unchanged
  screen/camera frames — a call doesn't push empty air over the mesh channel.

## What's new in 2.59
- **Yggdrasil TLS pinning:** instead of trusting any certificate, Android verifies the bundled Belka router certificate (the same one used by desktop) for the default Ygg address and uses system WebPKI trust for other hosts; OkHttp hostname verification stays enabled.
- **Traffic economy:** video is bounded by a continuous byte budget (camera 280 KB/s, screen 240 KB/s) alongside the existing silence VAD gate, static-frame skipping and JPEG limit; call quality stays intact.
- **Cleanup:** unused call/screen-share reaction code was removed; the downloaded APK is checked to be a newer build of this package (Android's installer additionally enforces the signing certificate).
- **Version 2.59 (code 82).**

- **People search:** by nickname/name, emoji avatar (“панда” or “panda” finds 🐼) and registration number `#1`, `#2`… — server 2.59 returns matching users with their number.
## Screenshots

<table>
  <tr>
    <td width="25%"><img src="docs/screenshots/android-instance-pick.png" alt="Belka server selection"><br><sub>Instance selection after connecting: Clearnet and Yggdrasil in one list</sub></td>
    <td width="25%"><img src="docs/screenshots/android-login.png" alt="Belka Android login"><br><sub>Login: accounts are per-server</sub></td>
    <td width="25%"><img src="docs/screenshots/android-chat.png" alt="Belka Android chat"><br><sub>Chat UI (Android): encrypted conversation attach, voice messages, call</sub></td>
    <td width="25%"><img src="docs/screenshots/android-call.png" alt="Belka Android call"><br><sub>Call UI (Android): outgoing call lives in a foreground service, doesn't die in the background</sub></td>
  </tr>
  <tr>
    <td width="50%" colspan="2" align="center"><img src="docs/screenshots/android-settings.png" alt="Belka Android settings" width="38%"><br><sub>Settings screen (Android): accent color and interface language</sub></td>
  </tr>
</table>

Screenshots of the real app on an emulator: network and instance selection,
login, correspondence and a call.

## How it works

```
                    ┌── Clearnet ──HTTPS──► VPS Belka ──┐
The app (Kotlin)    │                                    ├── one server codebase,
        │           └── Yggdrasil ─SOCKS5─► built-in Go node ┘   different instances
        ▼                    (yggstack, peers tls://…?sni=vk.ru)
  OkHttp client ──► REST (history, files, voice) + WebSocket (events and calls)
```

### Two transports, one client

- **Clearnet** — plain HTTPS to a public server
  ([belka-clearnet](https://github.com/checklist2012/belka-clearnet), VPS + Caddy).
- **Yggdrasil** — the app raises a **built-in Go node** (yggdrasil-go + yggstack,
  built with gomobile into an `.aar`; the glue is `android/yggsocks/proxy.go`):
  the node finds peers from `android/assets/ygg-peers.json` (73 TLS peers with
  `sni=vk.ru` camouflage, Russian ones first; peer DNS is resolved in parallel
  by the system resolver), and traffic to the router server goes through a
  **local SOCKS5** — no VPN mode.

First-run flow: pick a network → connect the transport (the node waits for
convergence, Clearnet — a probe) → **the instance selection page** with both
networks' servers → tapping a server opens login/registration exactly there.
We deliberately do not log you in automatically: databases differ per instance,
so a new server starts with registration.

The instance list is assembled by itself and merged without duplicates:

1. `instances.json` from GitHub (`ServerConfig.INSTANCES_GITHUB_URL`) —
   **one file at the root of this repository**: admins add an instance with one
   line `{"name": "...", "url": "..."}` to the `clearnet` or `ygg` array;
2. `/instances.json` of the connected server (each server serves the list
   with itself and syncs it with GitHub daily) and of the main Clearnet server;
3. your own addresses added via the "Add your server" button.

### Events and calls: WebSocket, media — relay or WebRTC

Like the web client, the app holds **one WebSocket**: chat events, presence and
call signaling. Call media by default goes as **binary frames through the server
media relay** (microphone PCM 24 kHz with a fractional resampler, camera and
screen-share JPEG frames; the server splits audio/video lanes, cuts silence with
a VAD gate and skips unchanged screen frames). If the server runs in `webrtc`
mode, the app uses classic WebRTC connections. Screen sharing is via
MediaProjection; the demo rotation follows the actual display rotation, and the
last frame is held on the receiver's screen.

### Encryption: E2E like the web

ECDH P-256 identity keys, password → PBKDF2-SHA-256 (600,000) → the wrapping key
of the private key (AES-GCM 256), messages encrypted on-device. The server stores
only ciphertext and the wrapped key. Keys and the session are bound to the
instance URL (`SavedSession`/`Identity` with an instance suffix); the default
server keeps the historical key names — existing logins survive updates.

### Background call resilience

While a call runs, the app holds a **foreground service** (mediaPlayback /
microphone / mediaProjection / camera types by state), a partial WakeLock and a
WifiLock. Settings offer a battery-optimization exemption button — without it,
aggressive skins (EMUI and similar) can kill a background call. A call accepted
on another device of the same account silences the incoming screen and ringtone
on the rest — and vice versa.

### Self-updates

On login (and via a button in settings) the client asks its server:
`GET /updates/android` → `{versionCode, versionName, size, sha256}`.
Newer version — an "Update available" dialog → download of
`/updates/android/belka.apk` with a SHA-256 check → install through the system
installer (`UpdateProvider`, content://). Up to date — the settings button is
greyed out and nothing is offered.

---

## Installing the app — step by step

You need a server first (either type): a public VPS —
[belka-clearnet](https://github.com/checklist2012/belka-clearnet), or a home
router in Yggdrasil —
[belka-yggdrasil](https://github.com/checklist2012/belka-yggdrasil).
Without a server there is nowhere to connect (you can add your own address manually).

### Method 1. Ready APK from the release (easiest)

1. Open the latest release page:
   <https://github.com/checklist2012/belka-android/releases/latest>
2. Download the **`belka.apk`** asset.
3. Move the file to the phone (USB, a "Saved messages" chat, local network — whatever suits you).
4. Open the file on the phone. Android will ask permission to install from this
   source (for the file manager/browser you opened it with):
   allow "Install from this source" — the exact wording depends on the Android version.
5. Tap **"Install"**, then "Open".

The same APK lives on every live Belka server: on the website — the **"Workshop"**
button (hammer with a pencil), or the direct address
`https://<your-server>/updates/android/belka.apk`. The client later updates
itself from there.

### Method 2. Via adb from a computer

You need: a USB cable or Wi-Fi debugging (Settings → Developer options →
"USB debugging"), and `adb` from the Android SDK platform-tools on the computer
(Step "Building from sources" below installs the whole SDK).

```sh
adb install belka.apk           # Success — the app is installed
adb shell am start -n space.djparkour.belka/.NativeActivity
```

`-r` on `install` updates in place keeping data: `adb install -r belka.apk`.

### Step. First run

1. The app offers to pick a network: **Clearnet** (regular internet) or
   **Yggdrasil** (a network on top of the internet — the option under censorship
   and allow-lists).
2. After the transport connects, **server selection** opens: the instance list of
   both networks. Tap the server card you need. Your server isn't in the list —
   "Add your server" at the bottom of the list, enter its `https://…` address.
3. On the chosen server — plain login. If there is no account there yet, the
   **"Register"** button creates one (the very first account on a server may need
   the administrator code — the field shows it during registration; the server
   installer issues the code).
4. Allow notifications when the app asks (for incoming calls and messages).
   For background calls enable "Allow background work" in the app settings
   (battery optimization exemption).
5. Switching servers later: Settings → Connection.

## Building from sources — step by step

### Step 1. Tools

Four things are needed. Verify with the commands after each installation:

```sh
java -version                  # JDK 17 or newer
go version                     # Go not older than android/yggsocks/go.mod
python3 --version              # for packaging the sources
adb version                    # from the Android SDK (Step 2)
```

- **JDK 17+**: Debian/Ubuntu — `sudo apt install openjdk-17-jdk`;
  macOS — `brew install --cask zulu@17`; Windows — Adoptium Temurin 17.
- **Go**: from <https://go.dev/dl/> (a package for your OS) or a package manager.
  The version the project expects (`go 1.26…` in go.mod) is downloaded by
  `gomobile` during the build itself, but a local Go must not be older.
- **Python 3** — usually preinstalled; Debian/Ubuntu: `sudo apt install python3`.

### Step 2. Android SDK and the required packages

Install Android Studio (easiest, the SDK comes bundled) **or** just the
command-line tools from <https://developer.android.com/tools/sdklint#command-line>.
Then one series of commands (substitute your SDK path):

```sh
export ANDROID_HOME=$HOME/Android/Sdk        # Windows: %LOCALAPPDATA%\Android\Sdk
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
yes | sdkmanager --licenses >/dev/null || true
sdkmanager "platforms;android-35" "build-tools;36.0.0" "ndk;27.2.12479018"
```

Exactly these packages are required: platform 35, build-tools 36.0.0,
NDK 27.2.12479018. Verify:

```sh
ls "$ANDROID_HOME/platforms" "$ANDROID_HOME/build-tools" "$ANDROID_HOME/ndk"
```

### Step 3. Clone the repository

```sh
git clone https://github.com/checklist2012/belka-android.git
cd belka-android
```

### Step 4. Signing key (once for all releases)

Updating in place works only with **the same** signing key. Generate the key
once and guard it like the apple of your eye — a lost key means a manual
reinstall with removal of the old version for every user:

```sh
keytool -genkeypair -keystore belka-signing.p12 -storetype PKCS12 \
  -alias belka -keyalg RSA -keysize 4096 -validity 10000
```

The command will ask for a password — invent a long one and store it in a
password manager. For CI the same key goes into repository secrets (see
"Signing" below): `BELKA_ANDROID_KEYSTORE_BASE64` — base64 of the file
(`base64 -w0 belka-signing.p12`), `BELKA_ANDROID_KEY_PASSWORD` — the password.

### Step 5. Build the APK

```sh
export ANDROID_HOME=$HOME/Android/Sdk
export BELKA_ANDROID_KEYSTORE=$HOME/belka-signing.p12   # path to your .p12
export BELKA_ANDROID_KEY_PASSWORD='your-key-password'
sh android/build.sh $HOME/belka.apk
```

What happens: the script downloads `gomobile` and the Kotlin compiler into the
`~/.cache/belka-android` cache itself, builds the Go node into an `.aar`,
compiles Kotlin, packs resources (aapt2), Dex (d8), signs the APK with your
key and writes **`android-latest.json`** next to the APK
(`{versionCode, versionName, sha256}`) — server repositories need it for client
self-updates. Only `arm64-v8a` and `armeabi-v7a` go into the APK — on an x86
emulator you need an ARM image or ARM emulation.

Verify the result:

```sh
ls -lh $HOME/belka.apk $HOME/android-latest.json
cat $HOME/android-latest.json
adb install -r $HOME/belka.apk && adb shell am start -n space.djparkour.belka/.NativeActivity
```

### Step 6. Raise your own server and check the app

Build/install a server from the neighboring repositories (links above), open
the app: network selection → your instance (add it via "Add your server" if
it's not in the common list) → registration → correspondence. Put the built
`belka.apk` and `android-latest.json` into the server's updates (`updates/` on
a VPS, `/mnt/flash/` on a router) — clients will start updating themselves.

## Signing (important for updates)

Repository secrets (Settings → Secrets and variables → Actions), needed by the CI build:

- `BELKA_ANDROID_KEYSTORE_BASE64` — base64 of the .p12 from Step 4;
- `BELKA_ANDROID_KEY_PASSWORD` — the key password.

In CI (.github/workflows/build.yml on a `v*` tag) the runner installs the
SDK/NDK itself; the key comes from these secrets.

## Versions and releases

The version lives in two places in sync (bump both on every release):

- `android/version.properties` — `VERSION_CODE` (+1), `VERSION_NAME`;
- `android/AndroidManifest.xml` — `android:versionCode`, `android:versionName`.

`build.sh` reads `version.properties`, passes the version to aapt2 and after
signing writes `android-latest.json` next to the APK — server repositories
pick up this file together with the APK.

Release cycle: version bump → commit → tag `v<versionName>` → the workflow
builds the signed APK and publishes it as GitHub release assets.

## Servers (no hardcoding across the code)

Default addresses live in one file, **`android/native/ServerConfig.kt`**
(`CLEAR_URL`, `YGG_URL`), but they are only a fallback. After picking a network
(Clearnet/Yggdrasil) the app shows **instance selection** (this is a native-client
feature: in the web version you just open your instance URL in a browser).
Flow: network selection → transport connection (the Ygg node comes up and waits
for convergence OR a Clearnet probe) → **a separate instance selection page**
(we do NOT auto-login) → tapping an instance opens login/registration exactly
there: sessions and key pins are stored per instance URL, databases differ.
The list is assembled automatically and merged without duplicates:

1. `instances.json` from GitHub (`ServerConfig.INSTANCES_GITHUB_URL`) —
   **one file at the root of the belka-android repository**: admins add an
   instance with one line `{"name": "...", "url": "..."}` to the `clearnet`
   or `ygg` array, clients pick it up themselves;
2. `/instances.json` of the connected server (each server serves the list
   with itself and syncs it with GitHub daily — see the server repositories)
   and of the main Clearnet server;
3. your own addresses added by the user via the "Add your server" button.

Your fork: change the URLs in `ServerConfig.kt` and `INSTANCES_GITHUB_URL`
to your repository — addresses are hardcoded nowhere else.
The file-host list for file cards lives in one place:
`android/native/FileShare.kt` (GoFile only;
choice by an availability probe on the user's network, upload progress).

How the client checks the server for updates (implemented):
`GET /updates/android` on the current network → versionCode comparison →
an "Update available" dialog (silent if up to date, the settings button is
greyed out) → download of `/updates/android/belka.apk` with a SHA-256 check →
install via the system installer (`UpdateProvider`, content://).

## Build/runtime requirements

- minSdk 26 (Android 8), targetSdk 35.
- Yggdrasil peers: `android/assets/ygg-peers.json` — 73 TCP/TLS peers with
  `sni=vk.ru`, Russian ones first; DNS is resolved in parallel at node start.
- The Go part (`android/yggsocks/proxy.go`, ~200 lines of glue over
  yggdrasil-go and yggstack) is built by gomobile into an `.aar`;
  only `arm64-v8a` and `armeabi-v7a` go into the APK (x86_64 is cut out).

## How to add your instance (a server to the selection list)

There are three places for new servers, from widest reach to narrowest:

1. **Per-type lists on GitHub (every client sees them).** Each type has its own file
   at the root of its own repository: Clearnet instances — `belka-clearnet/instances.json`
   (the `clearnet` array), Ygg instances — `belka-yggdrasil/instances.json` (the `ygg` array).
   Open the file you need on GitHub → the pencil (Edit) button → add one line:
   `{"name": "Clearnet instance", "url": "https://chat.example.org"}` (Clearnet) or
   `{"name": "Yggdrasil instance", "url": "https://[200:xxxx::1]:8443"}` (Ygg).
   The name is the label users see; the url has no trailing slash; IPv6 goes in square brackets.
   Commit changes. The rest is automatic: servers of that type pull the list at startup
   and daily and serve it from their `/instances.json`, and Android pulls both files
   plus this repository's `instances.json` when the server selection screen opens.
2. **A file on the server itself.** `instances.json` sits in the server's data
   directory (VPS: `/var/lib/belka-clearnet/instances.json`; router:
   `/etc/belka/data/instances.json`) — the server creates it itself on first start,
   with the format explained inside. Addresses you add there are merged by the
   server with the GitHub list and served to clients; no restart needed —
   file changes invalidate the cache automatically, no restart needed.
3. **My phone only.** The "Add your server" button on the selection screen —
   the address is stored locally on the device and sent nowhere.

Accounts are not linked between instances: on a new server you register separately.

The format is forgiving: you can just list links comma-separated in one string (`"https://a.example.org, https://b.example.org"`) — the apps fill in names by themselves.

**WebRTC on Android:** the app embeds a real WebRTC engine (`org.webrtc`, experimental). When an administrator enables it, Android and the PC connect P2P via SDP/ICE signalled through the server's `voice_signal`, and PC audio arrives as a native remote audio track. If WebRTC is unavailable or the ICE connection fails, the call automatically stays on the websocket relay — sound does not disappear.

## Repository map (for AI agents)

- `android/native/NativeActivity.kt` — the whole UI in one file: pages,
  calls (tiles), chat, voice messages, settings, updates.
- `android/native/Connection.kt` — networking: OkHttp over Clearnet or
  SOCKS5/the Ygg node, `Network` (CLEAR/YGG) reads addresses from `ServerConfig.kt`.
- `android/native/ServerConfig.kt` — server addresses (the only place).
- `android/native/Calls.kt` — call signaling over WS + the media socket.
- `android/native/VoiceAudio.kt` — microphone/speaker, PCM 24 kHz, VAD gate.
- `android/native/VideoSenders.kt` — camera (Camera2, YUV→JPEG) and screen sharing
  (MediaProjection, display recreation on device rotation by the actual display
  rotation, static-frame skipping).
- `android/native/CallService.kt` — the call foreground service
  (mediaPlayback/microphone/mediaProjection/camera types, WakeLock, WifiLock).
- `android/native/Identity.kt`, `SavedSession.kt` — E2E crypto and the session.
- `android/native/UpdateProvider.kt` — content provider for the downloaded APK.
- `android/native/FileShare.kt` — file cards: GoFile only,
  choice by availability probe, upload progress; attaching works in both networks.
- `android/yggsocks/proxy.go` — Go: the Yggdrasil node + its own SOCKS5 (atyp=1).
- `android/res/drawable/ic_squirrel.xml` — the logo, verbatim from the web SVG.
- `android/build.sh` — the whole APK build (gomobile → aapt2 → kotlinc → d8 → signing).

## Problems and diagnostics

- Ygg won't connect: the node log is `Downloads/belka-ygg.log` on the phone
  (never deleted, rotated at >4 MB), with `probe ok=...` lines there too.
- A call dies in the background: Settings → Connection → "Allow background work"
  (battery optimization exemption); the call service holds a WakeLock.
- No update offered: compare `versionCode` in the server's `android-latest.json`
  (`<server>/updates/android`) with yours — the "Check for updates" item in
  Settings → Updates helps.

## Support the Belka developers

If Belka is useful to you, you can support its creators and developers directly (this is not the instance sponsor badge — that one is configured by the owner of your server):

- BTC: `bc1qtt67fvj2r8g9u60dxnlvp9q7h4r4cctl0ar7vp`
- ETH: `0x09a404df79d3521e6a317d8a455416e442b0a8a9`
- USDT (TRC-20): `TBz6d1yGetZfkA9a4C1KphKYtTTjnTS5Zx`

## License

MIT — see the `LICENSE` file at the repository root.
Third-party component licenses: `android/THIRD-PARTY-NOTICES.md`, `android/licenses/`.


---

### Current transport state (correction of older documentation)

Belka has **two working call transports**, not "WebSocket plus an experimental checkbox":

1. **WebSocket relay** — primary path. The control channel `/ws` carries chat events and signaling; media uses a separate WebSocket `/voice-media/{id}` with binary frames (8-byte target id + 1-byte kind + 12-byte IV + AES-GCM). The server splits audio (0/3) and video (1/2), gates silence, drops stale frames, never buffers. Works over Yggdrasil without port forwarding.
2. **WebRTC** — second path, enabled by an administrator via `media_transport = webrtc` (env `BELKA_MEDIA_TRANSPORT`). SDP/ICE travel inside `voice_signal` as `signal.rtc`. `/rtc-config` provides ICE servers (default STUN, router TURN). On Android WebRTC is receive-only (`caps{send:false,recv:true}`): the microphone always goes over the relay to avoid double audio. If WebRTC fails, the client stays on the relay.

Signaling in both modes is `/ws`. Media is **not** on the same socket.
