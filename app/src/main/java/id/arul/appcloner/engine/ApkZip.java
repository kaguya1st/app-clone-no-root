package id.arul.appcloner.engine;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;

/**
 * Penulis ZIP (APK) STREAMING dengan alignment 4-byte ala zipalign.
 *
 * KENAPA STREAMING (v1.3 — laporan user 2026-12-06 02:43 + 02:47 WIB:
 * cloner FC saat memuat daftar / saat clone WhatsApp & Telegram):
 * v1.0–v1.2 memuat SELURUH APK ke RAM berkali-kali — ApkZip.read()
 * (semua entry uncompressed) + ApkZip.build() (daftar compressedData +
 * ByteArrayOutputStream ZIP utuh + toByteArray() salinan lagi) +
 * ApkSigner.signV2() (ByteArrayOutputStream salinan utuh lagi) = puncak
 * heap ~4–5x ukuran APK. Untuk base.apk WhatsApp/Telegram (40–70 MB,
 * uncompressed 80–120 MB) itu 300+ MB — melewati batas heap per-aplikasi
 * (~256 MB) → OutOfMemoryError → FC. DIBUKTIKAN di sandbox: kode v1.2
 * dengan -Xmx128m OOM di ApkZip.readAll pada APK 42 MB (68 MB
 * uncompressed) — lihat test/TestMemory.java.
 *
 * Desain v1.3: SATU pass streaming dari ZipFile sumber ke file ZIP
 * sementara — tiap entry dibaca, di-patch (hanya manifest + arsc yang
 * kecil yang ditahan di RAM), lalu langsung ditulis ke file output.
 * Yang ditahan di RAM: metadata per entry (nama + CRC + ukuran +
 * digest SHA-256 untuk v1, hanya puluhan byte per entry). Entry
 * DEFLATED dikompresi ke FILE TAMPUNG (spill) di disk, bukan RAM —
 * entry 20 MB yang tidak bisa dikompresi tetap ~20 MB terkompresi dan
 * buffer RAM sebesar itu akan OOM di heap kecil (bug ini ditangkap
 * harness TestMemory v1.3). Puncak heap kini ~20 MB tidak peduli
 * seberapa besar APK-nya.
 *
 * Aturan alignment (yang dicek `zipalign -c` dan dibutuhkan sistem agar
 * file STORED seperti resources.arsc / .so bisa di-mmap langsung):
 * data entry STORED harus mulai di offset kelipatan 4 dari awal file.
 * Dicapai dengan mengganjal extra field local header (extra ID 0xD935,
 * konvensi zipalign) sehingga data jatuh tepat di batas 4 byte.
 * Entry DEFLATED tidak perlu alignment (datanya di-decompress ke RAM).
 *
 * Writer ini menulis ulang ZIP dari nol (tanpa APK Signing Block lama —
 * block v2 lama dibuang; penanda tangan baru dibuat ApkSigner sesudahnya).
 */
public class ApkZip {

    /**
     * Metadata SATU entry — yang disimpan untuk central directory +
     * penanda tangan v1. Hanya angka + nama + digest (32 byte), BUKAN
     * isi entry — jadi daftar ini murah walau APK punya ribuan entry.
     */
    public static class EntryMeta {
        public String name;
        public int method; // ZipEntry.STORED atau ZipEntry.DEFLATED
        public long crc;       // CRC32 data UNCOMPRESSED
        public long compSize;  // ukuran data terkompresi (== size kalau STORED)
        public long size;      // ukuran data uncompressed
        public long time;      // millis (waktu modifikasi); 0 = pakai default
        public long localOffset;
        public byte[] digest;  // SHA-256 data uncompressed (untuk v1)
        public byte[] extra;   // extra field local header (alignment STORED)
    }

    private static final int LOCAL_HEADER_SIG = 0x04034b50;
    private static final int CENTRAL_HEADER_SIG = 0x02014b50;
    private static final int EOCD_SIG = 0x06054b50;
    private static final int ALIGNMENT_EXTRA_ID = 0xD935;

    /** Penulis ZIP streaming — tulis entry satu per satu ke file. */
    public static final class ZipWriter {
        private final OutputStream out;
        private final File spillFile;
        private final List<EntryMeta> metas = new ArrayList<EntryMeta>();
        private long pos = 0;
        private int cdOffset = -1;
        private int cdSize = -1;
        private boolean finished = false;

        public ZipWriter(File outFile) throws Exception {
            out = new BufferedOutputStream(new FileOutputStream(outFile), 65536);
            // File tampung SEMENTARA untuk data terkompresi satu entry —
            // supaya kompresi tidak butuh buffer RAM sebesar entry
            // (entry DEFLATED 20 MB yang tidak bisa dikompresi tetap
            // ~20 MB terkompresi; ByteArrayOutputStream akan menggandakan
            // diri sampai 40 MB dan OOM di heap kecil).
            spillFile = new File(outFile.getParentFile(),
                    outFile.getName() + ".spill");
        }

        /**
         * Tulis entry STORED (tanpa kompresi) dengan streaming — data
         * dibaca dari stream dan langsung ditulis ke file, digest
         * SHA-256 dihitung sambil jalan. CRC + ukuran HARUS diketahui
         * di muka (dari ZipEntry sumber) karena local header ditulis
         * sebelum data.
         */
        public EntryMeta writeStored(String name, long time, InputStream in,
                                     long size, long crc) throws Exception {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] nameBytes = name.getBytes("UTF-8");
            byte[] extra = alignmentExtra(pos, nameBytes.length, alignmentFor(name));
            EntryMeta m = new EntryMeta();
            m.name = name;
            m.method = ZipEntry.STORED;
            m.crc = crc;
            m.compSize = size;
            m.size = size;
            m.time = time;
            m.localOffset = pos;
            m.extra = extra;
            writeLocalHeader(m, nameBytes);
            byte[] buf = new byte[65536];
            long remaining = size;
            int n;
            while (remaining > 0
                    && (n = in.read(buf, 0, (int) Math.min(buf.length, remaining))) > 0) {
                md.update(buf, 0, n);
                write(buf, 0, n);
                remaining -= n;
            }
            if (remaining != 0) {
                throw new Exception("Entry STORED terpotong: " + name
                        + " (kurang " + remaining + " byte)");
            }
            m.digest = md.digest();
            metas.add(m);
            return m;
        }

        /**
         * Tulis entry DEFLATED dengan streaming — data dibaca, dihitung
         * CRC + digest-nya, dikompresi ke FILE TAMPUNG (spill, di disk —
         * bukan RAM), lalu disalin ke output. Dua fase ini perlu karena
         * local header harus tahu CRC + ukuran terkompresi SEBELUM data
         * ditulis. RAM yang dipakai: 2 buffer 64 KB + state digest.
         */
        public EntryMeta writeDeflated(String name, long time, InputStream in)
                throws Exception {
            CRC32 crc = new CRC32();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            // Fase 1: kompresi ke spill file (streaming, RAM kecil).
            long size = 0;
            long compSize;
            OutputStream spill = new BufferedOutputStream(
                    new FileOutputStream(spillFile), 65536);
            Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
            // PENTING: buffer input dan output HARUS beda — Deflater
            // membaca input sambil menulis output; kalau pakai array yang
            // sama, data yang belum terkompresi tertimpa hasil kompresi
            // (khususnya data yang tidak bisa dikompresi: output bisa
            // LEBIH BESAR dari input) → isi ZIP korup tapi digest v1
            // tetap benar → apksigner "digest does not match".
            byte[] inBuf = new byte[65536];
            byte[] outBuf = new byte[65536];
            try {
                int n;
                while ((n = in.read(inBuf)) > 0) {
                    crc.update(inBuf, 0, n);
                    md.update(inBuf, 0, n);
                    size += n;
                    def.setInput(inBuf, 0, n);
                    while (!def.needsInput()) {
                        int d = def.deflate(outBuf);
                        if (d > 0) spill.write(outBuf, 0, d);
                    }
                }
                def.finish();
                while (!def.finished()) {
                    int d = def.deflate(outBuf);
                    if (d > 0) spill.write(outBuf, 0, d);
                }
                spill.flush();
            } finally {
                def.end();
                spill.close();
            }
            compSize = spillFile.length();
            // Fase 2: header + salin spill ke output (streaming).
            byte[] nameBytes = name.getBytes("UTF-8");
            EntryMeta m = new EntryMeta();
            m.name = name;
            m.method = ZipEntry.DEFLATED;
            m.crc = crc.getValue();
            m.compSize = compSize;
            m.size = size;
            m.time = time;
            m.localOffset = pos;
            m.extra = new byte[0];
            m.digest = md.digest();
            writeLocalHeader(m, nameBytes);
            java.io.InputStream spillIn = new java.io.FileInputStream(spillFile);
            try {
                int n;
                while ((n = spillIn.read(outBuf)) > 0) write(outBuf, 0, n);
            } finally {
                spillIn.close();
            }
            metas.add(m);
            return m;
        }

        /**
         * Tulis entry dari byte[] yang sudah ada di RAM (dipakai untuk
         * AndroidManifest.xml + resources.arsc yang sudah di-patch, dan
         * file v1 META-INF/ — semuanya kecil).
         */
        public EntryMeta writeBytes(String name, int method, long time, byte[] data)
                throws Exception {
            CRC32 crc = new CRC32();
            crc.update(data);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            byte[] nameBytes = name.getBytes("UTF-8");
            EntryMeta m = new EntryMeta();
            m.name = name;
            m.method = method;
            m.crc = crc.getValue();
            m.size = data.length;
            m.time = time;
            m.localOffset = pos;
            m.digest = digest;
            if (method == ZipEntry.STORED) {
                m.extra = alignmentExtra(pos, nameBytes.length, alignmentFor(name));
                m.compSize = data.length;
                writeLocalHeader(m, nameBytes);
                write(data, 0, data.length);
            } else {
                m.extra = new byte[0];
                // Kompresi satu entry kecil ke buffer transien.
                Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
                ByteArrayOutputStream comp = new ByteArrayOutputStream(data.length);
                try {
                    def.setInput(data);
                    def.finish();
                    byte[] buf = new byte[65536];
                    while (!def.finished()) {
                        int d = def.deflate(buf);
                        comp.write(buf, 0, d);
                    }
                } finally {
                    def.end();
                }
                byte[] compBytes = comp.toByteArray();
                m.compSize = compBytes.length;
                writeLocalHeader(m, nameBytes);
                write(compBytes, 0, compBytes.length);
            }
            metas.add(m);
            return m;
        }

        /** Tulis central directory + EOCD; sesudah ini writer ditutup. */
        public void finish() throws Exception {
            if (finished) return;
            finished = true;
            cdOffset = (int) pos;
            for (EntryMeta m : metas) {
                byte[] nameBytes = m.name.getBytes("UTF-8");
                int versionNeeded = m.method == ZipEntry.STORED ? 10 : 20;
                writeU32(CENTRAL_HEADER_SIG);
                writeU16(20); // version made by
                writeU16(versionNeeded);
                writeU16(0x0800); // flag: nama file UTF-8
                writeU16(m.method);
                writeU16(dosTime(m.time));
                writeU16(dosDate(m.time));
                writeU32(m.crc);
                writeU32(m.compSize);
                writeU32(m.size);
                writeU16(nameBytes.length);
                writeU16(m.extra.length);
                writeU16(0); // comment length
                writeU16(0); // disk number start
                writeU16(0); // internal attributes
                writeU32(0); // external attributes
                writeU32(m.localOffset);
                write(nameBytes, 0, nameBytes.length);
                write(m.extra, 0, m.extra.length);
            }
            cdSize = (int) (pos - cdOffset);
            // End of central directory (22 byte)
            writeU32(EOCD_SIG);
            writeU16(0); // disk number
            writeU16(0); // disk tempat CD mulai
            writeU16(metas.size());
            writeU16(metas.size());
            writeU32(cdSize);
            writeU32(cdOffset);
            writeU16(0); // comment length
            out.flush();
        }

        public int cdOffset() {
            return cdOffset;
        }

        public int cdSize() {
            return cdSize;
        }

        public int entryCount() {
            return metas.size();
        }

        public void close() throws Exception {
            try {
                out.flush();
            } finally {
                out.close();
                spillFile.delete();
            }
        }

        // ---- tulis biner (semua lewat sini supaya pos akurat) ----

        private void writeLocalHeader(EntryMeta m, byte[] nameBytes) throws Exception {
            int versionNeeded = m.method == ZipEntry.STORED ? 10 : 20;
            writeU32(LOCAL_HEADER_SIG);
            writeU16(versionNeeded);
            writeU16(0x0800); // flag: nama file UTF-8
            writeU16(m.method);
            writeU16(dosTime(m.time));
            writeU16(dosDate(m.time));
            writeU32(m.crc);
            writeU32(m.compSize);
            writeU32(m.size);
            writeU16(nameBytes.length);
            writeU16(m.extra.length);
            write(nameBytes, 0, nameBytes.length);
            write(m.extra, 0, m.extra.length);
        }

        /**
         * Alignment entry STORED: .so native library wajib page-aligned
         * 16384 (extractNativeLibs=false me-mmap langsung dari APK;
         * alignment 4 saja = UnsatisfiedLinkError / FC saat clone dibuka
         * di banyak aplikasi non-Muse). Entry lain cukup 4 (zipalign).
         */
        private static int alignmentFor(String name) {
            return name.endsWith(".so") ? 16384 : 4;
        }

        /** Extra field alignment supaya data STORED mulai di kelipatan align. */
        private byte[] alignmentExtra(long headerStart, int nameLen, int align) {
            // v1.5 FIX (Quetta res=-2): total extra field TERMASUK header
            // 4 byte. v1.4 membuat extra 4+p sehingga data .so meleset
            // 4 byte dari batas halaman -> Failed to extract native
            // libraries. Padding total p harus 0 atau >=4.
            int p = (int) ((align - ((headerStart + 30 + nameLen) % align)) % align);
            if (p == 0) return new byte[0];
            if (p < 4) p += align;
            byte[] extra = new byte[p];
            extra[0] = (byte) (ALIGNMENT_EXTRA_ID & 0xFF);
            extra[1] = (byte) ((ALIGNMENT_EXTRA_ID >> 8) & 0xFF);
            extra[2] = (byte) ((p - 4) & 0xFF);
            extra[3] = (byte) (((p - 4) >> 8) & 0xFF);
            return extra;
        }

        private void write(byte[] b, int off, int len) throws Exception {
            out.write(b, off, len);
            pos += len;
        }

        private void writeU16(int v) throws Exception {
            out.write(v & 0xFF);
            out.write((v >> 8) & 0xFF);
            pos += 2;
        }

        private void writeU32(long v) throws Exception {
            out.write((int) (v & 0xFF));
            out.write((int) ((v >> 8) & 0xFF));
            out.write((int) ((v >> 16) & 0xFF));
            out.write((int) ((v >> 24) & 0xFF));
            pos += 4;
        }
    }

    // ---- util waktu DOS ----

    /** Waktu DOS (2 detik per satuan) dari millis. */
    public static int dosTime(long millis) {
        Calendar c = calendar(millis);
        int sec = c.get(Calendar.SECOND) / 2;
        int min = c.get(Calendar.MINUTE);
        int hour = c.get(Calendar.HOUR_OF_DAY);
        return (hour << 11) | (min << 5) | sec;
    }

    public static int dosDate(long millis) {
        Calendar c = calendar(millis);
        int day = c.get(Calendar.DAY_OF_MONTH);
        int month = c.get(Calendar.MONTH) + 1;
        int year = c.get(Calendar.YEAR) - 1980;
        if (year < 0) year = 0;
        return (year << 9) | (month << 5) | day;
    }

    private static Calendar calendar(long millis) {
        Calendar c = Calendar.getInstance();
        if (millis > 0) {
            c.setTimeInMillis(millis);
        } else {
            c.set(1980, Calendar.JANUARY, 1, 0, 0, 0);
        }
        return c;
    }
}
