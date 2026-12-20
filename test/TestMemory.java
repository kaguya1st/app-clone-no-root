package id.arul.appcloner.engine;

import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

/**
 * Harness uji MEMORI (bukan bagian APK): clone APK BESAR dengan heap
 * kecil — membuktikan mesin v1.3 (streaming) tidak lagi OOM.
 *
 * Bukti regresi: kode v1.2 dengan -Xmx128m OOM di ApkZip.readAll pada
 * APK 42 MB (68 MB uncompressed) — lihat README v1.3. Mesin v1.3 harus
 * SELESAI dengan -Xmx64m pada fixture yang sama (kini ~62 MB file /
 * ~88 MB uncompressed, termasuk entry DEFLATED yang tidak bisa
 * dikompresi — lihat run-tests.sh).
 *
 * Pakai: java -Xmx64m TestMemory <apk-besar> <pkg-lama> <pkg-baru> <label>
 *        <apk-keluar> <keystore> <storepass> <alias> <keypass>
 */
public class TestMemory {

    public static void main(String[] args) throws Exception {
        if (args.length != 9) {
            System.out.println("Pakai: TestMemory <apk> <pkg-lama> <pkg-baru> <label> <apk-keluar>"
                    + " <keystore> <storepass> <alias> <keypass>");
            System.exit(2);
        }
        String inApk = args[0];
        String oldPkg = args[1];
        String newPkg = args[2];
        String label = args[3];
        String outApk = args[4];
        String ksPath = args[5];
        String ksPass = args[6];
        String alias = args[7];
        String keyPass = args[8];

        Runtime rt = Runtime.getRuntime();
        System.out.println("Heap maks (-Xmx): " + rt.maxMemory() / 1048576 + " MB");
        System.out.println("Input : " + new File(inApk).length() + " byte");

        KeyStore ks = KeyStore.getInstance("JKS");
        FileInputStream fis = new FileInputStream(ksPath);
        try {
            ks.load(fis, ksPass.toCharArray());
        } finally {
            fis.close();
        }
        PrivateKey key = (PrivateKey) ks.getKey(alias, keyPass.toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);

        CloneEngine.Result r = CloneEngine.cloneApk(
                new File(inApk), oldPkg, newPkg, label, new File(outApk),
                key, cert,
                new CloneEngine.ProgressListener() {
                    @Override
                    public void onProgress(String step) {
                        System.out.println(step);
                    }
                });

        long used = rt.totalMemory() - rt.freeMemory();
        System.out.println("=== HASIL ===");
        System.out.println("Output: " + r.outputSize + " byte -> " + outApk);
        System.out.println("Waktu : " + r.elapsedMs + " ms");
        System.out.println("Heap terpakai sesudah clone: " + used / 1048576 + " MB"
                + " (total dialokasikan JVM: " + rt.totalMemory() / 1048576 + " MB)");
        System.out.println("PASS: clone APK besar selesai tanpa OOM");
    }
}
