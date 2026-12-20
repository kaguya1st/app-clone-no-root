package id.arul.appcloner;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Daftar clone yang sudah dibuat — disimpan lokal di SharedPreferences
 * (satu string, satu baris per clone, dipisah tab).
 *
 * Satu baris: package \t label \t versionName \t waktu-dibuat (ms)
 *              [\t file-split-dipisah-koma].
 * Kolom ke-5 (BARU v1.3, opsional): nama file split clone di
 * getFilesDir()/clones/ ("<pkg>.split.<nama>.apk", dipisah koma) —
 * baris lama (v1.0–v1.2, 4 kolom) tetap terbaca (split kosong).
 * Tidak ada data yang keluar dari HP; tidak ada akun, tidak ada server.
 */
public class CloneStore {

    private static final String PREFS = "app_cloner_clones";
    private static final String KEY_LIST = "clones_v1";

    public static class CloneRecord {
        public String packageName;
        public String label;
        public String versionName;
        public long createdAt;
        /** Nama file split clone (di clones/), kosong kalau tanpa split. */
        public List<String> splitFiles = new ArrayList<String>();

        public CloneRecord(String p, String l, String v, long t) {
            packageName = p;
            label = l;
            versionName = v;
            createdAt = t;
        }

        public boolean hasSplits() {
            return splitFiles != null && !splitFiles.isEmpty();
        }
    }

    public static List<CloneRecord> load(Context ctx) {
        List<CloneRecord> out = new ArrayList<CloneRecord>();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_LIST, "");
        if (raw == null || raw.length() == 0) return out;
        for (String line : raw.split("\n")) {
            if (line.length() == 0) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 4) continue;
            try {
                CloneRecord r = new CloneRecord(p[0], p[1], p[2],
                        Long.parseLong(p[3]));
                if (p.length >= 5 && p[4].length() > 0) {
                    for (String f : p[4].split(",", -1)) {
                        if (f.length() > 0) r.splitFiles.add(f);
                    }
                }
                out.add(r);
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public static void add(Context ctx, CloneRecord rec) {
        List<CloneRecord> all = load(ctx);
        for (CloneRecord r : all) {
            if (r.packageName.equals(rec.packageName)) {
                // Sudah ada: update label/versi/split saja, jangan duplikat baris.
                r.label = rec.label;
                r.versionName = rec.versionName;
                r.splitFiles = rec.splitFiles;
                save(ctx, all);
                return;
            }
        }
        all.add(0, rec); // terbaru di atas
        save(ctx, all);
    }

    public static void remove(Context ctx, String packageName) {
        List<CloneRecord> all = load(ctx);
        List<CloneRecord> kept = new ArrayList<CloneRecord>();
        for (CloneRecord r : all) {
            if (!r.packageName.equals(packageName)) kept.add(r);
        }
        save(ctx, kept);
    }

    public static boolean contains(Context ctx, String packageName) {
        for (CloneRecord r : load(ctx)) {
            if (r.packageName.equals(packageName)) return true;
        }
        return false;
    }

    private static void save(Context ctx, List<CloneRecord> all) {
        StringBuilder sb = new StringBuilder();
        for (CloneRecord r : all) {
            sb.append(r.packageName).append('\t')
                    .append(safe(r.label)).append('\t')
                    .append(safe(r.versionName)).append('\t')
                    .append(r.createdAt).append('\t')
                    .append(joinSplits(r.splitFiles)).append('\n');
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LIST, sb.toString()).apply();
    }

    /** Gabung nama file split dengan koma (tanpa tab/newline — aman di baris). */
    private static String joinSplits(List<String> files) {
        if (files == null || files.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String f : files) {
            if (f == null) continue;
            String clean = f.replace(',', '_').replace('\t', '_').replace('\n', '_');
            if (clean.length() == 0) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(clean);
        }
        return sb.toString();
    }

    private static String safe(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ');
    }
}
