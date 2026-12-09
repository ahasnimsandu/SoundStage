#!/usr/bin/env bash
# Builds SignalWalk for Android without Gradle:
#   aapt2 (resources) -> javac -> d8 (dex) -> zip -> apksig (v1/v2/v3)
#
# Requires: JDK 17, android.jar (platform 33+), aapt2, d8, apksig.jar.
# Override with env vars: ANDROID_JAR, AAPT2, D8, APKSIG_JAR, KEYSTORE.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
ANDROID_JAR="${ANDROID_JAR:-$SDK/platforms/android-33/android.jar}"
AAPT2="${AAPT2:-$SDK/build-tools/34.0.0/aapt2}"
D8="${D8:-d8}"
APKSIG_JAR="${APKSIG_JAR:-$ROOT/tools/apksig.jar}"
KEYSTORE="${KEYSTORE:-$ROOT/tools/signal-signing.jks}"
KEYSTORE_PASS="${KEYSTORE_PASS:-signal}"
KEYSTORE_ALIAS="${KEYSTORE_ALIAS:-signal}"
OUT="$ROOT/build"
APP="$ROOT/app/src/main"
APK="$ROOT/SoundStage.apk"

if [ ! -f "$APKSIG_JAR" ]; then
  echo "missing apksig.jar at $APKSIG_JAR; aborting" >&2
  exit 1
fi

# --- generate a signing keystore if missing ---
if [ ! -f "$KEYSTORE" ]; then
  echo "no keystore at $KEYSTORE; generating signal/sign PKCS12 keystore" >&2
  keytool -genkeypair \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storetype PKCS12 \
    -keystore "$KEYSTORE" \
    -storepass "$KEYSTORE_PASS" \
    -alias "$KEYSTORE_ALIAS" \
    -dname "CN=SignalWalk, OU=dev, O=dev, L=dev, ST=dev, C=US" \
    < /dev/null || {
      echo "failed to generate keystore at $KEYSTORE" >&2
      exit 1
    }
fi

VERSION_NAME="$(tr -d '[:space:]' < "$ROOT/version.txt" 2>/dev/null || true)"
VERSION_NAME="${VERSION_NAME:-1.0.0}"
V_MAJOR="$(echo "$VERSION_NAME" | cut -d. -f1)"; V_MAJOR="${V_MAJOR:-0}"
V_MINOR="$(echo "$VERSION_NAME" | cut -d. -f2)"; V_MINOR="${V_MINOR:-0}"
V_PATCH="$(echo "$VERSION_NAME" | cut -d. -f3 | cut -d- -f1)"; V_PATCH="${V_PATCH:-0}"
VERSION_CODE=$((V_MAJOR * 10000 + V_MINOR * 100 + V_PATCH))
echo "[0/6] SoundStage $VERSION_NAME ($VERSION_CODE)"

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/sign"

echo "[1/6] resources"
"$AAPT2" compile --dir "$APP/res" -o "$OUT/res.zip"

echo "[2/6] link"
python3 - "$APP/AndroidManifest.xml" "$OUT/AndroidManifest.xml" <<'PY'
import sys
src = sys.argv[1]
dst = sys.argv[2]
xml = open(src, encoding="utf-8").read()
# Only inject the package attribute if it is not already present, so we
# never produce a duplicate-package manifest.
if 'package=' not in xml.split('<application', 1)[0]:
    marker = 'xmlns:android="http://schemas.android.com/apk/res/android"'
    xml = xml.replace(marker, marker + ' package="com.soundstage.app"', 1)
open(dst, "w", encoding="utf-8").write(xml)
PY
"$AAPT2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$OUT/AndroidManifest.xml" \
  -R "$OUT/res.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  --auto-add-overlay

echo "[3/6] javac"
find "$APP/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac --release 11 -nowarn -classpath "$ANDROID_JAR" -d "$OUT/classes" @"$OUT/sources.txt"

echo "[4/6] dex"
find "$OUT/classes" -name '*.class' -print0 | xargs -0 "$D8" \
  --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex"

echo "[5/6] package"
python3 "$ROOT/tools/package.py" "$OUT/base.apk" "$OUT/dex/classes.dex" "$OUT/unsigned.apk"

echo "[6/6] sign"
javac -nowarn -classpath "$APKSIG_JAR" -d "$OUT/sign" "$ROOT/tools/Sign.java"
java -classpath "$APKSIG_JAR:$OUT/sign" Sign \
  "$OUT/unsigned.apk" "$APK" "$KEYSTORE" "$KEYSTORE_PASS" "$KEYSTORE_ALIAS"
python3 - "$APK" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    a = z.getinfo("resources.arsc")
    print("signed apk: resources.arsc stored=%s aligned=%s" % (
        a.compress_type == zipfile.ZIP_STORED, a.header_offset % 4 == 0))
PY

ls -lh "$APK"
echo "APK ready: $APK"
