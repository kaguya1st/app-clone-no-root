package id.arul.appcloner;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Daftar clone yang sudah dibuat (dari CloneStore): package + label +
 * versi, tombol BUKA dan UNINSTALL. Clone yang sudah dihapus dari HP
 * tetap tercatat — tombolnya menawarkan hapus dari daftar.
 */
public class ClonesActivity extends Activity {

    private LinearLayout listBox;
    private TextView statusText;
    private BroadcastReceiver installReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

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
        TextView title = Ui.text(this, "CLONE SAYA", 17, Ui.GREEN);
        title.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        title.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        banner.addView(title);
        root.addView(banner);
        root.addView(Ui.divider(this));

        statusText = Ui.text(this, "", 12, Ui.GRAY);
        statusText.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        root.addView(statusText);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 12));
        scroll.addView(listBox);
        root.addView(scroll);

        setContentView(root);

        // Receiver hasil install — jalur yang sama dengan CloneSetupActivity
        // (lihat Installer.java: status -1 = PENDING_USER_ACTION, layar
        // konfirmasi sistem diluncurkan dari sini, BUKAN gagal).
        installReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                boolean done = Installer.handleStatus(ClonesActivity.this, intent,
                        new Installer.Log() {
                            @Override public void line(final String s) {
                                runOnUiThread(new Runnable() {
                                    @Override public void run() { statusText.setText(s); }
                                });
                            }
                        });
                if (done) refresh();
            }
        };
        registerReceiver(installReceiver,
                new IntentFilter(Installer.ACTION_INSTALL_RESULT));

        refresh();
    }

    @Override
    protected void onDestroy() {
        if (installReceiver != null) {
            try { unregisterReceiver(installReceiver); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        backfillDownloads();
    }

    /**
     * BARU v1.2: clone yang sudah dibuat di v1.0/v1.1 (sebelum fitur
     * Download) disalin otomatis ke folder Download saat layar ini dibuka
     * — supaya "aplikasi yg udah di Clone" juga ada di Download tanpa
     * harus membuat ulang. Hanya yang belum punya jejak Download dan
     * file internalnya masih ada; jalan di thread worker (I/O MediaStore
     * tidak boleh di UI thread). Sekali tersimpan, tidak disalin ulang.
     * v1.3: split clone ikut di-backfill (satu file per split).
     */
    private void backfillDownloads() {
        final List<CloneStore.CloneRecord> clones = CloneStore.load(this);
        new Thread(new Runnable() {
            @Override public void run() {
                int done = 0;
                File dir = new File(getFilesDir(), "clones");
                for (CloneStore.CloneRecord rec : clones) {
                    if (DownloadExport.getDownloadUri(ClonesActivity.this,
                            rec.packageName) != null) {
                        // Base sudah ada — cek split-nya.
                    } else {
                        File apk = new File(dir, rec.packageName + ".apk");
                        if (apk.exists()) {
                            DownloadExport.Result r = DownloadExport.saveToDownloads(
                                    ClonesActivity.this, apk, rec.label, rec.packageName);
                            if (r.ok) done++;
                        }
                    }
                    if (rec.splitFiles != null) {
                        for (String splitFile : rec.splitFiles) {
                            String key = rec.packageName + ".split."
                                    + splitNameOf(splitFile);
                            if (DownloadExport.getDownloadUri(ClonesActivity.this,
                                    key) != null) continue;
                            File split = new File(dir, splitFile);
                            if (!split.exists()) continue;
                            DownloadExport.Result r = DownloadExport.saveToDownloads(
                                    ClonesActivity.this, split, rec.label, key);
                            if (r.ok) done++;
                        }
                    }
                }
                if (done > 0) {
                    final int n = done;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            statusText.setText(n + " file clone lama disalin ke Download.");
                            refresh();
                        }
                    });
                }
            }
        }).start();
    }

    /** Nama split dari nama file "<pkg>.split.<nama>.apk". */
    private static String splitNameOf(String fileName) {
        if (fileName == null) return "";
        int s = fileName.indexOf(".split.");
        int e = fileName.lastIndexOf(".apk");
        if (s < 0 || e < 0 || e <= s + 7) return fileName;
        return fileName.substring(s + 7, e);
    }

    private void refresh() {
        listBox.removeAllViews();
        List<CloneStore.CloneRecord> clones = CloneStore.load(this);
        statusText.setText(clones.isEmpty()
                ? "belum ada clone — buat dari daftar aplikasi."
                : clones.size() + " clone tercatat");
        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy HH:mm", Locale.getDefault());
        for (final CloneStore.CloneRecord rec : clones) {
            boolean installed = isInstalled(rec.packageName);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackgroundColor(Ui.PANEL);
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            row.setLayoutParams(rowLp);
            row.addView(Ui.text(this, rec.label, 14, installed ? Ui.WHITE : Ui.GRAY));
            row.addView(Ui.text(this, rec.packageName, 11, Ui.GREEN_DIM));
            row.addView(Ui.text(this,
                    (rec.versionName != null && rec.versionName.length() > 0
                            ? "v" + rec.versionName + "  ·  " : "")
                            + fmt.format(new Date(rec.createdAt))
                            + (installed ? "  ·  ter-install" : "  ·  TIDAK ter-install"),
                    11, Ui.GRAY));
            // BARU v1.3: tandai clone bersplit.
            if (rec.hasSplits()) {
                row.addView(Ui.text(this, "⚠ " + rec.splitFiles.size()
                        + " split (base + split di-install bersama)",
                        11, Ui.AMBER));
            }
            LinearLayout btns = Ui.row(this);
            if (installed) {
                Button openBtn = Ui.button(this, "BUKA");
                openBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { openClone(rec.packageName); }
                });
                Button unBtn = Ui.buttonOutline(this, "UNINSTALL");
                unBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { uninstallClone(rec.packageName); }
                });
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                openBtn.setLayoutParams(bp);
                unBtn.setLayoutParams(bp);
                btns.addView(openBtn);
                btns.addView(unBtn);
            } else {
                // Belum ter-install: INSTALL memakai jalur yang sama dengan
                // CloneSetupActivity (Installer.java) — jadi clone yang
                // sudah dibuat di v1.0 (mis. "saviloid" / com.facebook.aura2)
                // bisa di-install dari sini tanpa membuat ulang.
                Button installBtn = Ui.button(this, "INSTALL");
                installBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { installClone(rec); }
                });
                Button delBtn = Ui.buttonOutline(this, "HAPUS DARI DAFTAR");
                delBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CloneStore.remove(ClonesActivity.this, rec.packageName);
                        Toast.makeText(ClonesActivity.this,
                                "Dihapus dari daftar", Toast.LENGTH_SHORT).show();
                        refresh();
                    }
                });
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                installBtn.setLayoutParams(bp);
                delBtn.setLayoutParams(bp);
                btns.addView(installBtn);
                // BARU v1.2: buka file APK di folder Download (kalau ada)
                // — install manual dari installer sistem.
                // v1.3: TIDAK untuk clone bersplit — membuka base.apk saja
                // akan meng-install clone tanpa split (FC saat dibuka).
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
                btns.addView(delBtn);
            }
            row.addView(btns);
            listBox.addView(row);
        }
    }

    /** Install clone tercatat lewat jalur yang sama (Installer.java). */
    private void installClone(final CloneStore.CloneRecord rec) {
        if (!Installer.ensureInstallPermission(this, new Installer.Log() {
            @Override public void line(final String s) {
                runOnUiThread(new Runnable() {
                    @Override public void run() { statusText.setText(s); }
                });
            }
        })) return;
        // v1.3: installRecord — base + split dalam satu session kalau
        // clone punya split (WhatsApp/Telegram).
        Installer.installRecord(this, rec, new Installer.Log() {
            @Override public void line(final String s) {
                runOnUiThread(new Runnable() {
                    @Override public void run() { statusText.setText(s); }
                });
            }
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
        Installer.openApkFile(this, uri, new Installer.Log() {
            @Override public void line(final String s) {
                runOnUiThread(new Runnable() {
                    @Override public void run() { statusText.setText(s); }
                });
            }
        });
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void openClone(String pkg) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch != null) {
            startActivity(launch);
        } else {
            Toast.makeText(this, "Tidak ada launcher untuk clone ini.",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void uninstallClone(String pkg) {
        Intent i = new Intent(Intent.ACTION_DELETE);
        i.setData(Uri.parse("package:" + pkg));
        startActivity(i);
    }
}
