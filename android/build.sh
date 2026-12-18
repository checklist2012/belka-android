#!/bin/sh
set -eu

src=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
: "${ANDROID_HOME:?Укажи каталог Android SDK}"
: "${BELKA_ANDROID_KEYSTORE:?Укажи путь к хранилищу подписи APK}"
: "${BELKA_ANDROID_KEY_PASSWORD:?Укажи пароль хранилища и ключа}"
cache=${BELKA_ANDROID_CACHE:-"$HOME/.cache/belka-android"}
output=${1:-"$PWD/belka.apk"}
tools="$ANDROID_HOME/build-tools/36.0.0"
platform="$ANDROID_HOME/platforms/android-35/android.jar"
ygg_version=v0.5.15
mobile_version=v0.0.0-20261210021432-8278c22f72ca
webrtc_version=97.4692.04
mkdir -p "$cache" "$(dirname "$output")"
work=$(mktemp -d "$cache/build.XXXXXX")
trap 'rm -rf "$work"' EXIT
export TMPDIR="$work"

export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
if [ ! -f "$cache/yggsocks.aar" ] || [ "$src/yggsocks/proxy.go" -nt "$cache/yggsocks.aar" ] ||
        [ "$src/yggsocks/go.mod" -nt "$cache/yggsocks.aar" ] || [ "$src/yggsocks/go.sum" -nt "$cache/yggsocks.aar" ]; then
    mkdir -p "$work/bin"
    GOBIN="$work/bin" go install "golang.org/x/mobile/cmd/gomobile@$mobile_version" \
        "golang.org/x/mobile/cmd/gobind@$mobile_version"
    (
        cd "$src/yggsocks"
        PATH="$work/bin:$PATH" gomobile bind -target android/arm64,android/arm,android/amd64 \
            -androidapi 26 -ldflags '-s -w -checklinkname=0' -o "$work/yggsocks.aar" .
    )
    cp "$work/yggsocks.aar" "$cache/yggsocks.aar"
fi

k="$cache/kotlin"
mkdir -p "$k"
for artifact in \
    org/jetbrains/kotlin/kotlin-compiler-embeddable/2.1.21/kotlin-compiler-embeddable-2.1.21 \
    org/jetbrains/kotlin/kotlin-stdlib/2.1.21/kotlin-stdlib-2.1.21 \
    org/jetbrains/kotlin/kotlin-script-runtime/2.1.21/kotlin-script-runtime-2.1.21 \
    org/jetbrains/kotlin/kotlin-reflect/1.6.10/kotlin-reflect-1.6.10 \
    org/jetbrains/kotlin/kotlin-daemon-embeddable/2.1.21/kotlin-daemon-embeddable-2.1.21 \
    org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330 \
    org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.0/kotlinx-coroutines-core-jvm-1.8.0 \
    org/jetbrains/annotations/24.1.0/annotations-24.1.0 \
    com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0 \
    com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0; do
    jar_path="$k/${artifact##*/}.jar"
    if [ ! -s "$jar_path" ]; then
        curl -fsSL --retry 6 --retry-delay 10 --retry-all-errors "https://repo.maven.apache.org/maven2/$artifact.jar" -o "$work/dependency.jar"
        mv "$work/dependency.jar" "$jar_path"
    fi
done
mkdir "$work/generated" "$work/classes" "$work/dex" "$work/apk" "$work/assets"
cp "$src/assets/ygg-peers.json" "$work/assets/"
cp "$src/THIRD-PARTY-NOTICES.md" "$work/assets/THIRD-PARTY-NOTICES.txt"
cp "$src/licenses/"* "$work/assets/"
go mod download "github.com/yggdrasil-network/yggdrasil-go@$ygg_version"
cp "$(go env GOMODCACHE)/github.com/yggdrasil-network/yggdrasil-go@$ygg_version/LICENSE" \
    "$work/assets/Yggdrasil-LICENSE.txt"
yggstack_version=$(awk '$1 == "github.com/yggdrasil-network/yggstack" { print $2 }' "$src/yggsocks/go.mod")
go mod download "github.com/yggdrasil-network/yggstack@$yggstack_version"
cp "$(go env GOMODCACHE)/github.com/yggdrasil-network/yggstack@$yggstack_version/LICENSE" \
    "$work/assets/Yggstack-LICENSE.txt"
"$tools/aapt2" compile --dir "$src/res" -o "$work/resources.zip"
version_code=$(sed -n 's/^VERSION_CODE=//p' "$src/version.properties" | tr -d ' \r')
version_name=$(sed -n 's/^VERSION_NAME=//p' "$src/version.properties" | tr -d ' \r')
"$tools/aapt2" link -I "$platform" --manifest "$src/AndroidManifest.xml" \
    --version-code "$version_code" --version-name "$version_name" \
    --java "$work/generated" -A "$work/assets" "$work/resources.zip" -o "$work/base.apk"
unzip -p "$cache/yggsocks.aar" classes.jar > "$work/ygg.jar"
webrtc_aar="$cache/webrtc-$webrtc_version.aar"
if [ ! -s "$webrtc_aar" ]; then
    echo "==> downloading WebRTC AAR $webrtc_version"
    # jitpack иногда отдаёт 429 — повторяем с задержкой, иначе релиз падает
    # на случайном лимите запросов, а не на ошибке кода.
    curl -fsSL --retry 6 --retry-delay 10 --retry-all-errors \
        "https://jitpack.io/com/github/webrtc-sdk/android/$webrtc_version/android-$webrtc_version.aar" \
        -o "$work/webrtc.aar.tmp"
    unzip -tq "$work/webrtc.aar.tmp" >/dev/null
    mv "$work/webrtc.aar.tmp" "$webrtc_aar"
fi
unzip -p "$webrtc_aar" classes.jar > "$work/webrtc.jar"
find "$work/generated" -name '*.java' -print > "$work/sources"
javac --release 17 -classpath "$platform" -d "$work/classes" @"$work/sources"
stdlib="$k/kotlin-stdlib-2.1.21.jar"
okhttp="$k/okhttp-4.12.0.jar"
okio="$k/okio-jvm-3.6.0.jar"
java -cp "$k/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
    -classpath "$platform:$work/classes:$work/ygg.jar:$work/webrtc.jar:$stdlib:$okhttp:$okio" \
    -d "$work/classes" "$src"/native/*.kt
jar --create --file "$work/belka.jar" -C "$work/classes" .
# EXPERIMENTAL WebRTC (org.webrtc via webrtc-sdk AAR): native ARM libraries.
"$tools/d8" --min-api 26 --lib "$platform" --output "$work/dex" "$work/belka.jar" "$work/ygg.jar" "$work/webrtc.jar" "$stdlib" "$okhttp" "$okio"
unzip -q "$cache/yggsocks.aar" 'jni/arm64-v8a/*' 'jni/armeabi-v7a/*' -d "$work/apk"
mv "$work/apk/jni" "$work/apk/lib"
rtc_jni=$(mktemp -d "$work/rtcjni.XXXXXX")
unzip -oq "$webrtc_aar" 'jni/arm64-v8a/*' 'jni/armeabi-v7a/*' -d "$rtc_jni"
cp -f "$rtc_jni"/jni/arm64-v8a/* "$work/apk/lib/arm64-v8a/" 2>/dev/null || true
cp -f "$rtc_jni"/jni/armeabi-v7a/* "$work/apk/lib/armeabi-v7a/" 2>/dev/null || true
rm -rf "$rtc_jni"
# Stripping нативных библиотек: убираем локальные символы и отладочную
# информацию, оставляя .dynsym (JNI_OnLoad / Java_org_webrtc_*).
if [ -n "${ANDROID_NDK_HOME:-}" ]; then
    strip_bin=$(set -- "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-strip; echo "$1")
    if [ -x "$strip_bin" ]; then
        find "$work/apk/lib" -type f -name '*.so' -exec "$strip_bin" --strip-unneeded {} +
    fi
fi
cp "$work/dex"/classes*.dex "$work/apk/"
(
    cd "$work/apk"
    jar --update --no-compress --file "$work/base.apk" lib classes*.dex
)
"$tools/zipalign" -f -P 16 4 "$work/base.apk" "$work/aligned.apk"
"$tools/apksigner" sign --ks "$BELKA_ANDROID_KEYSTORE" --ks-key-alias belka \
    --ks-pass env:BELKA_ANDROID_KEY_PASSWORD --key-pass env:BELKA_ANDROID_KEY_PASSWORD \
    --v4-signing-enabled false --out "$output" "$work/aligned.apk"
"$tools/apksigner" verify "$output"
# Сайдкар для серверов Belka (/updates/android): версия + контрольная сумма.
apk_sha=$(sha256sum "$output" | cut -d' ' -f1)
printf '{"versionCode":%s,"versionName":"%s","sha256":"%s"}\n' \
    "$version_code" "$version_name" "$apk_sha" > "$(dirname "$output")/android-latest.json"
echo "android-latest.json: versionCode=$version_code versionName=$version_name sha256=$apk_sha"
