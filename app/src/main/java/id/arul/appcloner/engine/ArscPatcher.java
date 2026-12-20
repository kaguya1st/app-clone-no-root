package id.arul.appcloner.engine;

/**
 * Patch nama package di resources.arsc.
 *
 * resources.arsc menyimpan nama package di header tiap package chunk
 * (ResTable_package: id u32 lalu name[128] UTF-16 = 256 byte, di offset
 * 12 dalam chunk). Field ini panjangnya tetap (128 char), jadi patch
 * dilakukan in-place: tulis nama baru sebagai UTF-16LE, diakhiri NUL,
 * sisa field di-nol-kan. Nama package baru harus &lt;= 127 karakter.
 *
 * Hanya package chunk yang namanya cocok dengan package lama yang
 * di-patch (chunk library seperti "android" dilewati). Kembalikan true
 * kalau ada yang di-patch.
 */
public class ArscPatcher {

    private static final int TYPE_PACKAGE = 0x0200;
    private static final int PACKAGE_NAME_CHARS = 128; // ResTable_package.name[128]

    /**
     * @return true kalau nama package berhasil di-patch.
     */
    public static boolean patchPackageName(byte[] arsc, String oldPackage,
                                           String newPackage) throws Exception {
        if (newPackage.length() > PACKAGE_NAME_CHARS - 1) {
            throw new Exception("Package baru terlalu panjang untuk resources.arsc"
                    + " (max " + (PACKAGE_NAME_CHARS - 1) + " karakter): " + newPackage);
        }
        if (arsc == null || arsc.length < 12) {
            throw new Exception("resources.arsc terlalu pendek");
        }
        int fileType = u16(arsc, 0);
        if (fileType != 0x0002) {
            throw new Exception("Bukan resources.arsc (type=0x" + Integer.toHexString(fileType) + ")");
        }
        boolean patched = false;
        int pos = 12; // setelah header ResTable (type 2 + headerSize 2 + size 4 + packageCount 4)
        while (pos + 8 <= arsc.length) {
            int type = u16(arsc, pos);
            int size = u32(arsc, pos + 4);
            if (size < 8 || pos + size > arsc.length) {
                throw new Exception("Chunk arsc rusak di offset " + pos);
            }
            if (type == TYPE_PACKAGE) {
                int nameOff = pos + 12; // id u32 di offset 8, name[128] di offset 12
                String cur = readUtf16(arsc, nameOff, PACKAGE_NAME_CHARS);
                if (cur.equals(oldPackage)) {
                    writeUtf16(arsc, nameOff, newPackage);
                    patched = true;
                }
            }
            pos += size;
        }
        return patched;
    }

    /** Baca string UTF-16LE yang diakhiri NUL (maks maxChars char). */
    private static String readUtf16(byte[] d, int off, int maxChars) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < maxChars; i++) {
            int c = u16(d, off + i * 2);
            if (c == 0) break;
            sb.append((char) c);
        }
        return sb.toString();
    }

    /** Tulis string sebagai UTF-16LE + NUL, nol-kan sisa field. */
    private static void writeUtf16(byte[] d, int off, String s) {
        for (int i = 0; i < PACKAGE_NAME_CHARS; i++) {
            int c = i < s.length() ? s.charAt(i) : 0;
            d[off + i * 2] = (byte) (c & 0xFF);
            d[off + i * 2 + 1] = (byte) ((c >> 8) & 0xFF);
        }
    }

    private static int u16(byte[] d, int pos) {
        return (d[pos] & 0xFF) | ((d[pos + 1] & 0xFF) << 8);
    }

    private static int u32(byte[] d, int pos) {
        return (d[pos] & 0xFF) | ((d[pos + 1] & 0xFF) << 8)
                | ((d[pos + 2] & 0xFF) << 16) | ((d[pos + 3] & 0xFF) << 24);
    }
}
