#!/usr/bin/env bash
# Android instrumentation 回归（CI 与本地共用）。版本口径与 build.sh / Manifest 保持一致：
# minSdk 27、targetSdk 37、compileSdk 取已安装最新平台（目前 android-36；
# Google 尚未发布 android-37 平台包）。
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SDK:?Set ANDROID_SDK to the Android SDK directory}"
MIN_SDK="${MIN_SDK:-27}"
BT_VER="${BT_VER:-37.0.0}"
PLAT_VER="${PLAT_VER:-36}"
BT="$ANDROID_SDK/build-tools/$BT_VER"
AJ="$ANDROID_SDK/platforms/android-$PLAT_VER/android.jar"
OUT="$PWD/build-manual"
mkdir -p "$OUT/test-classes" "$OUT/test-dex"
# build-tools 里 aapt2/zipalign 是 .exe（Windows）或无后缀（Linux），d8/apksigner 可能只有 .bat
tool() {
  local b="$BT/$1"
  if   [ -f "$b" ];      then printf '%s' "$b"
  elif [ -f "$b.exe" ];  then printf '%s' "$b.exe"
  elif [ -f "$b.bat" ];  then printf '%s' "$b.bat"
  else printf '%s' "$b"; fi
}
AAPT2="$(tool aapt2)"; D8="$(tool d8)"; ZIPALIGN="$(tool zipalign)"; APKSIGNER="$(tool apksigner)"
"$AAPT2" link -o "$OUT/test.apk" -I "$AJ" --manifest tests/android/AndroidManifest.xml
javac --release 8 -encoding UTF-8 -cp "$AJ:$OUT/classes" -d "$OUT/test-classes" tests/android/GlassRegressionTest.java
find "$OUT/test-classes" -name '*.class' > "$OUT/test-sources.txt"
"$D8" --lib "$AJ" --classpath "$OUT/classes" --min-api "$MIN_SDK" --output "$OUT/test-dex" @"$OUT/test-sources.txt"
# 用 JDK 自带的 jar 而不是 zip：精简环境（Git Bash / 部分 CI 镜像）常缺 zip 命令
(cd "$OUT/test-dex" && jar uf "$OUT/test.apk" classes.dex)
"$ZIPALIGN" -f 4 "$OUT/test.apk" "$OUT/test-aligned.apk"
"$APKSIGNER" sign --ks "$OUT/debug.keystore" --ks-pass pass:android --key-pass pass:android "$OUT/test-aligned.apk"
adb install -r app-v1.53.0-dev.apk
adb install -r "$OUT/test-aligned.apk"
adb shell am instrument -w com.guga.music.tests/com.guga.music.GlassRegressionTest | tee "$OUT/android-test.log"
mkdir -p "$OUT/screenshots"
adb pull /sdcard/Android/data/com.guga.music/files/glass-preview/. "$OUT/screenshots/" || true
adb logcat -d -t 300 > "$OUT/logcat.txt"
grep -q 'PASS: visibility' "$OUT/android-test.log"
