package id.arul.appcloner.engine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Penanda tangan APK murni Java (tanpa apksigner/jarsigner di HP).
 *
 * v1 (JAR signing): MANIFEST.MF + CLONER.SF + CLONER.RSA (PKCS#7 SignedData,
 * DER ditulis tangan — tidak ada API PKCS#7 publik di java.security).
 * Dipakai untuk kompatibilitas perangkat lama; v1 SAJA tidak cukup untuk
 * aplikasi targetSdk 30+.
 *
 * v2 (APK Signature Scheme v2, ID block 0x7109871a): SATU top-level digest
 * atas tiga section (konten sebelum CD, central directory, EOCD tanpa
 * signing block) dengan chunk 1 MB (prefix 0xA5 + panjang chunk, final
 * prefix 0x5A + JUMLAH chunk), signature RSA SHA-256 atas signedData.
 * WAJIB untuk targetSdk 30+ (Android 11+) dan yang dicek Play Protect /
 * installer modern. Dibuktikan terhadap implementasi apksig resmi
 * (oracle: digest library == digest di block v2 buatan apksigner).
 *
 * Kunci: (PrivateKey, X509Certificate). Di aplikasi, kunci dibuat sekali
 * di AndroidKeyStore (tidak bisa diekspor); di harness sandbox, kunci
 * dibaca dari keystore JKS/PKCS12.
 */
public class ApkSigner {

    // ---- v1 ----

    /** Hasil v1: tiga file META-INF/ (byte mentah, ditulis ke ZIP sesudahnya). */
    public static class V1Files {
        public byte[] manifestBytes;
        public byte[] sfBytes;
        public byte[] rsaBytes;
    }

    /**
     * Bangun MANIFEST.MF + CLONER.SF + CLONER.RSA dari metadata entry
     * (v1.3: digest SHA-256 tiap entry sudah dihitung saat streaming —
     * tidak perlu lagi data entry di RAM).
     */
    public static V1Files signV1(List<ApkZip.EntryMeta> entries, PrivateKey key,
                                 X509Certificate cert) throws Exception {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");

        // MANIFEST.MF — simpan tiap section supaya .SF bisa mendigest-nya.
        StringBuilder mf = new StringBuilder();
        mf.append("Manifest-Version: 1.0\r\n");
        mf.append("Created-By: 1.0 (App Cloner By Kaguya)\r\n");
        mf.append("\r\n");
        List<String> sections = new ArrayList<String>();
        for (ApkZip.EntryMeta e : entries) {
            if (e.name.startsWith("META-INF/")) continue;
            String digest = base64(e.digest);
            String section = "Name: " + e.name + "\r\n"
                    + "SHA-256-Digest: " + digest + "\r\n\r\n";
            sections.add(section);
            mf.append(section);
        }
        byte[] mfBytes = mf.toString().getBytes("UTF-8");

        // CLONER.SF
        StringBuilder sf = new StringBuilder();
        sf.append("Signature-Version: 1.0\r\n");
        sf.append("Created-By: 1.0 (App Cloner By Kaguya)\r\n");
        sf.append("SHA-256-Digest-Manifest: ")
                .append(base64(sha256.digest(mfBytes))).append("\r\n");
        sf.append("\r\n");
        int i = 0;
        for (ApkZip.EntryMeta e : entries) {
            if (e.name.startsWith("META-INF/")) continue;
            String section = sections.get(i++);
            String digest = base64(sha256.digest(section.getBytes("UTF-8")));
            sf.append("Name: ").append(e.name).append("\r\n");
            sf.append("SHA-256-Digest: ").append(digest).append("\r\n");
            sf.append("\r\n");
        }
        byte[] sfBytes = sf.toString().getBytes("UTF-8");

        // CLONER.RSA — PKCS#7 SignedData atas .SF
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key);
        sig.update(sfBytes);
        byte[] signature = sig.sign();
        byte[] rsaBytes = buildPkcs7(sfBytes, signature, cert);

        V1Files out = new V1Files();
        out.manifestBytes = mfBytes;
        out.sfBytes = sfBytes;
        out.rsaBytes = rsaBytes;
        return out;
    }

    // ---- PKCS#7 (DER tulis tangan) ----

    private static byte[] buildPkcs7(byte[] content, byte[] signature,
                                     X509Certificate cert) throws Exception {
        byte[] algSha256 = derSequence(
                derOid("2.16.840.1.101.3.4.2.1"), derNull());
        // ContentInfo data: OID data + [0] OCTET STRING(content)
        byte[] contentInfo = derSequence(
                derOid("1.2.840.113549.1.7.1"),
                derExplicit(0, derOctetString(content)));
        // SignerInfo (tanpa authenticated attributes: signature atas content langsung)
        // Urutan field PKCS#7: version, issuerAndSerialNumber, digestAlgorithm,
        // signatureAlgorithm, signature. signatureAlgorithm WAJIB ada (SEQUENCE)
        // — tanpanya apksigner gagal parse v1 ("Expected SEQUENCE, found OCTET STRING").
        byte[] algSha256WithRsa = derSequence(
                derOid("1.2.840.113549.1.1.11"), derNull());
        byte[] issuer = cert.getIssuerX500Principal().getEncoded();
        byte[] signerInfo = derSequence(
                derInteger(BigInteger.ONE),
                derSequence(issuer, derInteger(cert.getSerialNumber())),
                algSha256,
                algSha256WithRsa,
                derOctetString(signature));
        // SignedData
        byte[] signedData = derSequence(
                derInteger(BigInteger.ONE),
                derSet(algSha256),
                contentInfo,
                derExplicit(0, cert.getEncoded()),
                derSet(signerInfo));
        // ContentInfo luar: OID signedData + [0] SignedData
        return derSequence(
                derOid("1.2.840.113549.1.7.2"),
                derExplicit(0, signedData));
    }

    private static byte[] derLength(int len) {
        if (len < 128) return new byte[]{(byte) len};
        int numBytes = 0;
        int tmp = len;
        while (tmp > 0) { numBytes++; tmp >>= 8; }
        byte[] out = new byte[1 + numBytes];
        out[0] = (byte) (0x80 | numBytes);
        for (int i = numBytes - 1; i >= 0; i--) {
            out[1 + i] = (byte) (len & 0xFF);
            len >>= 8;
        }
        return out;
    }

    private static byte[] derTlv(int tag, byte[] content) {
        byte[] lenBytes = derLength(content.length);
        byte[] out = new byte[1 + lenBytes.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(lenBytes, 0, out, 1, lenBytes.length);
        System.arraycopy(content, 0, out, 1 + lenBytes.length, content.length);
        return out;
    }

    private static byte[] derSequence(byte[]... parts) {
        return derTlv(0x30, concat(parts));
    }

    private static byte[] derSet(byte[]... parts) {
        return derTlv(0x31, concat(parts));
    }

    private static byte[] derOctetString(byte[] data) {
        return derTlv(0x04, data);
    }

    private static byte[] derNull() {
        return new byte[]{0x05, 0x00};
    }

    private static byte[] derExplicit(int n, byte[] content) {
        return derTlv(0xA0 + n, content);
    }

    private static byte[] derInteger(BigInteger v) {
        return derTlv(0x02, v.toByteArray());
    }

    private static byte[] derOid(String oid) {
        String[] parts = oid.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            long v = Long.parseLong(parts[i]);
            int numBytes = 1;
            long t = v;
            while (t >= 128) { numBytes++; t >>= 7; }
            for (int j = numBytes - 1; j >= 0; j--) {
                int b = (int) ((v >> (7 * j)) & 0x7F);
                if (j > 0) b |= 0x80;
                out.write(b);
            }
        }
        return derTlv(0x06, out.toByteArray());
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    // ---- v2 ----

    private static final long V2_BLOCK_ID = 0x7109871aL;
    private static final int DIGEST_SHA256 = 0x0103; // SHA-256 / RSA PKCS1 v1.5 + SHA-256
    private static final int CHUNK_SIZE = 1024 * 1024; // 1 MB
    private static final byte[] V2_MAGIC = "APK Sig Block 42".getBytes();

    /**
     * Tambah APK Signing Block v2 ke ZIP yang sudah lengkap (termasuk file v1).
     *
     * v1.3 STREAMING: APK unsigned dibaca dari FILE (bukan byte[] di RAM)
     * — digest dihitung per chunk 1 MB sambil membaca file, dan APK final
     * dirakit dengan salin streaming (konten + block + CD + EOCD final).
     * Puncak RAM: ~1 MB buffer, tidak peduli ukuran APK.
     *
     * @param unsignedApk file ZIP tanpa signing block (EOCD offset CD masih lama)
     * @param cdOffset    offset central directory di unsignedApk
     * @param cdSize      ukuran central directory
     * @param outputApk   file APK final (ditulis streaming)
     */
    public static void signV2File(File unsignedApk, int cdOffset, int cdSize,
                                  PrivateKey key, X509Certificate cert,
                                  File outputApk) throws Exception {
        byte[] certBytes = cert.getEncoded();
        // Public key (SubjectPublicKeyInfo DER) — BUKAN sertifikat penuh.
        byte[] pubKeyBytes = cert.getPublicKey().getEncoded();
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");

        // 1. Ukur signing block dulu (pakai digest + signature dummy —
        //    ukurannya deterministik, tidak tergantung nilai digest).
        byte[] dummyDigest = new byte[32];
        byte[] dummySignedData = buildSignedData(
                new byte[][]{dummyDigest}, certBytes);
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key);
        sig.update(dummySignedData);
        byte[] dummySignature = sig.sign();
        byte[] dummyBlock = buildV2V3Block(dummyDigest, certBytes, pubKeyBytes, key);
        int blockSize = dummyBlock.length; // total byte block (termasuk 2 field size + magic)

        // 2. Offset CD final = offset lama + ukuran block.
        int finalCdOffset = cdOffset + blockSize;

        // 3. EOCD final (22 byte) dengan offset CD yang sudah di-update.
        //    Dibaca dari file unsigned (offset = cdOffset + cdSize).
        byte[] finalEocd;
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(unsignedApk, "r");
        try {
            int eocdOffset = cdOffset + cdSize;
            finalEocd = readRange(raf, eocdOffset, 22);
            if (u32(finalEocd, 0) != 0x06054b50) {
                throw new Exception("Signature EOCD salah di offset " + eocdOffset);
            }
            putU32(finalEocd, 12, cdSize);        // ukuran central directory
            putU32(finalEocd, 16, finalCdOffset); // offset central directory

            // 4. SATU top-level digest atas tiga section (konten, CD, EOCD
            //    TANPA signing block — EOCD dengan offset CD = cdOffset,
            //    seperti di unsignedApk). Chunk 1 MB, prefix 0xA5;
            //    top-level prefix 0x5A + JUMLAH chunk (bukan total byte).
            //    Dibuktikan via oracle apksig.
            byte[] topDigest = digestSectionsFile(raf, cdOffset, cdSize, eocdOffset, sha256);

            // 5. SignedData asli + signature asli + block asli.
            byte[] block = buildV2V3Block(topDigest, certBytes, pubKeyBytes, key);
            if (block.length != blockSize) {
                throw new Exception("Ukuran block v2 berubah (" + block.length
                        + " != " + blockSize + ") — kunci tidak deterministik");
            }

            // 6. Rakit APK final dengan salin streaming:
            //    konten [0, cdOffset) + block + CD + EOCD final.
            java.io.FileOutputStream fos = new java.io.FileOutputStream(outputApk);
            java.io.BufferedOutputStream out =
                    new java.io.BufferedOutputStream(fos, 65536);
            try {
                copyRange(raf, out, 0, cdOffset);
                out.write(block);
                copyRange(raf, out, cdOffset, cdSize);
                out.write(finalEocd);
                out.flush();
            } finally {
                out.close();
            }
        } finally {
            raf.close();
        }
    }

    /** Baca tepat {@code length} byte dari file pada offset tertentu. */
    private static byte[] readRange(java.io.RandomAccessFile raf, long offset,
                                    int length) throws Exception {
        byte[] buf = new byte[length];
        raf.seek(offset);
        int read = 0;
        while (read < length) {
            int n = raf.read(buf, read, length - read);
            if (n < 0) throw new Exception("File terpotong saat membaca offset " + offset);
            read += n;
        }
        return buf;
    }

    /** Salin {@code length} byte dari file (offset) ke stream, buffer 64 KB. */
    private static void copyRange(java.io.RandomAccessFile raf,
                                  java.io.OutputStream out,
                                  long offset, long length) throws Exception {
        raf.seek(offset);
        byte[] buf = new byte[65536];
        long remaining = length;
        while (remaining > 0) {
            int n = raf.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) throw new Exception("File terpotong saat menyalin offset " + offset);
            out.write(buf, 0, n);
            remaining -= n;
        }
    }

    /**
     * SATU top-level digest atas tiga section APK (konten sebelum CD,
     * central directory, EOCD) — sesuai spec v2 + implementasi apksig
     * (dibuktikan via oracle: digest library == digest di block v2
     * buatan apksigner untuk file yang sama):
     * tiap section dibagi chunk 1 MB; tiap chunk di-hash sebagai
     * SHA-256(0xA5 || u32LE(panjang chunk) || chunk); hasil akhir =
     * SHA-256(0x5A || u32LE(JUMLAH chunk) || digestChunk1 || digestChunk2 ...).
     * EOCD yang dipakai adalah EOCD TANPA signing block (offset CD = offset
     * CD di unsignedApk, seperti apa adanya di file), BUKAN EOCD final.
     * Semua pembacaan streaming dari file (buffer 1 MB).
     */
    private static byte[] digestSectionsFile(java.io.RandomAccessFile raf,
                                             int cdOffset, int cdSize,
                                             int eocdOffset,
                                             MessageDigest md) throws Exception {
        List<byte[]> chunkDigests = new ArrayList<byte[]>();
        // section 1: konten [0, cdOffset)
        addChunkDigestsFile(raf, 0, cdOffset, md, chunkDigests);
        // section 2: central directory [cdOffset, cdOffset+cdSize)
        addChunkDigestsFile(raf, cdOffset, cdSize, md, chunkDigests);
        // section 3: EOCD (22 byte, dari unsignedApk — offset CD masih lama)
        addChunkDigestsFile(raf, eocdOffset, 22, md, chunkDigests);
        md.reset();
        md.update((byte) 0x5A);
        md.update(u32le(chunkDigests.size())); // JUMLAH chunk, bukan total byte
        for (byte[] cd : chunkDigests) md.update(cd);
        return md.digest();
    }

    /** Hash tiap chunk 1 MB dari satu section file, append ke daftar chunk digest. */
    private static void addChunkDigestsFile(java.io.RandomAccessFile raf,
                                            long offset, long length,
                                            MessageDigest md,
                                            List<byte[]> out) throws Exception {
        byte[] buf = new byte[CHUNK_SIZE];
        long pos = offset;
        long end = offset + length;
        while (pos < end) {
            int chunkLen = (int) Math.min(CHUNK_SIZE, end - pos);
            raf.seek(pos);
            int read = 0;
            while (read < chunkLen) {
                int n = raf.read(buf, read, chunkLen - read);
                if (n < 0) throw new Exception("File terpotong saat digest offset " + pos);
                read += n;
            }
            md.reset();
            md.update((byte) 0xA5);
            md.update(u32le(chunkLen));
            md.update(buf, 0, chunkLen);
            out.add(md.digest());
            pos += chunkLen;
        }
    }

    /** Serialisasi signedData (konten, tanpa prefix panjang luar).
     *  Semua panjang di blok v2 adalah u32 (BUKAN u64) — dibuktikan dari
     *  block v2 buatan apksigner. */
    private static byte[] buildSignedData(byte[][] digests, byte[] certBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // digests: u32 panjang + entries (tiap entry length-prefixed u32:
        // u32 entryLen + u32 algo + u32 digestLen + digest)
        ByteArrayOutputStream dig = new ByteArrayOutputStream();
        for (byte[] d : digests) {
            ByteArrayOutputStream entry = new ByteArrayOutputStream();
            writeU32(entry, DIGEST_SHA256);
            writeU32(entry, d.length);
            entry.write(d);
            writeU32(dig, entry.size());
            dig.write(entry.toByteArray());
        }
        writeU32(out, dig.size());
        out.write(dig.toByteArray());
        // certificates: u32 panjang + (u32 len + cert)
        ByteArrayOutputStream certs = new ByteArrayOutputStream();
        writeU32(certs, certBytes.length);
        certs.write(certBytes);
        writeU32(out, certs.size());
        out.write(certs.toByteArray());
        // additional attributes: kosong
        writeU32(out, 0);
        return out.toByteArray();
    }

    /** Rakit APK Signing Block v2 lengkap dari signedData + signature + cert.
     *  Struktur (panjang dalam = u32; hanya size block + pair length = u64):
     *  block = [u64 size][pair][u64 size][magic "APK Sig Block 42"]
     *  pair  = [u64 len=4+len(value)][u32 id=0x7109871a][value]
     *  value = [u32 totalLen][signer entry]
     *  signer entry = [u32 len][signer content]
     *  signer content = [u32 signedDataLen][signedData]
     *                   [u32 sigsLen][signatures] [u32 pubKeyLen][publicKey]
     *  signatures entry = [u32 entryLen][u32 algo][u32 sigLen][signature] */
    private static byte[] buildV2Block(byte[] signedData, byte[] signature,
                                       byte[] certBytes, byte[] pubKeyBytes) throws Exception {
        // signatures: u32 panjang + entries (length-prefixed u32)
        ByteArrayOutputStream sigs = new ByteArrayOutputStream();
        ByteArrayOutputStream sigEntry = new ByteArrayOutputStream();
        writeU32(sigEntry, DIGEST_SHA256);
        writeU32(sigEntry, signature.length);
        sigEntry.write(signature);
        writeU32(sigs, sigEntry.size());
        sigs.write(sigEntry.toByteArray());
        // signer content: signedData + signatures + publicKey (length-prefixed u32)
        ByteArrayOutputStream signerContent = new ByteArrayOutputStream();
        writeU32(signerContent, signedData.length);
        signerContent.write(signedData);
        writeU32(signerContent, sigs.size());
        signerContent.write(sigs.toByteArray());
        writeU32(signerContent, pubKeyBytes.length);
        signerContent.write(pubKeyBytes);
        // signer entry: u32 panjang + content
        ByteArrayOutputStream signerEntry = new ByteArrayOutputStream();
        writeU32(signerEntry, signerContent.size());
        signerEntry.write(signerContent.toByteArray());
        // value v2: u32 panjang total + signer entries
        ByteArrayOutputStream value = new ByteArrayOutputStream();
        writeU32(value, signerEntry.size());
        value.write(signerEntry.toByteArray());
        // pair: u64 panjang (4 + len value) + u32 id + value
        ByteArrayOutputStream pair = new ByteArrayOutputStream();
        writeU64(pair, 4 + value.size());
        writeU32(pair, (int) V2_BLOCK_ID);
        pair.write(value.toByteArray());
        // block: u64 size + pair + u64 size + magic
        long blockSize = pair.size() + 8 + 16;
        ByteArrayOutputStream block = new ByteArrayOutputStream();
        writeU64(block, blockSize);
        block.write(pair.toByteArray());
        writeU64(block, blockSize);
        block.write(V2_MAGIC);
        return block.toByteArray();
    }

    /**
     * Signing block v2 + v3 (v1.4). v3 (ID 0xF05368C0, API 28+) memakai
     * digest konten yang sama; signedData v3 = digests + certificates +
     * minSdk(28) + maxSdk + additionalAttributes; signer v3 = signedData
     * + minSdk + maxSdk + signatures + publicKey. Diverifikasi apksigner
     * di harness build (v1+v2+v3 harus Verifies, kalau tidak build gagal).
     */
    private static byte[] buildV2V3Block(byte[] topDigest, byte[] certBytes,
                                         byte[] pubKeyBytes, PrivateKey key)
            throws Exception {
        // v2
        byte[] sd2 = buildSignedData(new byte[][]{topDigest}, certBytes);
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key); sig.update(sd2);
        byte[] pair2 = buildPair(V2_BLOCK_ID,
                buildSignerValue(sd2, sig.sign(), pubKeyBytes, -1));
        // v3
        ByteArrayOutputStream sd3 = new ByteArrayOutputStream();
        ByteArrayOutputStream dig = new ByteArrayOutputStream();
        ByteArrayOutputStream de = new ByteArrayOutputStream();
        writeU32(de, DIGEST_SHA256); writeU32(de, topDigest.length);
        de.write(topDigest);
        writeU32(dig, de.size()); dig.write(de.toByteArray());
        writeU32(sd3, dig.size()); sd3.write(dig.toByteArray());
        ByteArrayOutputStream certs = new ByteArrayOutputStream();
        writeU32(certs, certBytes.length); certs.write(certBytes);
        writeU32(sd3, certs.size()); sd3.write(certs.toByteArray());
        writeU32(sd3, 28);              // minSdk v3
        writeU32(sd3, 0x7fffffff);      // maxSdk
        writeU32(sd3, 0);               // additional attributes
        byte[] sd3Bytes = sd3.toByteArray();
        sig.initSign(key); sig.update(sd3Bytes);
        byte[] pair3 = buildPair(0xF05368C0L,
                buildSignerValue(sd3Bytes, sig.sign(), pubKeyBytes, 28));
        long blockSize = pair2.length + pair3.length + 8 + 16;
        ByteArrayOutputStream block = new ByteArrayOutputStream();
        writeU64(block, blockSize);
        block.write(pair2); block.write(pair3);
        writeU64(block, blockSize);
        block.write(V2_MAGIC);
        return block.toByteArray();
    }

    private static byte[] buildPair(long id, byte[] value) throws Exception {
        ByteArrayOutputStream pair = new ByteArrayOutputStream();
        writeU64(pair, 4 + value.length);
        writeU32(pair, (int) id);
        pair.write(value);
        return pair.toByteArray();
    }

    /** value = [u32 total][u32 signerLen][signer]; minSdk>=0 = format v3. */
    private static byte[] buildSignerValue(byte[] signedData, byte[] signature,
                                           byte[] pubKeyBytes, int minSdk)
            throws Exception {
        ByteArrayOutputStream sigs = new ByteArrayOutputStream();
        ByteArrayOutputStream se = new ByteArrayOutputStream();
        writeU32(se, DIGEST_SHA256); writeU32(se, signature.length);
        se.write(signature);
        writeU32(sigs, se.size()); sigs.write(se.toByteArray());
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        writeU32(content, signedData.length); content.write(signedData);
        if (minSdk >= 0) { writeU32(content, minSdk); writeU32(content, 0x7fffffff); }
        writeU32(content, sigs.size()); content.write(sigs.toByteArray());
        writeU32(content, pubKeyBytes.length); content.write(pubKeyBytes);
        ByteArrayOutputStream entry = new ByteArrayOutputStream();
        writeU32(entry, content.size()); entry.write(content.toByteArray());
        ByteArrayOutputStream value = new ByteArrayOutputStream();
        writeU32(value, entry.size()); value.write(entry.toByteArray());
        return value.toByteArray();
    }

    // ---- util biner ----

    private static String base64(byte[] data) {
        return Base64.getEncoder().encodeToString(data);
    }

    private static byte[] u32le(int v) {
        return new byte[]{(byte) (v & 0xFF), (byte) ((v >> 8) & 0xFF),
                (byte) ((v >> 16) & 0xFF), (byte) ((v >> 24) & 0xFF)};
    }

    private static void writeU32(ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >> 8) & 0xFF));
        out.write((int) ((v >> 16) & 0xFF));
        out.write((int) ((v >> 24) & 0xFF));
    }

    private static void writeU64(ByteArrayOutputStream out, long v) {
        for (int i = 0; i < 8; i++) {
            out.write((int) ((v >> (8 * i)) & 0xFF));
        }
    }

    private static int u32(byte[] d, int pos) {
        return (d[pos] & 0xFF) | ((d[pos + 1] & 0xFF) << 8)
                | ((d[pos + 2] & 0xFF) << 16) | ((d[pos + 3] & 0xFF) << 24);
    }

    private static void putU32(byte[] d, int pos, int v) {
        d[pos] = (byte) (v & 0xFF);
        d[pos + 1] = (byte) ((v >> 8) & 0xFF);
        d[pos + 2] = (byte) ((v >> 16) & 0xFF);
        d[pos + 3] = (byte) ((v >> 24) & 0xFF);
    }
}
