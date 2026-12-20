package id.arul.appcloner.engine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Harness uji SANDBOX (bukan bagian APK): patch manifest sebuah APK nyata,
 * tulis ulang ke APK baru, lalu biarkan aapt/apksigner memverifikasi.
 *
 * Pakai: java TestManifest <apk-masuk> <package-lama> <package-baru> <label-baru> <apk-keluar>
 * Contoh: java TestManifest FastCharge-v1.6.apk id.arul.fastcharge id.arul.fastcharge2 guru out.apk
 */
public class TestManifest {

    public static void main(String[] args) throws Exception {
        if (args.length != 5) {
            System.out.println("Pakai: TestManifest <apk-masuk> <pkg-lama> <pkg-baru> <label> <apk-keluar>");
            System.exit(2);
        }
        String inApk = args[0];
        String oldPkg = args[1];
        String newPkg = args[2];
        String label = args[3];
        String outApk = args[4];

        // Baca AndroidManifest.xml dari APK.
        ZipFile zf = new ZipFile(new File(inApk));
        ZipEntry manifestEntry = zf.getEntry("AndroidManifest.xml");
        if (manifestEntry == null) throw new Exception("AndroidManifest.xml tidak ada");
        byte[] manifestBytes = readAll(zf.getInputStream(manifestEntry));
        System.out.println("Manifest asli: " + manifestBytes.length + " byte");

        Axml ax = Axml.parse(manifestBytes);
        System.out.println("String pool: " + ax.getStrings().size() + " string, UTF-8=" + ax.isUtf8());
        System.out.println("Package asli: " + ax.getPackage());

        ManifestPatcher.Report rep = ManifestPatcher.patch(ax, oldPkg, newPkg, label);
        System.out.println(rep);

        byte[] patched = ax.serialize();
        System.out.println("Manifest hasil patch: " + patched.length + " byte");

        // Verifikasi round-trip: parse lagi hasil patch.
        Axml ax2 = Axml.parse(patched);
        System.out.println("Round-trip package: " + ax2.getPackage());
        if (!newPkg.equals(ax2.getPackage())) {
            throw new Exception("Round-trip GAGAL: package tidak berubah");
        }

        // Tulis APK baru (salin semua entry, ganti manifest saja).
        FileOutputStream fos = new FileOutputStream(outApk);
        ZipOutputStream zos = new ZipOutputStream(fos);
        java.util.Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            String name = e.getName();
            if (name.startsWith("META-INF/")) continue; // buang signature lama
            byte[] data;
            if (name.equals("AndroidManifest.xml")) {
                data = patched;
            } else {
                data = readAll(zf.getInputStream(e));
            }
            ZipEntry ne = new ZipEntry(name);
            ne.setMethod(e.getMethod());
            ne.setTime(e.getTime());
            if (e.getMethod() == ZipEntry.STORED) {
                // ZipOutputStream butuh ukuran + CRC di muka untuk STORED.
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(data);
                ne.setSize(data.length);
                ne.setCompressedSize(data.length);
                ne.setCrc(crc.getValue());
            }
            zos.putNextEntry(ne);
            zos.write(data);
            zos.closeEntry();
        }
        zos.close();
        zf.close();
        System.out.println("APK hasil patch ditulis: " + outApk);
    }

    static byte[] readAll(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toByteArray();
    }
}
