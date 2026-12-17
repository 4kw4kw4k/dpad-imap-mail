#!/usr/bin/env bash
# Compilation manuelle de l'APK (aapt2 + kotlinc + d8 + apksigner),
# sans dépendre de la résolution des plugins Gradle.
# Prérequis : JDK 17, Android SDK (platform 34, build-tools 34), kotlinc.
set -euo pipefail

cd "$(dirname "$0")"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk17}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
KOTLINC="${KOTLINC:-$HOME/workspace/tools/kotlinc/bin/kotlinc}"
export JAVA_HOME ANDROID_HOME
export PATH="$JAVA_HOME/bin:$PATH"

BUILD_TOOLS="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
APP="app/src/main"
BUILD="build/manual"
OUT="${1:-$HOME/workspace/mail-dpad/files/Mail-Dpad-1.2.0.apk}"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$(dirname "$OUT")"

echo "== Ressources (aapt2) =="
"$BUILD_TOOLS/aapt2" compile --dir "$APP/res" -o "$BUILD/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -o "$BUILD/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 29 \
  --target-sdk-version 34 \
  --version-code 5 \
  --version-name 1.2.0 \
  -A "$APP/assets" \
  "$BUILD/res.zip"

echo "== Code Kotlin =="
KOTLIN_STDLIB="$(dirname "$(dirname "$KOTLINC")")/lib/kotlin-stdlib.jar"
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 8 -cp "$ANDROID_JAR" -d "$BUILD/classes" \
  $(find "$BUILD/gen" -name '*.java')
"$KOTLINC" \
  -classpath "$ANDROID_JAR:$BUILD/classes:$KOTLIN_STDLIB" \
  -jvm-target 1.8 \
  -no-stdlib \
  -d "$BUILD/classes.jar" \
  $(find "$APP/java" -name '*.kt')

echo "== Dex (d8) =="
(cd "$BUILD/classes" && "$JAVA_HOME/bin/jar" cf "../r.jar" .)
"$BUILD_TOOLS/d8" \
  --lib "$ANDROID_JAR" \
  --min-api 29 \
  --output "$BUILD/dex" \
  "$BUILD/classes.jar" "$BUILD/r.jar" "$KOTLIN_STDLIB"

cp "$BUILD/unsigned.apk" "$BUILD/with-dex.apk"
python3 - "$BUILD/with-dex.apk" "$BUILD/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY

echo "== Alignement et signature =="
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD/with-dex.apk" "$BUILD/aligned.apk"
KEYSTORE="${KEYSTORE:-$HOME/workspace/tools/s60-debug.keystore}"
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  "$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=S60 Launcher Debug,O=Brice,C=FR" >/dev/null
fi
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$BUILD/aligned.apk"

rm -f "$OUT.idsig"
"$BUILD_TOOLS/apksigner" verify --verbose "$OUT"
"$BUILD_TOOLS/aapt2" dump badging "$OUT"
echo "APK prêt : $OUT"
