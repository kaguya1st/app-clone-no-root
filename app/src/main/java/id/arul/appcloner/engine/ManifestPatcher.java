package id.arul.appcloner.engine;

/**
 * Aturan patch manifest untuk clone.
 *
 * Prinsip kunci (supaya clone bisa jalan tanpa menulis ulang dex):
 *  - Package name diganti ke package BARU (identitas aplikasi di
 *    PackageManager, direktori data, proses).
 *  - Nama komponen (activity/service/receiver/provider/application)
 *    yang relatif (".MainActivity") dibuat ABSOLUT dengan package LAMA
 *    ("id.arul.x.MainActivity") — karena kelas di dex tetap berada di
 *    package lama. Kalau dibiarkan relatif, sistem akan mencari kelas
 *    di package baru dan aplikasi crash saat dibuka.
 *  - Provider authorities diganti prefix package-nya ke package baru
 *    supaya tidak bentrok "duplicate provider authority" dengan aplikasi
 *    aslinya.
 *  - Label aplikasi/activity diganti ke nama custom.
 *  - Permission yang didefinisikan aplikasi itu sendiri diganti prefix
 *    package-nya (supaya tidak bentrok INSTALL_FAILED_DUPLICATE_PERMISSION).
 *
 * Yang TIDAK diubah (batasan v1): nama package yang di-hardcode di dalam
 * kode dex / resource string, meta-data, dan native library.
 */
public class ManifestPatcher {

    public static final String ANDROID_NS =
            "http://schemas.android.com/apk/res/android";

    public static class Report {
        public String oldPackage;
        public String newPackage;
        public String newLabel;
        public int componentsAbsolutized;
        public int authoritiesPatched;
        public int labelsSet;
        public int permissionsPatched;
        public int targetPackagesPatched;
        public int metaDataPatched;
        public int miscPatched;

        @Override
        public String toString() {
            return "ManifestPatcher: " + oldPackage + " -> " + newPackage
                    + " | label='" + newLabel + "'"
                    + " | komponen di-absolut-kan=" + componentsAbsolutized
                    + " | authorities=" + authoritiesPatched
                    + " | label=" + labelsSet
                    + " | permission=" + permissionsPatched
                    + " | targetPackage=" + targetPackagesPatched
                    + " | meta-data=" + metaDataPatched
                    + " | lain=" + miscPatched;
        }
    }

    /**
     * Patch manifest yang sudah di-parse. Mengubah Axml di tempat.
     *
     * @throws Exception kalau package manifest tidak cocok dengan oldPackage.
     */
    public static Report patch(Axml ax, String oldPackage,
                               String newPackage, String newLabel) throws Exception {
        return patch(ax, oldPackage, newPackage, newLabel, false);
    }

    /**
     * @param compatMode mode kompatibilitas per aplikasi: targetSdk
     *        diturunkan maks 28 (hindari penolakan install/FC akibat
     *        aturan targetSdk baru: exported wajib, splash, exact alarm,
     *        dll. pada aplikasi lama) + requestLegacyExternalStorage
     *        dinyalakan bila atributnya ada. Coba mode ini kalau clone
     *        mode standar FC/gagal install.
     */
    public static Report patch(Axml ax, String oldPackage,
                               String newPackage, String newLabel,
                               boolean compatMode) throws Exception {
        Report rep = new Report();
        rep.oldPackage = oldPackage;
        rep.newPackage = newPackage;
        rep.newLabel = newLabel;

        String pkg = ax.getPackage();
        if (pkg == null) {
            throw new Exception("Atribut package tidak ditemukan di manifest");
        }
        if (!pkg.equals(oldPackage)) {
            throw new Exception("Package manifest (" + pkg
                    + ") tidak cocok dengan yang diharapkan (" + oldPackage + ")");
        }

        // 1. Package name -> baru.
        Axml.Element manifest = ax.manifestElement();
        Axml.Attr pkgAttr = manifest.findAttr(ax, "package", null);
        if (pkgAttr == null) {
            throw new Exception("Atribut package tidak ditemukan di elemen manifest");
        }
        ax.setAttrString(pkgAttr, newPackage);

        // Suffix clone untuk nama yang TIDAK diawali package lama
        // (mis. permission "com.foo.PERMISSION" di aplikasi com.bar):
        // tanpa rename, install gagal DUPLICATE_PERMISSION / duplicate
        // provider authority karena nama sama dengan aplikasi asli tapi
        // signature beda. v1.4: semua permission yang didefinisikan
        // aplikasi ini + semua authorities ikut di-rename.
        final String suffix = newPackage.startsWith(oldPackage)
                ? newPackage.substring(oldPackage.length()) : ".clone";
        java.util.Set<String> definedPerms = new java.util.HashSet<String>();
        for (Axml.Element el : ax.getElements()) {
            if (el.name.equals("permission")
                    || el.name.equals("permission-group")
                    || el.name.equals("permission-tree")) {
                Axml.Attr n = el.findAttr(ax, "name", ANDROID_NS);
                if (n != null && n.dataType == Axml.VAL_STRING) {
                    definedPerms.add(n.stringValue(ax));
                }
            }
        }

        // sharedUserId: kalau dipertahankan, install clone ditolak
        // (shared user milik signature lain). Ganti jadi unik per clone.
        Axml.Attr suid = manifest.findAttr(ax, "sharedUserId", ANDROID_NS);
        if (suid != null && suid.dataType == Axml.VAL_STRING) {
            ax.setAttrString(suid, newPackage + ".shared");
            rep.miscPatched++;
        }

        // isSplitRequired=false: base tidak menolak jalan bila satu split
        // config gagal ter-install (pola merge-split OpenClone/ARSCLib).
        Axml.Attr isr = manifest.findAttr(ax, "isSplitRequired", ANDROID_NS);
        if (isr != null) { ax.setAttrBool(isr, false); rep.miscPatched++; }

        // v1.5 (Quetta res=-2): extractNativeLibs=false mewajibkan semua
        // .so STORED+page-aligned dan handler executable Chromium tidak
        // bisa di-exec dari dalam ZIP. Clone dipaksa true: installer
        // mengekstrak native libs, selalu bisa install+jalan.
        for (Axml.Element el : ax.getElements()) {
            if (el.name.equals("application")) {
                Axml.Attr enl = el.findAttr(ax, "extractNativeLibs", ANDROID_NS);
                if (enl != null) { ax.setAttrBool(enl, true); rep.miscPatched++; }
            }
        }

        if (compatMode) {
            for (Axml.Element el : ax.getElements()) {
                if (el.name.equals("uses-sdk")) {
                    Axml.Attr t = el.findAttr(ax, "targetSdkVersion", ANDROID_NS);
                    if (t != null && t.dataType == Axml.VAL_INT_DEC && t.data > 28) {
                        ax.setAttrInt(t, 28);
                        rep.miscPatched++;
                    }
                }
                if (el.name.equals("application")) {
                    Axml.Attr r = el.findAttr(ax,
                            "requestLegacyExternalStorage", ANDROID_NS);
                    if (r != null) { ax.setAttrBool(r, true); rep.miscPatched++; }
                }
            }
        }

        // 2. Jalan tiap elemen.
        for (Axml.Element el : ax.getElements()) {
            String en = el.name;

            boolean isComponent = en.equals("instrumentation")
                    || en.equals("activity")
                    || en.equals("activity-alias")
                    || en.equals("service")
                    || en.equals("receiver")
                    || en.equals("provider")
                    || en.equals("application");
            if (isComponent) {
                Axml.Attr name = el.findAttr(ax, "name", ANDROID_NS);
                if (name != null && name.dataType == Axml.VAL_STRING) {
                    String v = name.stringValue(ax);
                    String nv = absolutize(v, oldPackage);
                    if (nv != null) {
                        ax.setAttrString(name, nv);
                        rep.componentsAbsolutized++;
                    }
                }
            }

            if (en.equals("activity-alias")) {
                Axml.Attr ta = el.findAttr(ax, "targetActivity", ANDROID_NS);
                if (ta != null && ta.dataType == Axml.VAL_STRING) {
                    String v = ta.stringValue(ax);
                    String nv = absolutize(v, oldPackage);
                    if (nv != null) {
                        ax.setAttrString(ta, nv);
                        rep.componentsAbsolutized++;
                    }
                }
            }

            if (en.equals("provider")) {
                Axml.Attr au = el.findAttr(ax, "authorities", ANDROID_NS);
                if (au != null && au.dataType == Axml.VAL_STRING) {
                    String v = au.stringValue(ax);
                    String nv = renameAuthorities(v, oldPackage, newPackage, suffix);
                    if (nv != null) {
                        ax.setAttrString(au, nv);
                        rep.authoritiesPatched++;
                    }
                }
            }

            if (en.equals("permission") || en.equals("permission-group")
                    || en.equals("permission-tree")
                    || en.equals("uses-permission")
                    || en.equals("uses-permission-sdk-23")
                    || en.equals("uses-permission-sdk-m")) {
                Axml.Attr n = el.findAttr(ax, "name", ANDROID_NS);
                if (n != null && n.dataType == Axml.VAL_STRING) {
                    String v = n.stringValue(ax);
                    String nv = replacePackagePrefix(v, oldPackage, newPackage);
                    if (nv == null && definedPerms.contains(v)) {
                        nv = v + (suffix.length() > 0 ? suffix : ".clone");
                    }
                    if (nv != null) {
                        ax.setAttrString(n, nv);
                        rep.permissionsPatched++;
                    }
                }
            }

            // Atribut permission di komponen (activity/service/receiver/
            // provider) yang menunjuk permission definisi sendiri.
            String[] permAttrs = {"permission", "readPermission", "writePermission"};
            for (String pa : permAttrs) {
                Axml.Attr n = el.findAttr(ax, pa, ANDROID_NS);
                if (n != null && n.dataType == Axml.VAL_STRING) {
                    String v = n.stringValue(ax);
                    String nv = replacePackagePrefix(v, oldPackage, newPackage);
                    if (nv == null && definedPerms.contains(v)) {
                        nv = v + (suffix.length() > 0 ? suffix : ".clone");
                    }
                    if (nv != null) {
                        ax.setAttrString(n, nv);
                        rep.permissionsPatched++;
                    }
                }
            }

            // Atribut kelas lain di <application>: absolut-kan dgn package lama.
            if (en.equals("application")) {
                String[] classAttrs = {"backupAgent", "manageSpaceActivity",
                        "appComponentFactory", "zygotePreloadName"};
                for (String ca : classAttrs) {
                    Axml.Attr n = el.findAttr(ax, ca, ANDROID_NS);
                    if (n != null && n.dataType == Axml.VAL_STRING) {
                        String nv = absolutize(n.stringValue(ax), oldPackage);
                        if (nv != null) {
                            ax.setAttrString(n, nv);
                            rep.componentsAbsolutized++;
                        }
                    }
                }
            }

            // meta-data value string berawalan package lama (authority
            // FileProvider, account type, dll.) ikut package baru.
            if (en.equals("meta-data")) {
                Axml.Attr n = el.findAttr(ax, "value", ANDROID_NS);
                if (n != null && n.dataType == Axml.VAL_STRING) {
                    String nv = replacePackagePrefix(
                            n.stringValue(ax), oldPackage, newPackage);
                    if (nv != null) {
                        ax.setAttrString(n, nv);
                        rep.metaDataPatched++;
                    }
                }
            }

            // process / taskAffinity berawalan package lama -> package baru
            // (hindari bentrok proses & task dengan aplikasi asli).
            String[] prefixAttrs = {"process", "taskAffinity"};
            for (String pa : prefixAttrs) {
                Axml.Attr n = el.findAttr(ax, pa, ANDROID_NS);
                if (n != null && n.dataType == Axml.VAL_STRING) {
                    String nv = replacePackagePrefix(
                            n.stringValue(ax), oldPackage, newPackage);
                    if (nv != null) {
                        ax.setAttrString(n, nv);
                        rep.miscPatched++;
                    }
                }
            }

            if (en.equals("application") || en.equals("activity")
                    || en.equals("service") || en.equals("receiver")) {
                Axml.Attr lab = el.findAttr(ax, "label", ANDROID_NS);
                if (lab != null) {
                    ax.setAttrString(lab, newLabel);
                    rep.labelsSet++;
                }
            }

            Axml.Attr tp = el.findAttr(ax, "targetPackage", ANDROID_NS);
            if (tp != null && tp.dataType == Axml.VAL_STRING) {
                String v = tp.stringValue(ax);
                String nv = replacePackagePrefix(v, oldPackage, newPackage);
                if (nv != null) {
                    ax.setAttrString(tp, nv);
                    rep.targetPackagesPatched++;
                }
            }
        }
        return rep;
    }

    /**
     * Buat nama komponen jadi absolut dengan package LAMA.
     * ".MainActivity" -&gt; "id.arul.x.MainActivity",
     * "MainActivity" -&gt; "id.arul.x.MainActivity".
     * Kembalikan null kalau sudah absolut (tidak perlu diubah).
     */
    static String absolutize(String v, String oldPackage) {
        if (v == null || v.length() == 0) return null;
        if (v.charAt(0) == '.') return oldPackage + v;
        if (v.indexOf('.') < 0) return oldPackage + "." + v;
        return null;
    }

    /**
     * Ganti prefix package: "id.arul.x" -&gt; "id.arul.x2",
     * "id.arul.x.foo" -&gt; "id.arul.x2.foo".
     * Kembalikan null kalau tidak diawali package lama.
     */
    static String replacePackagePrefix(String v, String oldPackage, String newPackage) {
        if (v == null) return null;
        if (v.equals(oldPackage)) return newPackage;
        if (v.startsWith(oldPackage + ".")) {
            return newPackage + v.substring(oldPackage.length());
        }
        return null;
    }

    /**
     * Rename SEMUA authorities: prefix package lama -> package baru;
     * authority lain (custom, tidak diawali package) diberi suffix clone
     * supaya tidak bentrok duplicate authority dengan aplikasi asli.
     */
    static String renameAuthorities(String v, String oldPackage,
                                    String newPackage, String suffix) {
        if (v == null) return null;
        String[] parts = v.split(";", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(';');
            String nv = replacePackagePrefix(parts[i], oldPackage, newPackage);
            if (nv == null && parts[i].length() > 0) {
                nv = parts[i] + (suffix.length() > 0 ? suffix : ".clone");
            }
            sb.append(nv != null ? nv : parts[i]);
        }
        String out = sb.toString();
        return out.equals(v) ? null : out;
    }

    /** Sama seperti di atas, untuk nilai authorities yang dipisah ';'. */
    static String replacePackagePrefixMulti(String v, String oldPackage, String newPackage) {
        if (v == null) return null;
        String[] parts = v.split(";", -1);
        boolean changed = false;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(';');
            String nv = replacePackagePrefix(parts[i], oldPackage, newPackage);
            if (nv != null) {
                sb.append(nv);
                changed = true;
            } else {
                sb.append(parts[i]);
            }
        }
        return changed ? sb.toString() : null;
    }
}
