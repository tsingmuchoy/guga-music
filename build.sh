#!/usr/bin/env bash
# 手动管线打包（本项目未使用 Gradle，原因见 README「构建」一节）
set -e
cd "$(dirname "$0")"
JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk17}"
ANDROID_SDK="${ANDROID_SDK:-$HOME/tools/android-sdk}"
# targetSdk 固定为 API 37（Android 17），minSdk 27（Android 8.1）；compileSdk 取已安装的最新平台。
# 这三个值与 src/AndroidManifest.xml 的 <uses-sdk> 必须一致，改一处就要同步另一处。
# 注意：Google 尚未发布 android-37 平台包（2026-12-04 查 dl.google.com 官方索引，
# 最新平台为 android-36；build-tools 37.0.0 已有），所以 PLAT_VER 兜底取 36，
# 等 37 平台包发布后再改；targetSdk 37 只是 Manifest 声明，不依赖平台包。
# minSdk 27 的由来：主题用了 windowLightNavigationBar（API 27 引入），
# 与其分目录维护两套主题，不如把门槛提到 27，让该属性在所有目标设备上生效。
MIN_SDK=27
TARGET_SDK=37
# 构建工具与平台版本不写死：机器上没装对应版本就自动取 SDK 里最新的一套（可用 BT_VER/PLAT_VER 覆盖）
BT_VER="${BT_VER:-$(ls "$ANDROID_SDK/build-tools" 2>/dev/null | sort -V | tail -1)}"
PLAT_VER="${PLAT_VER:-$(ls "$ANDROID_SDK/platforms" 2>/dev/null | sed 's/^android-//' | sort -V | tail -1)}"
BT="$ANDROID_SDK/build-tools/${BT_VER:-37.0.0}"
AJ="$ANDROID_SDK/platforms/android-${PLAT_VER:-36}/android.jar"
# 工具的磁盘命名随 build-tools 版本不同：aapt2 / zipalign 是 .exe，
# d8 / apksigner 只有 .bat。Git Bash 会自动补 .exe 但不会补 .bat，逐个探测。
tool() {
  local b="$BT/$1"
  if   [ -f "$b" ];      then printf '%s' "$b"
  elif [ -f "$b.exe" ];  then printf '%s' "$b.exe"
  elif [ -f "$b.bat" ];  then printf '%s' "$b.bat"
  else printf '%s' "$b"; fi
}
AAPT2="$(tool aapt2)"; D8="$(tool d8)"; ZIPALIGN="$(tool zipalign)"; APKSIGNER="$(tool apksigner)"
# 源码就在仓库 src/ 下（src/java、src/res、src/AndroidManifest.xml），不存在 src/main 这一层
SRC="$PWD/src"
OUT="$PWD/build-manual"
VER_CODE="${1:-1}"
VER_NAME="${2:-1.0.0}"
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p "$OUT"
if [ ! -f "$OUT/debug.keystore" ]; then
  keytool -genkeypair -keystore "$OUT/debug.keystore" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" 2>/dev/null
fi
"$AAPT2" compile --dir "$SRC/res" -o "$OUT/compiled.zip"
"$AAPT2" link -o "$OUT/app-unsigned.apk" -I "$AJ" --manifest "$SRC/AndroidManifest.xml" \
  --java "$OUT/gen" --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
  --version-code "$VER_CODE" --version-name "$VER_NAME" "$OUT/compiled.zip"
# Windows 上 javac / d8 是原生程序，不认 MSYS 风格路径（/d/code/...）。
# 有 cygpath 就统一转成 D:\... 形式；没有（Linux/macOS）保持原样。
winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1"; fi; }
: > "$OUT/sources.txt"
find "$SRC/java" "$OUT/gen" -name "*.java" | while read -r f; do winpath "$f"; echo; done > "$OUT/sources.txt"
rm -rf "$OUT/classes" "$OUT/dex"; mkdir -p "$OUT/classes" "$OUT/dex"
# 用 --release 8 而不是 -source/-target：以 JDK 8 的平台签名编译，
# 防止将来误用 Java 9+ API 时 javac 放行、Android 8-13 运行时抛 NoSuchMethodError
javac --release 8 -encoding UTF-8 -cp "$AJ" -d "$OUT/classes" @"$OUT/sources.txt"
# d8 同理：类文件路径也要 Windows 形式。70 个类的绝对路径会超过 Windows 命令行
# 上限（约 8K 字符），改用 d8 支持的 @argfile 传参，避免「命令行太长」。
: > "$OUT/classes.txt"
find "$OUT/classes" -name "*.class" | while read -r f; do winpath "$f"; echo; done > "$OUT/classes.txt"
"$D8" --lib "$AJ" --min-api "$MIN_SDK" --output "$OUT/dex" @"$OUT/classes.txt"
cp "$OUT/app-unsigned.apk" "$OUT/app-with-dex.apk"
# 不用 zip：Git Bash / 精简环境常缺这个命令。改用 JDK 自带的 jar 更新归档，
# -C dex 保证 classes.dex 落在 APK 根目录（而不是 dex/classes.dex）。
(cd "$OUT" && jar uf app-with-dex.apk -C dex classes.dex)
"$ZIPALIGN" -p -f 4 "$OUT/app-with-dex.apk" "$OUT/app-aligned.apk"
"$APKSIGNER" sign --ks "$OUT/debug.keystore" --ks-pass pass:android --key-pass pass:android \
  --out "$PWD/app-v$VER_NAME.apk" "$OUT/app-aligned.apk"
echo "✔ 已生成 app-v$VER_NAME.apk"
