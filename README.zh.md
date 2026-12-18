# Belka Android

<img src="docs/logo.png" width="140" alt="Belka">

Belka 是自托管即时通讯与语音聊天：服务器运行在你的 VPS 或路由器，客户端为原生 Android 或网页。注册只需昵称与密码。

## 功能
- 三套主题：棕色 Belka UI（默认）、纯白强调的 OLED、绿色。方形几何与 Belka 风格复选框。
- 消息：连续消息堆叠、表情头像小气泡、时间位于气泡内、回应与可跳转原消息的回复。
- 通话：语音、摄像头与带声音的屏幕共享；默认 WebSocket 中继，WebRTC 可选。
- 昵称每小时可改一次，登录名不变；公开账号编号无空洞。
- 首位注册者成为管理员；管理员可在设置中一键从 GitHub 安装更新。

## 安装
从 v2.39 发布页下载 `belka.apk`，在 Android 8+ 上安装。

## 构建
需要 JDK 17、Go、Android SDK 35/build-tools 36/NDK 27.2：
```sh
sh android/build.sh "$PWD/belka.apk"
```
签名使用 `BELKA_ANDROID_KEYSTORE` 与 `BELKA_ANDROID_KEY_PASSWORD`。

## 目录
- `android/native/` — Kotlin 客户端
- `android/build.sh` — APK 构建
- `instances.json` — 实例列表

## 许可证
MIT。Belka 徽标属于项目。
