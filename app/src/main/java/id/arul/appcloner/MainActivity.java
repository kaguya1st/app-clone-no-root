package id.arul.appcloner;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Layar utama: daftar aplikasi ter-install (ikon + label + package),
 * dengan pencarian. Tap aplikasi -> layar setup clone.
 *
 * Performa (android-profiler / anr-audit-and-fix): daftar dimuat di
 * thread worker — PackageManager bisa lambat; UI tidak pernah diblokir.
 * Hasil di-post ke UI thread; adapter hanya me-render baris yang
 * terlihat (ListView recycling).
 *
 * TAHAN GAGAL (v1.3 — laporan user 2026-12-06 02:43 WIB: cloner FC saat
 * "memuat daftar aplikasi..." sebelum sempat clone WhatsApp):
 * v1.0–v1.2 memuat SEMUA ikon aplikasi di thread worker TANPA try/catch
 * tingkat atas dan MENAHAN semua ikon full-res di RAM (adaptive icon
 * besar x puluhan aplikasi = lonjakan heap → OutOfMemoryError, dan
 * `catch (Exception)` TIDAK menangkap Error) — exception/error yang
 * tidak tertangkap di thread mana pun mematikan proses → dialog
 * "terus berhenti". v1.3: (a) seluruh pemuatan dibungkus try/catch
 * Throwable — gagal total menampilkan pesan + tombol COBA LAGI, BUKAN
 * crash; (b) tiap aplikasi dibungkus try/catch Throwable sendiri —
 * satu aplikasi rusak dilewati + dihitung, bukan menjatuhkan daftar;
 * (c) ikon TIDAK dimuat di depan — dimuat MALAS per baris terlihat,
 * di-downsample ke 96px, di-cache maksimal 64 ikon (~2 MB); (d) semua
 * update UI hanya dari UI thread.
 */
public class MainActivity extends Activity {

    /** Ikon di-downsample ke ukuran ini (px) — cukup untuk baris 44dp. */
    private static final int ICON_PX = 96;
    private static final int ICON_CACHE_MAX = 64;

    private List<AppItem> allApps = new ArrayList<AppItem>();
    private List<AppItem> shownApps = new ArrayList<AppItem>();
    private AppAdapter adapter;
    private ProgressBar loading;
    private TextView statusText;
    private EditText searchBox;
    private Button retryBtn;

    /** Cache ikon (LRU, maks 64) + loader satu thread + penanda sedang dimuat. */
    private final Map<String, Drawable> iconCache =
            Collections.synchronizedMap(new LinkedHashMap<String, Drawable>(
                    ICON_CACHE_MAX, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<String, Drawable> eldest) {
                    return size() > ICON_CACHE_MAX;
                }
            });
    private final ExecutorService iconExec = Executors.newSingleThreadExecutor();
    private final Set<String> iconLoading =
            Collections.synchronizedSet(new HashSet<String>());

    static class AppItem {
        String label;
        String packageName;
        String versionName;
        ApplicationInfo appInfo;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BLACK);

        // Banner matrix rain (88dp, seperti AI Clone v1.17) + judul terminal.
        FrameLayout banner = new FrameLayout(this);
        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 88));
        banner.setLayoutParams(bannerLp);
        banner.setBackgroundColor(Ui.BLACK);
        MatrixRainView rain = new MatrixRainView(this);
        banner.addView(rain, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView title = Ui.text(this, "APP CLONER\nBY KAGUYA", 18, Ui.GREEN);
        title.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        title.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        banner.addView(title);
        root.addView(banner);
        root.addView(Ui.divider(this));

        TextView sub = Ui.text(this,
                ">_ clone aplikasi apa saja, tanpa batas", 12, Ui.GREEN_DIM);
        sub.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), Ui.dp(this, 6));
        root.addView(sub);

        searchBox = Ui.input(this, "cari aplikasi... (mis. termux, muse)");
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.setMargins(Ui.dp(this, 12), Ui.dp(this, 2), Ui.dp(this, 12), Ui.dp(this, 6));
        searchBox.setLayoutParams(searchLp);
        root.addView(searchBox);

        loading = new ProgressBar(this);
        loading.setIndeterminate(true);
        LinearLayout.LayoutParams loadLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        loadLp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        loading.setLayoutParams(loadLp);
        root.addView(loading);

        statusText = Ui.text(this, "memuat daftar aplikasi...", 12, Ui.GRAY);
        statusText.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        root.addView(statusText);

        // BARU v1.3: tombol COBA LAGI — hanya muncul kalau pemuatan
        // daftar gagal total (bukan crash, user bisa mencoba ulang).
        retryBtn = Ui.buttonOutline(this, "[↻] COBA LAGI");
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryLp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        retryLp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        retryBtn.setLayoutParams(retryLp);
        retryBtn.setVisibility(View.GONE);
        retryBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                retryBtn.setVisibility(View.GONE);
                loadApps();
            }
        });
        root.addView(retryBtn);

        ListView list = new ListView(this);
        list.setBackgroundColor(Ui.BLACK);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setCacheColorHint(Ui.BLACK);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        list.setLayoutParams(listLp);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= shownApps.size()) return;
                AppItem item = shownApps.get(position);
                Intent i = new Intent(MainActivity.this, CloneSetupActivity.class);
                i.putExtra("package", item.packageName);
                i.putExtra("label", item.label);
                i.putExtra("version", item.versionName);
                startActivity(i);
            }
        });
        root.addView(list);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 12));
        android.widget.Button clonesBtn = Ui.buttonOutline(this, "[=] CLONE SAYA");
        clonesBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, ClonesActivity.class));
            }
        });
        android.widget.Button aboutBtn = Ui.buttonOutline(this, "[?] TENTANG");
        aboutBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAbout();
            }
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clonesBtn.setLayoutParams(btnLp);
        aboutBtn.setLayoutParams(btnLp);
        bottom.addView(clonesBtn);
        bottom.addView(aboutBtn);
        root.addView(bottom);

        setContentView(root);

        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                applyFilter(s.toString());
            }
        });

        loadApps();
    }

    @Override
    protected void onDestroy() {
        iconExec.shutdownNow();
        super.onDestroy();
    }

    private void showAbout() {
        // v1.4: Tentang berisi semua situs & sosmed Bahrul1st, tiap baris
        // bisa diklik langsung membuka platform/situs tersebut.
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(Ui.BLACK);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 12),
                Ui.dp(this, 16), Ui.dp(this, 12));
        scroll.addView(body);

        TextView info = Ui.text(this,
                "Clone aplikasi apa saja tanpa root.\n\n"
                + "- Nama clone & nama paket bisa di-custom.\n"
                + "- Bikin banyak clone sekaligus, tanpa batas.\n"
                + "- Split APK ikut semua & di-install bersama.\n"
                + "- Mode kompatibilitas untuk clone yang FC.\n"
                + "- Clone di-sign ulang v1+v2+v3 kunci cloner.\n\n"
                + "Batasan jujur:\n"
                + "- Aplikasi dengan cek signature / Play Integrity\n"
                + "  server-side, package di-hardcode, atau wajib GMS\n"
                + "  bisa tetap tidak jalan — itu tidak bisa ditembus\n"
                + "  tanpa root, tidak ada cloner yang bisa jamin 100%.\n"
                + "- Clone tidak bisa update via Play Store.\n"
                + "- Tiap install butuh konfirmasi system installer.\n\n"
                + "KUNJUNGI KAMI (ketuk untuk membuka):",
                13, Ui.WHITE);
        body.addView(info);

        String[][] links = {
            {"🌐 Website Bahrul1st", "https://bahrul1st.pages.dev"},
            {"🌐 Mirror Website", "https://kaguya1st.github.io/kaguya1st/"},
            {"▶️ YouTube Bahrul1st Channel", "https://www.youtube.com/@BahrulChannel"},
            {"🎵 TikTok @arul1st", "https://www.tiktok.com/@arul1st"},
            {"📸 Instagram @bahrul1st", "https://www.instagram.com/bahrul1st"},
            {"👍 Facebook kaguya1996", "https://www.facebook.com/kaguya1996"},
            {"💻 GitHub kaguya1st", "https://github.com/kaguya1st"},
        };
        for (final String[] link : links) {
            android.widget.Button btn = Ui.buttonOutline(this,
                    link[0] + "\n" + link[1]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, Ui.dp(this, 6), 0, 0);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                android.net.Uri.parse(link[1])));
                    } catch (Throwable t) {
                        statusText.setText("tidak bisa membuka " + link[1]);
                    }
                }
            });
            body.addView(btn);
        }

        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle("App Cloner By Kaguya v1.5");
        b.setView(scroll);
        b.setPositiveButton("OK", null);
        b.show();
    }

    /**
     * Muat daftar aplikasi di thread worker (jangan blokir UI).
     * TAHAN GAGAL: try/catch Throwable di tingkat atas (gagal total =
     * pesan + COBA LAGI, bukan crash) DAN per aplikasi (satu aplikasi
     * rusak dilewati + dihitung). Ikon TIDAK dimuat di sini — malas
     * per baris di adapter (downsample 96px, cache 64).
     */
    private void loadApps() {
        loading.setVisibility(View.VISIBLE);
        retryBtn.setVisibility(View.GONE);
        statusText.setText("memuat daftar aplikasi...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<AppItem> items = new ArrayList<AppItem>();
                    final int[] skipped = new int[]{0};
                    PackageManager pm = getPackageManager();
                    List<ApplicationInfo> apps = pm.getInstalledApplications(
                            PackageManager.GET_META_DATA);
                    if (apps == null) {
                        throw new Exception(
                                "PackageManager mengembalikan daftar kosong");
                    }
                    for (ApplicationInfo ai : apps) {
                        try {
                            if (ai == null || ai.packageName == null) {
                                skipped[0]++;
                                continue;
                            }
                            // Hanya aplikasi user (bukan bawaan sistem) — yang
                            // bisa di-clone dan dipakai sehari-hari.
                            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                            if (ai.packageName.equals(getPackageName())) continue;
                            AppItem item = new AppItem();
                            item.appInfo = ai;
                            item.packageName = ai.packageName;
                            try {
                                CharSequence l = pm.getApplicationLabel(ai);
                                item.label = l != null ? String.valueOf(l)
                                        : ai.packageName;
                            } catch (Throwable t) {
                                item.label = ai.packageName;
                            }
                            try {
                                String v = pm.getPackageInfo(ai.packageName, 0).versionName;
                                item.versionName = v != null ? v : "";
                            } catch (Throwable t) {
                                item.versionName = "";
                            }
                            items.add(item);
                        } catch (Throwable t) {
                            // Satu aplikasi rusak (label/ikon/metadata
                            // aneh) tidak boleh menjatuhkan seluruh daftar.
                            skipped[0]++;
                        }
                    }
                    Collections.sort(items, new Comparator<AppItem>() {
                        @Override
                        public int compare(AppItem a, AppItem b) {
                            String la = a.label != null ? a.label : "";
                            String lb = b.label != null ? b.label : "";
                            return la.compareToIgnoreCase(lb);
                        }
                    });
                    final int skipCount = skipped[0];
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            allApps = items;
                            loading.setVisibility(View.GONE);
                            statusText.setText(items.size()
                                    + " aplikasi ter-install"
                                    + (skipCount > 0
                                            ? " — " + skipCount + " dilewati"
                                            : "")
                                    + " — tap untuk clone");
                            applyFilter(searchBox.getText().toString());
                        }
                    });
                } catch (final Throwable t) {
                    // Gagal total (mis. PackageManager mati sesaat) —
                    // tampilkan pesan + COBA LAGI, JANGAN crash.
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            loading.setVisibility(View.GONE);
                            String why = t.getMessage() != null
                                    ? t.getMessage() : t.toString();
                            statusText.setText("gagal memuat daftar aplikasi: "
                                    + why + " — ketuk COBA LAGI.");
                            retryBtn.setVisibility(View.VISIBLE);
                        }
                    });
                }
            }
        }).start();
    }

    private void applyFilter(String q) {
        shownApps.clear();
        String query = q == null ? "" : q.trim().toLowerCase();
        for (AppItem item : allApps) {
            String label = item.label != null ? item.label : "";
            String pkg = item.packageName != null ? item.packageName : "";
            if (query.length() == 0
                    || label.toLowerCase().contains(query)
                    || pkg.toLowerCase().contains(query)) {
                shownApps.add(item);
            }
        }
        adapter.notifyDataSetChanged();
        if (allApps.size() > 0) {
            statusText.setText(shownApps.size() + " / " + allApps.size()
                    + " aplikasi" + (query.length() > 0 ? " — cocok: \"" + q + "\"" : ""));
        }
    }

    /**
     * Ikon dimuat MALAS: hanya untuk baris yang terlihat, di thread
     * worker, di-downsample ke 96px (cukup untuk baris 44dp), di-cache
     * maksimal 64 ikon. Gagal memuat satu ikon = baris tanpa ikon,
     * BUKAN crash. Dipakai lewat getView (UI thread) — hasil di-post
     * kembali ke UI thread dan hanya dipasang kalau barisnya masih
     * menampilkan package yang sama (anti tertukar saat scroll cepat).
     */
    private void loadIconAsync(final AppItem item, final ImageView iconView) {
        if (item == null || item.appInfo == null) return;
        Drawable cached = iconCache.get(item.packageName);
        if (cached != null) {
            iconView.setImageDrawable(cached);
            return;
        }
        iconView.setImageDrawable(null); // placeholder kosong dulu
        if (!iconLoading.add(item.packageName)) return; // sudah antre
        final PackageManager pm = getPackageManager();
        final ApplicationInfo ai = item.appInfo;
        iconExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Drawable raw = null;
                    try {
                        raw = pm.getApplicationIcon(ai);
                    } catch (Throwable t) {
                        raw = null; // ikon rusak — baris tetap tampil tanpa ikon
                    }
                    Drawable small = raw != null ? downsample(raw) : null;
                    if (small != null) {
                        iconCache.put(item.packageName, small);
                    }
                    final Drawable done = small;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (item.packageName.equals(iconView.getTag())) {
                                iconView.setImageDrawable(done);
                            }
                        }
                    });
                } catch (Throwable t) {
                    // Jangan pernah menjatuhkan UI karena satu ikon.
                } finally {
                    iconLoading.remove(item.packageName);
                }
            }
        });
    }

    /**
     * Downsample drawable apa pun (bitmap / adaptive icon / vektor) ke
     * bitmap 96x96 — digambar lewat Canvas, jadi tidak ada referensi
     * kelas API 26+ (aman di minSdk 21). Gagal = kembalikan drawable
     * asli (pemanggil yang menangkap Throwable).
     */
    private Drawable downsample(Drawable d) {
        try {
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b == null) return d;
                if (b.getWidth() <= ICON_PX && b.getHeight() <= ICON_PX) return d;
            }
            int w = d.getIntrinsicWidth();
            int h = d.getIntrinsicHeight();
            if (w <= 0 || h <= 0) {
                w = ICON_PX;
                h = ICON_PX;
            }
            float scale = Math.min((float) ICON_PX / w, (float) ICON_PX / h);
            int tw = Math.max(1, Math.round(w * scale));
            int th = Math.max(1, Math.round(h * scale));
            Bitmap bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, tw, th);
            d.draw(c);
            return new BitmapDrawable(getResources(), bmp);
        } catch (Throwable t) {
            return d;
        }
    }

    private class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return shownApps.size(); }
        @Override public Object getItem(int p) { return shownApps.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            ImageView iconView;
            TextView labelView;
            TextView pkgView;
            if (convertView == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(Ui.dp(MainActivity.this, 12), Ui.dp(MainActivity.this, 8),
                        Ui.dp(MainActivity.this, 12), Ui.dp(MainActivity.this, 8));
                row.setBackgroundColor(Ui.BLACK);
                iconView = new ImageView(MainActivity.this);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                        Ui.dp(MainActivity.this, 44), Ui.dp(MainActivity.this, 44));
                iconLp.setMargins(0, 0, Ui.dp(MainActivity.this, 10), 0);
                iconView.setLayoutParams(iconLp);
                LinearLayout texts = new LinearLayout(MainActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                texts.setLayoutParams(textsLp);
                labelView = Ui.text(MainActivity.this, "", 14, Ui.WHITE);
                pkgView = Ui.text(MainActivity.this, "", 11, Ui.GRAY);
                texts.addView(labelView);
                texts.addView(pkgView);
                row.addView(iconView);
                row.addView(texts);
                row.setTag(new Object[]{iconView, labelView, pkgView});
            } else {
                row = (LinearLayout) convertView;
                Object[] tags = (Object[]) row.getTag();
                iconView = (ImageView) tags[0];
                labelView = (TextView) tags[1];
                pkgView = (TextView) tags[2];
            }
            AppItem item = shownApps.get(position);
            iconView.setTag(item.packageName);
            loadIconAsync(item, iconView);
            labelView.setText(item.label != null ? item.label : item.packageName);
            pkgView.setText(item.packageName
                    + (item.versionName != null && item.versionName.length() > 0
                            ? "  v" + item.versionName : ""));
            return row;
        }
    }
}
