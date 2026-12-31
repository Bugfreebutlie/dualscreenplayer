#!/bin/bash
# 构建双屏播放器 APK（不依赖 Gradle，直接 aapt2 + javac + d8 + apksigner）
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

SDK="tools/android-sdk"
JDK="$ROOT/tools/jdk"
PLATFORM="$SDK/platforms/android-34/android.jar"
BUILD="build"

BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
BT="${BT%/}"
if [ -z "$BT" ]; then echo "missing build-tools"; exit 1; fi
if [ ! -f "$PLATFORM" ]; then echo "missing platform android-34"; exit 1; fi

export JAVA_HOME="$JDK"

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex"

echo "== aapt2 compile"
RESARG=""
mkdir -p "$BUILD/gen"
if [ -d "app/res" ]; then
  "$BT/aapt2.exe" compile --dir "app/res" -o "$BUILD/res.zip"
  RESARG="$BUILD/res.zip"
fi

echo "== aapt2 link"
"$BT/aapt2.exe" link \
  --manifest "app/AndroidManifest.xml" \
  -I "$PLATFORM" \
  --min-sdk-version 29 \
  --target-sdk-version 34 \
  --version-code 114 \
  --version-name "2.11" \
  --java "$BUILD/gen" \
  -o "$BUILD/base.apk" \
  $RESARG

echo "== javac"
find app/src -name '*.java' > "$BUILD/sources.txt"
find "$BUILD/gen" -name '*.java' >> "$BUILD/sources.txt"
"$JDK/bin/javac.exe" -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$PLATFORM" -classpath "$PLATFORM" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "== d8"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8.bat" --release --min-api 29 --lib "$PLATFORM" \
  --output "$BUILD/dex" @"$BUILD/classes.txt"

echo "== package"
python - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/withdex.apk" <<'PY'
import sys, zipfile
src, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
zin = zipfile.ZipFile(src)
zout = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    zout.writestr(item, zin.read(item.filename))
zout.writestr('classes.dex', open(dex, 'rb').read())
zout.close()
print('packaged', out)
PY

echo "== zipalign"
"$BT/zipalign.exe" -f -p 4 "$BUILD/withdex.apk" "$BUILD/aligned.apk"

echo "== sign"
if [ ! -f "tools/debug.keystore" ]; then
  "$JDK/bin/keytool.exe" -genkeypair -keystore "tools/debug.keystore" \
    -alias androiddebugkey -storepass android -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign --ks "tools/debug.keystore" \
  --ks-pass pass:android --key-pass pass:android \
  --out "DualScreenPlayer.apk" "$BUILD/aligned.apk"

ls -lh "DualScreenPlayer.apk"
echo "OK"
