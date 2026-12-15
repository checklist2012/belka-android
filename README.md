# Belka Android

Нативный Android-клиент Belka (Kotlin, без WebView): чаты, звонки
с камерой и демкой экрана, голосовые, самообновление из приложения.
Yggdrasil внутри приложения — через встроенную Go-ноду (yggsocks)
и локальный SOCKS5, без VPN и без внешних установок.

Репозитории-спутники: `belka-clearnet` (VPS-сервер), `belka-yggdrasil`
(сервер на OpenWrt-роутере). Этот репозиторий публикует релизный APK,
который серверы тех репозиториев раздают клиентам для обновления.

## Сборка

Локально нужны: JDK 17, Go, Android SDK (platform 35, build-tools 36.0.0,
NDK 27.2.12479018), ключи подписи. Скрипт сам докачает gomobile и
kotlin-компилятор в кэш `~/.cache/belka-android`:

```sh
export ANDROID_HOME=$HOME/Android/Sdk   # или свой путь к SDK
export BELKA_ANDROID_KEYSTORE=$HOME/.cache/belka-android/belka-signing.p12
export BELKA_ANDROID_KEY_PASSWORD=пароль_ключа
sh android/build.sh /путь/belka.apk      # рядом появится android-latest.json
```

В CI (.github/workflows/build.yml по тегу `v*`) всё это ставит раннер,
ключ берётся из секретов репозитория (см. «Подпись»).

## Подпись (важно для обновлений)

Обновление приложения поверх старой версии работает только с **тем же**
ключом подписи. Сгенерируй ключ один раз и храни его как зеницу ока:

```sh
keytool -genkeypair -keystore belka-signing.p12 -storetype PKCS12 \
  -alias belka -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 belka-signing.p12   # значение для секрета
```

Секреты репозитория (Settings → Secrets and variables → Actions):

- `BELKA_ANDROID_KEYSTORE_BASE64` — base64 от .p12 выше;
- `BELKA_ANDROID_KEY_PASSWORD` — пароль ключа.

Потеряешь ключ — пользователи не смогут обновиться поверх, придётся
переустанавливать вручную с удалением старой версии.

## Версии и релизы

Версия живёт в двух местах синхронно (поднимай обе при каждом релизе):

- `android/version.properties` — `VERSION_CODE` (+1), `VERSION_NAME`;
- `android/AndroidManifest.xml` — `android:versionCode`, `android:versionName`.

`build.sh` читает `version.properties`, прокидывает версию в aapt2 и после
подписи пишет `android-latest.json` (`{versionCode, versionName, sha256}`)
рядом с APK — этот файл вместе с APK забирают серверные репозитории.

Релизный цикл: бамп версии → коммит → тег `v<versionName>` → workflow
собирает подписанный APK и публикует его ассетами релиза GitHub.

## Серверы (без хардкода по всему коду)

Адреса по умолчанию — в одном файле **`android/native/ServerConfig.kt`**
(`CLEAR_URL`, `YGG_URL`), но это только фолбэк. После выбора сети
(Clearnet/Yggdrasil) приложение показывает **выбор инстанса**
(это функция нативного клиента: в веб-версии пользователь просто открывает
URL своего инстанса в браузере). Поток: выбор сети → подключение транспорта
(Ygg-нода поднимается и ждёт сходимости ЛИБО Clearnet-проба) → **отдельная
страница выбора инстанса** (в аккаунт автоматически НЕ входим) → тап по
инстансу открывает логин/регистрацию именно на нём: сессии и пины ключей
хранятся отдельно по URL инстанса, базы у серверов разные. Список
собирается автоматически и сливается без дублей:

1. `instances.json` с GitHub (`ServerConfig.INSTANCES_GITHUB_URL`) —
   **один файл в корне репозитория belka-android**: админы добавляют
   инстанс одной строкой `{"name": "...", "url": "..."}` в массив
   `clearnet` или `ygg`, клиенты подхватывают сами;
2. `/instances.json` подключённого сервера (каждый сервер отдаёт список
   с собой и сам синхронизируется с GitHub-списком при старте и раз в сутки —
   см. репозитории серверов) и основного Clearnet-сервера;
3. свои адреса, добавленные пользователем кнопкой «Добавить свой сервер».

Свой форк: поменяй URL-ы в `ServerConfig.kt` и `INSTANCES_GITHUB_URL`
на свой репозиторий — больше нигде адреса не зашиты.
Список файлообменников для карточек файлов — в одном месте:
`android/native/FileShare.kt` (основной GoFile, запасной Filebin;
выбор — пробой доступности в сети пользователя, прогресс заливки).

Как клиент сверяется с сервером при обновлении (реализовано):
`GET /updates/android` на текущий сети → сравнение versionCode →
диалог «Вышло обновление» (если актуально — молча, кнопка в настройках
серая) → скачивание `/updates/android/belka.apk` с проверкой SHA-256 →
установка через системный установщик (`UpdateProvider`, content://).

## Требования сборки/рантайма

- minSdk 26 (Android 8), targetSdk 35.
- Пиры Yggdrasil: `android/assets/ygg-peers.json` — 73 TCP/TLS-пиров с `sni=vk.ru`, российские первыми; DNS резолвится параллельно при старте ноды.
- Go-часть (`android/yggsocks/proxy.go`, ~200 строк клея поверх
  yggdrasil-go и yggstack) собирается gomobile в `.aar`;
  в APK кладутся только `arm64-v8a` и `armeabi-v7a` (x86_64 вырезан).

## Карта репозитория (для ИИ-агента)

- `android/native/NativeActivity.kt` — весь UI одним файлом: страницы,
  звонок (плитки), чат, голосовые, настройки, обновления.
- `android/native/Connection.kt` — сеть: OkHttp поверх Clearnet или
  SOCKS5/Ygg-ноды, `Network` (CLEAR/YGG) читает адреса из `ServerConfig.kt`.
- `android/native/ServerConfig.kt` — адреса серверов (единственное место).
- `android/native/Calls.kt` — сигналинг звонка по WS + медиа-сокет.
- `android/native/VoiceAudio.kt` — микрофон/динамик, PCM 24 кГц, VAD-гейт.
- `android/native/VideoSenders.kt` — камера (Camera2, YUV→JPEG) и демка
  экрана (MediaProjection, пересоздание дисплея при повороте устройства
  по фактическому повороту дисплея, скип статичных кадров).
- `android/native/CallService.kt` — foreground-служба звонка
  (типы mediaPlayback/microphone/mediaProjection/camera, WakeLock, WifiLock).
- `android/native/Identity.kt`, `SavedSession.kt` — E2E-крипта и сессия.
- `android/native/UpdateProvider.kt` — content-провайдер скачанного APK.
- `android/native/FileShare.kt` — файловые карточки: GoFile основной, Filebin запасной, выбор пробой доступности, прогресс заливки; прикрепление доступно в обеих сетях.
- `android/yggsocks/proxy.go` — Go: нода Yggdrasil + свой SOCKS5 (atyp=1).
- `android/res/drawable/ic_squirrel.xml` — логотип, дословно с веб-SVG.
- `android/build.sh` — сборка APK целиком (gomobile → aapt2 → kotlinc → d8 → подпись).

## Проблемы и диагностика

- Ygg не подключается: лог ноды — `Downloads/belka-ygg.log` на телефоне
  (не удаляется, ротируется при >4 МБ), там же строки `probe ok=...`.
- Звонок гаснет в фоне: Настройки → Подключение → «Разрешить работу в фоне»
  (исключение из оптимизации батареи); служба звонка держит WakeLock.
- Обновление не предлагается: сверь `versionCode` в `android-latest.json`
  на сервере (`<сервер>/updates/android`) со своим — помогает параметр
  «Проверить обновления» в Настройки → Обновления.

## Лицензия

Добавь сюда файл LICENSE по своему выбору при публикации репозитория.
Сторонние лицензии компонентов: `android/THIRD-PARTY-NOTICES.md`, `android/licenses/`.
