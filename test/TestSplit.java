package id.arul.appcloner.engine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Harness uji SPLIT APK (bukan bagian APK): membuktikan mesin clone
 * v1.3 bisa mem-patch manifest SPLIT (minimal, tanpa komponen) —
 * persis bentuk manifest split config WhatsApp/Telegram
 * (package + split + application kosong).
 *
 * Cara kerja: bangun manifest split biner MINIMAL dengan emitter AXML
 * tulis tangan (string pool UTF-8 + namespace android + elemen manifest
 * [package, split] + elemen application [android:hasCode=false]),
 * bungkus jadi APK split bersama resources.arsc asli + satu dummy .so,
 * lalu clone dan verifikasi package hasil + atribut split tetap ada.
 *
 * Pakai: java TestSplit <apk-donor-arsc> <apk-split-keluar> <apk-clone-keluar>
 *        <keystore> <storepass> <alias> <keypass>
 *   donor: APK asli yang resources.arsc-nya dipakai (mis. FastCharge v1.6)
 */
public class TestSplit {

    private static final String OLD_PKG = "id.arul.fastcharge";
    private static final String NEW_PKG = "id.arul.fastcharge2";
    private static final String SPLIT_NAME = "config.arm64_v8a";

    public static void main(String[] args) throws Exception {
        if (args.length != 7) {
            System.out.println("Pakai: TestSplit <apk-donor> <apk-split-keluar>"
                    + " <apk-clone-keluar> <keystore> <storepass> <alias> <keypass>");
            System.exit(2);
        }
        String donorApk = args[0];
        String splitApk = args[1];
        String cloneApk = args[2];
        String ksPath = args[3];
        String ksPass = args[4];
        String alias = args[5];
        String keyPass = args[6];

        // 1. Bangun APK split sintetis.
        byte[] manifest = buildSplitManifest();
        byte[] arsc = null;
        ZipFile donor = new ZipFile(donorApk);
        try {
            Enumeration<? extends ZipEntry> en = donor.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.getName().equals("resources.arsc")) {
                    java.io.InputStream in = donor.getInputStream(e);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    in.close();
                    arsc = bos.toByteArray();
                }
            }
        } finally {
            donor.close();
        }
        if (arsc == null) throw new Exception("resources.arsc tidak ada di donor");
        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(splitApk));
        try {
            ZipEntry m = new ZipEntry("AndroidManifest.xml");
            m.setMethod(ZipEntry.DEFLATED);
            zos.putNextEntry(m);
            zos.write(manifest);
            zos.closeEntry();
            ZipEntry a = new ZipEntry("resources.arsc");
            a.setMethod(ZipEntry.STORED);
            a.setSize(arsc.length);
            a.setCrc(crc32(arsc));
            zos.putNextEntry(a);
            zos.write(arsc);
            zos.closeEntry();
            // v1.5 regresi Quetta: .so DEFLATED (crashpad handler) +
            // extractNativeLibs=false = res=-2. Clone wajib STORED.
            ZipEntry so = new ZipEntry("lib/arm64-v8a/libdummy.so");
            so.setMethod(ZipEntry.DEFLATED);
            byte[] dummy = new byte[1024];
            for (int i = 0; i < dummy.length; i++) dummy[i] = (byte) (i & 0xFF);
            zos.putNextEntry(so);
            zos.write(dummy);
            zos.closeEntry();
        } finally {
            zos.close();
        }
        System.out.println("Split APK sintetis: " + splitApk
                + " (" + new File(splitApk).length() + " byte)");

        // 2. Clone APK split itu.
        KeyStore ks = KeyStore.getInstance("JKS");
        FileInputStream fis = new FileInputStream(ksPath);
        try {
            ks.load(fis, ksPass.toCharArray());
        } finally {
            fis.close();
        }
        PrivateKey key = (PrivateKey) ks.getKey(alias, keyPass.toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);

        CloneEngine.Result r = CloneEngine.cloneApk(
                new File(splitApk), OLD_PKG, NEW_PKG, "guru", new File(cloneApk),
                key, cert,
                new CloneEngine.ProgressListener() {
                    @Override
                    public void onProgress(String step) {
                        System.out.println(step);
                    }
                });
        System.out.println("Clone split selesai: " + r.outputSize + " byte");

        // 3. Verifikasi manifest hasil: package baru + atribut split utuh.
        ZipFile zf = new ZipFile(cloneApk);
        try {
            ZipEntry me = zf.getEntry("AndroidManifest.xml");
            if (me == null) throw new Exception("AndroidManifest.xml hilang di clone");
            java.io.InputStream in = zf.getInputStream(me);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            Axml ax = Axml.parse(bos.toByteArray());
            String pkg = ax.getPackage();
            System.out.println("Package hasil: " + pkg);
            if (!NEW_PKG.equals(pkg)) {
                throw new Exception("FAIL: package hasil " + pkg + " != " + NEW_PKG);
            }
            Axml.Element manifestEl = ax.manifestElement();
            Axml.Attr split = manifestEl.findAttr(ax, "split", null);
            if (split == null || !SPLIT_NAME.equals(split.stringValue(ax))) {
                throw new Exception("FAIL: atribut split hilang/berubah di clone");
            }
            System.out.println("Atribut split hasil: " + split.stringValue(ax));
            ZipEntry soOut = zf.getEntry("lib/arm64-v8a/libdummy.so");
            if (soOut == null) throw new Exception("FAIL: entry .so hilang");
            if (soOut.getMethod() != ZipEntry.STORED)
                throw new Exception("FAIL: .so tidak STORED di clone");
            // extractNativeLibs wajib true sesudah patch
            boolean enlTrue = false;
            for (Axml.Element el2 : ax.getElements())
                if (el2.name.equals("application")) {
                    Axml.Attr a2 = el2.findAttr(ax, "extractNativeLibs",
                            "http://schemas.android.com/apk/res/android");
                    if (a2 != null && a2.data != 0) enlTrue = true;
                }
            if (!enlTrue) throw new Exception("FAIL: extractNativeLibs bukan true");
            System.out.println(".so STORED + extractNativeLibs=true OK");
        } finally {
            zf.close();
        }
        // Offset data .so wajib kelipatan 16384 (bug v1.4 meleset 4 byte)
        byte[] raw = java.nio.file.Files.readAllBytes(new File(cloneApk).toPath());
        String needle = "lib/arm64-v8a/libdummy.so";
        boolean aligned = false;
        for (int i = 0; i + 30 < raw.length; i++) {
            if (raw[i]==0x50 && raw[i+1]==0x4B && raw[i+2]==3 && raw[i+3]==4) {
                int nl = (raw[i+26]&0xFF)|((raw[i+27]&0xFF)<<8);
                int xl = (raw[i+28]&0xFF)|((raw[i+29]&0xFF)<<8);
                if (i+30+nl <= raw.length && needle.equals(
                        new String(raw, i+30, nl, "UTF-8"))) {
                    long dataOff = (long)i + 30 + nl + xl;
                    System.out.println("Offset data .so: " + dataOff);
                    if (dataOff % 16384 != 0)
                        throw new Exception("FAIL: .so tidak 16K-aligned: "+dataOff);
                    aligned = true;
                }
            }
        }
        if (!aligned) throw new Exception("FAIL: local header .so tidak ketemu");
        System.out.println("PASS: split + native libs v1.5 (STORED, 16K-aligned, extract=true)");
    }

    private static long crc32(byte[] data) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(data);
        return c.getValue();
    }

    // ---- emitter AXML minimal (manifest split) ----

    private static final int TYPE_STRING_POOL = 0x0001;
    private static final int TYPE_RESOURCE_MAP = 0x0180;
    private static final int TYPE_START_NAMESPACE = 0x0100;
    private static final int TYPE_END_NAMESPACE = 0x0101;
    private static final int TYPE_START_ELEMENT = 0x0102;
    private static final int TYPE_END_ELEMENT = 0x0103;
    private static final int VAL_STRING = 0x03;
    private static final int VAL_INT_DEC = 0x10;
    private static final int VAL_INT_BOOLEAN = 0x12;

    /** Manifest split minimal: package + split + application[hasCode=false]. */
    private static byte[] buildSplitManifest() throws Exception {
        String[] pool = new String[]{
                "manifest", "package", OLD_PKG, "split", SPLIT_NAME,
                "application", "android",
                "http://schemas.android.com/apk/res/android", "hasCode",
                // uses-sdk (supaya apksigner tidak memverifikasi untuk API 1):
                "uses-sdk", "minSdkVersion", "targetSdkVersion", "extractNativeLibs"
        };
        ByteArrayOutputStream file = new ByteArrayOutputStream();

        // Header file: type 0x0003, headerSize 8, size (diisi belakangan).
        writeU16(file, 0x0003);
        writeU16(file, 8);
        writeU32(file, 0); // placeholder ukuran file

        // String pool (UTF-8, flags 0x100).
        ByteArrayOutputStream poolData = new ByteArrayOutputStream();
        java.util.List<Integer> offsets = new java.util.ArrayList<Integer>();
        for (String s : pool) {
            offsets.add(poolData.size());
            byte[] b = s.getBytes("UTF-8");
            writeLen8(poolData, s.length()); // panjang UTF-16 (== chars di sini)
            writeLen8(poolData, b.length);   // panjang byte UTF-8
            poolData.write(b);
        }
        ByteArrayOutputStream poolChunk = new ByteArrayOutputStream();
        writeU16(poolChunk, TYPE_STRING_POOL);
        writeU16(poolChunk, 28);
        // Pad chunk string pool ke kelipatan 4 byte — aapt menolak chunk
        // yang ukurannya bukan kelipatan 4 ("not on an integer boundary").
        // Ukuran yang ditulis di header SUDAH termasuk padding.
        int poolPad = (4 - ((28 + 4 * pool.length + poolData.size()) % 4)) % 4;
        int poolSize = 28 + 4 * pool.length + poolData.size() + poolPad;
        writeU32(poolChunk, poolSize);
        writeU32(poolChunk, pool.length); // stringCount
        writeU32(poolChunk, 0);          // styleCount
        writeU32(poolChunk, 0x100);      // flags UTF-8
        writeU32(poolChunk, 28 + 4 * pool.length); // stringsStart
        writeU32(poolChunk, 0);          // stylesStart
        for (int off : offsets) writeU32(poolChunk, off);
        poolChunk.write(poolData.toByteArray());
        for (int i = 0; i < poolPad; i++) poolChunk.write(0);
        file.write(poolChunk.toByteArray());

        // Resource map (type 0x0180): satu u32 resource ID per string di
        // pool (0 = bukan atribut resource). aapt/apksigner mengenali
        // android:minSdkVersion & targetSdkVersion LEWAT resource ID-nya
        // (0x0101020C / 0x01010270), bukan lewat nama — tanpa map ini
        // minSdk terbaca 1 dan v1 SHA-256 ditolak ("not supported on API
        // 9-17"). Manifest split asli (bundletool) selalu punya map ini.
        ByteArrayOutputStream mapChunk = new ByteArrayOutputStream();
        writeU16(mapChunk, TYPE_RESOURCE_MAP);
        writeU16(mapChunk, 8);
        writeU32(mapChunk, 8 + 4 * pool.length);
        for (int i = 0; i < pool.length; i++) {
            int resId = 0;
            if (i == 10) resId = 0x0101020C; // android:minSdkVersion
            if (i == 11) resId = 0x01010270; // android:targetSdkVersion
            if (i == 12) resId = 0x010104EA; // android:extractNativeLibs
            writeU32(mapChunk, resId);
        }
        file.write(mapChunk.toByteArray());

        // Start namespace: android.
        writeChunkHeader(file, TYPE_START_NAMESPACE, 24);
        writeU32(file, 0); // lineNumber
        writeU32(file, 0xFFFFFFFF); // comment
        writeU32(file, 6); // prefix "android"
        writeU32(file, 7); // uri android

        // Start element "manifest" + 2 atribut (package, split).
        ByteArrayOutputStream el = new ByteArrayOutputStream();
        writeU16(el, TYPE_START_ELEMENT);
        writeU16(el, 16);
        writeU32(el, 36 + 2 * 20);
        writeU32(el, 0); // lineNumber
        writeU32(el, 0xFFFFFFFF); // comment
        writeU32(el, 0xFFFFFFFF); // nsIdx (tidak ada)
        writeU32(el, 0); // nameIdx "manifest"
        writeU16(el, 20); // attributeStart (relatif ke attrExt)
        writeU16(el, 20); // attributeSize
        writeU16(el, 2);  // attributeCount
        writeU16(el, 0);  // idIndex
        writeU16(el, 0);  // classIndex
        writeU16(el, 0);  // styleIndex
        writeAttr(el, 0xFFFFFFFF, 1, 2, VAL_STRING, 2); // package
        writeAttr(el, 0xFFFFFFFF, 3, 4, VAL_STRING, 4); // split
        file.write(el.toByteArray());

        // Start element "uses-sdk" + 2 atribut int (minSdk 21, targetSdk 28)
        // — tanpa ini apksigner memverifikasi untuk API 1 dan menolak
        // v1 SHA-256/RSA (hanya didukung API 18+).
        el = new ByteArrayOutputStream();
        writeU16(el, TYPE_START_ELEMENT);
        writeU16(el, 16);
        writeU32(el, 36 + 2 * 20);
        writeU32(el, 0);
        writeU32(el, 0xFFFFFFFF);
        writeU32(el, 0xFFFFFFFF);
        writeU32(el, 9); // nameIdx "uses-sdk"
        writeU16(el, 20);
        writeU16(el, 20);
        writeU16(el, 2);
        writeU16(el, 0);
        writeU16(el, 0);
        writeU16(el, 0);
        writeAttr(el, 7, 10, 0xFFFFFFFF, VAL_INT_DEC, 21); // android:minSdkVersion
        writeAttr(el, 7, 11, 0xFFFFFFFF, VAL_INT_DEC, 28); // android:targetSdkVersion
        file.write(el.toByteArray());

        // End element "uses-sdk" (langsung sesudah start-nya — nesting XML).
        writeChunkHeader(file, TYPE_END_ELEMENT, 24);
        writeU32(file, 0);
        writeU32(file, 0xFFFFFFFF);
        writeU32(file, 0xFFFFFFFF);
        writeU32(file, 9);

        // Start element "application" + 1 atribut (android:hasCode=false).
        el = new ByteArrayOutputStream();
        writeU16(el, TYPE_START_ELEMENT);
        writeU16(el, 16);
        writeU32(el, 36 + 2 * 20);
        writeU32(el, 0);
        writeU32(el, 0xFFFFFFFF);
        writeU32(el, 0xFFFFFFFF);
        writeU32(el, 5); // nameIdx "application"
        writeU16(el, 20);
        writeU16(el, 20);
        writeU16(el, 2);
        writeU16(el, 0);
        writeU16(el, 0);
        writeU16(el, 0);
        writeAttr(el, 7, 8, 0xFFFFFFFF, VAL_INT_BOOLEAN, 0); // android:hasCode=false
        writeAttr(el, 7, 12, 0xFFFFFFFF, VAL_INT_BOOLEAN, 0); // extractNativeLibs=false
        file.write(el.toByteArray());

        // End element "application" + "manifest".
        writeChunkHeader(file, TYPE_END_ELEMENT, 24);
        writeU32(file, 0);
        writeU32(file, 0xFFFFFFFF);
        writeU32(file, 0xFFFFFFFF);
        writeU32(file, 5);
        writeChunkHeader(file, TYPE_END_ELEMENT, 24);
        writeU32(file, 0);
        writeU32(file, 0xFFFFFFFF);
        writeU32(file, 0xFFFFFFFF);
        writeU32(file, 0);

        // End namespace: android.
        writeChunkHeader(file, TYPE_END_NAMESPACE, 24);
        writeU32(file, 0);
        writeU32(file, 0xFFFFFFFF);
        writeU32(file, 6);
        writeU32(file, 7);

        byte[] out = file.toByteArray();
        // Isi ukuran file di header (offset 4).
        out[4] = (byte) (out.length & 0xFF);
        out[5] = (byte) ((out.length >> 8) & 0xFF);
        out[6] = (byte) ((out.length >> 16) & 0xFF);
        out[7] = (byte) ((out.length >> 24) & 0xFF);
        return out;
    }

    private static void writeChunkHeader(ByteArrayOutputStream out, int type, int size)
            throws Exception {
        writeU16(out, type);
        writeU16(out, 16);
        writeU32(out, size);
    }

    private static void writeAttr(ByteArrayOutputStream out, int ns, int name,
                                  int raw, int dataType, int data) throws Exception {
        writeU32(out, ns);
        writeU32(out, name);
        writeU32(out, raw);
        writeU16(out, 8); // ukuran Res_value
        out.write(0);     // res0
        out.write(dataType);
        writeU32(out, data);
    }

    private static void writeLen8(ByteArrayOutputStream out, int len) throws Exception {
        if (len < 0x80) {
            out.write(len);
        } else {
            out.write(0x80 | (len >> 8));
            out.write(len & 0xFF);
        }
    }

    private static void writeU16(ByteArrayOutputStream out, int v) throws Exception {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, long v) throws Exception {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >> 8) & 0xFF));
        out.write((int) ((v >> 16) & 0xFF));
        out.write((int) ((v >> 24) & 0xFF));
    }
}
