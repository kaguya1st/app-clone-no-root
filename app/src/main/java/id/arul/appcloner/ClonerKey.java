package id.arul.appcloner;

import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.math.BigInteger;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Calendar;

/**
 * Kunci penanda tangan clone — dibuat SEKALI di AndroidKeyStore dan
 * tidak pernah keluar dari sana (private key tidak bisa diekspor).
 *
 * AndroidKeyStore menghasilkan pasangan RSA 2048 + sertifikat
 * self-signed (CN=App Cloner By Kaguya). Sertifikat yang sama dipakai
 * untuk semua clone, jadi semua clone berbagi signature — persis
 * seperti satu developer yang menandatangani banyak aplikasi.
 *
 * Keamanan (review-owasp-security): kunci tidak disimpan di file,
 * tidak di-hardcode, tidak dikirim ke mana pun; Signature API
 * (SHA256withRSA) adalah satu-satunya jalan memakai kunci ini.
 * Sertifikat self-signed memang TIDAK dipercaya Play Store — clone
 * memang tidak untuk Play Store (lihat README).
 */
public class ClonerKey {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "app-cloner-signing-key";

    public static class KeyMaterial {
        public PrivateKey privateKey;
        public X509Certificate certificate;
    }

    /** Ambil (atau buat bila belum ada) material kunci penanda tangan. */
    public static synchronized KeyMaterial getOrCreate() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            generate(ks);
        }
        KeyMaterial out = new KeyMaterial();
        out.privateKey = (PrivateKey) ks.getKey(ALIAS, null);
        Certificate cert = ks.getCertificate(ALIAS);
        if (!(cert instanceof X509Certificate)) {
            throw new Exception("Sertifikat kunci cloner bukan X.509");
        }
        out.certificate = (X509Certificate) cert;
        return out;
    }

    private static void generate(KeyStore ks) throws Exception {
        Calendar start = Calendar.getInstance();
        Calendar end = Calendar.getInstance();
        end.add(Calendar.YEAR, 25);
        KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE);
        KeyGenParameterSpec.Builder spec =
                new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                        .setKeySize(2048)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                        .setCertificateSubject(
                                new javax.security.auth.x500.X500Principal(
                                        "CN=App Cloner By Kaguya, OU=IT Community, O=Kaguya, C=ID"))
                        .setKeyValidityStart(start.getTime())
                        .setKeyValidityEnd(end.getTime());
        // setCertificateSerialNumber baru ada di API 24+ — jaga HP lama.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            spec.setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()));
        }
        kpg.initialize(spec.build());
        kpg.generateKeyPair();
    }
}
