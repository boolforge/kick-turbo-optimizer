#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="$ROOT_DIR/build"
KEYSTORE="${KEYSTORE:-$BUILD_DIR/kickturbo.jks}"
KEY_ALIAS="${KEY_ALIAS:-kickturbo}"
KEY_PASS="${KEY_PASS:-kickturbo}"
ANDROID_RES="${ANDROID_RES:-/system/framework/framework-res.apk}"
OUT_APK="$BUILD_DIR/kick-turbo-v1.1.0.apk"

if [ ! -f "$ANDROID_RES" ]; then
  echo "Error: framework-res.apk / android.jar not found at $ANDROID_RES"
  echo "Set ANDROID_RES=/path/to/android.jar (or framework-res.apk on Android)."
  exit 1
fi

rm -rf "$BUILD_DIR/stubs" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/unsigned.apk" "$OUT_APK"
mkdir -p "$BUILD_DIR/stubs" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

echo "[1/5] Compiling compile-time stubs..."
javac -source 8 -target 8 -d "$BUILD_DIR/stubs" \
  "$ROOT_DIR"/stubs/android/os/Build.java \
  "$ROOT_DIR"/stubs/android/util/Log.java \
  "$ROOT_DIR"/stubs/de/robv/android/xposed/*.java \
  "$ROOT_DIR"/stubs/de/robv/android/xposed/callbacks/*.java

echo "[2/5] Compiling KickTurboHook..."
javac -source 8 -target 8 -cp "$BUILD_DIR/stubs" -d "$BUILD_DIR/classes" \
  "$ROOT_DIR/src/com/kick/turbo/KickTurboHook.java"

echo "[3/5] Converting classes to DEX (min-api 26 / Android 8.0+)..."
d8 --min-api 26 --output "$BUILD_DIR/dex" "$BUILD_DIR/classes/com/kick/turbo"/*.class

echo "[4/5] Packaging resources & manifest..."
aapt package -f \
  -M "$ROOT_DIR/AndroidManifest.xml" \
  -S "$ROOT_DIR/res" \
  -A "$ROOT_DIR/assets" \
  -I "$ANDROID_RES" \
  -F "$BUILD_DIR/unsigned.apk"

python3 - "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/dex/classes.dex" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "a", zipfile.ZIP_DEFLATED) as z:
    z.write(sys.argv[2], "classes.dex")
PY

echo "[5/5] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" \
    -storepass "$KEY_PASS" -keypass "$KEY_PASS" \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=KickTurbo,OU=Opt,O=Community,L=ES,ST=ES,C=ES"
fi

apksigner sign \
  --ks "$KEYSTORE" \
  --ks-pass "pass:$KEY_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$OUT_APK" \
  "$BUILD_DIR/unsigned.apk"

apksigner verify "$OUT_APK"
echo "Built & verified: $OUT_APK ($(du -h "$OUT_APK" | cut -f1))"
