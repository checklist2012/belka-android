# Belka — полный дизайн-документ / супер-промпт
## Нативный Rust-десктоп клиент Belka (Linux AppImage сейчас; Windows/macOS потом)

> Версия документа: 1.0. Дата: 2026-12-19.
> Назначение: это не README и не краткий espec. Это книжный источник истины для другой (более тяжёлой) языковой модели, которой предстоит **с нуля написать нативный десктопный клиент Belka на Rust**. Документ описывает: как устроен и что реально умеет текущий сервер, текущий сайтовый клиент и текущий Android-клиент; что именно переносить; какие ошибки уже были допущены в проекте и как они чинились; как не повторить их; как сделать так, чтобы тот же код компилировался в бинари для Linux, Windows и macOS (Intel + Apple Silicon).
>
> **Главное ограничение, которое нельзя нарушать:** нельзя использовать WebView, Electron, Tauri с WebView, CEF или любую другую встроенную браузерную оболочку «чтобы быстро скопировать интерфейс 1 в 1». Интерфейс должен быть **нативным**, написанным на Rust, с собственной отрисовкой. Сайт — это эталон вёрстки и поведения, но не технология реализации.

---

## 0. Как читать и использовать этот документ

0.1. Документ разделён на две категории утверждений:
- **«Заморозка протокола»** — вещи, которые нельзя менять ни на йоту, иначе клиент перестанет понимать существующий сервер и существующие клиенты (Android и сайт). Это форматы шифрования, имена и поля WebSocket-событий, бинарный формат медиа-пакетов, cookie, коды ошибок.
- **«Свобода реализации»** — всё остальное: фреймворк UI, способ хранения состояния, библиотеки HTTP/WebSocket, архитектура модулей. Здесь можно и нужно выбирать идиоматичный Rust.

0.2. Порядок работы другой модели:
1. Прочитать разделы 1–4 (репозитории, философия, сервер, протокол) **до** написания кода.
2. Прочитать разделы 5–7 (веб как UI-эталон, Android как эталон поведения, правда о двух транспортах).
3. Только после этого выбрать стек из раздела 8 и начать с milestone 1 из раздела 14.
4. Перед каждым коммитом сверяться с разделом 12 (каталог багов) и разделом 16 (чеклист).

0.3. Что считать «готово»: клиент должен: (а) зарегистрировать/войти два аккаунта на тестовом сервере, (б) обменяться E2E-сообщениями с сайтом и Android, (в) принять/совершить голосовой звонок по WebSocket-релею, (г) принять вызов из голосового канала сервера, (д) подключиться к Yggdrasil-инстансу через локальный yggstack и выбрать инстанс, (е) собраться в AppImage и запуститься на чистой Ubuntu 24.04 без установленных зависимостей.

0.4. Язык документа: русский. Идентификаторы, имена файлов, JSON-поля и константы — как в исходниках (не переводить).

---

## 1. Репозитории, версии, живой стенд

### 1.1. Три репозитория (обязательные ссылки для сверки с исходниками)

| Репозиторий | URL | Что содержит |
|---|---|---|
| belka-android | https://github.com/checklist2012/belka-android | Эталон поведения клиента: Kotlin `android/native/*`, Go `android/yggsocks/proxy.go`, `android/build.sh`, `instances.json`, 4 локали `strings.xml`, README на 4 языка |
| belka-clearnet | https://github.com/checklist2012/belka-clearnet | Сервер (feature `watch`), сайтовый клиент `belka-0.1.0/static/*`, `tlswrap/`, `deploy/`, `install.sh`, VPS-установщик |
| belka-yggdrasil | https://github.com/checklist2012/belka-yggdrasil | Тот же сервер без `watch`, `.run`-сборка для OpenWrt ARM64, `openwrt/`, HTTP-страница 8081, `tlswrap/` |

Все три репозитория находятся под аккаунтом `checklist2012`. Ветка `main`. Теги сейчас: `v2.39`, `v2.40`, `v2.54`, `v2.55`, `v2.56` (точку `v2.56.1` удалили намеренно — см. раздел 12.18). Актуальная версия: **2.56**, Android `VERSION_CODE=79`, сервер `SERVER_VERSION = "2.56"`.

### 1.2. Живой стенд для сверки

- Clearnet: **https://belka.djparkour.space** (Ubuntu 24.04, IP `45.15.129.80`, Caddy на 80/443, сервер слушает `127.0.0.1:18743`, сервис `belka-clearnet.service`, база и данные в `/var/lib/belka-clearnet`).
- Обновление APK: `https://belka.djparkour.space/updates/android` и `/updates/android/belka.apk`.
- Yggdrasil: отдельный инстанс на роутере, подробности — в `instances.json` репозиториев.

### 1.3. Инструменты сборки, которые уже существуют

- Android: `sh android/build.sh "$PWD/belka.apk"` — скачивает Kotlin 2.1.21, OkHttp 4.12, gomobile-привязку Go-ноды, WebRTC AAR `97.4692.04`, компонует dex и подписывает APK. **Локального Rust-тулчейна на машине разработки нет** — вся проверка Rust идёт через GitHub Actions (`workflow_dispatch` build.yml, tag push `v*`). Это важное ограничение процесса, не архитектуры.
- Clearnet VPS-пакет: `sh scripts/build-clearnet.sh dist` → `belka-clearnet-x86_64.tar.gz`. Установка: `curl -fsSL .../install.sh | sh -s -- domain.example.org` (домен) или без аргумента (IP-режим, tlswrap на 8443).
- Yggdrasil: `sh build/build.sh dist` → `belka-0.1.0-openwrt-arm64.run` (сам распаковывается, ставит сервисы и чистит старые APK с флешки).

### 1.4. Правила работы с секретами (обязательно)

PAT GitHub и пароли VPS **никогда** не пишутся в файлы, README, remotes или логи. Для пушей используется временный remote `https://x-access-token:${GH_TOKEN}@github.com/checklist2012/<repo>.git`, после пушаURL возвращается на plain HTTPS. Git-author: `Belka Dev <dev@belka.local>`. В Rust-клиенте секреты пользователя хранятся в OS keyring (Linux Secret Service, macOS Keychain, Windows Credential Manager), а не в plaintext-конфиге.

---

## 2. Философия Belka (что именно мы переносим в Rust)

2.1. **Самостоятельность.** Сервер — на своём VPS или домашнем роутере. Никаких чужих облаков, почты и телефонов: регистрация только никнейм и пароль. Клиент — полноценный участник сети, а не «тонкий» веб-клиент.

2.2. **Две сети в одном клиенте.** `Network.CLEAR` — обычный HTTPS/WSS. `Network.YGG` — Yggdrasil mesh через локальный SOCKS5 (yggstack), маршрутизация по Ygg-адресам. Аккаунты, друзья и чаты **разные** между инстансами; клиент хранит сессии и ключи раздельно. Пользователь видит экран выбора инстанса и может переключаться без потери других аккаунтов.

2.3. **Два транспорта звонков — это правда, не «эксперимент».** В проекте одновременно существуют:
- **`websocket`** — основной, стабильный релей: бинарные аудио/видео кадры через `/voice-media/{id}`, сервер пересылает их по получателям. Работает везде, включая Yggdrasil, без проброса портов.
- **`webrtc`** — прямой P2P-медиа-путь через `org.webrtc` в Android и `RTCPeerConnection` в браузере; SDP/ICE едут внутри тех же WS-сообщений `voice_signal` (`signal.rtc`). Включение —.admin-переключателем `media_transport` в `/admin/settings`. При неудаче WebRTC клиент автоматически остаётся/возвращается на WS-релей (`bridgeWebRtcToWs`). Важная деталь: **Android-микрофон всегда идёт через WS-релей** (`caps{send:false,recv:true}`), WebRTC в Android используется только для приёма звука с ПК. Это нужно точно повторить в Rust-клиенте, если мы хотим совместимости с текущими клиентами. Подробности — раздел 7.

2.4. **E2E без серверной тайны.** Сервер хранит только шифротекст и контейнеры ключей. Пароль никогда не передаётся: клиент выводит `login_secret`, сервер хранит Argon2-хэш от него. Закрытый ключ шифруется на устройстве ключом, выведенным из пароля. Расшифровка — только на устройстве получателя.

2.5. **Belka UI — отдельная дизайн-система.** Три темы (коричневая/ OLED, зелёная, синяя), квадратная геометрия по желанию, собственные галочки, собственные SVG-иконки, зазоры между элементами, никаких «склеиваний». Дата и время внутри бабла, стопки сообщений одного автора, аватарки-эмодзи отдельными баблами, реакции и ответы с переходом к исходнику.

2.6. **Анти-телепорт звука.** Любая реализация обязана отбрасывать просроченные аудиокадры (150 мс) вместо ускоренного проигрывания накопленного буфера. Это зафиксировано и в вебе, и в Android после отдельного багфикса.

2.7. **Статус — серверная истина.** Непрочитанные счётчики, присутствие, состав беседы приходят с сервера; клиент не «додумывает» локально.

---

## 3. Архитектура системы сегодня (карта перед портом)

```
              ┌─────────────── HTTPS/WSS ───────────────┐
Сайт (static) │                                         │  Android (Kotlin)
Rust-десктоп ─┼──> belka (axum, SQLite, tokio)          │  (здесь будет Rust)
              │      ├─ /ws        JSON-события         │
              │      ├─ /voice-media/{id}  бинарные кадры
              │      └─ WebSocket relay медиа (основной транспорт)
              │             ▲
              │             │ SDP/ICE в voice_signal.signal.rtc (опционально)
              │             └─ WebRTC P2P (второй транспорт)
              │
              └─ Yggdrasil: локальный yggstack SOCKS5 → роутер → тот же сервер
```

- **Сервер** (`belka-0.1.0/src/main.rs`, ~8500 строк) — axum 0.8, sqlx (SQLite, WAL), tokio, broadcast-канал событий, JWT (HS256), Argon2, TOTP, rate-limit, web.rs с CSP и embedded-статикой. Два билда: с `feature = "watch"` (Clearnet) и без (Yggdrasil/OpenWrt).
- **Веб-клиент** — статические JS/CSS без сборки. Монолит `app.js`, модули `crypto.js`, `voice-media.js`, `voice-ui.js`, `webrtc.js`, `i18n.js`, `directory.js`, `console.js`, `fileshare.js`, `ui.js`, `sounds.js`, `watch.js`.
- **Android-клиент** — один `NativeActivity` + набор Kotlin-классов; нативный WebRTC (`org.webrtc`), нативный Opus/PCM, Go-нода Yggdrasil через gomobile.
- **tlswrap** — Rust-фронт для IP-режима: терминация TLS на 8443, подмена `X-Forwarded-For` реальным peer IP, вырезание клиентских XFF, TCP keepalive, защита от паники.

Для Rust-десктопа нужно заменить **веб и Android**, но **не трогать сервер**: протокол уже стабилен и проверен на трёх клиентах.

---

## 4. Сервер: протокол, который нельзя ломать

### 4.1. HTTP-маршруты (полный каталог)

**Публичные:** `POST /register`, `POST /login`, `GET /instances.json`, `GET /updates/android`, `GET /updates/android/belka.apk`, `GET /stats`, `GET /invites/{code}`.

**Сессия/профиль:** `POST /logout`, `GET /me`, `DELETE /me`, `POST /me/presence` (`{status:"online"|"dnd"|"invisible"}`), `POST /me/nickname`, `POST /me/totp` (`action: prepare|enable|disable`), `POST /profile` (`{bio,dm_policy}`), `GET /users`, `GET /users/{id}/profile`, `POST|DELETE /users/{id}/block`.

**Друзья/беседы:** `GET /friends`, `GET|POST /friends/requests`, `POST /friends/requests/{id}/accept|decline`, `DELETE /friends/{id}`, `POST /dm`, `GET /conversations`, `DELETE /conversations/{id}`, `POST /conversations/{id}/read`, `GET /conversations/{id}/members`, `GET /conversations/{id}/keys`, `GET|POST /conversations/{id}/messages`, `DELETE /conversations/{id}/messages/{mid}`, `GET|POST /conversations/{id}/messages/{mid}/reactions`, `POST /rooms`, `POST /rooms/{id}/members`, `GET /room-invites`, `POST /room-invites/{id}/accept|decline`, `GET /message-mute`.

**Серверы:** `GET|POST /servers`, `GET|POST|DELETE /servers/{id}`, `GET /servers/{id}/members`, `GET|POST /servers/{id}/roles`, `POST|DELETE /servers/{id}/roles/{rid}`, `POST /servers/{id}/members/{uid}/role`, `POST /servers/{id}/members/{uid}` (`action`), `GET|POST /servers/{id}/channels`, `DELETE /servers/{id}/channels/{cid}`, `POST /voice/{id}/mute/{uid}`, `POST|GET /servers/{id}/invite`, `POST /invites/{code}/join`, `GET /public-servers`, `POST /public-servers/{id}/join`.

**Звонки/медиа:** `GET /ws` (WS), `GET /calls`, `GET /voice-media/{id}` (binary WS), `GET /rtc-config`, `GET/POST /call-invites`, `POST /call-invites/{id}/accept|decline`, `GET /conversations/{id}/watch` + `POST` (только Clearnet), `POST /voice-messages` (сырые байты, заголовки `x-conversation-id`, `x-duration-secs`), `GET|DELETE /voice-messages/{id}`, `POST /voice-messages/{id}/listened`.

**Админка:** `GET|POST /admin/settings`, `POST /admin/cleanup-now`, `GET /admin/update-check[?force=1]`, `POST /admin/install-update`, `POST /admin/users/{id}/badge`, `POST /admin/users/{id}/badge/grant`, `POST /admin/users/{id}/grant-admin` (`{confirm:"ДА_СДЕЛАТЬ_АДМИНИСТРАТОРОМ"}`), `DELETE /admin/users/{id}`, `GET|POST /patch-notes`, `POST /patch-notes/{id}`, `GET|POST /donation`, `GET /badge/requests`, `POST /badge/requests/{id}/review`.

`GET /rtc-config` возвращает (важно для планирования транспорта):
```
{ iceServers, mediaTransport: "websocket"|"webrtc", voiceCapacity,
  weeklyHistory, messageLimit, groupCapacity, historyLimit,
  textChannelsLimit, voiceChannelsLimit, autoUpdate, bridgeWebRtcToWs }
```
Сайт дополнительно читает `httpPort/httpsPort` (сервер их не шлёт) и делает fallback 8081 → 8443. В Rust-клиенте сделайте то же: не полагайтесь на эти поля.

### 4.2. База данных (что важно клиенту)

SQLite в WAL, `secure_delete=ON`. Ключевые таблицы: `users` (id, username, password_hash=Argon2, crypto_public_key, private_key_wrapped, key_salt, key_iv, totp_secret, auth_version, badge, badge_url, presence_status, display_name, display_name_changed_at, avatar_emoji), `registration_ips`, `revoked_sessions`, `sessions` (cookie), `servers`, `server_members`, `server_roles` (permissions JSON, rank, color), `server_invites`, `server_bans`, `conversations` (kind, server_id, channel_type `text|voice`), `conversation_members`, `conversation_invites`, `call_invites`, `messages` (payload TEXT = зашифрованный JSON), `message_reactions`, `friend_requests`, `user_blocks`, `conversation_unreads`, `voice_messages` + `voice_message_listens`, `message_limits`, `patch_notes`, `instance_settings`, `weekly_history`.

`account_no` **не хранится**: публичный номер = `COUNT(*) FROM users WHERE id <= ?`. После удаления аккаунта номера «съезжают», но внутренний `id` стабилен. Клиент показывает `account_no`, но не должен использовать его в ключах/WS — только `id`.

### 4.3. Аутентификация

- Пароль **не отправляется**. Клиент: `login_secret = base64(PBKDF2-HMAC-SHA256(password, JSON.stringify(["Belka v1","login",username]), 600000, 32 bytes))`. Сервер хранит Argon2-хэш от `login_secret`.
- Cookie `belka_session=<jwt>; Path=/; HttpOnly; SameSite=Strict; Max-Age=86400[; Secure]`. `Secure` по умолчанию; отключается только `BELKA_SECURE_COOKIE=0`.
- JWT HS256: `{sub:"<id>", username, exp, version, jti}`, secret 32 байта из `/dev/urandom`, файл `data_dir/jwt.secret` mode 0600. `auth_version` инкрементируется при смене TOTP; старые токены отзываются через `revoked_sessions`.
- WS и браузер используют cookie; API-клиенты могут `Authorization: Bearer <jwt>`.
- Rate limits: auth 8/мин/IP, WS 30/мин/IP, TOTP 5/мин/пользователь. Первый зарегистрированный становится админом; не более 2 аккаунтов с IP (IPv4 в Clearnet, IPv6 в Ygg).
- `origin_guard`: без `Origin` запрос пускается только если нет `Sec-Fetch-Site` или он `none`/`same-origin`; с `Origin` — схема https (или http при выключенном Secure) и authority == Host. Нативные клиенты не шлют ни Origin, ни Sec-Fetch-Site — это легально.

### 4.4. E2E: форматы, замороженные раз и навсегда

Кривая **`secp256r1` / P-256**. `crypto_public_key` — base64 65-байтовой неcompressed точки `0x04||X||Y` (ровно 88 символов). Закрытый ключ в PKCS#8 оборачивается клиентом AES-GCM под ключом `PBKDF2-HMAC-SHA256(password, JSON.stringify(["Belka v1","storage",username,salt]), 600000)`; AAD `['Belka v1','identity',username,publicKey]`.

`context(...values) = UTF8(JSON.stringify(['Belka v1', ...values]))` — **байт-в-байт**, без пробелов, слеши не экранируются. Метки AAD: `login`, `storage`, `identity`, `pair`, `message`, `envelope`, `call-media`.

Парный ключ: ECDH → HKDF-SHA256 с `salt=context('pair')`, `info=context(min(id), max(id))` → AES-GCM-256. Pinning: localStorage `belka:key:<JSON([username,peer])>` хранит `JSON([id, publicKey])`; при несовпадении клиент отказывается шифровать. **Сервер не рассылает смену ключа** — это локальная проверка. Rust-клиент обязан хранить pins в своём защищённом хранилище и показывать отпечаток (SHA-256 публичного ключа, hex по 4 символа в группе).

Формат сообщения (проверка сервера `valid_payload` + `covers_members`):
```
{
  "version": 1,
  "iv": "<base64 12 байт>",
  "ciphertext": "<base64 AES-GCM, 17..20016 байт>",
  "envelopes": [
    {"user_id": 123, "iv": "<base64 12 байт>", "wrapped_key": "<base64 48 байт>"},
    ...
  ]
}
```
- Контентный ключ: 32 случайных байта.
- AAD шифрования текста: `['Belka v1','message',conversation_id,sender_id,base64(iv)]`.
- AAD обёртки ключа: `['Belka v1','envelope',conversation_id,sender_id,base64(iv),recipient_id]`.
- Множество `user_id` в envelopes обязано **точно совпадать** с отсортированным составом беседы (иначе HTTP 409 «Состав участников изменился»). 1..64 получателей.
- Ответные сообщения: plaintext `{"belka_reply_v1":{"id":..,"author":..,"text":..},"text":"..."}`.
- Голосовые сообщения: `{"belka-voice":<id>,"dur":<секунды>}`.
- Файлы: plaintext `📎 Файл: <name> (<size>)\n<url>`.

Сервер видит conversation_id, sender, получателей, размеры и время, но **не видит текст**.

### 4.5. WebSocket: события и команды

`GET /ws`,Same-origin cookie, до 64 KiB на кадр. Сервер шлёт **голые** JSON-объекты `{"type":"...","data":{...}}` (внутренняя обёртка `{"recipients":[...],"event":{...}}` снимается перед отправкой).

**События сервера (полная таблица для порта):**

| type | data | Действие клиента |
|---|---|---|
| `message` | полный объект Message: `id, conversation_id, user_id, display_name, username, payload, created_at, reactions` | звук/уведомление только если `user_id != my_id`; если беседа открыта — вставить пузырь и POST `/read`; иначе обновить список |
| `presence` | `user_id, online, status, raw_status` | своя точка и presenceState; другие — friend list + панель «Участники» |
| `sessions_changed` | `version` | если версия не наша — закрыть WS и перелогиниться |
| `session_revoked` | `{}` | то же |
| `account_deleted` | `user_id, username, conversation_ids, server_ids` | себя → logout; чужого → убрать из списков |
| `nickname_changed` | `user_id, nickname` | переписать ники в загруженных сообщениях, инвалидировать списки |
| `message_reactions` / `message_deleted` / `history_reset` / `message_muted` / `voice_deleted` | `conversation_id,message_id` / `seconds` / `first_id,weekly` / `voice_id` | обновить соответствующий элемент |
| `friend_request`, `friend_accepted`, `friend_declined`, `friend_removed` | `from_user,to_user` | перезагрузить друзей/заявки |
| `room_invite`, `conversation_created`, `conversation_deleted` | ids | обновить списки |
| `server_roster_changed`, `member_role_changed`, `server_membership_changed`, `channel_created`, `channel_deleted` | `server_id,...` | обновить сервер и консоль |
| `presence`/`voice_presence` | `conversation_id,members[]` | доступные звонки, плитки, speaking |
| `voice_speaking` | `conversation_id,user_id,speaking` | подсветка говорящего (обязательно перерисовывать!) |
| `voice_roster` | `conversation_id,users[],media_ticket` | открыть `/voice-media/{id}`, отправить тикет первым текстовым кадром |
| `voice_user_joined/left`, `voice_replaced`, `voice_error` | ids/message | обновить состав/закрыть медиа |
| `voice_signal` | `conversation_id,from_user,target_user,signal` | `signal.rtc` → WebRTC; остальное → классический SDP/ICE/медиа |
| `call_incoming`, `call_available`, `call_accepted`, `call_accepted_elsewhere`, `call_moved`, `call_busy`, `call_error`, `call_declined`, `call_cancelled`, `call_ended`, `call_left` | `conversation_id, caller_id, caller_name, group, title, previous_id, message, action` | экран входящего, рингтон, состояние и переходы |
| `call_invite`, `call_invite_accepted`, `call_declined` | `invite_id,server_id,voice_conversation_id,from_user,channel_name,inviter_name` | приглашение в голосовой канал сервера: принять/отклонить; принятие → вход на сервер и в канал |
| `voice_reaction` | `conversation_id,from_user,emoji,color,kind` | эффект реакции в звонке |

**Команды клиента:** `voice_join{conversation_id,muted,deafened}`, `voice_leave`, `voice_controls{...}`, `voice_activity{speaking}`, `voice_reaction{...}`, `voice_signal{target_user,signal}`, `call_invite`, `call_accept`, `call_join`, `call_decline`, `call_cancel`, `call_end`, `call_add{username}`.

`voice_join` создаёт 16 случайных байт (hex) — `media_ticket`, приходит только инициатору в `voice_roster`. Reconnect grace **30 секунд**: сокет помечается `reconnecting`, после таймаута место удаляется.

### 4.6. Медиа-протокол `/voice-media/{id}` (бинарный, жёсткий)

1. Первый кадр — **текстовый**, содержащий hex `media_ticket` (регистр не важен), в течение 5 секунд. Сервер отвечает текстом `ready`.
2. Бинарный кадр:
```
байты 0..7   : i64 big-endian — target user id (при пересылке сервер меняет на sender id)
байт  8      : kind (0=MIC, 1=CAMERA, 2=SCREEN, 3=SCREEN_AUDIO)
байты 9..20  : 12-байтовый IV AES-GCM
байты 21..   : ciphertext
```
3. `0` и `3` — **аудио** (обязательно!), `1`/`2` — видео (JPEG). Ошибка здесь ломает mute и буферизацию.
4. Ключ — тот же парный ECDH/HKDF; AAD `['Belka v1','call-media',room,from,to,kind]`.
5. Аудио: 24 кГц, Int16 mono, 480 сэмплов = 20 мс (в вебе AudioWorklet собирает 480, в Android VoiceAudio такой же FRAME). Видео: JPEG ≤52 КБ, ~960×540, подавление неизменных кадров.
6. Ограничения: отдельные lanes для аудио и видео; сервер дропает при переполнении (`try_reserve`) и не буферизует. Клиент обязан дропать кадры старше 150 мс.

### 4.7. Админка, обновления, патчноуты

- `/admin/settings`: `message_limit` 50..100000 (по умолчанию 5000), `history_limit`, `weekly_clean`, `auto_update`, **`media_transport` = `websocket`|`webrtc`**, `text_channels` 4, `voice_channels` 2, `voice_room` 20, `group` 20, `voice_message_limit` 10.
- `/admin/update-check`: сравнение **по имени версии И по versionCode** (оба должны быть больше) — исправление ложного «2.51 новее». Кэш 1 час, `?force=1`. Ответ: `server_local/server_latest/server_update/apk_latest/apk_local/apk_update/token` (только bool, never секрет).
- `/admin/install-update`: запускает detached updater через `nohup sh -c 'sleep 2; sh <script>'`, чтобы не убить собственный сервер при замене бинарника.
- `/updates/android`: `{versionCode, versionName, size, sha256}`; APK отдаётся с `Content-Disposition: attachment`.
- Патчноуты: версия/заголовок/текст, сортировка по числовой версии, лимит 50; при старте удаляются версии > 2.56 (`version_tuple`).

### 4.8. Clearnet и Yggdrasil: отличия в сборке

Один и тот же `main.rs` с `#[cfg(feature="watch")]`. Clearnet: watch-маршрут и `watch.js`, HTTPS через Caddy на 443, updater `/usr/local/lib/belka-clearnet/updater.sh`, HTTP на 8081 делает 308-редирект. Yggdrasil: `--no-default-features`, без watch, updater `/usr/libexec/belka-updater.sh`, HTTP на 8081 отдаёт **локализованную HTML-страницу** с просьбой открыть HTTPS (RU/EN/ZH/HI) и строгим CSP; `.run` для OpenWrt чистит старые APK на флешке. `tlswrap` — общий.

---

## 5. Сайтовый клиент как эталон интерфейса

### 5.1. Состав файлов `belka-0.1.0/static/`

| Файл | Роль |
|---|---|
| `index.html` (523 строки) | Статический DOM: inline SVG-спрайт (27 символов), экран входа, чат (сайдбар/main/список участников), все `<dialog>` (ключи, TOTP, медиа, патчноуты), оверлеи звонка, ящик настроек, подключение скриптов с версиями кэш-бастинга |
| `app.js` (~4354) | Монолит: API, WS, звонки, аутентификация, серверы/друзья/беседы, рендер и отправка сообщений, реакции, файлы, голосовые, патчноуты, профиль, настройки, админка, темы, запуск |
| `crypto.js` (244) | E2E: PBKDF2, ECDH P-256, AES-GCM, пининг ключей, IndexedDB-сессия, медиа-шифрование |
| `ui.js` (233) | `BelkaUI`: свои модальные окна вместо `prompt/alert/confirm`, стек `.ui-layer`, плашки значков |
| `i18n.js` (~221) | `BelkaI18n`: 815 ключей на RU-исходнике × 3 словаря (`en/zh/hi`), обратный словарь, ~49 regex-паттернов, TreeWalker + MutationObserver |
| `sounds.js` (135) | `BelkaSounds`: WebAudio для `/ring.*` и `/notif.*`, подавление звука для собственных отправок |
| `voice-media.js` (419) | `BelkaMedia`: WS-релей, AudioWorklet, публикация JPEG, очереди приёма, 150 мс анти-телепорт |
| `voice-ui.js` (439) | `BelkaVoice`: плитки, фокус/зум, реакции, локальные громкости, mic level → `voice_activity` |
| `voice-capture.js` (40) | AudioWorklet `belka-capture`: сбор 480 сэмплов при 24 кГц |
| `webrtc.js` (208) | `BelkaRtc`: прямой WebRTC-звук, сигналинг через `voice_signal`, подавление дубля релея |
| `directory.js` (409) | `BelkaDirectory`: поповер профиля, панель участников, точки присутствия, админ-действия |
| `console.js` (814) | `BelkaConsole`: каналы сервера, настройки сервера (вкладки), права, события |
| `fileshare.js` (125) | `BelkaFiles`: только GoFile, прогресс, текст сообщения, разбор карточки |
| `watch.js` (286) | `BelkaWatch`: YouTube/Rutube/VK встраивание и синхронизация (только Clearnet) |
| `style.css` (2554) | Вся геометрия, темы, `body.square-ui`, модалки, плитки звонка |
| `mobile-media.css`, `theme-init.js`, `accent.js`, `icons.json` | Адаптив, до-пейнтовая тема, мёртвый старый пикер акцента, неиспользуемый список иконок |

**Не копировать** `accent.js` и `icons.json` — мёртвый код. SVG-символы встроены прямо в `index.html`.

### 5.2. Структура интерфейса (эталон для десктопа)

- `.chat-screen` — flex `100dvh`. `.sidebar` 322 px: `.server-rail` 62 px + прокручиваемый `.sidebar-content`.
- Главная панель: Группы / Друзья / Заявки в друзья / Приглашения в группы / Найти друзья. **Пункта «Приглашение в звонк» в меню нет** — приглашение приходит как полноценный входящий вызов с рингтоном и кнопками принять/отклонить.
- Панель сервера: список каналов (текстовые/голосовые), сводка, кнопки по правам.
- Шапка чата: блокировка, список участников, звонок, HTTPS-подсказка, приглашение, ключи, голосовые элементы.
- Тело чата: видео-панель → watch-панель → «загрузить предыдущие» → сообщения → уведомление об истории → удалённый аудиопоток → композер. Справа aside `#server-roster`.
- Модалки: нативные `<dialog>` (ключи, TOTP, медиа, патчноуты), кастомный стек `BelkaUI` для динамических подтверждений, поповер профиля без затемнения (закрытие по клику вне/Escape, repositions on scroll/resize).
- Композер: квадратные иконки «прикрепить» (40→48 px) и «отправить» (SVG `i-send`), зазоры, счётчик символов, блокировка при флуде.

### 5.3. Три темы и точные палитры

`app.js THEMES = [[bg, surface, raised, border, text, textMuted, accent], ...]`:
```
0 (коричневая/OLED): #110e0d, #1a1513, #241d1a, #392f2a, #f6efeb, #c2b1a7, #ffffff
1 (зелёная):        #0d1a13, #14261c, #1d3528, #2f5340, #d8f0e0, #93b9a3, #7fc99f
2 (синяя):          #0b1420, #121e2e, #1a2b40, #2b4562, #eaf4ff, #a8c1d8, #a8d8ff
```
`--accent-hover` = каждый канал ярче на 7% к 255; `--accent-soft` = `color-mix(in srgb, accent 16%, surface)`; `--accent-ink` выбирается по WCAG-яркости ≥ 0.179. В Android theme 0 акцент мягкий `#c3c2c2` — при порте на десктоп сохраняйте именно мягкий вариант для кнопок, не чистый белый на красном тексте.

Квадратный режим: `border-radius:0!important` для кнопок/инпутов/диалогов/плиток/значков, зазор `.message-row` 10→12 px, кастомные чекбоксы 18×18 с радиусом 5→0.

### 5.4. Локализация: точный механизм

- Исходные строки — русские. `STR` содержит по 815 ключей в `en`, `zh`, `hi`; `ru` — identity.
- `REVERSE[lang]` перевод → русский источник. Это критично: динамический текст, уже переведённый через `t()`, должен пере-переводиться при смене языка, иначе застревает.
- `PATTERNS` — ~49 правил `{re, en, zh, hi}` с плейсхолдером `{}`. Если фраза содержит подставленное имя/версию, её нужно либо переводить по частям через `t(ключ)` + значение, либо добавлять pattern. Иначе остаётся русской.
- `translate(raw)`: `ru`/пусто/уже переведено → raw; точный ключ; затем pattern; сохранение ведущих/ведомых пробелов.
- `walk()` — TreeWalker по текстовым узлам, пропуск SCRIPT/STYLE/TEXTAREA, WeakMap `nativeOrig`; атрибуты `placeholder,title,aria-label,data-empty-hint` через `attrOrig`; `restore()` при смене языка; MutationObserver пере-проходит в следующем animation frame.
- `setLang`: `belka-lang`, `''` = системная локаль (ru→ru, zh→zh, hi→hi, остальное→en).
- RU-строки «Приглашение в звонок», «Невидимка» (с заглавной!), «Установить обновления с GitHub», диалоги удаленияグループ/диалога/сервера, строки проверки обновлений — обязательные ключи.

### 5.5. Звук уведомлений (баг, который нельзя вернуть)

`notify()` играет только если `Date.now() >= ownSendUntil`, не muted, не ringing и прошло ≥800 мс. `suppressOwn(1500)` вызывается в обеих функциях отправки. **Корневая причина старого бага**: сервер шлёт `user_id`, а код читал `from_user` → `undefined` → `NaN !== id` → звук на своём сообщении. Проверка исправлена: `Number(ev.data.user_id ?? ev.data.from_user)` + `Number.isFinite`. В Rust: сравнивайте `user_id` как `i64`, никогда не используйте `from_user`.

### 5.6. Кэш-бастинг (вторая причина «я же исправил, а не работает»)

`index.html` подключает скрипты с `?v=`: `style.css?v=26`, `theme-init.js?v=2`, `ui.js?v=6`, `crypto.js?v=3`, `sounds.js?v=3`, `fileshare.js?v=2`, `voice-media.js?v=7`, `voice-ui.js?v=12`, `directory.js?v=4`, `webrtc.js?v=1`, `i18n.js?v=4`, `console.js?v=10`, `watch.js?v=3`, `app.js?v=29`. Сервер отдаёт статику с `Cache-Control: public, max-age=86400`. **Любое изменение JS/CSS без поднятия `?v=` означает, что браузер продолжит показывать старый код сутки.** В Rust-клиенте этой проблемы нет (бинарь обновляется целиком), но при миграции логики держите это в голове как объяснение «старых» багов на сайте.

### 5.7. Веб-пайплайн звонка

`callableNow()` требует `isSecureContext && getUserMedia`. По HTTP показывается подсказка про HTTPS (8081→8443).

- Микрофон: `{deviceId:{exact?}, echoCancellation:true, noiseSuppression, autoGainControl:true}`; отказ → пустой `MediaStream` (режим прослушивания).
- Камера: `video:{deviceId exact?, width:{ideal:1280}, height:{ideal:720}}`.
- Демка экрана: `getDisplayMedia({video:{max1920×1080, ideal 30fps}, audio:!input, systemAudio:'include', windowAudio:'system'})`.
- Ticket из `voice_roster` → первый текстовый кадр в `/voice-media/{id}`.
- Publish packet: 8-byte id + kind + 12-byte IV + AES-GCM (см. 4.6).
- Приём: очереди ≤8 аудио / ≤5 видео; дропать кадры старше 150 мс; аудио планировать по абсолютному времени AudioContext, после провала >250 мс возобновлять с `now+60 мс` (не «догонять»!).
- Видео: JPEG q0.5→0.3, ≤40 КБ, даунскейл ×0.66 при нужде, подавление неизменных кадров (16×9 тайл, diff ≤3, 900 мс), ~14 fps камера / ~11 fps демка.
- Зум камеры/демки — локальный toggle, другим не рассылается; hover-оверлей полупрозрачный (не закрывает картинку).
- WebRTC — второй транспорт, работает через `voice_signal.signal.rtc`; дубль релея гасится событием `belka-rtc-audio`.

---

## 6. Android-клиент как эталон поведения

Android — не просто «ещё один клиент», а самый полный по поведению: там есть Yggdrasil-нода, Foreground Service, WebRTC, VAD, реальные звонки с двумя транспортами. Rust-десктоп должен **повторять поведение**, отбрасывая только Android-специфичные ограничения (жизненный цикл Activity, Keystore, MediaProjection, wake lock).

### 6.1. Файлы `android/native/`

| Файл | Роль |
|---|---|
| `NativeActivity.kt` (~4362) | Одна Activity: жизненный цикл, `Retained` (состояние при повороте/смене языка), оркестрация подключения, все страницы/виджеты, обработка WS, уведомления, обновления, рендер чата/звонка |
| `Connection.kt` (492) | `Network.CLEAR/YGG`, OkHttp + cookies, запуск Ygg-ноды, SOCKS5, TLS, retry/retarget/restart, probe, ротация логов |
| `Calls.kt` (731) | Машина состояний звонка, `/ws` сигналинг, события `call_*`/`voice_*`, `/voice-media/{room}`, склейка с WebRTC, Ygg-failover |
| `RtcAudio.kt` (203) | `org.webrtc`: receive-only аудио, SDP/ICE через `voice_signal` |
| `VoiceAudio.kt` (267) | 24 кГц PCM16 микрофон/проигрывание, ресемплер, VAD, `JitterQueue`, детектор речи |
| `VideoSenders.kt` (729) | Camera2 YUV→JPEG и MediaProjection + системный звук, лимиты 960×540/52 КБ |
| `CallService.kt` (84) | Foreground service, PARTIAL_WAKE_LOCK + низколатентный WIFI_LOCK |
| `FileShare.kt` (149) | Только GoFile, прогресс, карточка, обход SOCKS5 |
| `SettingsPage.kt` (446) | Карточки: аккаунт/админка/присутствие/внешний вид/лимиты/подключение/звуки/обновления/поддержка |
| `InstancePickPage.kt` (186) | Разбор `instances.json`, GitHub/сервер/локальный списки, ручной ввод инстанса |
| `BelkaStyle.kt` (204) | Палитры, 3 темы, `RADIUS=12`, pathData иконок, минимальный SVG-парсер |
| `L10n.kt` (64) | `t()`, `savedLang/saveLang`, `wrap()` |
| `ServerConfig.kt` (27) | URL Clear/YGG и три GitHub-списка инстансов |
| `UpdateProvider.kt` (54) | `content://` провайдер APK для внутренней установки |
| `android/yggsocks/proxy.go` (220) | Yggdrasil-нода + ручной SOCKS5 (10-байтовые ответы), gomobile binding |

Ресурсы: `AndroidManifest.xml`, `version.properties`, `instances.json`, `assets/ygg-peers.json` (73 TLS-пира), 4 локали `strings.xml` (по 521 строке).

### 6.2. Запуск, инстансы, Yggdrasil

- `attachBaseContext` → `L10n.wrap`. `onCreate` восстанавливает `Retained` (connection/identity/calls/page/history/instanceCache) при повороте или смене языка и **не переподключается**.
- Холодный старт: pref `network`, иначе `choose()` (Clearnet или Yggdrasil). `connect()` использует `serial`-guard, переиспользует транспорт для другого URL той же сети (`Connection.retarget`), иначе `Connection.start`.
- `awaitYgg`: бюджет 180 с, первый рестарт ноды только после 45 с непрерывных неудачных проб, интервал ×1.5 до 120 с, опрос каждые 400 мс.
- При падении Clearnet — автоматический переход на Ygg. При падении Ygg-инстанса — один запасной URL из кэша (`instanceCache[YGG]`). При полном провале — экран выбора инстанса.
- `Connection.start` для YGG: AtomicFile `ygg-node.json`, `ygg-peers.json`, принудительно `tls://` + `sni=vk.ru`, DNS-пул 16 потоков, HJSON настроек (`IfMTU=65535`, `NodeInfoPrivacy=true`), ротация пиров `(attempt*4)%size`, 9 попыток. `restartYgg` поднимает новую ноду **до** остановки старой (иначе звонок гарантированно рвётся).
- SOCKS5 слушает `127.0.0.1:<ephemeral>`; адрес проверяется на принадлежность `200::/7`; ERP-подмена `X-Forwarded-For` не клиентом, а tlswrap.
- В Rust-десктопе можно использовать системную Ygg-ноду или написать SOCKS5-клиент на Rust, но **порядок failover и тайминги должны быть теми же**.

### 6.3. Криптография Android (совместимая с вебом)

Тот же `secp256r1`, PBKDF2 600k, AAD `['Belka v1', ...]`, 65-байтовый публичный ключ. Парный ключ: ECDH → HMAC-SHA256 с ключом `['Belka v1','pair']`, затем info с `min(id),max(id)`. Отличия только в хранилище: SharedPreferences `pins-<NETWORK>[-instanceHash]`, Keystore AES-GCM для сессии (`SavedSession.kt`).

Медиа: `encodeMedia` добавляет 8 байт target id + 1 байт kind + 12 байт nonce; AAD `['Belka v1','call-media',room,from,to,kind]`.

### 6.4. Звонки Android (обязательные детали)

- `Calls.connect()` читает `/rtc-config`, создаёт `RtcAudio` **только если** `mediaTransport == "webrtc"`, открывает `/ws`; `onOpen` шлёт `voice_join` + `controls()`.
- `voice_roster.media_ticket` читается через `optString` (null-safe) → `connectMedia` → первый текстовый кадр тикета → текст `ready`.
- Бинарный пакет 38..(55КБ+37) байт, kinds 0/1/2/3 как в разделе 4.6. Retry media до 10 попыток.
- `VoiceAudio`: `WIRE_RATE=24000`, `FRAME=480`, `PRIME=5`, `MAX_QUEUE=10`, `MAX_AGE_MS=150`. `JitterQueue.put/next` выбрасывает кадры старше 150 мс и сбрасывает прайминг — это анти-телепорт.
- Микрофон: вход 48/44.1 кГц, дробный ресемплер; speaking: peak > 1800, удержание 350 мс, edge-triggered; VAD-гейт peak ≥ 300, цифровая тишина каждые 240 мс после 250 мс тишины.
- Очередь отправки: 1 поток, `ArrayBlockingQueue(5)`, `DiscardOldestPolicy`; дроп при `queueSize()>48000` (аудио), `>96000` (видео), `>256000` (звук демки).
- Reconnect: задержка `min(1200*n, 8000)`; каждые 3-й Ygg-обрыв (не чаще 45 с) — рестарт ноды с ротацией пиров, **но во время звонка** вызывается `onYggStall()` → фоновая проверка запасных URL → `failoverTo()` с 8-секундным `swapping`-флагом (чтобы `voice_replaced` не закрыл звонок).
- `CallService`: FGS типы MICROPHONE/MEDIA_PROJECTION/CAMERA, wake/wifi locks — в десктопе не нужны, но поведение «звонок живёт в фоне» должно сохраниться.

### 6.5. Поведение UI, которые переносим 1 в 1

- `MessageBubble`: свои сообщения справа (END), чужие слева; аватарка 42 dp; **ник над баблом**, но скрывается вместе с аватаркой в стопке; `dd.MM.yy HH:mm` внутри бабла; реакции чипами; цитата кликабельна → переход к исходнику; файловая карточка с предупреждением и Open/Download; голосовая карточка с PLAY/PAUSE/CHECK; ширина ≤ `84% - 58dp`, 140..520 dp.
- Стек сообщений: любые подряд сообщения одного `userId` без reply — ника/время/аватарка не повторяются.
- Три темы с теми же ARGB (`BelkaStyle.kt:31-35`): `0xff110e0d/0xff1a1513/0xff241d1a/0xff392f2a/0xfff6efeb/0xffc2b1a7/0xffc3c2c2`, зелёная и синяя — как в разделе 5.3. `danger=0xffffa6b0`, `dangerSurface=0xff48232e`, `online=0xffa4d5a5`.
- Кнопки звонка: 52 dp квадрат, отступы 6 dp со всех сторон, иконки 24 dp. `callControl()` **не должен** перезаписывать `layoutParams` без отступов — это была причина «зазор только у трубы».
- SVG-парсер `BelkaStyle.kt` понимает только абсолютные `M/L/H/V/C/A/Z`; команда `A` рисует **прямую** (`lineTo`), поэтому иконки наушников и настроек переписаны на кубические `C`. В Rust используйте полноценный `resvg` и берите SVG от сайта — но визуально сохраняйте те же формы.
- Опасные кнопки (Log out, Delete account): тёмный `dangerSurface` фон + белый текст; старый вариант красного текста на мягком акценте был нечитаем.

### 6.6. Обновление внутри приложения

`VERSION_CODE=79`, `VERSION_NAME=2.56`. `GET /updates/android` → версия/размер/sha256; сравнение по коду **и** имени; скачивание в `cacheDir/belka-update.apk`; **проверка SHA-256 в нижнем регистре**; установка через `content://`. Админка: кнопки проверки и установки обновлений с GitHub (вынесены в отдельную карточку «Администрирование»).

### 6.7. Локализация Android

`L10n.t(id, args)` → `resources.getString`. Язык: `belka-ui/lang`, `''` = системный; `wrap()` строит свежий ConfigurationContext. Все пользовательские строки — через `L10n.t`; исключения: бренд, эмодзи, URL. В Rust сделайте свой `tr(key)` с 4 словарями и той же ключевой политикой.

---

## 7. Правда о двух транспортах (исправление лжи в документации)

В старых README написано, что «медиа идёт релеем через сервер» и WebRTC — это якобы только «экспериментальная галочка». Это неполная правда и источник ошибок при порте. Факт:

1. **`websocket` — основной транспорт.** `/voice-media/{id}` принимает бинарные кадры, сервер пересылает их по получателям. Стабилен, работает в Yggdrasil без проброса портов,это первый выбор для Rust MVP.
2. **`webrtc` — второй транспорт, давно существующий.** Включение через `/admin/settings → media_transport = webrtc`. СDP/ICE не идут мимо сервера: они встроены в `voice_signal` как `signal.rtc`. Native Android использует `org.webrtc`, браузер — `RTCPeerConnection`. Сервер отдаёт ICE-конфиг через `/rtc-config` (STUN `stun:stun.l.google.com:19302`, на роутере — TURN с realm `belka` и HMAC-credentials). Есть `bridgeWebRtcToWs` для микса.
3. **Важное compatibility-правило:** Android-микрофон **всегда** идёт через WS-релей, WebRTC-трансивер объявляется `recv_only` (`caps{send:false,recv:true}`). Если WebRTC доставляет звук того же участника, релейная копия глушится локально (`belka-rtc-audio`). Если сделать наоборот — будет двойной звук или тишина.
4. **Откат:** если WebRTC не.connectится, клиент остаётся на WS-релее. `bridgeWebRtcToWs` и `mediaTransport` нужно читать из `/rtc-config` при каждом входе в звонок.
5. **В Rust MVP** можно реализовать только WS-релей (он обязателен), но: (а) парсить `voice_signal.signal.rtc` толерантно, (б) не писать в документации, что WebRTC «не работает» — он работает, просто опционален, (в) во втором milestone добавить `webrtc` через `webrtc-rs` или нативный `libwebrtc` FFI с теми же `caps`.

**Итог для README/документации:** везде, где сказано «звонки идут через WebSocket-релей», добавить: «основной транспорт — WebSocket-релей; дополнительный — WebRTC (P2P, включается администратором, SDP/ICE через voice_signal, при неудаче автоматически остаётся релей)». Это=fact, который теперь зафиксирован в этом документе и будет перенесён в README всех трёх репозиториев.

---

## 8. Целевой Rust desktop-клиент: стек и структура

### 8.1. Выбор UI-фреймворка (решение)

Требования: нативная отрисовка, без WebView, 1 в 1 как сайт, SVG-иконки, сложные списки/модалки, кросс-платформа, AppImage на Linux.

| Кандидат | Плюсы | Минусы | Вердикт |
|---|---|---|---|
| `egui` + `eframe` | Прост, быстрый старт, легкий кросс-платформенный рендер, SVG через `resvg` → texture | Immediate mode: сложно делать точный CSS-подобный layout и сложные виджеты ( виртуализированные списки, поповеры) | Хорош для MVP, но риск «не 1 в 1» |
| `iced` (MIT/Apache) | Декларативный Elm-стиль, wgpu, свои widget, MQTT-подобное состояние, SVG через `resvg` | Нужно писать много кастомных виджетов; API меняется между версиями | **Рекомендуемый основной выбор** |
| `gpui` (от Zed) | Очень мощный, точная типографика, отличная производительность, нативный | API менее стабилен, больше внутренних зависимостей | Альтернатива для 2-го milestone |
| `slint` | Декларативный UI, Skia-рендер, SVG из коробки, кросс-платформа | Лицензия (GPL/commercial) может не подойти | Рассмотреть, если лицензия допустима |
| `tauri`/`electron`/CEF | Быстрый 1 в 1 | **Запрещено** — WebView | Не использовать |

**Рекомендация:** `iced` 0.13+ как baseline, `resvg` для SVG-иконок, `ab_glyph`/встроенный font для типографики, `wgpu` рендер через `iced_wgpu`. Состояние — один `AppState` в стиле Elm (`update(&mut self, Message) -> Command`). Если команда решит, что `iced` не даёт нужной точности — следующий выбор `gpui`, но не WebView.

### 8.2. Каркас crate-ов (workspace)

```
belka-desktop/
  Cargo.toml            # workspace, edition 2021/2024, release profile: strip, lto="thin", opt-level="z", codegen-units=1
  crates/
    belka-protocol/     # DTO, JSON-схемы, константы событий, envelope'ы, версии
    belka-crypto/       # secp256r1, PBKDF2, HKDF, AES-GCM, pinning, base64
    belka-api/          # HTTP-клиент (reqwest rustls), cookie jar, endpoints
    belka-ws/           # tokio-tungstenite, event loop, reconnect, commands
    belka-media/        # /voice-media WS, jitter queue, VAD,Opus/PCM, send queues
    belka-webrtc/       # milestone 2: webrtc-rs / FFI
    belka-ygg/          # запуск/подключение к Ygg, SOCKS5, instance cache, peers
    belka-store/        # SQLite (rusqlite) + OS keyring + конфиг/темы/локаль
    belka-ui/           # iced-приложение, виджеты, темы, SVG, и18н
    belka-app/          # связывает всё, entrypoint
  packaging/
    appimage/           # AppRun, .desktop, icon, build.sh (linuxdeploy/appimagetool)
    windows/            # milestone 3: WiX/MSI, cargo build --release
    macos/              # milestone 3: .app bundle, codesign, Intel + arm64
```

### 8.3. Кросс-платформенность с первого дня

- Не использовать POSIX-only API в ядре: никаких `/dev/urandom` напрямую — `getrandom`; никаких `/etc/...` путей без `cfg(target_os)`.
- Пути данных через `directories`/`dirs`: Linux `$XDG_DATA_HOME/belka` или `~/.local/share/belka`, Windows `%APPDATA%\Belka`, macOS `~/Library/Application Support/Belka`.
- Секреты: `keyring` crate (Secret Service / Keychain / Credential Manager), fallback — зашифрованный файл с ключом из криптографически стойкий машинный ключ; **никогда** plaintext.
- TLS: `rustls` + `webpki-roots`, только https/wss. Для Ygg-роутера с самоподписанным CA — явный trust anchor из конфига инстанса, не `dangerous().accept_invalid_certs()` на весь мир.
- Медиа-устройства: `cpal` (кросс-платформенный audio I/O), `nokhwa` или абстракцию захвата экрана/окна для камеры/экрана. На Linux Wayland — portal (`pipewire`/`xdg-desktop-portal`), на Windows — WASAPI/MF, на macOS — CoreAudio/ScreenCaptureKit.
- Сборки: `cargo build --release --target x86_64-unknown-linux-gnu` → AppImage; `x86_64-pc-windows-msvc`; `aarch64-apple-darwin` и `x86_64-apple-darwin`. llvm-target; без `webview` dependency в Cargo.lock.

### 8.4. AppImage (Linux, первый milestone)

1. Собрать бинарь с `strip=true`, `lto="thin"`, `opt-level="z"`, `codegen-units=1` (как на сервере).
2. Создать `usr/bin/belka-desktop`, `usr/share/applications/belka.desktop`, `usr/share/icons/hicolor/256x256/apps/belka.png` (логотип v2.39 — **не менять**).
3. `AppRun` — скрипт, задающий `LD_LIBRARY_PATH` и запускающий бинарь.
4. `appimagetool` (или `linuxdeploy` + `appimagetool`) → `Belka-Desktop-x86_64.AppImage`.
5. Проверка на чистой Ubuntu 24.04: распаковать, `chmod +x`, запустить без root и без установки зависимостей.

---

## 9. Модули клиента: детальная спецификация

### 9.1. `belka-crypto`

- `derive_login_secret(username, password) -> [u8;32]`: PBKDF2-HMAC-SHA256, 600000 iterations, salt = `context("login", username)`, output 32 bytes, base64 (standard, с `=`).
- `context(parts: &[&str]) -> Vec<u8>`: `serde_json::to_vec(&["Belka v1", ...parts])` — **без пробелов**, слеши не экранируются. `serde_json` по умолчанию сериализует именно так.
- `generate_identity()`: P-256 (e.g. `p256` crate), публичный ключ = 65-byte uncompressed SEC1 (`0x04||X||Y`), base64 88 chars.
- `wrap_private_key(password, username, salt, iv, pkcs8)`: AES-256-GCM, AAD `context("identity", username, publicKey)`, 16-byte salt, 12-byte IV. AAD строка на русском не используется — только латиница.
- `pair_key(local_id, remote_id, remote_pub)`: ECDH → HKDF-SHA256 (`salt=context("pair")`, `info=context(min,max)`, 32 bytes) → AES-256-GCM. Pinning: `HashMap<(String,String),(i64,String)>` в защищённом хранилище; mismatch → `KeyChanged { user, fingerprint }` и отказ отправки.
- `encrypt_message(text, room, sender_id, members) -> EncryptedPayload`: 32-byte content key, 12-byte IV, AAD как в 4.4, envelopes для каждого участника, base64. Гарантия: sorting member ids, ровно одно совпадение с серверным составом.
- `decrypt_message(payload, room, sender_id, my_id)`: найти envelope по `user_id`, проверить `version==1`, AAD, лимит символов (из `/rtc-config.messageLimit`, default 500).
- `seal_media(key, room, from, to, kind, frame) -> Vec<u8>`: 8-byte BE target + 1 kind + 12 IV + ciphertext; AAD `context("call-media", room, from, to, kind)`.
- `fingerprint(pubkey)`: SHA-256 hex, groups of 4.

**Тест-ветки:** unknown version → error; missing own envelope → error; key pin mismatch → error; wrong member set → HTTP 409 must be surfaced with a clear message.

### 9.2. `belka-store`

- `InstanceSession` keyed by `network + instance_url hash`: cookie/JWT, user id, username, public key, wrapped private key, salt/iv, theme, language, pins, last `history_floor`.
- `Settings`: theme index 0..2, square bool, sound mute, voice autoplay, noise suppression, device ids, language, notification permission.
- `Cache`: conversations list, friends, requests, rooms invites, patch notes, server roster — in-memory with signature invalidation (как в web `conversationsSig`).
- Хранилище: SQLite для кэша, OS keyring для session/JWT, обычный JSON для настроек (без секретов).

### 9.3. `belka-api`

`reqwest` с cookie store и `rustls`. Все ответы проверять: `401` → `SessionExpired`, `403` → `Forbidden`, `409` → `MembershipChanged` (перезапросить `/conversations/{id}/keys` и повторить один раз), `429` → прочитать `Retry-After`/refresh `message_mute`. Запросы с таймаутом: 4 s обычные, 25 s Ygg, как в Android `Connection.kt`.

### 9.4. `belka-ws`

- Авто-переподключение с exponential backoff `min(1200*n, 8000)`.
- На `sessions_changed{version}` и `session_revoked` — закрыть сокет и перелогиниться.
- На `Lagged` — перечитать сообщения/историю (как web).
- Каждые 20 s — проверка токена; 60 s idle → close (как сервер).
- События десериализуются в `enum Event` с `#[serde(tag="type", content="data")]`; все поля по таблице 4.5. Неизвестные события игнорируются, но логируются.
- Исходящие команды — `enum Command` с теми же именами полей.

### 9.5. `belka-media`

Два независимых WS-соединения: control `/ws` и media `/voice-media/{room}`. Ticket из `voice_roster` — первым текстовым кадром. Очереди:
```
JitterQueue { deque: VecDeque<(samples, enqueued_at)>, primed: bool }
const FRAME_SAMPLES: usize = 480; // 20ms @24k
const PRIME: usize = 5;
const MAX_QUEUE: usize = 10;
const MAX_AGE_MS: u64 = 150;
```
`put`: сначала выбросить старые по времени, затем drop-oldest при переполнении. `next`: выбросить старые, сбросить primed, вернуть ровно один кадр; **никогда не ускорять draining**. Отправка: bounded channel, drop при backlog, VAD-keepalive 240 мс, speaking peak>1800/350 ms, `voice_activity` только на границах.

### 9.6. `belka-ygg`

Повторить логику Android:
- Читать `instances.json` из GitHub (три URL) + с сервера (`/instances.json`) + локальный overriding.
- Показывать экран выбора: Clearnet quick entry + Yggdrasil + custom instance.
- Для YGG: запуск/подключение к локальному SOCKS5 (если системная нода уже есть — использовать её; если нет — run yggstack as child process), проверка convergence, 180 s бюджет, ротация пиров, 9 попыток.
- При обрыве **во время звонка** — не убивать ноду, а пробовать запасные инстансы в фоне и мягко переключить медиа-сокеты (`swapping` guard).
- Хранить сессии и ключи **раздельно** для каждого инстанса.

### 9.7. `belka-ui`

- Elm-архитектура: `AppState` + `Message`, одно направление данных; все сетевые эффекты через `Command`.
- Модули-экраны: `Login`, `Directory` (лички/группы/друзья/заявки), `ServerView`, `Chat`, `CallOverlay`, `Settings`, `InstancePicker`, `ProfilePopover`.
- Виджеты: `MessageBubble`, `ReactionChip`, `ReplyQuote`, `FileCard`, `VoiceCard`, `PresenceDot`, `ThemeSwatch`, `BelkaCheckbox`, `CallTile`, `UnreadBadge`, `Toast`.
- Все строки — из `tr(key)`; все SVG — из ассетов, скопированных с сайта; все цвета — из three palettes; `square_ui` переключает радиусы глобально.

---

## 10. Интерфейс 1 в 1 с сайтом без WebView

10.1. **Почему сайт — эталон именно для десктопа:** он спроектирован под мышь/клавиатуру: сайдбар 322 px с серверным рельсом, right-side roster, поповер профиля, модалки с фокусом, широкие плитки звонка, hover-состояния. Android — эталон поведения, но его UI адаптирован под телефон. Rust должен взять **десктопную геометрию сайта** и ** android-логику**.

10.2. **Обязательные визуальные детали:** мягкий accent `#c3c2c2` в коричневой теме для кнопок; белый акцент в палитре — только как база для `--accent-soft` и `--accent-ink`; dangerSurface `#48232e` + белый текст; зазоры 6..12 px; скругление `RADIUS=12`, в square-режиме 0; иконки 18–24 px с `stroke-width=1.8`, `stroke-linecap=round`.

10.3. **Ключевые компоненты и их поведение:**

- `MessageBubble`: own → END, others → START; аватарка 42px; ник над баблом только при `!grouped`; grouped = предыдущее сообщение того же `user_id` без reply; время+дата внизу внутри бабла `dd.MM.yy HH:mm`; реакции кликабельны (до 10 разных, свои выделены); цитата кликабельна → scroll-to-original; файл/голосовые карточки с предупреждением; максимальная ширина 84% − 58px, 140..520.
- `Composer`: квадратные кнопки attach/send 48px с зазором, счётчик `N / limit`, mute-блокировка, Enter → send.
- `CallOverlay`: входящий экран с «принять/отклонить» + рингтон; outgoing; active — плитки участников, mic/deafen/camera/screen/speaker/hang-up/invite, 52px кнопки с 6px margins; зум по клику на плитку (локально, 430/200 dp лимиты в Android → в десктопе 94vw/94vh как на сайте); hover-оверлей полупрозрачный; статус `WebRTC`/`relay` в подписи.
- `SettingsDrawer`: account, privacy (presence select `В сети / Не беспокоить / Невидимка`), notifications, voice autoplay, theme swatches, square checkbox, nickname (раз в час), admin card «Администрирование» с «Check GitHub updates» и «Install updates from GitHub», language selector (RU/EN/ZH/HI).
- `ServerConsole`: каналы, роли, участники, приглашения, права — по тем же endpoint-ам.
- `ProfilePopover`: без затемнения, закрытие по клику вне/Escape, плашки значков, **Artist link только если в badge есть `artist`**, кнопки админа (grant/revoke/delete).
- `Members panel`: `#server-roster` с точками присутствия; обновляется мгновенно на `presence`, без перезагрузки списка.

10.4. **Ни в коем случае:** не использовать `innerHTML`-эквивалент с непроверенным текстом; в Rust это означает: не передавать серверные строки в разметку UI без экранирования. `iced` по умолчанию безопасен (текст — отдельный `text()`), но кастомные SVG/HTML-подобные шаблоны должны экранировать `& < > " '`.

10.5. **Скриншотная проверка:** эталон — PNG в `belka-android/docs/screenshots/` и `belka-clearnet/docs/screenshots/` с подписями под каждым (окно авторизации, интерфейс чата, интерфейс звонка, настройки). Если вы делаете новый клиент — снимайте реальные скриншоты, не SVG-мокапы.

---

## 11. Каталог уже совершённых ошибок (обязательно прочитать перед реализацией)

Каждый пункт — реальный баг, который был в проекте и исправлен. В Rust-клиенте он либо уже не может возникнуть (если архитектура другая), либо требует явного теста.

### 11.1. Звук уведомления на собственном сообщении
**Симптом:** при отправке своего сообщения играет `notif`. **Причина:** сервер шлёт `user_id`, код читал nonexistent `from_user` → `undefined` → `NaN !== myId` →>true. Вторая причина: строка собиралась с подставленным id и не совпадала с ключом локализации. **Исправление:** `Number(ev.data.user_id ?? ev.data.from_user)` + `Number.isFinite`; `BelkaSounds.suppressOwn(1500)` перед каждой отправкой; debounce 800 мс. **Урок:** Compare explicit ID, not a guessed field name; never assume field names from another event type.

### 11.2. Счётчик непрочитанных копил сообщения
**Симптом:** badge рос даже на своих сообщениях и не обнулялся при ответе. **Причина:** клиент делал `unread+1` локально поверх серверного счётчика. **Исправление:** источник истины — `c.unread` из `/conversations`; при открытии чата POST `/read` и `unread=0`; при живом сообщении в открытом чате — throttled 700 ms POST `/read` и reload списка. **Урок:** state, owned by the server, is never incremented locally.

### 11.3. Статус в панели «Участники» не обновлялся
**Симптом:** сменил DND→Online, в Members осталось DND. **Причина:** `presence` обновлял только friend list. **Исправление:** `BelkaDirectory.serverPresence(uid, online, raw)` мутирует кэш и перерисовывает панель; своя точка тоже следует `raw_status`. **Урок:** every UI surface that displays a server-owned value must be subscribed to its event.

### 11.4. «Приглашения в звонк» не переводилось
**Симптом:** пункт меню оставался русским на английском. **Причина:** русский текст без ключа в словаре + pattern оставлял подставленное слово русским. **Исправление:** полноценные строки-ключи для всех языков и убирание лишнего пункта меню (приглашение — это входящий вызов с рингтоном). **Урок:** dynamic text must be localized by whole phrase or by explicit per-language templates, never by translating a template with an untranslated inserted word.

### 11.5. Cache-busting не менялся
**Симптом:** «я исправил код, а браузер показывает старое». **Причина:** `app.js?v=25` не менялся при правках; `Cache-Control: max-age=86400`. **Исправление:** поднимать `?v=` на каждый изменённый ассет. **Урок:** in a native binary this class of bug disappears — но если вы когда-либо добавите обновляемые ассеты, версионируйте их.

### 11.6. Ложное «доступна версия 2.52/2.51»
**Причина 1:** `/admin/update-check` сравнивал только `versionCode` (устаревший sidecar 2.51 с кодом 54 > 44). **Причина 2:** патчноуты 2.41–2.52 оставались в БД и чистились только при старте; **Причина 3:** старый APK/sidecar в `/var/lib/belka-clearnet/updates` на VPS. **Исправление:** сравнение по имени версии **и** коду; очистка patch_notes > current при старте; чистка APK на флешке/Router; на VPS замена `belka.apk` и `android-latest.json`. **Урок:** version comparison must use semantic version first; никогда не полагайтесь на одно монотонно растущее число; stale artifacts on disk are as dangerous as stale code.

### 11.7. Динамический текст застревал при смене языка
**Причина:** `t()` возвращал уже переведённый текст, TreeWalker запоминал его как «исходный». **Исправление:** `REVERSE[lang]` map перевод→RU + WeakMaps originals. **Урок:** in Rust, keep the source key attached to every localized string in the view model; never store only the translated display string.

### 11.8. Звонки: зазоры, иконки, речь
- Кнопки звонка липли друг к другу: `callControl()` переприсваивал `layoutParams` без margins, зазор оставался только у hangup. **Исправление:** сохранять margins.
- Иконка наушников была «приплюснутой»: SVG-парсер рисовал `A` как прямую. **Исправление:** переписать на `C`.
- Иконка настроек выглядела как «недотреугольник»: lowercase-команды парсер не понимал. **Исправление:** только абсолютные `M/L/C/Z`.
- Индикатор говорящего не работал: `voice_speaking` был в списке исключений перерисовки. **Исправление:** убрать из исключений, перерисовывать плитки.
- Сигналинг «пропал»: `rtc_state` из `Calls.kt` не имел обработчика в `event()`. **Исправление:** добавить кейс и показывать `WebRTC`/`relay` в подписи.
**Урок:** UI state, received from the network, must have an explicit handler AND a redraw path. Silent `update(type,data)` without a consumer is a no-op.

### 11.9. Сообщение с файлом выходило за экран
**Причина:** дочерние элементы бабла не имели ограничения ширины; дублировался сырой текст с URL. **Исправление:** `maxWidth` для всех детей, age/wrap, скрывать plaintext при наличии file card, ограничение контейнеров. **Урок:** every text widget needs an explicit max width and wrap strategy; never rely on parent to constrain.

### 11.10. Смена сети показывала Clearnet
**Причина:** `Retained` не сохранял `network`; после `recreate()` поле инициализировалось `CLEAR`. **Исправление:** `network = connection?.network ?: network` и чтение authoritative network во всех UI. **Урок:** never duplicate a state field that has an authoritative source; restore derived state from the source.

### 11.11. Кнопки выхода/удаления невидимы
**Причина:** `$danger` (светло-розовый) текст на мягком акценте `#c3c2c2` — контраст ~1.04:1. **Исправление:** dangerSurface фон + белый текст. **Урок:** contrast check for every semantic color against every theme, especially after changing accent.

### 11.12. Скриншоты Android в CI
Эмулятор на GitHub не имеет KVM/HVF; TCG работает медленно и Peripheral показывает ANR-диалоги поверх приложения. Попытки фиксить: `ANDROID_I_WANT_MY_TCG=yes`, размер 480×800/720×1280, тапы «Wait», macOS ARM. Итог: **чистые снимки приложения в CI получить не удалось**; в репозитории остались последние валидные. **Урок:** для настоящих скриншотов нужен реальный девайс через `adb` или ручная загрузка; не выдавайте мусор за скриншоты.

### 11.13. Хранение обновлений на VPS
APK обновления лежал в `/var/lib/belka-clearnet/updates/` (глубже, чем проверяли). **Урок:** при деплое проверять не только `/usr/local/lib`, но и data-dir сервиса, а также sidecar `android-latest.json`; проверять sha256 через loopback и через публичный URL.

---

## 12. Методология исправления багов (примитивных и не очень)

12.1. **Симптом → источник данных → подписчик → отрисовка.** Почти все UI-баги в этом проекте сводились к одному из трёх: (а) не то поле прочитали, (б) не тот источник истины, (в) не вызвали перерисовку. Всегда проверяйте все три.

12.2. **Проверка «а доезжает ли код?»** Перед долгим поиском логики проверьте кэш/версию ассета/бинарник на сервере. Дважды в проекте «неисправленный» баг оказался старым JS в браузере.

12.3. **Проверка контраста и геометрии.** Каждый новый цвет проверяется на всех трёх темах; каждый новый текст — на максимальную длину; каждая кнопка — на зазор и размер касания.

12.4. **Проверка по всем языкам.** Любая новая пользовательская строка добавляется во все 4 локали Android и 3 словаря сайта. Симметрия ключей — обязательный CI-тест.

12.5. **Проверка по всем клиентам.** Изменение протокола тестируется как минимум на трёх парах: web↔web, Android↔web, Android↔Android. В Rust-клиенте — добавить Rust↔web и Rust↔Android.

12.6. **Границы ошибок и диагностика.** Логи с префиксом модуля; `RUST_LOG=belka_*=debug` incl. `voice_signal`, `media`, `ygg`; structured fields (user_id, room, kind). Никаких паролей/токенов в логах.

12.7. **Ограничение локальной разработки.** Локального Rust-тулчейна нет. Любая правка Rust проверяется через GitHub Actions; batch issues (429 при скачивании APK, stale release) решаются rerun workflow. Это не архитектурный, а процессный факт.

12.8. **Релизы и теги.** Версия поднимается осознанно: 2.54 → 2.55 → 2.56 (2.56.1 удалён). Патчноуты > текущей версии удаляются при старте. Старые теги/releases вне списка — удаляются. На VPS бинарник и sidecar обновляются вместе.

---

## 13. План реализации по milestone

### Milestone 0 — каркас и протокол (без UI)
- Workspace crates из 8.2, `belka-protocol` DTO + event enum + command enum.
- `belka-crypto` и его тесты: совместимость с веб-векторами (шифрование → расшифровка web-тестом, и наоборот).
- `belka-api`: register/login/me/conversations/messages/keys.
- Acceptance: два аккаунта на `https://belka.djparkour.space`, обмен E2E-сообщениями через Rust и через сайт, сообщения видны в обоих.

### Milestone 1 — UI на `iced`, без WebView
- Экран входа, выбор инстанса, список чатов, чат, композер, баблы, реакции, ответы, файлы, голосовые.
- Три темы, square UI, i18n RU/EN/ZH/HI, настройки, профиль.
- Acceptance: визуальное сравнение со скриншотами сайта; никаких WebView/Electron в `Cargo.lock`.

### Milestone 2 — звонки, WS-релей, WebRTC
- `/ws` события, `voice_join`, ticket handshake, `/voice-media`, 150 ms jitter bound, VAD, speaking.
- Второй транспорт: `webrtc` через `webrtc-rs` или FFI с `caps{recv:true,send:false}`, SDP/ICE через `voice_signal`, fallback на релей.
- Приглашение в голосовой канал сервера как входящий вызов.
- Acceptance: matrix из раздела 14, стабильность 30+ минут, отсутствие «телепорта» звука.

### Milestone 3 — Yggdrasil и self-update
- Ygg-нода/SOCKS5, 73 пира, 180 s convergence, failover, инстансы.
- Админская карточка «Check/Install GitHub updates», SHA-256 verify, кросс-платформенный self-update (на Linux — через AppImage update или отдельный бинарник).
- Acceptance: подключение к Ygg-инстансу, выбор инстанса, раздельные сессии.

### Milestone 4 — упаковка и порты
- AppImage, .desktop, иконка; Windows MSI; macOS .app (Intel + arm64), codesign.
- Acceptance: запуск на чистой Ubuntu 24.04/Windows 11/macOS Sonoma без дополнительных зависимостей.

---

## 14. Тестовая матрица (обязательная)

| № | Сценарий | Ожидаемый результат |
|---|---|---|
| 1 | registers два аккаунта на Clearnet | первый — админ без кода; второй — обычный; max 2/IP |
| 2 | Rust → сайт, личка | ciphertext, сайт расшифровал, ответ виден в Rust |
| 3 | Android → Rust, личка | совместимость AAD и pinning |
| 4 | Отправка своего сообщения | **звук не играет**; unread не растёт |
| 5 | Входящее сообщение при закрытом окне | звук + desktop notification; unread=1 |
| 6 | Смена presence DND→Online | точка в своей панели и в Members меняется сразу |
| 7 | Язык EN/ZH/HI | **все** строки переведены, включая диалоги удаления и update-check |
| 8 | Группа из 3+ участников | один envelope на участника, sorted set; при устаревшем составе — 409 и повтор |
| 9 | Звонок Rust ↔ сайт (WS relay) | микрофон/камера/демка, mute/deafen, speaking |
| 10 | Звонок Rust ↔ Android (WS relay) | совместимость 21-байтового заголовка и AAD |
| 11 | Звонок Rust ↔ сайт (WebRTC) | SDP/ICE через `voice_signal`, duplicate relay muted |
| 12 | Разрыв сети 5–7 с во время звонка | нет «телепорта» звука; буфер дропается по 150 мс |
| 13 | Приглашение в голосовой канал сервера | входящий экран + рингтон; accept → вход на сервер и в канал |
| 14 | Ygg-инстанс | yggstack поднимается, инстансы выбираются, сессии раздельны |
| 15 | Обрыв одного Ygg-туннеля | фоновая смена адреса, звонок продолжается |
| 16 | Админ «Check GitHub updates» | локализованный вывод, ложных «2.52 новее» нет |
| 17 | Админ «Install updates» | сервер обновляется, сервис остаётся активным |
| 18 | AppImage на чистой Ubuntu 24.04 | запуск без root/deps |
| 19 | Переключение темы/square | все цвета и радиусы применяются, контраст danger-norm |
| 20 | Конфиг/секреты | пароль/JWT/закрытый ключ не в plaintext-конфиге |

---

## 15. Чеклист для другой модели (do / don't)

**DO:**
- Держать протокол в отдельном crate и не менять имена полей.
- Хранить `user_id` как `i64` и сравнивать его явно.
- Брать unread/presence/membership только с сервера.
- Переводить каждую строку через `tr(key)` во всех языках.
- Ограничивать ширину и возраст всего, что рендерится (особенно сообщений и медиа).
- Проверять SHA-256 обновлений.
- Тестировать на живом сервере и с реальными вторыми клиентами.
- Делать AppImage без WebView/Electron в зависимостях.

**DON'T:**
- Не использовать WebView/Electron/Tauri-webview.
- Не слать пароль на сервер (только derived `login_secret`).
- Не делать `unwrap()` на сетевых/криптографических путях — только явные ошибки.
- Не инкрементировать unread локально.
- Не играть звук на own send.
- Не кэшировать серверный стейт без подписки на события.
- Не использовать lowercase/дуги в самописном SVG-парсере (в Rust берите `resvg`, но сохраняйте форму иконок).
- Не хранить токены/ключи в plaintext.
- Не писать в документации, что WebRTC «не работает» — он второй транспорт.
- Не менять логотип v2.39.

---

## 16. Приложения

### 16.1. Точные константы

```
PBKDF2_ITERATIONS = 600000
CONTEXT_PREFIX = "Belka v1"
P-256 / secp256r1, public key = 65 bytes 0x04||X||Y, base64 88 chars
MESSAGE_VERSION = 1
CONTENT_KEY = 32 bytes, IV = 12 bytes, WRAPPED_KEY = 48 bytes base64
FRAME_SAMPLES = 480 @ 24000 Hz = 20 ms
JITTER_PRIME = 5, JITTER_MAX_QUEUE = 10, JITTER_MAX_AGE_MS = 150
RECONNECT_GRACE = 30 s
WS backoff = min(1200*n, 8000) ms
YGG convergence budget = 180 s, первый рестарт после 45 с, interval x1.5 capped 120 s
GROUP_CAPACITY = 20, VOICE_ROOM_LIMIT = 20
NOTIFY_DEBOUNCE = 800 ms, OWN_SEND_SUPPRESS = 1500 ms
THEME 0 accent (soft) = #c3c2c2
DANGER_SURFACE = #48232e, DANGER = #ffa6b0
RADIUS = 12, square = 0
VERSION = 2.56, ANDROID_VERSION_CODE = 79
```

### 16.2. Ключи localStorage/IndexedDB сайта (для миграции состояния)
`belka-lang`, `belka:sound-muted`, `belka:roster-expanded`, `belka:theme`, `belka:square`, `belka:voice-autoplay`, `belka:accent-v2`, `belka:key:<JSON([username,peer])>`, IndexedDB `belka/identity/session`, sessionStorage `belka:voice-place`.

### 16.3. Ссылки на репозитории (ещё раз, для быстрого доступа)

- https://github.com/checklist2012/belka-android
- https://github.com/checklist2012/belka-clearnet
- https://github.com/checklist2012/belka-yggdrasil

### 16.4. Что обновить в README после этого документа

Во всех README всех трёх репозиториев и в любых docs:
1. Заменить «медиа идёт через WebSocket-релей» на «два транспорта: WebSocket-релей (основной) и WebRTC (опциональный, SDP/ICE через voice_signal, fallback на релей)».
2. Убрать формулировки «WebRTC экспериментальный и не работает» — он работает и включается админом.
3. Обновить версию до 2.56, упомянуть code 79.
4. Упомянуть статус Yggdrasil с yggstack и выбор инстансов как обязательную функцию клиента.
5. Не упоминать удалённые версии 2.40.1/2.51/2.56.1 как доступные.

---

## 17. Финальная установка другой модели

Ты должна написать нативный Rust-код, который **не знает о существовании браузера**. Веб-клиент в репозитории — это не «готовую реализацию, которую можно обернуть», а спецификацию: как выглядит интерфейс, какие события приходят, как реагировать. Android-клиент — спецификация: как подключаться к Yggdrasil, как выбирать инстансы, как водить звонок через два транспорта, как не терять звук. Сервер — контракт, который нельзя менять.

Если в процессе окажется, что для точного повторения интерфейса нужно «просто вставить WebView» — **остановись и перепроектируй виджет**. Это и есть главная задача: доказать, что нативный Rust способен на тот же UX, без браузерной прослойки.

Удачи. Сверяйся с кодом трёх репозиториев по ссылкам из раздела 1 и с таблицами протокола из раздела 4.
