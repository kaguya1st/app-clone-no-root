package id.arul.appcloner.engine;

import java.io.File;
import java.io.InputStream;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Orkestrator mesin clone — satu alur, tanpa langkah tersembunyi.
 *
 * v1.3 STREAMING (laporan user 2026-12-06 02:47 WIB: clone WhatsApp &
 * Telegram FC berulang-ulang): v1.0–v1.2 memuat SELURUH APK ke RAM
 * berkali-kali (read + build + signV2), puncak heap ~4–5x ukuran APK —
 * untuk base.apk 40–70 MB itu 300+ MB → OutOfMemoryError → FC. Alur
 * v1.3 SATU pass streaming: baca entry dari ZipFile sumber → patch
 * (hanya manifest + arsc yang kecil yang ditahan di RAM) → tulis
 * langsung ke file ZIP sementara → tanda tangan v1 dari digest yang
 * dikumpulkan saat streaming → tanda tangan v2 dengan digest + rakit
 * streaming dari file. Puncak RAM ~20 MB (1 entry terkompresi transien
 * + manifest/arsc), tidak peduli ukuran APK. DIBUKTIKAN test/TestMemory:
 * APK 42 MB (68 MB uncompressed) selesai dengan -Xmx64m, sedangkan
 * kode v1.2 OOM di langkah baca dengan -Xmx128m.
 *
 * Alur:
 *  1. Stream semua entry APK target (buang META-INF/ = signature lama).
 *  2. Patch binary AndroidManifest.xml (package, komponen, authorities, label).
 *  3. Patch nama package di resources.arsc (kalau ada).
 *  4. Tanda tangan v1 (MANIFEST.MF + CLONER.SF + CLONER.RSA) — masuk ZIP.
 *  5. Bangun ZIP dengan alignment 4-byte (zipalign) — terjadi selama streaming.
 *  6. Tanda tangan v2 (APK Signing Block) — digest + rakit streaming dari file.
 *  7. Tulis APK clone.
 *
 * Semua langkah berjalan di thread pemanggil — pemanggil (Activity) WAJIB
 * menjalankannya di thread worker (anr-audit-and-fix: jangan blokir UI)
 * dan menangkap Throwable (termasuk OutOfMemoryError) supaya kegagalan
 * jadi pesan error, BUKAN force close.
 */
public class CloneEngine {

    public interface ProgressListener {
        void onProgress(String step);
    }

    public static class Result {
        public String oldPackage;
        public String newPackage;
        public String newLabel;
        public File outputApk;
        public ManifestPatcher.Report manifestReport;
        public boolean arscPatched;
        public boolean arscPresent;
        public long inputSize;
        public long outputSize;
        public long elapsedMs;
    }

    public static Result cloneApk(File inputApk, String oldPackage, String newPackage,
                                  String newLabel, File outputApk,
                                  PrivateKey key, X509Certificate cert,
                                  ProgressListener listener) throws Exception {
        return cloneApk(inputApk, oldPackage, newPackage, newLabel, outputApk,
                key, cert, listener, false);
    }

    public static Result cloneApk(File inputApk, String oldPackage, String newPackage,
                                  String newLabel, File outputApk,
                                  PrivateKey key, X509Certificate cert,
                                  ProgressListener listener,
                                  boolean compatMode) throws Exception {
        long t0 = System.currentTimeMillis();
        Result res = new Result();
        res.oldPackage = oldPackage;
        res.newPackage = newPackage;
        res.newLabel = newLabel;
        res.outputApk = outputApk;
        res.inputSize = inputApk.length();

        // File ZIP sementara (tanpa signing block) — dihapus di finally.
        // Pastikan direktori output ada (di aplikasi dibuat oleh pemanggil,
        // tapi jangan gagal dengan FileNotFoundException mentah kalau belum).
        File parentDir = outputApk.getParentFile();
        if (parentDir != null) parentDir.mkdirs();
        File tmpFile = new File(parentDir, outputApk.getName() + ".tmp");
        ZipFile zf = new ZipFile(inputApk);
        ApkZip.ZipWriter writer = null;
        try {
            progress(listener, "[1/6] Membaca APK target (" + oldPackage + ") — streaming...");
            writer = new ApkZip.ZipWriter(tmpFile);
            List<ApkZip.EntryMeta> metas = new ArrayList<ApkZip.EntryMeta>();
            java.util.Set<String> seenEntries = new java.util.HashSet<String>();
            boolean manifestFound = false;
            boolean arscFound = false;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                // v1.4: HANYA file signature lama yang dibuang. v1.0-1.3
                // membuang SEMUA META-INF/ termasuk META-INF/services/*
                // (ServiceLoader) dan META-INF/*.version library -> clone
                // banyak aplikasi FC saat dibuka (NoClassDefFound /
                // ServiceConfigurationError). File lain dipertahankan.
                if (isSignatureFile(name)) continue;
                if (!seenEntries.add(name)) continue; // entry duplikat: ambil pertama
                InputStream in = zf.getInputStream(e);
                try {
                    if (name.equals("AndroidManifest.xml")) {
                        // 2. Patch manifest (kecil — ditahan di RAM).
                        progress(listener, "[2/6] Patch AndroidManifest.xml...");
                        byte[] data = readAll(in);
                        Axml ax = Axml.parse(data);
                        res.manifestReport = ManifestPatcher.patch(
                                ax, oldPackage, newPackage, newLabel, compatMode);
                        metas.add(writer.writeBytes(name, e.getMethod(),
                                e.getTime(), ax.serialize()));
                        manifestFound = true;
                        progress(listener, "      " + res.manifestReport);
                    } else if (name.equals("resources.arsc")) {
                        // 3. Patch resources.arsc (kecil — ditahan di RAM).
                        progress(listener, "[3/6] Patch resources.arsc...");
                        byte[] data = readAll(in);
                        byte[] patched = data.clone();
                        res.arscPatched = ArscPatcher.patchPackageName(
                                patched, oldPackage, newPackage);
                        metas.add(writer.writeBytes(name, e.getMethod(), e.getTime(),
                                res.arscPatched ? patched : data));
                        arscFound = true;
                        progress(listener, "      resources.arsc: "
                                + (res.arscPatched ? "package di-patch"
                                        : "package tidak ditemukan (dilewati)"));
                    } else if (e.getMethod() == ZipEntry.STORED
                            || isNativeLib(name)) {
                        // v1.5: SEMUA lib/**/*.so dipaksa STORED. Chromium
                        // (Quetta) menyimpan crashpad handler .so DEFLATED;
                        // extractNativeLibs=false + satu .so terkompresi =
                        // INSTALL_FAILED_INVALID_APK res=-2. CRC+ukuran
                        // uncompressed tersedia dari ZipEntry sumber.
                        // Streaming mentah — tanpa salinan di RAM.
                        metas.add(writer.writeStored(name, e.getTime(), in,
                                e.getSize(), e.getCrc()));
                    } else {
                        // Streaming + kompresi ulang satu entry (transien).
                        metas.add(writer.writeDeflated(name, e.getTime(), in));
                    }
                } finally {
                    try { in.close(); } catch (Exception ignored) {}
                }
            }
            if (!manifestFound) {
                throw new Exception("AndroidManifest.xml tidak ditemukan di APK");
            }
            res.arscPresent = arscFound;
            if (!arscFound) {
                progress(listener, "[3/6] resources.arsc tidak ada — dilewati.");
            }

            // 4. Tanda tangan v1 (JAR) — dari digest yang sudah dikumpulkan.
            progress(listener, "[4/6] Tanda tangan v1 (JAR)...");
            ApkSigner.V1Files v1 = ApkSigner.signV1(metas, key, cert);
            long now = System.currentTimeMillis();
            writer.writeBytes("META-INF/MANIFEST.MF", ZipEntry.DEFLATED, now,
                    v1.manifestBytes);
            writer.writeBytes("META-INF/CLONER.SF", ZipEntry.DEFLATED, now,
                    v1.sfBytes);
            writer.writeBytes("META-INF/CLONER.RSA", ZipEntry.DEFLATED, now,
                    v1.rsaBytes);

            // 5. Selesaikan ZIP (central directory + EOCD) — sudah
            //    ter-align 4-byte selama streaming.
            progress(listener, "[5/6] Membangun ZIP (alignment 4-byte)...");
            writer.finish();
            int cdOffset = writer.cdOffset();
            int cdSize = writer.cdSize();
            int entryCount = writer.entryCount();
            writer.close();
            writer = null;
            progress(listener, "      " + entryCount + " entry, CD di offset "
                    + cdOffset + " (" + cdSize + " byte)");

            // 6. Tanda tangan v2 — digest + rakit streaming dari file.
            progress(listener, "[6/6] Tanda tangan v2 (APK Signing Block)...");
            ApkSigner.signV2File(tmpFile, cdOffset, cdSize, key, cert, outputApk);
        } finally {
            if (writer != null) {
                try { writer.close(); } catch (Exception ignored) {}
            }
            try { zf.close(); } catch (Exception ignored) {}
            // File sementara selalu dibersihkan (sukses maupun gagal).
            if (tmpFile.exists() && !tmpFile.delete()) {
                tmpFile.deleteOnExit();
            }
        }
        res.outputSize = outputApk.length();
        res.elapsedMs = System.currentTimeMillis() - t0;
        progress(listener, "Selesai: " + res.outputSize + " byte dalam " + res.elapsedMs + " ms");
        return res;
    }

    static boolean isNativeLib(String name) {
        return name.startsWith("lib/") && name.endsWith(".so");
    }

    /** File signature JAR lama yang wajib dibuang sebelum re-sign. */
    static boolean isSignatureFile(String name) {
        if (!name.startsWith("META-INF/")) return false;
        String rest = name.substring("META-INF/".length());
        if (rest.indexOf('/') >= 0) return false; // services/ dll dipertahankan
        String up = rest.toUpperCase(java.util.Locale.US);
        return up.equals("MANIFEST.MF") || up.endsWith(".SF")
                || up.endsWith(".RSA") || up.endsWith(".DSA")
                || up.endsWith(".EC") || up.startsWith("SIG-");
    }

    /** Baca stream kecil sampai habis (hanya untuk manifest/arsc). */
    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void progress(ProgressListener l, String s) {
        if (l != null) l.onProgress(s);
    }

    /** Validasi nama package (aturan Android: segmen huruf/angka/_ diawali huruf). */
    public static boolean isValidPackageName(String pkg) {
        if (pkg == null || pkg.length() == 0 || pkg.length() > 255) return false;
        if (pkg.startsWith(".") || pkg.endsWith(".")) return false;
        String[] parts = pkg.split("\\.", -1);
        for (String p : parts) {
            if (p.length() == 0) return false;
            char c0 = p.charAt(0);
            if (!Character.isLetter(c0) && c0 != '_') return false;
            for (int i = 1; i < p.length(); i++) {
                char c = p.charAt(i);
                if (!Character.isLetterOrDigit(c) && c != '_') return false;
            }
        }
        return true;
    }
}
