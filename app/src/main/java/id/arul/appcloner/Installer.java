package id.arul.appcloner;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Jalur install clone lewat PackageInstaller — DIPAKAI BERSAMA oleh
 * CloneSetupActivity (tombol INSTALL di hasil clone + auto-install clone
 * pertama) dan ClonesActivity (tombol INSTALL untuk clone yang tercatat
 * tapi belum ter-install, mis. "saviloid" dari v1.0).
 *
 * BUG v1.0/v1.1 (laporan user 2026-12-06 02:17 + 02:26 WIB, screenshot):
 * clone berhasil dibuat tapi install "gagal" dengan status -1, padahal
 * user sudah mengizinkan "Install unknown apps". Akar masalahnya —
 * DIBUKTIKAN dari kode + dokumentasi Android, bukan tebakan:
 *
 * 1. v1.0/v1.1 membuat PendingIntent receiver status dengan
 *    FLAG_IMMUTABLE. Sistem mengisi EXTRA_STATUS + EXTRA_INTENT lewat
 *    fill-in Intent di IntentSender, dan fill-in itu DIABAIKAN untuk
 *    PendingIntent IMMUTABLE di Android 12+ (contoh resmi PackageInstaller
 *    memakai FLAG_MUTABLE untuk receiver ini). Akibatnya receiver hanya
 *    menerima intent dasar: getIntExtra(EXTRA_STATUS, -1) default -1
 *    (= STATUS_PENDING_USER_ACTION) dan EXTRA_INTENT null — persis log
 *    user v1.1: "[!] sistem meminta konfirmasi tapi tidak membawa layar
 *    install". Perbaikan v1.2: FLAG_MUTABLE (nilai literal 0x02000000
 *    supaya tetap kompilasi dengan compileSdk 28; di API <31 bit ini
 *    diabaikan) + intent dibuat EKSPLISIT (setPackage) karena Android
 *    14+ menolak PendingIntent MUTABLE dengan intent implisit.
 *
 * 2. Jalur fallback (BARU di v1.2): kalau EXTRA_INTENT tetap null atau
 *    peluncurannya gagal, LANGSUNG install lewat ACTION_VIEW dengan URI
 *    FileProvider (CloneFileProvider) ke file APK clone — jalur klasik
 *    yang andal memunculkan layar install sistem. Tidak ada lagi pesan
 *    "ketuk INSTALL lagi" yang berulang tanpa perubahan.
 *
 * Alur yang benar (AOSP): commit -> broadcast STATUS_PENDING_USER_ACTION
 * (membawa EXTRA_INTENT) -> app meluncurkan EXTRA_INTENT -> user ketuk
 * Install / Batal di layar sistem -> sistem mengirim broadcast final
 * STATUS_SUCCESS atau STATUS_FAILURE_* ke receiver yang sama.
 */
public final class Installer {

    public static final String ACTION_INSTALL_RESULT =
            "id.arul.appcloner.INSTALL_RESULT";

    /**
     * PendingIntent.FLAG_MUTABLE (API 31+, nilai 0x02000000). Nilai
     * literal dipakai supaya kode tetap kompilasi dengan compileSdk 28;
     * di API <31 bit ini diabaikan sistem. WAJIB MUTABLE untuk receiver
     * status install (lihat penjelasan di atas) — IMMUTABLE membuat
     * sistem tidak bisa mengisi EXTRA_STATUS + EXTRA_INTENT.
     */
    private static final int FLAG_MUTABLE = 0x02000000;

    /** Callback log sederhana supaya pemanggil bisa mengisi terminal log / status. */
    public interface Log {
        void line(String s);
    }

    private Installer() {}

    /** Penjelasan status install dalam Bahasa Indonesia. */
    public static String statusText(int status) {
        switch (status) {
            case PackageInstaller.STATUS_SUCCESS:
                return "berhasil ter-install";
            case PackageInstaller.STATUS_PENDING_USER_ACTION:
                return "menunggu konfirmasi user di layar install sistem";
            case PackageInstaller.STATUS_FAILURE:
                return "gagal (alasan umum dari sistem)";
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "gagal — diblokir (\"Install unknown apps\" belum diizinkan "
                        + "untuk cloner, atau device admin memblokir install)";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "gagal — konflik (package sudah ter-install dengan "
                        + "signature lain, atau versi lama; hapus dulu yang lama)";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "gagal — tidak kompatibel (minSdk / ABI / arsitektur "
                        + "tidak cocok dengan HP ini)";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "gagal — APK tidak valid (file rusak / manifest tidak valid)";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "gagal — penyimpanan HP penuh";
            default:
                return "gagal — status tidak dikenal (" + status + ")";
        }
    }

    /**
     * Pastikan cloner boleh meminta install. Kalau belum, arahkan user ke
     * Settings "Install unknown apps" dan kembalikan false.
     */
    public static boolean ensureInstallPermission(Activity activity, Log log) {
        if (activity.getPackageManager().canRequestPackageInstalls()) return true;
        if (log != null) {
            log.line("[!] izinkan dulu \"Install unknown apps\" untuk cloner.");
        }
        Toast.makeText(activity,
                "Izinkan \"Install unknown apps\" untuk App Cloner dulu",
                Toast.LENGTH_LONG).show();
        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
        i.setData(Uri.parse("package:" + activity.getPackageName()));
        activity.startActivity(i);
        return false;
    }

    /** File APK clone di penyimpanan internal (satu-satunya sumber install). */
    public static File cloneApkFile(Context ctx, String packageName) {
        return new File(new File(ctx.getFilesDir(), "clones"), packageName + ".apk");
    }

    /**
     * Semua file APK satu clone: base + split yang masih ada di disk
     * (base dulu, lalu split — urutan ini yang ditulis ke session).
     */
    public static java.util.List<File> cloneFilesForRecord(
            Context ctx, CloneStore.CloneRecord rec) {
        java.util.List<File> out = new java.util.ArrayList<File>();
        File base = cloneApkFile(ctx, rec.packageName);
        if (base.exists()) out.add(base);
        if (rec.splitFiles != null) {
            File dir = new File(ctx.getFilesDir(), "clones");
            for (String f : rec.splitFiles) {
                if (f == null || f.length() == 0) continue;
                File split = new File(dir, f);
                if (split.exists()) out.add(split);
            }
        }
        return out;
    }

    /**
     * Install satu clone dari record-nya (base + split kalau ada) lewat
     * satu session PackageInstaller. Dipakai CloneSetupActivity +
     * ClonesActivity.
     */
    public static boolean installRecord(Activity activity,
                                        CloneStore.CloneRecord rec, Log log) {
        java.util.List<File> apks = cloneFilesForRecord(activity, rec);
        if (apks.isEmpty()) {
            if (log != null) {
                log.line("[ERROR] file clone tidak ditemukan: " + rec.packageName
                        + " — buat ulang clone ini.");
            }
            Toast.makeText(activity, "File clone tidak ditemukan — buat ulang clone ini.",
                    Toast.LENGTH_LONG).show();
            return false;
        }
        return installMultiple(activity, rec.packageName, apks, log);
    }

    /**
     * Install satu clone: tulis APK ke session PackageInstaller lalu commit.
     * Mengembalikan true kalau commit berhasil dikirim. Hasil akhir datang
     * lewat broadcast ACTION_INSTALL_RESULT — tangani dengan handleStatus().
     *
     * PendingIntent status WAJIB MUTABLE + intent EKSPLISIT (lihat
     * penjelasan di atas) — kalau tidak, Android 12+ mengabaikan fill-in
     * status dari sistem dan Android 14+ menolak getBroadcast().
     */
    public static boolean install(Activity activity, String packageName, Log log) {
        File apk = cloneApkFile(activity, packageName);
        if (!apk.exists()) {
            if (log != null) {
                log.line("[ERROR] file clone tidak ditemukan: " + packageName
                        + " — buat ulang clone ini.");
            }
            Toast.makeText(activity, "File clone tidak ditemukan — buat ulang clone ini.",
                    Toast.LENGTH_LONG).show();
            return false;
        }
        java.util.List<File> one = new java.util.ArrayList<File>();
        one.add(apk);
        return installMultiple(activity, packageName, one, log);
    }

    /**
     * Install SATU session dengan BANYAK APK (base + semua split) —
     * BARU v1.3. WhatsApp/Telegram memakai split APK (config ABI,
     * densitas, bahasa); clone HANYA base.apk akan FC saat dibuka karena
     * kehilangan native libs + resources config. Semua split HARUS
     * ter-install dalam session yang sama dengan base.
     */
    public static boolean installMultiple(Activity activity, String packageName,
                                          java.util.List<File> apks, Log log) {
        if (apks == null || apks.isEmpty()) {
            if (log != null) {
                log.line("[ERROR] tidak ada file APK untuk " + packageName + ".");
            }
            return false;
        }
        PackageInstaller.Session session = null;
        try {
            PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            int sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);
            byte[] buf = new byte[65536];
            for (int i = 0; i < apks.size(); i++) {
                File apk = apks.get(i);
                String entryName = (i == 0) ? "base" : "split" + i;
                OutputStream out = session.openWrite(entryName, 0, apk.length());
                InputStream in = new FileInputStream(apk);
                try {
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } finally {
                    in.close();
                }
                session.fsync(out);
                out.close();
            }
            Intent intent = new Intent(ACTION_INSTALL_RESULT);
            // EKSPLISIT — wajib untuk PendingIntent MUTABLE di Android 14+.
            intent.setPackage(activity.getPackageName());
            intent.putExtra("clone_package", packageName);
            intent.putExtra("clone_has_splits", apks.size() > 1);
            PendingIntent pi = PendingIntent.getBroadcast(
                    activity, sessionId, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | FLAG_MUTABLE);
            // commit DULU, baru close — commit setelah close melempar
            // IllegalStateException ("Session has been closed").
            session.commit(pi.getIntentSender());
            if (log != null) {
                log.line("$ installer disiapkan untuk " + packageName
                        + " (" + apks.size() + " APK: base"
                        + (apks.size() > 1 ? " + " + (apks.size() - 1) + " split" : "")
                        + ") — menunggu jawaban sistem...");
            }
            return true;
        } catch (Exception e) {
            if (log != null) log.line("[ERROR] install: " + e.getMessage());
            Toast.makeText(activity, "Install gagal: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            return false;
        } finally {
            if (session != null) {
                try { session.close(); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Fallback install klasik: buka file APK clone dengan ACTION_VIEW
     * lewat CloneFileProvider — langsung memunculkan layar install sistem.
     * Dipakai kalau EXTRA_INTENT null / gagal diluncurkan. Mengembalikan
     * true kalau layar installer berhasil dibuka.
     */
    public static boolean installViaFileView(Context ctx, String packageName, Log log) {
        File apk = cloneApkFile(ctx, packageName);
        if (!apk.exists()) {
            if (log != null) {
                log.line("[ERROR] file clone tidak ditemukan: " + packageName
                        + " — buat ulang clone ini.");
            }
            return false;
        }
        try {
            Uri uri = CloneFileProvider.uriForFile(ctx, apk);
            return openApkFile(ctx, uri, log);
        } catch (Exception e) {
            if (log != null) {
                log.line("[GAGAL] fallback installer file: " + e.getMessage());
            }
            return false;
        }
    }

    /**
     * Buka satu file APK (URI content:// apa pun — FileProvider internal
     * atau MediaStore Download) dengan installer sistem. Dipakai fallback
     * install DAN tombol "BUKA FILE" untuk file di Download.
     */
    public static boolean openApkFile(Context ctx, Uri apkUri, Log log) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(apkUri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            if (log != null) {
                log.line("[ERROR] tidak bisa membuka file APK: " + e.getMessage());
            }
            Toast.makeText(ctx, "Tidak bisa membuka file APK: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /**
     * Tangani broadcast hasil commit session. Dipanggil dari receiver tiap
     * activity (CloneSetupActivity + ClonesActivity).
     *
     * @return true kalau status FINAL (sukses / gagal beneran / fallback
     *         juga gagal), false kalau masih menunggu (layar konfirmasi
     *         atau fallback installer berhasil dibuka).
     */
    public static boolean handleStatus(Context ctx, Intent intent, Log log) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        String pkg = intent.getStringExtra("clone_package");
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        // BARU v1.3: clone dengan split TIDAK BOLEH di-install lewat
        // fallback file (hanya base.apk — clone-nya akan FC saat dibuka
        // karena kehilangan native libs/resources config).
        boolean hasSplits = intent.getBooleanExtra("clone_has_splits", false);
        if (pkg == null) pkg = "?";
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // BUKAN gagal: sistem minta konfirmasi user. Coba luncurkan
            // layar konfirmasi yang dibawa callback (Intent.EXTRA_INTENT).
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    ctx.startActivity(confirm);
                    if (log != null) {
                        log.line("$ menunggu konfirmasi user — layar install "
                                + "sistem dibuka untuk " + pkg
                                + ". Ketuk Install di layar itu.");
                    }
                    return false;
                } catch (Exception e) {
                    if (log != null) {
                        log.line("[!] tidak bisa membuka layar konfirmasi: "
                                + e.getMessage()
                                + " — coba fallback installer file...");
                    }
                    // Jatuh ke fallback di bawah (bukan "ketuk INSTALL lagi").
                }
            } else {
                if (log != null) {
                    log.line("[!] sistem meminta konfirmasi tapi tidak membawa "
                            + "layar install — coba fallback installer file...");
                }
            }
            // FALLBACK (v1.2): buka APK clone langsung dengan installer
            // sistem lewat FileProvider. Kalau ini berhasil, layar install
            // muncul dan user tinggal ketuk Install di situ.
            // KECUALI untuk clone bersplit (v1.3): fallback hanya
            // meng-install base.apk — clone-nya akan FC saat dibuka.
            // Lebih baik gagal dengan jelas daripada install clone rusak.
            if (hasSplits) {
                if (log != null) {
                    log.line("[GAGAL] install " + pkg + ": layar konfirmasi "
                            + "tidak bisa dibuka, dan clone ini punya split — "
                            + "fallback file TIDAK dipakai (hanya base.apk yang "
                            + "ter-install, clone bisa FC saat dibuka). "
                            + "Ketuk INSTALL lagi (PackageInstaller) supaya "
                            + "semua split ter-install bersama.");
                }
                Toast.makeText(ctx,
                        "Install gagal: layar konfirmasi tidak bisa dibuka — "
                                + "ketuk INSTALL lagi.",
                        Toast.LENGTH_LONG).show();
                return true;
            }
            boolean opened = installViaFileView(ctx, pkg, log);
            if (opened) {
                if (log != null) {
                    log.line("$ fallback: layar install sistem dibuka lewat "
                            + "installer file untuk " + pkg
                            + " — ketuk Install di layar itu. "
                            + "(Status install tidak terlacak dari jalur ini — "
                            + "cek daftar clone setelah install.)");
                }
                return false;
            }
            if (log != null) {
                log.line("[GAGAL] install " + pkg + ": layar konfirmasi tidak "
                        + "bisa dibuka (PackageInstaller maupun fallback file). "
                        + "Coba install manual dari file di folder Download "
                        + "(tombol BUKA FILE) atau buat ulang clone ini.");
            }
            Toast.makeText(ctx, "Install gagal: layar konfirmasi tidak bisa dibuka.",
                    Toast.LENGTH_LONG).show();
            return true;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            if (log != null) log.line("[OK] ter-install: " + pkg);
            Toast.makeText(ctx, "Clone ter-install: " + pkg, Toast.LENGTH_SHORT).show();
            return true;
        }
        // Gagal beneran: jelaskan alasan spesifik, bukan sekadar "GAGAL".
        String why = statusText(status);
        if (msg != null && msg.length() > 0) why += " — " + msg;
        if (log != null) log.line("[GAGAL] install " + pkg + ": " + why);
        Toast.makeText(ctx, "Install gagal: " + why, Toast.LENGTH_LONG).show();
        return true;
    }
}
