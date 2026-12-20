package id.arul.appcloner;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Simpan otomatis APK clone ke folder Download publik HP (BARU di v1.2,
 * permintaan user 2026-12-06 02:26 WIB) — supaya user bisa install manual
 * dari file manager kalau jalur PackageInstaller gagal.
 *
 * Android 10+ (API 29+): MediaStore Downloads (DISPLAY_NAME + MIME_TYPE
 * + RELATIVE_PATH) — TIDAK butuh izin storage. URI MediaStore yang
 * dikembalikan disimpan di SharedPreferences (per package) supaya tombol
 * "BUKA FILE" bisa membukanya lagi nanti.
 *
 * API <29 (legacy, best-effort): salin langsung ke
 * getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS); kalau gagal
 * (mis. izin), kembalikan gagal dengan jujur — clone di penyimpanan
 * internal tetap ada.
 *
 * Nama file: "<label>-<package>.apk" (label disanitasi), mis.
 * "saviloid-com.facebook.aura2.apk" — mudah dikenali di Download.
 *
 * Catatan kompilasi: MediaStore.Downloads + kolom RELATIVE_PATH /
 * IS_PENDING baru ada di API 29, sedangkan compileSdk proyek ini 28 —
 * jadi dipakai URI literal "content://media/external/downloads" dan
 * nama kolom literal ("relative_path" / "is_pending").
 */
public final class DownloadExport {

    private static final String PREFS = "app_cloner_downloads";
    private static final String MIME_APK = "application/vnd.android.package-archive";
    private static final String DOWNLOADS_URI = "content://media/external/downloads";

    public static class Result {
        public final boolean ok;
        public final String fileName;
        public final String uriString;
        public final String error;

        public Result(boolean ok, String fileName, String uriString, String error) {
            this.ok = ok;
            this.fileName = fileName;
            this.uriString = uriString;
            this.error = error;
        }
    }

    private DownloadExport() {}

    /** Nama file di Download: "<label>-<package>.apk", disanitasi. */
    public static String downloadFileName(String label, String packageName) {
        String base = (label == null) ? "" : label.trim();
        base = base.replaceAll("[^A-Za-z0-9._-]+", "-");
        base = base.replaceAll("^[-.]+|[-.]+$", "");
        if (base.length() == 0) base = "clone";
        if (base.length() > 60) base = base.substring(0, 60);
        return base + "-" + packageName + ".apk";
    }

    /** Salin APK clone ke folder Download publik. */
    public static Result saveToDownloads(Context ctx, File apkFile,
                                         String label, String packageName) {
        if (apkFile == null || !apkFile.exists()) {
            return new Result(false, null, null, "file clone tidak ditemukan");
        }
        String fileName = downloadFileName(label, packageName);
        if (Build.VERSION.SDK_INT >= 29) {
            return saveViaMediaStore(ctx, apkFile, fileName, packageName);
        }
        return saveViaLegacyFile(ctx, apkFile, fileName, packageName);
    }

    private static Result saveViaMediaStore(Context ctx, File apkFile,
                                            String fileName, String packageName) {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        v.put(MediaStore.MediaColumns.MIME_TYPE, MIME_APK);
        v.put("relative_path", Environment.DIRECTORY_DOWNLOADS);
        v.put("is_pending", 1);
        Uri itemUri = null;
        try {
            itemUri = cr.insert(Uri.parse(DOWNLOADS_URI), v);
            if (itemUri == null) {
                return new Result(false, fileName, null,
                        "MediaStore menolak insert ke Download");
            }
            OutputStream out = cr.openOutputStream(itemUri);
            if (out == null) {
                cr.delete(itemUri, null, null);
                return new Result(false, fileName, null,
                        "tidak bisa membuka stream Download");
            }
            copyBytes(apkFile, out);
            ContentValues done = new ContentValues();
            done.put("is_pending", 0);
            cr.update(itemUri, done, null, null);
            store(ctx, packageName, itemUri.toString(), fileName);
            return new Result(true, fileName, itemUri.toString(), null);
        } catch (Exception e) {
            if (itemUri != null) {
                try { cr.delete(itemUri, null, null); } catch (Exception ignored) {}
            }
            return new Result(false, fileName, null,
                    e.getMessage() != null ? e.getMessage() : "gagal tulis Download");
        }
    }

    private static Result saveViaLegacyFile(Context ctx, File apkFile,
                                            String fileName, String packageName) {
        try {
            File dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) {
                return new Result(false, fileName, null,
                        "folder Download tidak ditemukan");
            }
            dir.mkdirs();
            File out = new File(dir, fileName);
            copyToFile(apkFile, out);
            // Buka file Download lama: pakai URI FileProvider dari salinan
            // internal (file:// tidak boleh dipakai di API 24+).
            Uri openUri = CloneFileProvider.uriForFile(ctx, apkFile);
            store(ctx, packageName, openUri.toString(), fileName);
            return new Result(true, fileName, openUri.toString(), null);
        } catch (Exception e) {
            return new Result(false, fileName, null,
                    e.getMessage() != null ? e.getMessage() : "gagal tulis Download");
        }
    }

    private static void copyBytes(File src, OutputStream out) throws Exception {
        InputStream in = new FileInputStream(src);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    private static void copyToFile(File src, File dst) throws Exception {
        FileOutputStream out = new FileOutputStream(dst);
        try {
            copyBytes(src, out);
        } finally {
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    private static void store(Context ctx, String packageName,
                              String uriString, String fileName) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(packageName, uriString + "\t" + fileName)
                .apply();
    }

    /** URI file Download untuk satu clone (null kalau belum pernah disimpan). */
    public static Uri getDownloadUri(Context ctx, String packageName) {
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(packageName, null);
        if (raw == null) return null;
        String[] p = raw.split("\t", -1);
        if (p.length < 1 || p[0].length() == 0) return null;
        try {
            return Uri.parse(p[0]);
        } catch (Exception e) {
            return null;
        }
    }

    /** Nama file di Download untuk satu clone (null kalau belum disimpan). */
    public static String getDownloadFileName(Context ctx, String packageName) {
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(packageName, null);
        if (raw == null) return null;
        String[] p = raw.split("\t", -1);
        if (p.length < 2 || p[1].length() == 0) return null;
        return p[1];
    }

    /** Hapus jejak Download untuk satu clone (dipakai saat hapus dari daftar). */
    public static void forget(Context ctx, String packageName) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(packageName)
                .apply();
    }
}
