#!/usr/bin/env bash
# 夜听命令行构建脚本：不依赖 Gradle，只用 Android SDK 工具。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  echo "请设置 ANDROID_HOME 或 ANDROID_SDK_ROOT 指向 Android SDK" >&2
  exit 1
fi
BT="${BUILD_TOOLS:-35.0.0}"
PLATFORM="${PLATFORM:-android-35}"
JAR="$SDK/platforms/$PLATFORM/android.jar"
B="$SDK/build-tools/$BT"
OUT="$ROOT/build-release"
APK="$ROOT/night-ear-debug.apk"

command -v javac >/dev/null || { echo "未找到 javac" >&2; exit 1; }
[ -f "$JAR" ] || { echo "找不到 $JAR，请安装 platform $PLATFORM" >&2; exit 1; }
[ -x "$B/d8" ] || [ -f "$B/d8.bat" ] || { echo "找不到 build-tools $BT" >&2; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"
javac -encoding UTF-8 -source 8 -target 8 -classpath "$JAR" -d "$OUT/classes" "$ROOT"/src/local/nightear/*.java
jar cf "$OUT/compiled.jar" -C "$OUT/classes" .
winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1" | sed 's#/#\\#g'; fi; }
if [ -f "$B/d8.bat" ]; then
  cmd //c call "$(winpath "$B/d8.bat")" --lib "$(winpath "$JAR")" --min-api 26 --output "$(winpath "$OUT/dex")" "$(winpath "$OUT/compiled.jar")"
else
  "$B/d8" --lib "$JAR" --min-api 26 --output "$OUT/dex" "$OUT/compiled.jar"
fi
"$B/aapt2" link -I "$JAR" --manifest "$ROOT/AndroidManifest.xml" -o "$OUT/base.apk"
jar uf "$OUT/base.apk" -C "$OUT/dex" classes.dex
# 打包 assets（模型文件等）；用 jar 逐个加入，保留 assets/ 前缀
if [ -d "$ROOT/assets" ]; then
  (cd "$ROOT" && find assets -type f -print0 | while IFS= read -r -d '' f; do jar uf "$OUT/base.apk" "$f"; done)
fi
"$B/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -v -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
if [ -f "$B/apksigner.bat" ]; then
  cmd //c call "$(winpath "$B/apksigner.bat")" sign --ks "$(winpath "$KS")" --ks-key-alias androiddebugkey --ks-pass pass:android --out "$(winpath "$APK")" "$(winpath "$OUT/aligned.apk")"
  cmd //c call "$(winpath "$B/apksigner.bat")" verify "$(winpath "$APK")"
else
  "$B/apksigner" sign --ks "$KS" --ks-key-alias androiddebugkey --ks-pass pass:android --out "$APK" "$OUT/aligned.apk"
  "$B/apksigner" verify "$APK"
fi
echo "已生成 $APK"
