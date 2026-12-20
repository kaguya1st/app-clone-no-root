package id.arul.appcloner.engine;

import java.io.File;
import java.nio.file.Files;

/**
 * Debug: parse APK Signing Block (pair = u64 length + u32 id + value)
 * dan hex-dump awal value v2, untuk membandingkan dengan buatan apksigner.
 */
public class DebugV2 {

    public static void main(String[] args) throws Exception {
        byte[] apk = Files.readAllBytes(new File(args[0]).toPath());
        System.out.println("APK: " + apk.length + " byte");
        int eocd = -1;
        for (int i = apk.length - 22; i >= 0; i--) {
            if (u32(apk, i) == 0x06054b50) { eocd = i; break; }
        }
        if (eocd < 0) { System.out.println("EOCD tidak ditemukan"); return; }
        int cdOffset = u32(apk, eocd + 16);
        int cdSize = u32(apk, eocd + 12);
        System.out.println("EOCD di " + eocd + ", CD offset=" + cdOffset + ", CD size=" + cdSize);
        int magicPos = cdOffset - 16;
        String magic = new String(apk, magicPos, 16, "ASCII");
        System.out.println("Magic: '" + magic + "'");
        if (!"APK Sig Block 42".equals(magic)) return;
        long blockSize = u64(apk, cdOffset - 24);
        int blockStart = (int) (cdOffset - blockSize - 8);
        System.out.println("Block size=" + blockSize + ", mulai di " + blockStart);
        int pos = blockStart + 8;
        int endPairs = cdOffset - 24;
        while (pos + 12 <= endPairs) {
            long pairLen = u64(apk, pos);
            long id = u32(apk, pos + 8) & 0xFFFFFFFFL;
            System.out.println("Pair di " + pos + ": len=" + pairLen
                    + " (id+value), id=0x" + Long.toHexString(id)
                    + ", valueLen=" + (pairLen - 4));
            if (id == 0x7109871aL) {
                int valueOff = pos + 12;
                int valueLen = (int) pairLen - 4;
                System.out.println("  v2 value di " + valueOff + " (" + valueLen + " byte), hex 48 byte pertama:");
                System.out.println("  " + hex(apk, valueOff, 48));
                // Coba parse value sebagai [u32 totalLen][signer...] dan [u64 totalLen][signer...]
                System.out.println("  u32 pertama = " + (u32(apk, valueOff) & 0xFFFFFFFFL));
                System.out.println("  u64 pertama = " + u64(apk, valueOff));
                // Signer pertama: asumsikan value = [u32 len][signer] atau [u64 len][signer]
                // Coba: signerLen u64 di valueOff+8 (kalau ada totalLen u64)
                System.out.println("  u64 di valueOff+8 = " + u64(apk, valueOff + 8));
                System.out.println("  u64 di valueOff+4 = " + u64(apk, valueOff + 4));
            }
            pos += 8 + (int) pairLen;
        }
    }

    private static String hex(byte[] d, int off, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len && off + i < d.length; i++) {
            sb.append(String.format("%02x ", d[off + i]));
            if ((i + 1) % 16 == 0) sb.append("\n  ");
        }
        return sb.toString();
    }

    private static int u32(byte[] d, int pos) {
        return (d[pos] & 0xFF) | ((d[pos + 1] & 0xFF) << 8)
                | ((d[pos + 2] & 0xFF) << 16) | ((d[pos + 3] & 0xFF) << 24);
    }

    private static long u64(byte[] d, int pos) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v |= ((long) (d[pos + i] & 0xFF)) << (8 * i);
        }
        return v;
    }
}
