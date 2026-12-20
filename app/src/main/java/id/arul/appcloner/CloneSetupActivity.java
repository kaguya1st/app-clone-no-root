package id.arul.appcloner;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

import id.arul.appcloner.engine.CloneEngine;

/**
 * Layar setup clone: nama tampilan custom, suffix paket, jumlah clone.
 * Tombol CLONE menjalankan mesin di thread worker (anr-audit-and-fix:
 * patch + sign bisa 1-2 detik untuk APK besar — jangan blokir UI),
 * log ala terminal di-append per langkah, lalu tiap clone bisa
 * di-install lewat PackageInstaller (user konfirmasi di system installer).
 *
 * Alur install (android-permissions-editor): butuh
 * REQUEST_INSTALL_PACKAGES + "Install unknown apps" diizinkan untuk
 * cloner — kalau belum, user diarahkan ke Settings.
 */
public class CloneSetupActivity extends Activity {

    private String srcPackage;
    private String srcLabel;
    private String srcVersion;
    private EditText nameInput;
    private EditText suffixInput;
    private EditText countInput;
    private TextView logView;
    private ScrollView logScroll;
    private LinearLayout resultBox;
    private Button cloneButton;
    private android.widget.CheckBox compatCheck;
    private volatile boolean working = false;
    private volatile boolean compatMode = false;
    private BroadcastReceiver installReceiver;
    /** Info split APK target (diisi di onCreate) — untuk peringatan dini. */
    private int splitCount = 0;
    private String splitNamesText = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        srcPackage = getIntent().getStringExtra("package");
        srcLabel = getIntent().getStringExtra("label");
        srcVersion = getIntent().getStringExtra("version");
        if (srcPackage == null) srcPackage = "";
        if (srcLabel == null) srcLabel = srcPackage;
        if (srcVersion == null) srcVersion = "";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BLACK);

        FrameLayout banner = new FrameLayout(this);
        banner.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64)));
        banner.setBackgroundColor(Ui.BLACK);
        MatrixRainView rain = new MatrixRainView(this);
        banner.addView(rain, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView title = Ui.text(this, "SETUP CLONE", 17, Ui.GREEN);
        title.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        title.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        banner.addView(title);
        root.addView(banner);
        root.addView(Ui.divider(this));

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 12));

        body.addView(Ui.text(this, "TARGET", 12, Ui.GRAY));
        body.addView(Ui.text(this, srcLabel, 16, Ui.WHITE));
        body.addView(Ui.text(this, srcPackage
                + (srcVersion.length() > 0 ? "  v" + srcVersion : ""), 12, Ui.GREEN_DIM));
        body.addView(Ui.divider(this));

        // BARU v1.3: deteksi split APK SEBELUM clone dibuat — WhatsApp /
        // Telegram memakai split (config ABI, densitas, bahasa); clone
        // hanya base.apk akan FC saat dibuka. v1.3 meng-clone SEMUA split
        // dan meng-install-nya bersama dalam satu session PackageInstaller.
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(srcPackage, 0);
            if (ai.splitSourceDirs != null && ai.splitSourceDirs.length > 0) {
                splitCount = ai.splitSourceDirs.length;
                StringBuilder names = new StringBuilder();
                if (ai.splitNames != null) {
                    for (String n : ai.splitNames) {
                        if (n == null) continue;
                        if (names.length() > 0) names.append(", ");
                        names.append(n);
                    }
                }
                if (names.length() == 0) {
                    for (String p : ai.splitSourceDirs) {
                        if (names.length() > 0) names.append(", ");
                        names.append(new File(p).getName());
                    }
                }
                splitNamesText = names.toString();
            }
        } catch (Exception ignored) {
            splitCount = 0;
        }
        if (splitCount > 0) {
            TextView warn = Ui.text(this,
                    "⚠ APLIKASI INI PUNYA SPLIT APK (" + splitCount + " split: "
                            + splitNamesText + ") — semua split ikut di-clone "
                            + "& di-install bersama, supaya clone bisa dibuka.",
                    12, Ui.AMBER);
            warn.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            body.addView(warn);
        }

        body.addView(Ui.label(this, "NAMA CLONE (tampil di launcher)"));
        nameInput = Ui.input(this, srcLabel + " 2");
        nameInput.setText(srcLabel + " 2");
        body.addView(nameInput);
        body.addView(Ui.text(this, "bebas — mis. \"guru\" untuk clone Termux",
                11, Ui.GRAY));

        body.addView(Ui.label(this, "SUFFIX PAKET (kosong = otomatis 2, 3, 4...)"));
        suffixInput = Ui.input(this, "mis. 2 / pro / beta");
        body.addView(suffixInput);
        body.addView(Ui.text(this, "hasil: " + srcPackage + "<suffix> — harus nama paket valid",
                11, Ui.GRAY));

        body.addView(Ui.label(this, "JUMLAH CLONE SEKALIGUS (tanpa batas)"));
        countInput = Ui.input(this, "1");
        countInput.setText("1");
        countInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        body.addView(countInput);

        compatCheck = new android.widget.CheckBox(this);
        compatCheck.setText("MODE KOMPATIBILITAS (coba ini kalau clone FC/gagal install)");
        compatCheck.setTextColor(Ui.GREEN);
        compatCheck.setTextSize(12);
        body.addView(compatCheck);
        body.addView(Ui.text(this,
                "targetSdk diturunkan maks 28 + storage legacy. "
                + "Split APK tetap ikut semua & di-install bersama.",
                11, Ui.GRAY));

        cloneButton = Ui.button(this, "[>] CLONE SEKARANG");
        LinearLayout.LayoutParams cloneLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cloneLp.setMargins(0, Ui.dp(this, 14), 0, Ui.dp(this, 8));
        cloneButton.setLayoutParams(cloneLp);
        cloneButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startCloning(); }
        });
        body.addView(cloneButton);

        body.addView(Ui.text(this, "LOG — terminal", 12, Ui.GRAY));
        logScroll = new ScrollView(this);
        logScroll.setBackgroundColor(Ui.PANEL);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 180));
        logLp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
        logScroll.setLayoutParams(logLp);
        logView = Ui.text(this, "$ siap. tekan CLONE SEKARANG.\n", 12, Ui.GREEN);
        logView.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        logScroll.addView(logView);
        body.addView(logScroll);

        resultBox = new LinearLayout(this);
        resultBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(resultBox);

        scroll.addView(body);
        root.addView(scroll);
        setContentView(root);

        installReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                // Jalur install yang sama dipakai di sini dan di ClonesActivity
                // (lihat Installer.java — status -1 = PENDING_USER_ACTION,
                // BUKAN gagal: layar konfirmasi sistem diluncurkan dari sini).
                Installer.handleStatus(CloneSetupActivity.this, intent,
                        new Installer.Log() {
                            @Override public void line(String s) { appendLog(s); }
                        });
            }
        };
        registerReceiver(installReceiver,
                new IntentFilter(Installer.ACTION_INSTALL_RESULT));
    }

    @Override
    protected void onDestroy() {
        if (installReceiver != null) {
            try { unregisterReceiver(installReceiver); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    private void appendLog(final String line) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                logView.append(line + "\n");
                logScroll.post(new Runnable() {
                    @Override public void run() {
                        logScroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        });
    }

    private void startCloning() {
        if (working) return;
        final String baseLabel = nameInput.getText().toString().trim();
        final String customSuffix = suffixInput.getText().toString().trim();
        compatMode = compatCheck != null && compatCheck.isChecked();
        int count = 1;
        try {
            count = Integer.parseInt(countInput.getText().toString().trim());
        } catch (NumberFormatException ignored) {}
        if (count < 1) count = 1;
        if (count > 50) {
            Toast.makeText(this, "Maksimal 50 clone sekali jalan (biar tidak macet).",
                    Toast.LENGTH_LONG).show();
            count = 50;
        }
        final int total = count;
        final String labelBase = baseLabel.length() > 0 ? baseLabel : srcLabel + " 2";
        working = true;
        cloneButton.setEnabled(false);
        resultBox.removeAllViews();
        appendLog("$ clone " + srcPackage + " x" + total + " ...");

        // Izin install: kalau belum diizinkan, arahkan ke Settings dulu.
        if (!getPackageManager().canRequestPackageInstalls()) {
            appendLog("[!] izinkan dulu \"Install unknown apps\" untuk cloner.");
            Toast.makeText(this,
                    "Izinkan \"Install unknown apps\" untuk App Cloner dulu",
                    Toast.LENGTH_LONG).show();
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
            working = false;
            cloneButton.setEnabled(true);
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    doClone(labelBase, customSuffix, total);
                } catch (final Throwable e) {
                    // Throwable (termasuk OutOfMemoryError) — kegagalan
                    // jadi pesan error + tombol aktif lagi, BUKAN FC.
                    // v1.0–v1.2 hanya menangkap Exception: OOM pada APK
                    // besar (WhatsApp/Telegram 40–70 MB) lolos dan
                    // mematikan proses.
                    appendLog("[ERROR] " + e.getClass().getSimpleName() + ": "
                            + e.getMessage());
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(CloneSetupActivity.this,
                                    "Gagal: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                } finally {
                    working = false;
                    runOnUiThread(new Runnable() {
                        @Override public void run() { cloneButton.setEnabled(true); }
                    });
                }
            }
        }).start();
    }

    private void doClone(String labelBase, String customSuffix, int total) throws Exception {
        PackageManager pm = getPackageManager();
        ApplicationInfo ai = pm.getApplicationInfo(srcPackage, 0);
        String sourceDir = ai.sourceDir;
        if (sourceDir == null) throw new Exception("base.apk target tidak ditemukan");
        File srcApk = new File(sourceDir);
        if (!srcApk.canRead()) {
            throw new Exception("base.apk tidak bisa dibaca di HP ini (butuh root?)");
        }
        // Daftar split sumber (BARU v1.3) — disalin sekali saja, dipakai
        // untuk tiap clone yang dibuat dalam satu jalan ini.
        final List<String> splitSrcPaths = new ArrayList<String>();
        final List<String> splitDisplayNames = new ArrayList<String>();
        if (ai.splitSourceDirs != null) {
            for (int i = 0; i < ai.splitSourceDirs.length; i++) {
                if (ai.splitSourceDirs[i] == null) continue;
                splitSrcPaths.add(ai.splitSourceDirs[i]);
                String nm = (ai.splitNames != null && i < ai.splitNames.length
                        && ai.splitNames[i] != null)
                        ? ai.splitNames[i] : ("split" + (i + 1));
                splitDisplayNames.add(nm);
            }
        }
        if (!splitSrcPaths.isEmpty()) {
            appendLog("[+] split APK terdeteksi (" + splitSrcPaths.size()
                    + " split: " + splitDisplayNames
                    + ") — semua split ikut di-clone & di-install bersama.");
        }
        // Salin base.apk ke cache internal (mesin clone bekerja dari file).
        File workDir = new File(getCacheDir(), "clone-work");
        workDir.mkdirs();
        File inputCopy = new File(workDir, "base.apk");
        copyFile(srcApk, inputCopy);
        appendLog("$ base.apk disalin (" + inputCopy.length() + " byte)");

        appendLog("$ menyiapkan kunci penanda tangan...");
        ClonerKey.KeyMaterial key = ClonerKey.getOrCreate();
        appendLog("$ kunci siap: " + key.certificate.getSubjectX500Principal().getName());

        File outDir = new File(getFilesDir(), "clones");
        outDir.mkdirs();
        List<CloneStore.CloneRecord> made = new ArrayList<CloneStore.CloneRecord>();
        int autoNum = 2;
        for (int i = 0; i < total; i++) {
            String suffix;
            if (customSuffix.length() > 0) {
                suffix = (i == 0) ? customSuffix : customSuffix + (i + 1);
            } else {
                suffix = String.valueOf(autoNum + i);
            }
            String newPkg = resolvePackage(pm, srcPackage, suffix);
            String label = (total == 1) ? labelBase : labelBase + " " + suffixNumber(newPkg);
            appendLog("$ [" + (i + 1) + "/" + total + "] " + srcPackage + " -> " + newPkg
                    + "  \"" + label + "\"");
            File outApk = new File(outDir, newPkg + ".apk");
            CloneEngine.Result r = CloneEngine.cloneApk(inputCopy, srcPackage, newPkg,
                    label, outApk, key.privateKey, key.certificate,
                    new CloneEngine.ProgressListener() {
                        @Override public void onProgress(String step) { appendLog(step); }
                    }, compatMode);
            // Clone tiap split (BARU v1.3): manifest + arsc tiap split
            // di-patch dengan package baru yang sama lalu di-sign ulang —
            // tanpa ini clone WhatsApp/Telegram FC saat dibuka (kehilangan
            // native libs + resources config). File split disimpan di
            // clones/ sebagai "<pkgBaru>.split.<namaSplit>.apk".
            List<String> splitFiles = new ArrayList<String>();
            for (int s = 0; s < splitSrcPaths.size(); s++) {
                String splitName = splitDisplayNames.get(s);
                File splitSrc = new File(splitSrcPaths.get(s));
                if (!splitSrc.canRead()) {
                    appendLog("[!] split " + splitName
                            + " tidak bisa dibaca — dilewati (clone bisa tidak jalan).");
                    continue;
                }
                File splitCopy = new File(workDir, "split-" + s + ".apk");
                copyFile(splitSrc, splitCopy);
                String splitFileName = newPkg + ".split." + splitName + ".apk";
                File splitOut = new File(outDir, splitFileName);
                appendLog("$ [" + (i + 1) + "/" + total + "] split " + splitName
                        + " -> " + splitFileName);
                CloneEngine.cloneApk(splitCopy, srcPackage, newPkg,
                        label, splitOut, key.privateKey, key.certificate,
                        new CloneEngine.ProgressListener() {
                            @Override public void onProgress(String step) {
                                appendLog(step);
                            }
                        }, compatMode);
                splitFiles.add(splitFileName);
                appendLog("[OK] split " + splitName + " (" + splitOut.length()
                        + " byte)");
                // Split juga diekspor ke Download (cadangan — install
                // split hanya bisa lewat tombol INSTALL / PackageInstaller,
                // bukan buka file satu-satu dari file manager).
                DownloadExport.Result dlSplit = DownloadExport.saveToDownloads(
                        CloneSetupActivity.this, splitOut, label,
                        newPkg + ".split." + splitName);
                if (dlSplit.ok) {
                    appendLog("$ split tersimpan di Download: " + dlSplit.fileName);
                } else {
                    appendLog("[!] gagal simpan split ke Download (" + dlSplit.error
                            + ") — clone tetap ada di penyimpanan internal.");
                }
            }
            CloneStore.CloneRecord rec = new CloneStore.CloneRecord(
                    newPkg, label, srcVersion, System.currentTimeMillis());
            rec.splitFiles = splitFiles;
            CloneStore.add(CloneSetupActivity.this, rec);
            made.add(rec);
            appendLog("[OK] " + newPkg + " (" + r.outputSize + " byte, "
                    + r.elapsedMs + " ms)"
                    + (splitFiles.isEmpty() ? ""
                            : " + " + splitFiles.size() + " split"));
            // BARU v1.2: tiap clone yang selesai dibuat OTOMATIS disimpan
            // juga ke folder Download publik — supaya bisa install manual
            // dari file manager kalau jalur PackageInstaller gagal.
            DownloadExport.Result dl = DownloadExport.saveToDownloads(
                    CloneSetupActivity.this, outApk, label, newPkg);
            if (dl.ok) {
                appendLog("$ clone tersimpan di Download: " + dl.fileName);
            } else {
                appendLog("[!] gagal simpan ke Download (" + dl.error
                        + ") — clone tetap ada di penyimpanan internal.");
            }
            if (customSuffix.length() == 0) {
                autoNum = suffixNumber(newPkg) + 1;
            }
        }
        appendLog("$ selesai — " + made.size() + " clone dibuat.");
        final List<CloneStore.CloneRecord> done = made;
        runOnUiThread(new Runnable() {
            @Override public void run() { showResults(done); }
        });
    }

    /** Angka di akhir package (untuk label bernomor). */
    private int suffixNumber(String pkg) {
        int i = pkg.length() - 1;
        while (i >= 0 && Character.isDigit(pkg.charAt(i))) i--;
        if (i == pkg.length() - 1) return 2;
        try {
            return Integer.parseInt(pkg.substring(i + 1));
        } catch (NumberFormatException e) {
            return 2;
        }
    }

    /**
     * Cek konflik otomatis: kalau package hasil sudah ter-install,
     * naikkan suffix sampai unik (2->3->4...; suffix non-angka
     * ditambah angka di belakangnya).
     */
    private String resolvePackage(PackageManager pm, String base, String suffix) {
        String candidate = base + suffix;
        while (true) {
            try {
                pm.getPackageInfo(candidate, 0);
                // Sudah ter-install — naikkan suffix.
                candidate = incrementSuffix(base, candidate);
            } catch (PackageManager.NameNotFoundException e) {
                return candidate; // unik
            }
        }
    }

    private String incrementSuffix(String base, String candidate) {
        String tail = candidate.substring(base.length());
        int i = tail.length() - 1;
        while (i >= 0 && Character.isDigit(tail.charAt(i))) i--;
        if (i == tail.length() - 1) {
            return candidate + "2";
        }
        String head = tail.substring(0, i + 1);
        int num;
        try {
            num = Integer.parseInt(tail.substring(i + 1)) + 1;
        } catch (NumberFormatException e) {
            num = 2;
        }
        return base + head + num;
    }

    /** Tampilkan hasil: tiap clone dengan tombol INSTALL + BUKA. */
    private void showResults(List<CloneStore.CloneRecord> made) {
        resultBox.removeAllViews();
        resultBox.addView(Ui.text(this, "HASIL CLONE", 13, Ui.GREEN));
        for (final CloneStore.CloneRecord rec : made) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackgroundColor(Ui.PANEL);
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            row.setLayoutParams(rowLp);
            row.addView(Ui.text(this, rec.label, 14, Ui.WHITE));
            row.addView(Ui.text(this, rec.packageName, 11, Ui.GREEN_DIM));
            // BARU v1.3: clone bersplit — beri tahu user install-nya
            // HARUS lewat tombol INSTALL (semua split dalam satu session).
            if (rec.hasSplits()) {
                row.addView(Ui.text(this, "⚠ " + rec.splitFiles.size()
                        + " split ikut ter-install (base + split) — install "
                        + "hanya lewat tombol INSTALL.", 11, Ui.AMBER));
            }
            LinearLayout btns = Ui.row(this);
            Button installBtn = Ui.button(this, "INSTALL");
            installBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { installClone(rec); }
            });
            Button openBtn = Ui.buttonOutline(this, "BUKA");
            openBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openClone(rec.packageName); }
            });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            installBtn.setLayoutParams(bp);
            openBtn.setLayoutParams(bp);
            btns.addView(installBtn);
            btns.addView(openBtn);
            // BARU v1.2: buka file APK di folder Download (kalau tersimpan)
            // — install manual dari installer sistem, tanpa PackageInstaller.
            // v1.3: TIDAK untuk clone bersplit — membuka base.apk saja dari
            // file manager akan meng-install clone tanpa split (FC saat
            // dibuka). File split di Download hanya cadangan.
            if (!rec.hasSplits()
                    && DownloadExport.getDownloadUri(this, rec.packageName) != null) {
                Button fileBtn = Ui.buttonOutline(this, "BUKA FILE");
                fileBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        openDownloadedFile(rec.packageName);
                    }
                });
                fileBtn.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                btns.addView(fileBtn);
            }
            row.addView(btns);
            resultBox.addView(row);
        }
        // Install clone pertama otomatis — user tinggal konfirmasi.
        if (!made.isEmpty()) {
            appendLog("$ install clone pertama — konfirmasi di system installer.");
            installClone(made.get(0));
        }
    }

    /**
     * Install satu clone lewat PackageInstaller (konfirmasi user).
     * Jalur yang sama dipakai tombol INSTALL di hasil clone, auto-install
     * clone pertama, dan tombol INSTALL di ClonesActivity — lihat
     * Installer.java (status -1 = PENDING_USER_ACTION: layar konfirmasi
     * sistem diluncurkan, BUKAN gagal; kalau tidak bisa, fallback
     * installer file). v1.3: installRecord — base + split dalam satu
     * session kalau clone punya split.
     */
    private void installClone(CloneStore.CloneRecord rec) {
        if (!Installer.ensureInstallPermission(this, new Installer.Log() {
            @Override public void line(String s) { appendLog(s); }
        })) return;
        Installer.installRecord(this, rec, new Installer.Log() {
            @Override public void line(String s) { appendLog(s); }
        });
    }

    /**
     * BARU v1.2: buka file APK clone di folder Download dengan installer
     * sistem — jalur install manual kalau PackageInstaller gagal.
     */
    private void openDownloadedFile(String pkg) {
        android.net.Uri uri = DownloadExport.getDownloadUri(this, pkg);
        if (uri == null) {
            Toast.makeText(this,
                    "File di Download tidak ditemukan — buat ulang clone ini.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        String name = DownloadExport.getDownloadFileName(this, pkg);
        appendLog("$ buka file di Download: " + (name != null ? name : pkg));
        Installer.openApkFile(this, uri, new Installer.Log() {
            @Override public void line(String s) { appendLog(s); }
        });
    }

    private void openClone(String pkg) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch != null) {
            startActivity(launch);
        } else {
            Toast.makeText(this, "Clone belum ter-install / tidak ada launcher.",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            try { out.close(); } catch (Exception ignored) {}
        }
    }
}
