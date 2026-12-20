#!/bin/bash
# Harness uji sandbox App Cloner By Kaguya v1.3 (bukan bagian APK).
# Dijalankan otomatis oleh build-manual.sh sesudah kompilasi (langkah 3.5)
# — build BERHENTI kalau ada tes yang gagal (regression gate).
# Bisa juga dijalankan manual: bash test/run-tests.sh
#
# Tes:
#   1. TestClone  — pipeline penuh pada APK kecil (FastCharge v1.6) + verifikasi
#                   apksigner/aapt/zipalign.
#   2. TestMemory — clone APK besar 42 MB (68 MB uncompressed) dengan -Xmx64m.
#                   Kode v1.2 OOM di sini bahkan dengan -Xmx128m.
#   3. TestSplit  — clone APK split sintetis (manifest minimal package+split)
#                   + verifikasi package baru & atribut split utuh.
set -e
export JAVA_HOME="${JAVA_HOME:-$HOME/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
BT="$SDK/build-tools/28.0.3"
ANDROID_JAR="$SDK/platforms/android-28/android.jar"
SRC_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$SRC_DIR/out"
KEYSTORE_DIR="$SRC_DIR/keystore"
FIX_DIR="$OUT/test-fixtures"
FC_APK="$HOME/workspace/goals/fastcharge-app/files/FastCharge-By-Kaguya-v1.6.apk"

mkdir -p "$OUT/test-classes" "$FIX_DIR"
PASS=$(cat "$KEYSTORE_DIR/keystore-password.txt")

echo "== Tes: kompilasi harness =="
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
    -bootclasspath "$ANDROID_JAR" \
    -cp "$OUT/classes" -d "$OUT/test-classes" \
    "$SRC_DIR"/test/TestClone.java "$SRC_DIR"/test/TestMemory.java \
    "$SRC_DIR"/test/TestSplit.java

CP="$OUT/classes:$OUT/test-classes"

run_verify() {
    local apk="$1" label="$2"
    echo "-- verifikasi: $label"
    "$BT/apksigner" verify "$apk" || { echo "FAIL: apksigner verify $label"; exit 1; }
    "$BT/aapt" dump badging "$apk" | head -3
    "$BT/zipalign" -c 4 "$apk" || { echo "FAIL: zipalign $label"; exit 1; }
    echo "OK: $label"
}

if [ ! -f "$FC_APK" ]; then
    echo "PERINGATAN: $FC_APK tidak ada — semua tes harness dilewati."
    echo "(Bukan kegagalan build; jalankan lagi kalau APK donor tersedia.)"
    exit 0
fi

echo "== Tes 1: TestClone (APK kecil) =="
java -cp "$CP" id.arul.appcloner.engine.TestClone \
    "$FC_APK" id.arul.fastcharge id.arul.fastcharge2 "guru" \
    "$FIX_DIR/fc2-test.apk" "$KEYSTORE_DIR/release.keystore" "$PASS" appcloner "$PASS"
run_verify "$FIX_DIR/fc2-test.apk" "TestClone FastCharge"

echo "== Tes 2: TestMemory (APK besar, heap 64 MB) =="
if command -v python3 >/dev/null 2>&1; then
    python3 - "$FC_APK" "$FIX_DIR/big-60mb.apk" <<'PYEOF'
import sys, zipfile, os, random
src, dst = sys.argv[1], sys.argv[2]
random.seed(42)
big_rand = random.randbytes(40*1024*1024)
big_zero = b'\x00' * (25*1024*1024)
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        if item.filename.startswith('META-INF/'):
            continue
        zout.writestr(item, zin.read(item.filename))
    zout.writestr(zipfile.ZipInfo('assets/big-random.bin'), big_rand, compress_type=zipfile.ZIP_STORED)
    zout.writestr(zipfile.ZipInfo('assets/big-zeros.bin'), big_zero, compress_type=zipfile.ZIP_DEFLATED)
    # REGRESI v1.3: entry DEFLATED yang TIDAK bisa dikompresi (data acak) —
    # ini yang menangkap bug buffer Deflater (input/output array yang sama
    # merusak isi ZIP: digest v1 benar tapi konten korup).
    big_rand2 = random.randbytes(20*1024*1024)
    zout.writestr(zipfile.ZipInfo('assets/big-random-deflated.bin'), big_rand2, compress_type=zipfile.ZIP_DEFLATED)
print('fixture besar:', os.path.getsize(dst), 'byte')
PYEOF
    java -Xmx64m -cp "$CP" id.arul.appcloner.engine.TestMemory \
        "$FIX_DIR/big-60mb.apk" id.arul.fastcharge id.arul.fastcharge2 "guru" \
        "$FIX_DIR/big-test.apk" "$KEYSTORE_DIR/release.keystore" "$PASS" appcloner "$PASS"
    run_verify "$FIX_DIR/big-test.apk" "TestMemory APK besar"
else
    echo "PERINGATAN: python3 tidak ada — Tes 2 (memori) dilewati."
fi

echo "== Tes 3: TestSplit (APK split sintetis) =="
java -cp "$CP" id.arul.appcloner.engine.TestSplit \
    "$FC_APK" "$FIX_DIR/split.apk" "$FIX_DIR/split-test.apk" \
    "$KEYSTORE_DIR/release.keystore" "$PASS" appcloner "$PASS"
run_verify "$FIX_DIR/split-test.apk" "TestSplit APK split"

echo "== SEMUA TES HARNESS LOLOS =="
