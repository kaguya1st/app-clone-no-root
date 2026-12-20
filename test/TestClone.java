package id.arul.appcloner.engine;

import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

/**
 * Harness uji SANDBOX (bukan bagian APK): jalankan pipeline clone lengkap
 * (patch + arsc + v1 + zipalign + v2) pada APK nyata.
 *
 * Pakai: java TestClone <apk-masuk> <pkg-lama> <pkg-baru> <label> <apk-keluar>
 *        <keystore> <storepass> <alias> <keypass>
 */
public class TestClone {

    public static void main(String[] args) throws Exception {
        if (args.length != 9) {
            System.out.println("Pakai: TestClone <apk> <pkg-lama> <pkg-baru> <label> <apk-keluar>"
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

        KeyStore ks = KeyStore.getInstance("JKS");
        FileInputStream fis = new FileInputStream(ksPath);
        try {
            ks.load(fis, ksPass.toCharArray());
        } finally {
            fis.close();
        }
        PrivateKey key = (PrivateKey) ks.getKey(alias, keyPass.toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        System.out.println("Kunci: " + key.getAlgorithm() + " (" + key.getFormat() + ")");
        System.out.println("Sertifikat: " + cert.getSubjectX500Principal().getName());
        System.out.println("Serial: " + cert.getSerialNumber());

        CloneEngine.Result r = CloneEngine.cloneApk(
                new File(inApk), oldPkg, newPkg, label, new File(outApk),
                key, cert,
                new CloneEngine.ProgressListener() {
                    @Override
                    public void onProgress(String step) {
                        System.out.println(step);
                    }
                });

        System.out.println("=== HASIL ===");
        System.out.println("Input : " + r.inputSize + " byte");
        System.out.println("Output: " + r.outputSize + " byte -> " + outApk);
        System.out.println("Package: " + r.oldPackage + " -> " + r.newPackage);
        System.out.println("Label  : " + r.newLabel);
        System.out.println("ARSC   : ada=" + r.arscPresent + ", di-patch=" + r.arscPatched);
        System.out.println("Waktu : " + r.elapsedMs + " ms");
    }
}
