#!/bin/bash
# Manual release build untuk App Cloner By Kaguya v1.5 (tanpa Gradle).
# Tools: aapt / d8 / zipalign / apksigner dari Android SDK build-tools 28.0.3,
# keytool + apksigner dari Temurin JDK 17.
# Output: 3 file identik di ~/workspace/goals/app-cloner/files/ :
#   App-Cloner-By-Kaguya-v1.5.apk, App-Cloner-By-Kaguya.apk,
#   "App Cloner By Kaguya-v1.5.apk"
set -e
export JAVA_HOME="${JAVA_HOME:-$HOME/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
BT="$SDK/build-tools/28.0.3"
ANDROID_JAR="$SDK/platforms/android-28/android.jar"
SRC_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$SRC_DIR/app/src/main"
OUT="$SRC_DIR/out"
KEYSTORE_DIR="$SRC_DIR/keystore"
FILES_DIR="$HOME/workspace/goals/app-cloner/files"

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$KEYSTORE_DIR" "$FILES_DIR"

echo "== 1. Generate R.java =="
"$BT/aapt" package -f -m -J "$OUT/gen" -M "$APP_DIR/AndroidManifest.xml" \
    -S "$APP_DIR/res" -I "$ANDROID_JAR"

echo "== 2. Compile Java =="
find "$APP_DIR/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath "$ANDROID_JAR" \
    -d "$OUT/classes" @"$OUT/sources.txt"

echo "== 3. DEX =="
"$BT/d8" --release --lib "$ANDROID_JAR" --output "$OUT/dex" \
    $(find "$OUT/classes" -name '*.class')

echo "== 3.5. Harness uji sandbox (regression gate v1.5) =="
bash "$SRC_DIR/test/run-tests.sh"

echo "== 4. Package resources =="
"$BT/aapt" package -f -M "$APP_DIR/AndroidManifest.xml" -S "$APP_DIR/res" \
    -I "$ANDROID_JAR" -F "$OUT/app-unsigned.apk"
(cd "$OUT/dex" && "$BT/aapt" add "$OUT/app-unsigned.apk" classes.dex >/dev/null)

echo "== 5. Zipalign =="
"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"

echo "== 6. Keystore (dibuat sekali, disimpan di keystore/) =="
if [ ! -f "$KEYSTORE_DIR/release.keystore" ]; then
    PASS=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' | head -c 24)
    printf '%s' "$PASS" > "$KEYSTORE_DIR/keystore-password.txt"
    chmod 600 "$KEYSTORE_DIR/keystore-password.txt"
    keytool -genkeypair -v -keystore "$KEYSTORE_DIR/release.keystore" \
        -storepass "$PASS" -keypass "$PASS" \
        -alias appcloner -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=App Cloner By Kaguya, OU=IT Community, O=Kaguya, L=Tangerang, ST=Banten, C=ID"
fi
PASS=$(cat "$KEYSTORE_DIR/keystore-password.txt")

echo "== 7. Sign =="
"$BT/apksigner" sign --ks "$KEYSTORE_DIR/release.keystore" \
    --ks-pass "pass:$PASS" --key-pass "pass:$PASS" \
    --out "$OUT/app-signed.apk" "$OUT/app-aligned.apk"

echo "== 8. Verify =="
"$BT/apksigner" verify --verbose --print-certs "$OUT/app-signed.apk"
"$BT/aapt" dump badging "$OUT/app-signed.apk" | head -5

echo "== 9. Salin 3 nama file identik =="
cp "$OUT/app-signed.apk" "$FILES_DIR/App-Cloner-By-Kaguya-v1.5.apk"
cp "$OUT/app-signed.apk" "$FILES_DIR/App-Cloner-By-Kaguya.apk"
cp "$OUT/app-signed.apk" "$FILES_DIR/App Cloner By Kaguya-v1.5.apk"
ls -lh "$FILES_DIR"
md5sum "$FILES_DIR"/*.apk
