<p align="center">
  <img src="docs/logo.png" width="140" alt="Belka">
</p>

<h1 align="center">Belka Android</h1>

<p align="center">
  <strong>Belka का नेटिव Android क्लाइंट — एक ओपन-सोर्स Discord विकल्प, जिसे आप स्वयं चलाते हैं।</strong><br>
  एंड-टू-एंड एन्क्रिप्टेड चैट, कैमरा और स्क्रीन शेयर के साथ कॉल, वॉइस संदेश —
  और बिना VPN, बिना कुछ और इंस्टॉल किए बंद Yggdrasil नेटवर्क तक पहुँच।
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Kotlin-native%20%E2%80%94%20no%20WebView-7f54b3?style=flat-square" alt="Kotlin native">
  <img src="https://img.shields.io/badge/minSdk-26%20(Android%208)-3c873a?style=flat-square" alt="minSdk 26">
  <img src="https://img.shields.io/badge/Yggdrasil-built--in%20node%20%2B%20SOCKS5-718096?style=flat-square" alt="Yggdrasil">
  <img src="https://img.shields.io/badge/E2E-ECDH%20%2B%20AES--GCM-276749?style=flat-square" alt="E2E">
</p>

<p align="center"><a href="README.md">Русский</a> · <a href="README.en.md">English</a> · <a href="README.zh.md">中文</a> · <strong>हिन्दी</strong></p>

> **मैन्युअल रूप से इंस्टॉल नहीं कर पा रहे हैं?** बस अपने AI एजेंट से कहें कि वह इस README के अनुसार
> इंस्टॉलेशन करे। यह दस्तावेज़ शाब्दिक, चरण-दर-चरण निर्देश के रूप में लिखा गया है:
> कमांड, अपेक्षित परिणाम और जाँच — एजेंट को इसे समझकर बिल्ड/इंस्टॉलेशन को चालू ऐप तक पहुँचाना चाहिए।

Belka Discord के स्तर का मैसेंजर और वॉइस चैट है, लेकिन पूरी तरह आपका:
सर्वर आपके हार्डवेयर (VPS या घरेलू राउटर) पर चलता है, और Android क्लाइंट बिना WebView
का नेटिव ऐप है जो साधारण इंटरनेट (Clearnet) और बंद Yggdrasil नेटवर्क दोनों
बॉक्स से बाहर संभालता है।

## सुविधाएँ
- **चार भाषाओं में UI** — रूसी, अंग्रेज़ी, चीनी और हिन्दी; भाषा सिस्टम लोकैल से ली जाती है या सेटिंग्स में चुनी जा सकती है।
- **प्रशासक सीमाएँ और सफ़ाई** — Belka प्रशासक इंस्टेंस सीमाएँ (संदेश लंबाई, चैट प्रति संदेश सीमा, चैनल, वॉइस, समूह) सेट करता है, साप्ताहिक स्वतः-सफ़ाई चालू/बंद करता है और अभी सभी संदेश मिटा सकता है; Android में भी।
- **WebRTC (प्रयोगात्मक)** — प्रशासक एक चेकबॉक्स से P2P मीडिया चालू करता है; Android और वेब सीधे जुड़ते हैं, विफलता पर websocket रिले फ़ॉलबैक है।
- **सर्वर स्वतः-अपडेट**: VPS और राउटर रोज़ GitHub देखकर नया रिलीज़ स्वयं लगाते हैं; प्रशासक को अपडेट की सूचना मिलती है और वह «GitHub अपडेट अभी जाँचें» दबा सकता है।

- **पूरा नेटिव Kotlin क्लाइंट, WebView नहीं**: पत्राचार (E2E), दोस्त,
  चैनल और रोल वाले सर्वर, समूह, बैज के साथ प्रोफ़ाइल, 2FA।
- **ब्राउज़र के साथ दोनों दिशाओं में कॉल**: वॉइस, कैमरा, **ध्वनि के साथ** स्क्रीन शेयर,
  लाउडस्पीकर/इयरपीस स्विच। कॉल फ़ोरग्राउंड सेवा, WakeLock और WifiLock रखती है —
  ऐप ज़बरदस्ती बंद होने तक पृष्ठभूमि में नहीं मरेगी और Ygg कनेक्शन नहीं खोएगी।
- **बॉक्स से बाहर Yggdrasil**: ऐप अपना नोड उठाता है (Go, yggstack), पीयर्स खोजता है
  और स्थानीय SOCKS5 के ज़रिए राउटर सर्वर से बात करता है —
  सेंसरशिप और श्वेत सूचियाँ मायने नहीं रखतीं, VPN नहीं चाहिए।
- **जुड़ने के बाद इंस्टेंस चयन**: पहले ट्रांसपोर्ट (Ygg नोड या Clearnet प्रोब),
  फिर दोनों नेटवर्कों के सभी सर्वरों वाली अलग स्क्रीन। सत्र और E2E कुंजियाँ
  प्रति इंस्टेंस अलग संग्रहीत हैं — खाते कभी नहीं मिलते।
- **वॉइस संदेश** निजी चैट में 30 सेकंड तक (सुनने के बाद मिटा दिए जाते हैं)।
- **फ़ाइलें**: GoFile पर अपलोड (फ़ॉलबैक Filebin) प्रगति के साथ, अपरिचितों के कार्ड
  चेतावनी के साथ। दोनों नेटवर्कों में काम करता है।
- **ऐप से स्वयं-अपडेट**: क्लाइंट अपने सर्वर से जाँचता है, SHA-256 जाँच के साथ नया APK
  डाउनलोड करता है और सिस्टम इंस्टॉलर से लगाता है।
- **Ygg नेटवर्क में किफ़ायती**: VAD ख़ामोशी गेट और अपरिवर्तित स्क्रीन/कैमरा फ़्रेम छोड़ना —
  कॉल मेश चैनल पर खाली हवा नहीं धकेलती।

## स्क्रीनशॉट

<table>
  <tr>
    <td width="25%"><img src="docs/screenshots/android-instance-pick.png" alt="Belka सर्वर चयन"><br><sub>जुड़ने के बाद इंस्टेंस चयन: एक ही सूची में Clearnet और Yggdrasil</sub></td>
    <td width="25%"><img src="docs/screenshots/android-login.png" alt="Belka Android लॉगिन"><br><sub>लॉगिन: खाते प्रति-सर्वर हैं</sub></td>
    <td width="25%"><img src="docs/screenshots/android-chat.png" alt="Belka Android चैट"><br><sub>एन्क्रिप्टेड चैट: अटैच, वॉइस संदेश, कॉल</sub></td>
    <td width="25%"><img src="docs/screenshots/android-call.png" alt="Belka Android कॉल"><br><sub>आउटगोइंग कॉल: फ़ोरग्राउंड सेवा में रहती है, पृष्ठभूमि में नहीं मरती</sub></td>
  </tr>
  <tr>
    <td width="50%" colspan="2" align="center"><img src="docs/screenshots/android-settings.png" alt="Belka Android settings" width="38%"><br><sub>सेटिंग्स: एक्सेंट रंग और इंटरफ़ेस भाषा</sub></td>
  </tr>
</table>

एमुलेटर पर असली ऐप के स्क्रीनशॉट: नेटवर्क और इंस्टेंस चयन, लॉगिन, पत्राचार और कॉल।

## यह कैसे काम करता है

```
                    ┌── Clearnet ──HTTPS──► VPS Belka ──┐
ऐप (Kotlin)         │                                    ├── एक सर्वर कोडबेस,
        │           └── Yggdrasil ─SOCKS5─► बिल्ट-इन Go नोड ┘   अलग इंस्टेंस
        ▼                    (yggstack, पीयर्स tls://…?sni=vk.ru)
  OkHttp क्लाइंट ──► REST (इतिहास, फ़ाइलें, वॉइस) + WebSocket (घटनाएँ और कॉल)
```

### दो ट्रांसपोर्ट, एक क्लाइंट

- **Clearnet** — सार्वजनिक सर्वर को साधारण HTTPS
  ([belka-clearnet](https://github.com/checklist2012/belka-clearnet), VPS + Caddy)।
- **Yggdrasil** — ऐप **बिल्ट-इन Go नोड** उठाता है (yggdrasil-go + yggstack,
  gomobile से `.aar` में बिल्ड; ग्लू `android/yggsocks/proxy.go` है):
  नोड `android/assets/ygg-peers.json` से पीयर्स खोजता है (73 TLS पीयर
  `sni=vk.ru` छद्मावरण के साथ, रूसी पहले; पीयर DNS सिस्टम रिज़ॉल्वर से
  समानांतर रिज़ॉल्व होता है), और राउटर सर्वर तक ट्रैफ़िक **स्थानीय SOCKS5**
  के ज़रिए जाता है — बिना VPN मोड के।

पहले रन का प्रवाह: नेटवर्क चुनें → ट्रांसपोर्ट जोड़ें (नोड कन्वर्जेंस की प्रतीक्षा करता है,
Clearnet — प्रोब) → **इंस्टेंस चयन पेज** (दोनों नेटवर्कों के सर्वर) → सर्वर कार्ड टैप करने पर
ठीक उसी पर लॉगिन/रजिस्ट्रेशन खुलता है। हम जानबूझकर स्वतः लॉगिन नहीं करते:
इंस्टेंसों के डेटाबेस अलग हैं, नए सर्वर पर शुरुआत रजिस्ट्रेशन से होती है।

इंस्टेंस सूची स्वयं बनती है और बिना डुप्लीकेट मिलती है:

1. GitHub से `instances.json` (`ServerConfig.INSTANCES_GITHUB_URL`) —
   **इस रिपॉज़िटरी की रूट में एक फ़ाइल**: प्रशासक एक पंक्ति
   `{"name": "...", "url": "..."}` `clearnet` या `ygg` सरणी में जोड़ते हैं,
   क्लाइंट स्वयं उठा लेते हैं;
2. जुड़े सर्वर का `/instances.json` (हर सर्वर सूची अपने साथ देता है और रोज़
   GitHub से सिंक करता है) और मुख्य Clearnet सर्वर का;
3. "अपना सर्वर जोड़ें" बटन से उपयोगकर्ता के जोड़े अपने पते।

### घटनाएँ और कॉल: WebSocket, मीडिया — रिले या WebRTC

वेब क्लाइंट की तरह ऐप **एक WebSocket** रखता है: चैट घटनाएँ, presence और
कॉल सिग्नलिंग। कॉल मीडिया डिफ़ॉल्ट रूप से **सर्वर मीडिया रिले के ज़रिए बाइनरी
फ़्रेमों** में जाता है (माइक्रोफ़ोन PCM 24 kHz फ़्रैक्शनल रीसैंपलर के साथ, कैमरा और
स्क्रीन-शेयर JPEG फ़्रेम; सर्वर ऑडियो/वीडियो लेन अलग करता है, VAD गेट से ख़ामोशी
काटता है और अपरिवर्तित स्क्रीन फ़्रेम छोड़ता है)। सर्वर `webrtc` मोड में हो तो ऐप
क्लासिक WebRTC कनेक्शन उपयोग करता है। स्क्रीन शेयर MediaProjection से है;
डेमो रोटेशन वास्तविक डिस्प्ले रोटेशन से तय होता है, और अंतिम फ़्रेम रिसीवर की
स्क्रीन पर रखा रहता है।

### एन्क्रिप्शन: वेब जैसा E2E

ECDH P-256 पहचान कुंजियाँ, पासवर्ड → PBKDF2-SHA-256 (600,000) → निजी कुंजी की
रैपिंग कुंजी (AES-GCM 256), संदेश डिवाइस पर एन्क्रिप्ट। सर्वर केवल साइफ़रटेक्स्ट
और लिपटी कुंजी रखता है। कुंजियाँ और सत्र इंस्टेंस URL से बँधे हैं
(`SavedSession`/`Identity` इंस्टेंस सफ़िक्स के साथ); डिफ़ॉल्ट सर्वर पुराने कुंजी नाम
रखता है — मौजूदा लॉगिन अपडेट के बाद नहीं उड़ते।

### कॉल की पृष्ठभूमि स्थिरता

जब तक कॉल चलती है, ऐप **फ़ोरग्राउंड सेवा** (स्थिति अनुसार
mediaPlayback/microphone/mediaProjection/camera प्रकार), Partial WakeLock और
WifiLock रखता है। सेटिंग्स में बैटरी ऑप्टिमाइज़ेशन छूट का बटन है — उसके बिना
आक्रामक स्किन (EMUI आदि) पृष्ठभूमि कॉल मार सकती हैं। उसी खाते के दूसरे डिवाइस पर
स्वीकार की गई कॉल शेष डिवाइसों की इनकमिंग स्क्रीन और रिंगटोन तुरंत बंद कर देती है
— और उल्टा भी।

### स्व-अपडेट

लॉगिन पर (और सेटिंग्स के बटन से) क्लाइंट अपने सर्वर से पूछता है:
`GET /updates/android` → `{versionCode, versionName, size, sha256}`।
नया संस्करण — "अपडेट उपलब्ध है" संवाद → SHA-256 जाँच के साथ
`/updates/android/belka.apk` डाउनलोड → सिस्टम इंस्टॉलर से स्थापना
(`UpdateProvider`, content://)। अद्यतन हो तो सेटिंग्स बटन ग्रे है और कुछ पेश नहीं होता।

---

## ऐप स्थापना — चरण-दर-चरण

पहले एक सर्वर चाहिए (कोई भी प्रकार): सार्वजनिक VPS —
[belka-clearnet](https://github.com/checklist2012/belka-clearnet), या Yggdrasil में
घरेलू राउटर — [belka-yggdrasil](https://github.com/checklist2012/belka-yggdrasil)।
सर्वर के बिना जुड़ने को कुछ नहीं है (अपना पता मैन्युअल रूप से जोड़ा जा सकता है)।

### विधि 1. रिलीज़ का तैयार APK (सबसे आसान)

1. नवीनतम रिलीज़ पेज खोलें:
   <https://github.com/checklist2012/belka-android/releases/latest>
2. **`belka.apk`** एसेट डाउनलोड करें।
3. फ़ाइल फ़ोन पर ले जाएँ (USB, "सहेजे संदेश", स्थानीय नेटवर्क — जो सुविधाजनक हो)।
4. फ़ोन पर फ़ाइल खोलें। Android इस स्रोत से इंस्टॉल की अनुमति माँगेगा (जिस
   फ़ाइल मैनेजर/ब्राउज़र से खोला): "इस स्रोत से इंस्टॉल करें" अनुमति दें —
   सटीक शब्दावली Android संस्करण पर निर्भर है।
5. **"इंस्टॉल करें"** दबाएँ, फिर "खोलें"।

वही APK हर जीवंत Belka सर्वर पर है: वेबसाइट पर — **"वर्कशॉप"** बटन
(हथौड़ा-पेंसिल), या सीधा पता `https://<आपका-सर्वर>/updates/android/belka.apk`।
क्लाइंट फिर वहीं से स्वयं अपडेट होता है।

### विधि 2. कंप्यूटर से adb द्वारा

चाहिए: USB केबल या Wi-Fi डिबगिंग (सेटिंग्स → डेवलपर विकल्प →
"USB डिबगिंग"), और कंप्यूटर पर Android SDK platform-tools का `adb`
(नीचे "स्रोतों से बिल्ड" चरण पूरा SDK लगाता है)।

```sh
adb install belka.apk           # Success — ऐप इंस्टॉल
adb shell am start -n space.djparkour.belka/.NativeActivity
```

`install` पर `-r` डेटा बचाकर जगह-जगह अपडेट करता है: `adb install -r belka.apk`।

### चरण। पहला रन

1. ऐप नेटवर्क चुनने को देगा: **Clearnet** (साधारण इंटरनेट) या
   **Yggdrasil** (इंटरनेट के ऊपर नेटवर्क — सेंसरशिप और श्वेत सूचियों के तहत विकल्प)।
2. ट्रांसपोर्ट जुड़ने के बाद **सर्वर चयन** खुलेगा: दोनों नेटवर्कों की इंस्टेंस सूची।
   ज़रूरी सर्वर कार्ड टैप करें। सूची में आपका सर्वर न हो —
   नीचे "अपना सर्वर जोड़ें", उसका `https://…` पता डालें।
3. चुने सर्वर पर साधारण लॉगिन। वहाँ खाता न हो तो **"रजिस्ट्रेशन"** बटन बनाता है
   (सर्वर का बिल्कुल पहला खाता प्रशासक कोड माँग सकता है — रजिस्ट्रेशन पर फ़ील्ड
   दिखती है; कोड सर्वर इंस्टॉलर देता है)।
4. ऐप माँगे तो सूचनाएँ अनुमति दें (इनकमिंग कॉल और संदेशों के लिए)।
   पृष्ठभूमि कॉलों के लिए ऐप सेटिंग्स में "पृष्ठभूमि कार्य अनुमति दें"
   (बैटरी ऑप्टिमाइज़ेशन छूट) चालू करें।
5. बाद में सर्वर बदलना: सेटिंग्स → कनेक्शन।

## स्रोतों से बिल्ड — चरण-दर-चरण

### चरण 1. उपकरण

चार चीज़ें चाहिए। प्रत्येक स्थापना के बाद कमांडों से जाँचें:

```sh
java -version                  # JDK 17 या नया
go version                     # android/yggsocks/go.mod से पुराना नहीं
python3 --version              # स्रोत पैकेजिंग के लिए
adb version                    # Android SDK से (चरण 2)
```

- **JDK 17+**: Debian/Ubuntu — `sudo apt install openjdk-17-jdk`;
  macOS — `brew install --cask zulu@17`; Windows — Adoptium Temurin 17।
- **Go**: <https://go.dev/dl/> से (आपके OS का पैकेज) या पैकेज मैनेजर से।
  परियोजना जिस संस्करण की अपेक्षा करती है (`go 1.26…` go.mod में), उसे बिल्ड के
  दौरान `gomobile` स्वयं डाउनलोड करता है, पर स्थानीय Go उससे पुराना न हो।
- **Python 3** — आमतौर पर पहले से होता है; Debian/Ubuntu: `sudo apt install python3`।

### चरण 2. Android SDK और ज़रूरी पैकेज

Android Studio लगाएँ (सबसे आसान, SDK साथ आता है) **या** केवल कमांड-लाइन टूल्स
<https://developer.android.com/tools/sdklint#command-line> से। फिर एक शृंखला में
कमांड (अपना SDK पथ डालें):

```sh
export ANDROID_HOME=$HOME/Android/Sdk        # Windows: %LOCALAPPDATA%\Android\Sdk
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
yes | sdkmanager --licenses >/dev/null || true
sdkmanager "platforms;android-35" "build-tools;36.0.0" "ndk;27.2.12479018"
```

ठीक यही पैकेज चाहिए: platform 35, build-tools 36.0.0, NDK 27.2.12479018। जाँचें:

```sh
ls "$ANDROID_HOME/platforms" "$ANDROID_HOME/build-tools" "$ANDROID_HOME/ndk"
```

### चरण 3. रिपॉज़िटरी क्लोन करें

```sh
git clone https://github.com/checklist2012/belka-android.git
cd belka-android
```

### चरण 4. हस्ताक्षर कुंजी (सभी रिलीज़ों के लिए एक बार)

जगह-जगह अपडेट केवल **उसी** हस्ताक्षर कुंजी से काम करता है। कुंजी एक बार बनाएँ और
आँखों की पुतली की तरह रखें — खोई कुंजी का मतलब हर उपयोगकर्ता के लिए पुराना
संस्करण हटाकर मैन्युअल रीइंस्टॉल:

```sh
keytool -genkeypair -keystore belka-signing.p12 -storetype PKCS12 \
  -alias belka -keyalg RSA -keysize 4096 -validity 10000
```

कमांड पासवर्ड माँगेगा — लंबा पासवर्ड बनाएँ और पासवर्ड मैनेजर में रखें।
CI के लिए वही कुंजी रिपॉज़िटरी सीक्रेट्स में जाती है (नीचे "हस्ताक्षर" देखें):
`BELKA_ANDROID_KEYSTORE_BASE64` — फ़ाइल का base64
(`base64 -w0 belka-signing.p12`), `BELKA_ANDROID_KEY_PASSWORD` — कुंजी पासवर्ड।

### चरण 5. APK बनाएँ

```sh
export ANDROID_HOME=$HOME/Android/Sdk
export BELKA_ANDROID_KEYSTORE=$HOME/belka-signing.p12   # आपकी .p12 का पथ
export BELKA_ANDROID_KEY_PASSWORD='आपका-कुंजी-पासवर्ड'
sh android/build.sh $HOME/belka.apk
```

क्या होता है: स्क्रिप्ट स्वयं `gomobile` और Kotlin कंपाइलर को
`~/.cache/belka-android` कैश में डाउनलोड करता है, Go नोड को `.aar` में बनाता है,
Kotlin संकलित करता है, संसाधन (aapt2), Dex (d8) पैक करता है, APK को आपकी
कुंजी से हस्ताक्षर करता है और APK के पास **`android-latest.json`** लिखता है
(`{versionCode, versionName, sha256}`) — सर्वर रिपॉज़िटरीज़ क्लाइंट स्व-अपडेट के
लिए इसे लेती हैं। APK में केवल `arm64-v8a` और `armeabi-v7a` जाते हैं —
x86 एमुलेटर पर ARM इमेज या ARM एमुलेशन चाहिए।

परिणाम जाँचें:

```sh
ls -lh $HOME/belka.apk $HOME/android-latest.json
cat $HOME/android-latest.json
adb install -r $HOME/belka.apk && adb shell am start -n space.djparkour.belka/.NativeActivity
```

### चरण 6. अपना सर्वर उठाएँ और ऐप जाँचें

पड़ोसी रिपॉज़िटरीज़ से सर्वर बनाएँ/लगाएँ (ऊपर लिंक), ऐप खोलें: नेटवर्क चयन →
आपका इंस्टेंस (साझा सूची में न हो तो "अपना सर्वर जोड़ें" से) → रजिस्ट्रेशन →
पत्राचार। बने `belka.apk` और `android-latest.json` को सर्वर के अपडेट में रखें
(VPS पर `updates/`, राउटर पर `/mnt/flash/`) — क्लाइंट स्वयं अपडेट होने लगेंगे।

## हस्ताक्षर (अपडेटों के लिए महत्वपूर्ण)

रिपॉज़िटरी सीक्रेट्स (Settings → Secrets and variables → Actions), CI बिल्ड के लिए ज़रूरी:

- `BELKA_ANDROID_KEYSTORE_BASE64` — चरण 4 की .p12 का base64;
- `BELKA_ANDROID_KEY_PASSWORD` — कुंजी पासवर्ड।

CI में (.github/workflows/build.yml, `v*` टैग पर) रनर SDK/NDK स्वयं लगाता है;
कुंजी इन सीक्रेट्स से आती है।

## संस्करण और रिलीज़

संस्करण दो जगह सिंक में रहता है (हर रिलीज़ पर दोनों बढ़ाएँ):

- `android/version.properties` — `VERSION_CODE` (+1), `VERSION_NAME`;
- `android/AndroidManifest.xml` — `android:versionCode`, `android:versionName`।

`build.sh` `version.properties` पढ़ता है, संस्करण aapt2 को देता है और हस्ताक्षर के
बाद APK के पास `android-latest.json` लिखता है — सर्वर रिपॉज़िटरीज़ यह फ़ाइल APK के
साथ उठाती हैं।

रिलीज़ चक्र: संस्करण बंप → कमिट → टैग `v<versionName>` → workflow हस्ताक्षरित APK
बनाकर GitHub रिलीज़ एसेट के रूप में प्रकाशित करता है।

## सर्वर (पूरे कोड में हार्डकोड नहीं)

डिफ़ॉल्ट पते एक फ़ाइल में हैं, **`android/native/ServerConfig.kt`**
(`CLEAR_URL`, `YGG_URL`), पर वे केवल फ़ॉलबैक हैं। नेटवर्क (Clearnet/Yggdrasil)
चुनने के बाद ऐप **इंस्टेंस चयन** दिखाता है (यह नेटिव क्लाइंट का फ़ीचर है:
वेब संस्करण में आप अपने इंस्टेंस URL को ब्राउज़र में खोलते हैं)। प्रवाह:
नेटवर्क चयन → ट्रांसपोर्ट कनेक्शन (Ygg नोड उठता है और कन्वर्जेंस की प्रतीक्षा करता है
या Clearnet प्रोब) → **अलग इंस्टेंस चयन पेज** (स्वतः लॉगिन नहीं) → इंस्टेंस टैप करने पर
ठीक उसी पर लॉगिन/रजिस्ट्रेशन खुलता है: सत्र और कुंजी पिन प्रति इंस्टेंस URL अलग
संग्रहीत हैं, डेटाबेस अलग हैं। सूची स्वतः बनती है और बिना डुप्लीकेट मिलती है:

1. GitHub से `instances.json` (`ServerConfig.INSTANCES_GITHUB_URL`) —
   **belka-android रिपॉज़िटरी की रूट में एक फ़ाइल**: प्रशासक एक पंक्ति
   `{"name": "...", "url": "..."}` `clearnet` या `ygg` सरणी में जोड़ते हैं,
   क्लाइंट स्वयं उठा लेते हैं;
2. जुड़े सर्वर का `/instances.json` (हर सर्वर सूची अपने साथ देता है और रोज़
   GitHub से सिंक करता है — सर्वर रिपॉज़िटरीज़ देखें) और मुख्य Clearnet सर्वर का;
3. "अपना सर्वर जोड़ें" बटन से उपयोगकर्ता के जोड़े अपने पते।

आपका फ़ोर्क: `ServerConfig.kt` और `INSTANCES_GITHUB_URL` में URL अपने रिपॉज़िटरी
पर बदलें — पते और कहीं हार्डकोड नहीं हैं। फ़ाइल कार्डों के फ़ाइल-होस्टों की सूची
एक जगह है: `android/native/FileShare.kt` (प्राथमिक GoFile, फ़ॉलबैक Filebin;
उपयोगकर्ता नेटवर्क पर पहुँच-जाँच द्वारा चयन, अपलोड प्रगति)।

क्लाइंट सर्वर से अपडेट कैसे जाँचता है (कार्यान्वित):
`GET /updates/android` वर्तमान नेटवर्क पर → versionCode तुलना →
"अपडेट उपलब्ध है" संवाद (अद्यतन हो तो मौन, सेटिंग्स बटन ग्रे) →
SHA-256 जाँच के साथ `/updates/android/belka.apk` डाउनलोड → सिस्टम इंस्टॉलर से
स्थापना (`UpdateProvider`, content://)।

## बिल्ड/रनटाइम आवश्यकताएँ

- minSdk 26 (Android 8), targetSdk 35।
- Yggdrasil पीयर्स: `android/assets/ygg-peers.json` — `sni=vk.ru` के साथ 73 TCP/TLS पीयर,
  रूसी पहले; नोड स्टार्ट पर DNS समानांतर रिज़ॉल्व होता है।
- Go भाग (`android/yggsocks/proxy.go`, yggdrasil-go और yggstack पर ~200 पंक्तियों का ग्लू)
  gomobile से `.aar` में बिल्ड होता है; APK में केवल `arm64-v8a` और `armeabi-v7a`
  जाते हैं (x86_64 काटा गया है)।

## अपना इंस्टेंस कैसे जोड़ें (चयन सूची में सर्वर)

नए सर्वर के लिए तीन जगह हैं, सबसे व्यापक से सबसे संकुचित क्रम में:

1. **GitHub पर प्रकार-अनुसार सूचियाँ (हर क्लाइंट देखता है)।** हर प्रकार की अपनी फ़ाइल अपने
   रिपॉज़िटरी की रूट में है: Clearnet इंस्टेंस — `belka-clearnet/instances.json` (`clearnet` सरणी),
   Ygg इंस्टेंस — `belka-yggdrasil/instances.json` (`ygg` सरणी)। ज़रूरी फ़ाइल खोलकर पेंसिल (Edit)
   से एक पंक्ति जोड़ें: `{"name": "Clearnet instance", "url": "https://chat.example.org"}` या
   `{"name": "Yggdrasil instance", "url": "https://[200:xxxx::1]:8443"}`।
   नाम उपयोगकर्ता को दिखने वाला लेबल है; url में अंत में स्लैश न हो; IPv6 वर्ग कोष्ठकों में।
   Commit changes करें। आगे स्वतः: उस प्रकार के सर्वर स्टार्टअप पर और रोज़ सूची खींचकर अपने
   `/instances.json` से देते हैं, और Android चयन स्क्रीन खुलने पर दोनों फ़ाइलें तथा इस
   रिपॉज़िटरी की `instances.json` खींचता है।
2. **सर्वर पर स्वयं फ़ाइल।** डेटा निर्देशिका में `instances.json` है
   (VPS: `/var/lib/belka-clearnet/instances.json`; राउटर: `/etc/belka/data/instances.json`) —
   सर्वर पहले स्टार्ट पर स्वयं बनाता है, अंदर फ़ॉर्मेट की व्याख्या के साथ।
   वहाँ जोड़े पते सर्वर GitHub सूची के साथ मिलाकर क्लाइंटों को देता है;
   रीस्टार्ट ज़रूरी नहीं — फ़ाइल बदलते ही कैश अपने आप अमान्य हो जाता है।
3. **केवल मेरा फ़ोन।** चयन स्क्रीन पर "अपना सर्वर जोड़ें" बटन —
   पता केवल डिवाइस पर संग्रहीत होता है, कहीं नहीं भेजा जाता।

अलग-अलग इंस्टेंसों के खाते आपस में नहीं जुड़े हैं: नए सर्वर पर अलग से रजिस्टर करना होगा।

फ़ॉर्मेट लचीला है: लिंक अल्पविराम से अलग करके एक पंक्ति में लिख सकते हैं — नाम ऐप स्वयं भर देंगे।

**Android में WebRTC:** ऐप में वास्तविक WebRTC इंजन (`org.webrtc`, प्रयोगात्मक) है। प्रशासक इसे चालू करे तो Android और पीसी सर्वर के `voice_signal` से SDP/ICE आदान-प्रदान करके सीधे जुड़ते हैं और पीसी की ध्वनि नेटिव ऑडियो ट्रैक से Android तक पहुँचती है। WebRTC न हो या ICE कनेक्शन फेल हो तो कॉल स्वतः websocket रिले पर रहता है — आवाज़ नहीं रुकती।

## रिपॉज़िटरी मानचित्र (AI एजेंट के लिए)

- `android/native/NativeActivity.kt` — एक फ़ाइल में पूरा UI: पेज,
  कॉल (टाइल्स), चैट, वॉइस संदेश, सेटिंग्स, अपडेट।
- `android/native/Connection.kt` — नेटवर्किंग: Clearnet पर OkHttp या
  SOCKS5/Ygg नोड, `Network` (CLEAR/YGG) `ServerConfig.kt` से पते पढ़ता है।
- `android/native/ServerConfig.kt` — सर्वर पते (एकमात्र स्थान)।
- `android/native/Calls.kt` — WS पर कॉल सिग्नलिंग + मीडिया सॉकेट।
- `android/native/VoiceAudio.kt` — माइक्रोफ़ोन/स्पीकर, PCM 24 kHz, VAD गेट।
- `android/native/VideoSenders.kt` — कैमरा (Camera2, YUV→JPEG) और स्क्रीन शेयर
  (MediaProjection, वास्तविक डिस्प्ले रोटेशन से डिवाइस रोटेशन पर डिस्प्ले
  पुनर्निर्माण, स्थिर-फ़्रेम छोड़ना)।
- `android/native/CallService.kt` — कॉल फ़ोरग्राउंड सेवा
  (mediaPlayback/microphone/mediaProjection/camera प्रकार, WakeLock, WifiLock)।
- `android/native/Identity.kt`, `SavedSession.kt` — E2E क्रिप्टो और सत्र।
- `android/native/UpdateProvider.kt` — डाउनलोड किए APK का कंटेंट प्रोवाइडर।
- `android/native/FileShare.kt` — फ़ाइल कार्ड: प्राथमिक GoFile, फ़ॉलबैक Filebin,
  पहुँच-जाँच द्वारा चयन, अपलोड प्रगति; दोनों नेटवर्कों में अटैच होता है।
- `android/yggsocks/proxy.go` — Go: Yggdrasil नोड + अपना SOCKS5 (atyp=1)।
- `android/res/drawable/ic_squirrel.xml` — लोगो, वेब SVG से शब्दशः।
- `android/build.sh` — पूरा APK बिल्ड (gomobile → aapt2 → kotlinc → d8 → हस्ताक्षर)।

## समस्याएँ और निदान

- Ygg नहीं जुड़ता: फ़ोन पर नोड लॉग `Downloads/belka-ygg.log` है
  (कभी नहीं मिटता, >4 MB पर रोटेट), वहाँ `probe ok=...` पंक्तियाँ भी हैं।
- बैकग्राउंड में कॉल मरती है: सेटिंग्स → कनेक्शन → "पृष्ठभूमि कार्य अनुमति दें"
  (बैटरी ऑप्टिमाइज़ेशन छूट); कॉल सेवा WakeLock रखती है।
- अपडेट पेश नहीं होता: सर्वर के `android-latest.json` में versionCode
  (`<सर्वर>/updates/android`) अपने से मिलाएँ — सेटिंग्स → अपडेट में
  "अपडेट जाँचें" आइटम मदद करता है।

## Belka डेवलपर्स का समर्थन करें

अगर Belka आपके काम की है, तो आप इसके निर्माताओं और डेवलपर्स को सीधे सहायता दे सकते हैं (यह इंस्टेंस स्पॉन्सर बैज नहीं है — वह आपके सर्वर के मालिक सेट करते हैं):

- BTC: `bc1qtt67fvj2r8g9u60dxnlvp9q7h4r4cctl0ar7vp`
- ETH: `0x09a404df79d3521e6a317d8a455416e442b0a8a9`
- USDT (TRC-20): `TBz6d1yGetZfkA9a4C1KphKYtTTjnTS5Zx`

## लाइसेंस

MIT — रिपॉज़िटरी रूट में `LICENSE` फ़ाइल देखें।
तृतीय-पक्ष घटकों के लाइसेंस: `android/THIRD-PARTY-NOTICES.md`, `android/licenses/`।
