<p align="center">
  <img src="docs/logo.png" width="140" alt="Belka">
</p>

<h1 align="center">Belka Android</h1>

<p align="center">
  <strong>Belka 的原生 Android 客户端——一套由您自己部署的开源 Discord 替代品。</strong><br>
  端到端加密聊天、带摄像头与屏幕共享的通话、语音消息——
  并可直接接入封闭的 Yggdrasil 网络，无需 VPN、无需再安装任何东西。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Kotlin-native%20%E2%80%94%20no%20WebView-7f54b3?style=flat-square" alt="Kotlin native">
  <img src="https://img.shields.io/badge/minSdk-26%20(Android%208)-3c873a?style=flat-square" alt="minSdk 26">
  <img src="https://img.shields.io/badge/Yggdrasil-built--in%20node%20%2B%20SOCKS5-718096?style=flat-square" alt="Yggdrasil">
  <img src="https://img.shields.io/badge/E2E-ECDH%20%2B%20AES--GCM-276749?style=flat-square" alt="E2E">
</p>

<p align="center"><a href="README.md">Русский</a> · <a href="README.en.md">English</a> · <strong>中文</strong> · <a href="README.hi.md">हिन्दी</a></p>

> **无法手动安装？** 直接让您的 AI 助手按照本 README 执行安装即可。
> 本文档写成了逐字逐步的说明：命令、预期结果和检查方法一应俱全——
> 助手应当能理解并把构建/安装完成到应用可用为止。

Belka 是一款与 Discord 相当的即时通讯与语音聊天软件，但完全属于您自己：
服务器运行在您的硬件（VPS 或家用路由器）上，Android 客户端是无 WebView 的
原生应用，开箱即用地支持普通互联网（Clearnet）和封闭的 Yggdrasil 网络。

## 功能
- **四语言界面**——俄语、英语、中文、印地语；语言随系统区域自动选择，也可在设置中手动切换。
- **服务器通话邀请**——从服务器语音频道邀请好友，对方收到接受/拒绝提示，接受后自动加入服务器和该语音通话。群组邀请现在明确显示「已发送加入群组的邀请！」。
- **三套界面主题**——棕色 Belka（默认）、绿色、蓝色；方形几何与 Belka 风格复选框。在设置中切换，立即生效。
- **更清爽的聊天**——回应与可跳转原消息的回复、表情头像小气泡、气泡内显示日期与时间（`18.12.26 10:12`）、同一用户的连续消息堆叠而不重复昵称。
- **实例保护**——每个 IP 最多两个账号（Clearnet 用 IPv4，Yggdrasil 用 IPv6），首位注册者无需代码即成为管理员，昵称每小时可改一次。「隐身」状态对其他人隐藏在线状态。
- **一键更新**——管理员在网页或 Android 设置里按「从 GitHub 安装更新」，服务器自行升级，无需在 VPS 上手写脚本。
- **网站安全**——Content-Security-Policy、带 HttpOnly/SameSite=Strict 的 cookie、Origin 校验，以及 HTTP 端口防开放重定向。
- **管理员限额与清理**——Belka 管理员可设置实例限额（消息长度、聊天消息数上限、频道、语音、群组）、开关每周自动清理，并可立即清空所有消息；Android 中同样可用。
- **WebRTC（实验性）**——管理员勾选一次即可为所有客户端启用 P2P 媒体；Android 与网页端直连，失败时自动回退 websocket 中继。
- **服务器自动更新**：VPS 与路由器每天检查 GitHub 并自动安装新版本；管理员会看到更新提醒，并可点击「立即检查 GitHub 更新」。

- **完整的原生 Kotlin 客户端，无 WebView**：聊天（E2E）、好友、
  带频道和角色的服务器、群组、带徽章的个人资料、2FA。
- **与浏览器双向通话**：语音、摄像头、带**声音**的屏幕共享、扬声器/听筒切换。
  通话由前台服务、WakeLock 和 WifiLock 守护——不会在后台被杀掉，
  在应用被强制关闭前也不会丢掉 Ygg 连接。
- **开箱即用的 Yggdrasil**：应用自己拉起节点（Go、yggstack）、找到对等节点，
  并经本地 SOCKS5 访问路由器服务器——审查和「白名单」都拦不住，无需 VPN。
- **连接后选择实例**：先连传输层（Ygg 节点或 Clearnet 探测），再用单独页面
  列出两个网络的全部服务器。会话与 E2E 密钥按实例分别保存——账号不会串。
- **语音消息**最长 30 秒（仅私聊，听完即删）。
- **文件**：仅上传到 GoFile 并显示进度，陌生人的卡片带警告。
  两个网络都可用。
- **应用内自更新**：客户端向自己的服务器核对版本，下载新 APK 并校验 SHA-256，
  再经系统安装器安装。
- **在 Ygg 网络中省流量**：VAD 静音门和跳过不变的画面/摄像头帧——通话不会
  把空转的信号往 mesh 信道里推。

## 2.59 新内容
- **Yggdrasil TLS 固定：** Android 不再信任任意证书，而是为默认 Ygg 地址校验证书内置的 Belka 路由器证书（与桌面端相同），其他主机使用系统 WebPKI 信任；保留 OkHttp 主机名校验。
- **节省流量：** 在原有静音 VAD 门限、静态帧跳过和 JPEG 限制基础上，视频增加连续字节预算（摄像头 280 KB/s，屏幕 240 KB/s），通话质量不受影响。
- **清理：** 移除未使用的通话/屏幕共享表情回应代码；检查下载的 APK 是同一应用包的更新版本（Android 安装程序还会校验签名）。
- **版本 2.59（代码 82）。**

- **用户搜索：** 可按昵称/姓名、表情头像（“панда”或“panda”找到 🐼）和注册编号 `#1`、`#2`… 搜索——服务器 2.59 返回匹配用户及其编号。
## 截图

<table>
  <tr>
    <td width="25%"><img src="docs/screenshots/android-instance-pick.png" alt="Belka 服务器选择"><br><sub>连接后的实例选择：Clearnet 与 Yggdrasil 同在一列</sub></td>
    <td width="25%"><img src="docs/screenshots/android-login.png" alt="Belka Android 登录"><br><sub>登录：每个服务器的账号彼此独立</sub></td>
    <td width="25%"><img src="docs/screenshots/android-chat.png" alt="Belka Android 聊天"><br><sub>加密聊天：回形针、语音消息、通话</sub></td>
    <td width="25%"><img src="docs/screenshots/android-call.png" alt="Belka Android 通话"><br><sub>拨出通话：运行在前台服务中，后台不掉线</sub></td>
  </tr>
  <tr>
    <td width="50%" colspan="2" align="center"><img src="docs/screenshots/android-settings.png" alt="Belka Android settings" width="38%"><br><sub>设置：强调色与界面语言</sub></td>
  </tr>
</table>

截图为模拟器上的真实应用：选择网络与实例、登录、聊天与通话。

## 工作原理

```
                    ┌── Clearnet ──HTTPS──► VPS Belka ──┐
应用（Kotlin）       │                                    ├── 同一套服务器代码，
        │           └── Yggdrasil ─SOCKS5─► 内置 Go 节点 ┘   不同实例
        ▼                    （yggstack，对等节点 tls://…?sni=vk.ru）
  OkHttp 客户端 ──► REST（历史、文件、语音）+ WebSocket（事件与通话）
```

### 两种传输，一个客户端

- **Clearnet**——经 HTTPS 访问公共服务器
  （[belka-clearnet](https://github.com/checklist2012/belka-clearnet)，VPS + Caddy）。
- **Yggdrasil**——应用拉起**内置 Go 节点**（yggdrasil-go + yggstack，
  用 gomobile 编成 `.aar`；胶水代码在 `android/yggsocks/proxy.go`）：
  节点从 `android/assets/ygg-peers.json` 找到对等节点（73 个带 `sni=vk.ru`
  伪装的 TLS 对等节点，俄罗斯优先；节点对等 DNS 用系统解析器并行解析），
  到路由器服务器的流量走**本地 SOCKS5**——无需 VPN 模式。

首次启动流程：选网络 → 连传输（Ygg 节点等待收敛，或 Clearnet 探测）→
**实例选择页**（两个网络的服务器同屏）→ 点某个服务器即在其上登录/注册。
我们故意不自动登录：各实例的数据库不同，新服务器从注册开始。

实例列表自动汇集并去重合并：

1. GitHub 上的 `instances.json`（`ServerConfig.INSTANCES_GITHUB_URL`）——
   **本仓库根目录的一个文件**：管理员用一行 `{"name": "...", "url": "..."}`
   加到 `clearnet` 或 `ygg` 数组里即可；
2. 已连接服务器的 `/instances.json`（每个服务器都随自己提供该列表，
   并每天与 GitHub 同步）以及主 Clearnet 服务器的；
3. 用户点「添加自己的服务器」加的地址。

### 事件与通话：WebSocket，媒体走中继或 WebRTC

与网页客户端一样，应用保持**一条 WebSocket**：聊天事件、在线状态、
通话信令。通话媒体默认以**二进制帧经服务器媒体中继**传输（麦克风为
24 kHz PCM 带分数重采样，摄像头与屏幕共享为 JPEG 帧；服务器分音视频通道、
VAD 门限剪静音、跳过不变的画面帧）。服务器若设为 `webrtc` 模式，应用改用
经典 WebRTC 连接。屏幕共享走 MediaProjection；画面旋转以显示器实际方向为准，
接收端保持最后一帧。

### 加密：与网页一致的 E2E

ECDH P-256 身份密钥、密码 → PBKDF2-SHA-256（600,000 次）→ 私钥的包裹密钥
（AES-GCM 256）、设备端加密消息。服务器只保存密文和被包裹的密钥。
密钥与会话绑定实例 URL（`SavedSession`/`Identity` 带实例后缀）；
默认服务器保留历史键名——升级不会让已登录用户掉线。

### 通话的后台可靠性

通话期间应用持有**前台服务**（按状态取 mediaPlayback/microphone/mediaProjection/
camera 类型）、Partial WakeLock 与 WifiLock。设置里有「排除电池优化」按钮——
没有它，激进的厂商系统（EMUI 等）可能杀掉后台通话。同一账号另一台设备接听后，
其余设备的来电画面与铃声会立即熄灭，反之亦然。

### 自更新

登录时（以及设置里的按钮）客户端询问自己的服务器：
`GET /updates/android` → `{versionCode, versionName, size, sha256}`。
有新版本——弹「有更新」对话框 → 下载 `/updates/android/belka.apk` 并校验
SHA-256 → 经系统安装器安装（`UpdateProvider`，content://）。已是最新时
设置里的按钮置灰，不打扰。

---

## 安装应用——逐步说明

先需要一台服务器（两种皆可）：公共 VPS——
[belka-clearnet](https://github.com/checklist2012/belka-clearnet)，或家用路由器
上的 Yggdrasil 服务器——
[belka-yggdrasil](https://github.com/checklist2012/belka-yggdrasil)。
没有服务器就无处连接（也可以手动添加自己的地址）。

### 方式 1：发行版里的现成 APK（最简单）

1. 打开最新发行版页面：
   <https://github.com/checklist2012/belka-android/releases/latest>
2. 下载资产 **`belka.apk`**。
3. 把文件传到手机（USB、消息收藏、局域网——任意方便的方式）。
4. 在手机上打开该文件。Android 会询问是否允许此来源（你打开文件用的
   文件管理器/浏览器）安装：允许「安装此来源」——具体文字因 Android 版本而异。
5. 点**「安装」**，然后「打开」。

同一 APK 也在每台活着的 Belka 服务器上：网站上点**「工坊」**按钮
（扳手加铅笔），或直接访问
`https://<您的服务器>/updates/android/belka.apk`。客户端之后会从那里自更新。

### 方式 2：用电脑上的 adb 安装

需要：USB 数据线或 Wi-Fi 调试（设置 → 开发者选项 →「USB 调试」），
电脑上装有 Android SDK platform-tools 提供的 `adb`
（下面的「源码构建」一步会装整个 SDK）。

```sh
adb install belka.apk           # Success——应用已安装
adb shell am start -n space.djparkour.belka/.NativeActivity
```

`install` 加 `-r` 可覆盖更新并保留数据：`adb install -r belka.apk`。

### 步骤：首次启动

1. 应用会让您选择网络：**Clearnet**（普通互联网）或
   **Yggdrasil**（架在互联网之上的网络——受审查/白名单时的选项）。
2. 传输连通后打开**服务器选择**：两个网络的实例列表。点选需要的服务器卡片。
   列表中没有自己的服务器——点列表底部的「添加自己的服务器」，输入
   `https://…` 地址。
3. 在所选服务器上是普通登录。若那里还没有账号，点**「注册」**创建
   （服务器的第一个账号可能需要管理员代码——注册时字段里会提示，
   代码由服务器安装脚本给出）。
4. 应用请求时允许通知（来电与消息需要）。后台通话请在应用设置里打开
   「允许后台运行」（排除电池优化）。
5. 之后换服务器：设置 → 连接。

## 从源码构建——逐步说明

### 第 1 步：工具

需要四样东西。每次安装后用命令确认：

```sh
java -version                  # 需要 JDK 17 或更新
go version                     # 不低于 android/yggsocks/go.mod 的版本
python3 --version              # 打包源码时用
adb version                    # 来自 Android SDK（第 2 步）
```

- **JDK 17+**：Debian/Ubuntu——`sudo apt install openjdk-17-jdk`；
  macOS——`brew install --cask zulu@17`；Windows——Adoptium Temurin 17。
- **Go**：从 <https://go.dev/dl/> 下载适配您系统的包，或用包管理器。
  项目期望的版本（go.mod 里的 `go 1.26…`）构建时由 `gomobile` 自行下载，
  但本地 Go 不能更旧。
- **Python 3**——通常已预装；Debian/Ubuntu：`sudo apt install python3`。

### 第 2 步：Android SDK 与所需包

装 Android Studio（最省事，SDK 自带）**或**只装命令行工具（下载见
<https://developer.android.com/tools/sdklint#command-line>）。
然后执行这一组命令（请改成您自己的 SDK 路径）：

```sh
export ANDROID_HOME=$HOME/Android/Sdk        # Windows: %LOCALAPPDATA%\Android\Sdk
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
yes | sdkmanager --licenses >/dev/null || true
sdkmanager "platforms;android-35" "build-tools;36.0.0" "ndk;27.2.12479018"
```

需要的包恰好是这三个：platform 35、build-tools 36.0.0、NDK 27.2.12479018。确认：

```sh
ls "$ANDROID_HOME/platforms" "$ANDROID_HOME/build-tools" "$ANDROID_HOME/ndk"
```

### 第 3 步：克隆仓库

```sh
git clone https://github.com/checklist2012/belka-android.git
cd belka-android
```

### 第 4 步：签名密钥（所有发行版共用，只做一次）

覆盖安装只能用**同一把**签名密钥。生成一次并妥善保管——丢了密钥意味着
所有用户都得卸载旧版手动重装：

```sh
keytool -genkeypair -keystore belka-signing.p12 -storetype PKCS12 \
  -alias belka -keyalg RSA -keysize 4096 -validity 10000
```

命令会要求设置密码——请想一个长密码并存进密码管理器。
同一密钥在 CI 里放进仓库机密（见下方「签名」）：
`BELKA_ANDROID_KEYSTORE_BASE64` 是文件的 base64
（`base64 -w0 belka-signing.p12`），`BELKA_ANDROID_KEY_PASSWORD` 是密钥密码。

### 第 5 步：构建 APK

```sh
export ANDROID_HOME=$HOME/Android/Sdk
export BELKA_ANDROID_KEYSTORE=$HOME/belka-signing.p12   # 您的 .p12 路径
export BELKA_ANDROID_KEY_PASSWORD='您的密钥密码'
sh android/build.sh $HOME/belka.apk
```

构建过程：脚本自己把 `gomobile` 和 Kotlin 编译器下载到
`~/.cache/belka-android` 缓存，把 Go 节点编成 `.aar`，编译 Kotlin，
打包资源（aapt2）、Dex（d8），用您的密钥签名，并在 APK 旁写
**`android-latest.json`**（`{versionCode, versionName, sha256}`）——
服务器仓库需要它给客户端做自更新。APK 里只放 `arm64-v8a` 与
`armeabi-v7a`——x86 模拟器需要 ARM 镜像或 ARM 转译。

验证结果：

```sh
ls -lh $HOME/belka.apk $HOME/android-latest.json
cat $HOME/android-latest.json
adb install -r $HOME/belka.apk && adb shell am start -n space.djparkour.belka/.NativeActivity
```

### 第 6 步：拉起自己的服务器并测试应用

用邻近仓库构建/安装一台服务器（链接在上文），打开应用：选择网络 → 您的实例
（若不在共通列表里，用「添加自己的服务器」加上）→ 注册 → 聊天。
把构建出的 `belka.apk` 与 `android-latest.json` 放进服务器更新位置（VPS 的
`updates/`、路由器的 `/mnt/flash/`）——客户端便开始自更新。

## 签名（更新的关键）

仓库机密（Settings → Secrets and variables → Actions），CI 构建需要：

- `BELKA_ANDROID_KEYSTORE_BASE64`——第 4 步 .p12 的 base64；
- `BELKA_ANDROID_KEY_PASSWORD`——密钥密码。

CI 里（`.github/workflows/build.yml`，打 `v*` 标签时）runner 自行安装
SDK/NDK，密钥取自以上机密。

## 版本与发布

版本号同时存在于两处（每次发布同步更新）：

- `android/version.properties`——`VERSION_CODE`（+1）、`VERSION_NAME`；
- `android/AndroidManifest.xml`——`android:versionCode`、`android:versionName`。

`build.sh` 读 `version.properties`、把版本传给 aapt2，签名后在 APK 旁写出
`android-latest.json`——服务器仓库连同 APK 一起取用该文件。

发布流程：版本号提升 → 提交 → 打标签 `v<versionName>` → workflow 构建
签名 APK 并作为 GitHub 发布资产发布。

## 服务器（全代码无硬编码）

默认地址只在一处：**`android/native/ServerConfig.kt`**
（`CLEAR_URL`、`YGG_URL`），且仅作兜底。选好网络之后（Clearnet/Yggdrasil）
应用显示**实例选择**（这是原生客户端功能：网页版直接打开实例 URL）。
流程：选网络 → 连传输（Ygg 节点起来等收敛，或 Clearnet 探测）→
**单独的实例选择页**（不会自动登录）→ 点实例即在该实例上登录/注册：
会话和密钥钉扎按实例 URL 分别存储，数据库互不相同。列表自动汇集、去重合并：

1. GitHub 的 `instances.json`（`ServerConfig.INSTANCES_GITHUB_URL`）——
   **本仓库根目录的一个文件**：管理员用一行 `{"name": "...", "url": "..."}`
   加到 `clearnet` 或 `ygg` 数组，客户端自行获取；
2. 已连接服务器的 `/instances.json`（每个服务器都随自己提供列表，
   并每天与 GitHub 同步——见服务器仓库）以及主 Clearnet 服务器的；
3. 用户用「添加自己的服务器」按钮添加的地址。

自建分支：改 `ServerConfig.kt` 与 `INSTANCES_GITHUB_URL` 的 URL 为您的仓库即可——
别处没有硬编码地址。文件卡片的文件托管商列表集中在一处：
`android/native/FileShare.kt`（仅 GoFile；按用户网络测可用性选取，
显示上传进度）。

客户端如何从服务器核对更新（已实现）：对当前网络 `GET /updates/android` →
比较 versionCode →「有更新」对话框（为最新时静默，设置里的按钮置灰）→ 下载
`/updates/android/belka.apk` 并校验 SHA-256 → 经系统安装器安装
（`UpdateProvider`，content://）。

## 构建/运行时要求

- minSdk 26（Android 8）、targetSdk 35。
- Yggdrasil 对等节点：`android/assets/ygg-peers.json`——73 个带 `sni=vk.ru`
  的 TCP/TLS 对等节点，俄罗斯优先；节点启动时并行解析 DNS。
- Go 部分（`android/yggsocks/proxy.go`，在其之上的约 200 行胶水代码
  yggdrasil-go 与 yggstack）由 gomobile 编成 `.aar`；
  APK 里只放 `arm64-v8a` 与 `armeabi-v7a`（x86_64 被裁掉）。

## 如何添加自己的实例（加入服务器选择列表）

一共有三个地方添加服务器，影响范围从大到小：

1. **GitHub 上按类型分的列表（所有客户端可见）。** 每类服务器在自己仓库的根目录有文件：
   Clearnet 实例——`belka-clearnet/instances.json`（`clearnet` 数组）；Ygg 实例——
   `belka-yggdrasil/instances.json`（`ygg` 数组）。打开对应文件点编辑，加一行：
   `{"name": "Clearnet instance", "url": "https://chat.example.org"}` 或
   `{"name": "Yggdrasil instance", "url": "https://[200:xxxx::1]:8443"}`。
   名称是用户看到的标签；url 无尾随斜杠；IPv6 写在方括号里。提交后自动同步：
   本类服务器启动时和每天拉取并经 `/instances.json` 提供，Android 打开选择页时拉取这两个文件及本仓库文件。
2. **服务器自身的文件。** 数据目录里有 `instances.json`
   （VPS：`/var/lib/belka-clearnet/instances.json`；路由器：`/etc/belka/data/instances.json`）——
   服务器首次启动时自己创建，格式说明写在文件里。你加的地址会与 GitHub 列表合并后
   提供给客户端，无需重启（文件变更会自动使缓存失效）。
3. **只有我的手机。** 服务器选择页的「添加自己的服务器」按钮——地址只存本机，不外传。

不同实例的账户互不相通：在新服务器上需要单独注册。

格式很宽松：可以直接把链接用逗号分隔写成一行字符串，应用会自动补上名称。

**Android 的 WebRTC：**客户端内置了真正的 WebRTC 引擎（`org.webrtc`，实验性）。管理员开启后，Android 与电脑通过服务器 `voice_signal` 交换 SDP/ICE 并直连，电脑声音以原生音频轨到达 Android。若 WebRTC 不可用或连接失败，通话自动退回 websocket 中继，声音不会消失。

## 仓库地图（供 AI 助手）

- `android/native/NativeActivity.kt`——单个文件的全部界面：页面、
  通话（画面格）、聊天、语音消息、设置、更新。
- `android/native/Connection.kt`——网络：Clearnet 的 OkHttp 或
  SOCKS5/Ygg 节点，`Network`（CLEAR/YGG）从 `ServerConfig.kt` 读地址。
- `android/native/ServerConfig.kt`——服务器地址（唯一存放处）。
- `android/native/Calls.kt`——WS 通话信令 + 媒体套接字。
- `android/native/VoiceAudio.kt`——麦克风/扬声器、PCM 24 kHz、VAD 门限。
- `android/native/VideoSenders.kt`——摄像头（Camera2、YUV→JPEG）与屏幕共享
  （MediaProjection，按显示器实际方向在设备旋转时重建显示面，跳过静态帧）。
- `android/native/CallService.kt`——通话前台服务
  （mediaPlayback/microphone/mediaProjection/camera 类型、WakeLock、WifiLock）。
- `android/native/Identity.kt`、`SavedSession.kt`——E2E 加密与会话。
- `android/native/UpdateProvider.kt`——已下载 APK 的 content 提供者。
- `android/native/FileShare.kt`——文件卡片：仅 GoFile，
  按可用性探测选取，显示上传进度；两种网络都可附加文件。
- `android/yggsocks/proxy.go`——Go：Yggdrasil 节点 + 自研 SOCKS5（atyp=1）。
- `android/res/drawable/ic_squirrel.xml`——标志，与网页 SVG 逐字一致。
- `android/build.sh`——完整 APK 构建（gomobile → aapt2 → kotlinc → d8 → 签名）。

## 问题与诊断

- Ygg 连不上：手机上 `Downloads/belka-ygg.log` 为节点日志
  （从不删除，超过 4 MB 时轮转），其中有 `probe ok=...` 行。
- 通话在后台消失：设置 → 连接 →「允许后台运行」（排除电池优化）；
  通话服务持有 WakeLock。
- 不提示更新：核对服务器 `android-latest.json` 的 versionCode
  （`<服务器>/updates/android`）与自已版本——设置 → 更新里的
  「检查更新」参数有帮助。

## 支持 Belka 开发者

如果 Belka 对你有帮助，可以直接支持项目的创建者和开发者（这不是实例赞助者徽章——那个由你的服务器所有者设置）：

- BTC：`bc1qtt67fvj2r8g9u60dxnlvp9q7h4r4cctl0ar7vp`
- ETH：`0x09a404df79d3521e6a317d8a455416e442b0a8a9`
- USDT（TRC-20）：`TBz6d1yGetZfkA9a4C1KphKYtTTjnTS5Zx`

## 许可证

MIT——见仓库根目录的 `LICENSE` 文件。
第三方组件许可证：`android/THIRD-PARTY-NOTICES.md`、`android/licenses/`。


---

### 传输现状（修正旧文档）

Belka 有**两种可用的通话传输**，而不是「WebSocket 加一个实验开关」：

1. **WebSocket 中继**——主路径。`/ws` 负责消息事件与信令；媒体走独立的 `/voice-media/{id}` WebSocket，二进制帧为 8 字节目标 id + 1 字节类型 + 12 字节 IV + AES-GCM。服务端拆分音频（0/3）与视频（1/2），VAD 剪静音，丢弃过期帧，不缓存。Yggdrasil 下无需端口映射即可工作。
2. **WebRTC**——第二路径，管理员通过 `media_transport = webrtc`（env `BELKA_MEDIA_TRANSPORT`）开启。SDP/ICE 放在 `voice_signal.signal.rtc` 中。`/rtc-config` 下发 ICE 服务器。Android 上 WebRTC 只接收（`caps{send:false,recv:true}`），麦克风始终走中继以免双重声音。WebRTC 失败时留在中继。

两种模式的信令都是 `/ws`；媒体**不在同一个 WebSocket 上**。
