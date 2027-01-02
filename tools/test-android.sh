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
adb install --no-incremental -r app-v1.53.0-dev.apk
adb install --no-incremental -r "$OUT/test-aligned.apk"
# instrumentation 失败时 am 自己的退出码可能是非 0；这里不断言，改用日志里的 PASS/FAIL
# 判据（workflow 另有一个 step 按日志判定），保证无论成败都能收集截图与 logcat。
run_instr() {
  # $1=超时秒数 $2=phase（可空）。日志追加，判据仍是 PASS/FAIL 行。
  if [[ "$OSTYPE" == linux* ]] && command -v timeout >/dev/null; then
    timeout "$1s" adb shell am instrument -w ${2:+-e phase "$2"} com.guga.music.tests/com.guga.music.GlassRegressionTest 2>&1 | tee -a "$OUT/android-test.log" || true
  else
    adb shell am instrument -w ${2:+-e phase "$2"} com.guga.music.tests/com.guga.music.GlassRegressionTest 2>&1 | tee -a "$OUT/android-test.log" || true
  fi
}
: > "$OUT/android-test.log"
# TEST_MODE: all=主阶段+主题（API 27）；main=只主阶段；themes=只主题。
# API 33 拆成两个 job 各起一个模拟器：同一模拟器先跑完主阶段的玻璃用例
# 再截主题图，会在中途整体消失（资源累积），拆开后每台只承担一半。
TEST_MODE="${TEST_MODE:-all}"
if [ "$TEST_MODE" != "themes" ]; then run_instr 110 ""; fi
if [ "$TEST_MODE" != "main" ]; then
  for theme in glass liquid material rainbow paper deck ink; do
    run_instr 60 "theme:$theme"
  done
fi
mkdir -p "$OUT/screenshots"
# 测试在截图表单前就失败时，设备上的 glass-preview 目录根本不会建出来。
# 先探测再拉，否则 adb 会打 "failed to stat remote object ... No such file or directory"，
# 把真正的失败原因埋在这条噪音后面。
if adb shell "[ -d /sdcard/Android/data/com.guga.music/files/glass-preview ]" 2>/dev/null; then
  adb pull /sdcard/Android/data/com.guga.music/files/glass-preview/. "$OUT/screenshots/" || true
else
  echo "no screenshots: glass-preview not created (test aborted before captureTheme)"
fi
# logcat 拉不到（设备已断）不该中断脚本：它对结论无影响，只用来辅助排障
if [[ "$OSTYPE" == linux* ]] && command -v timeout >/dev/null; then
  timeout -k 3s 12s adb logcat -d -t 300 > "$OUT/logcat.txt" 2>/dev/null || true
else
  adb logcat -d -t 300 > "$OUT/logcat.txt" 2>/dev/null || true
fi
case "${TEST_MODE:-all}" in
  main)   grep -q 'PASS: visibility' "$OUT/android-test.log" ;;
  themes) [ "$(grep -c 'PASS: theme ' "$OUT/android-test.log")" -eq 7 ] ;;
  *)      grep -q 'PASS: visibility' "$OUT/android-test.log" && [ "$(grep -c 'PASS: theme ' "$OUT/android-test.log")" -eq 7 ] ;;
esac
