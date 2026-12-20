package id.arul.appcloner.engine;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parser + editor minimal untuk binary AndroidManifest.xml (AXML).
 *
 * Dipakai mesin clone untuk, TANPA aapt di HP:
 *  - mengganti package name (atribut "package" elemen &lt;manifest&gt;),
 *  - membuat nama komponen relatif menjadi absolut dengan package LAMA
 *    (".MainActivity" -&gt; "id.arul.x.MainActivity") supaya kelas di dex
 *    tetap ketemu setelah package diganti,
 *  - mengganti prefix package pada provider authorities
 *    ("id.arul.x.shizuku" -&gt; "id.arul.x2.shizuku"),
 *  - mengganti label aplikasi/activity dengan nama custom,
 *  - mengganti prefix package pada &lt;permission&gt; / &lt;uses-permission&gt;
 *    yang didefinisikan aplikasi itu sendiri.
 *
 * Cara kerja: string pool di-parse jadi daftar String; semua perubahan
 * dilakukan di level atribut (string baru di-intern ke pool, indeks
 * atribut di-update) — string pool yang lama tidak pernah dimutasi
 * isinya, jadi referensi string lain tidak ikut berubah. Saat
 * serialisasi, string pool ditulis ulang (offset + ukuran baru) dan
 * chunk lain disalin apa adanya (dengan patch byte atribut yang diubah).
 * Mendukung pool UTF-8 maupun UTF-16.
 *
 * Referensi format: AOSP frameworks/base/libs/androidfw/ResourceTypes.h
 * (ResStringPool, ResXMLTree_attr, Res_value) — ditulis ulang dari nol
 * dari spesifikasi format, tanpa kode AOSP.
 */
public class Axml {

    // ---- chunk types ----
    private static final int TYPE_STRING_POOL = 0x0001;
    private static final int TYPE_RESOURCE_MAP = 0x0180;
    private static final int TYPE_START_NAMESPACE = 0x0100;
    private static final int TYPE_END_NAMESPACE = 0x0101;
    private static final int TYPE_START_ELEMENT = 0x0102;
    private static final int TYPE_END_ELEMENT = 0x0103;
    private static final int TYPE_CDATA = 0x0104;

    // ---- Res_value data types ----
    public static final int VAL_NULL = 0x00;
    public static final int VAL_REFERENCE = 0x01;
    public static final int VAL_STRING = 0x03;
    public static final int VAL_INT_DEC = 0x10;
    public static final int VAL_INT_HEX = 0x11;
    public static final int VAL_INT_BOOLEAN = 0x12;

    /** Satu chunk AXML (salinan byte yang bisa diubah). */
    private static final class Chunk {
        int type;
        int offset;      // offset di file asli
        int size;        // ukuran chunk asli
        int headerSize;
        byte[] bytes;    // salinan byte chunk (bisa di-patch)
    }

    /** Satu atribut elemen (dengan posisi byte-nya di dalam chunk). */
    public static final class Attr {
        public final Chunk chunk;
        public final int attrPos;   // offset atribut di dalam chunk.bytes (20 byte)
        public final int nsIdx;     // indeks string namespace (-1 = tanpa ns)
        public final int nameIdx;   // indeks string nama atribut
        public int rawIdx;          // indeks string raw value (-1 = tidak ada)
        public int dataType;        // tipe Res_value
        public int data;            // nilai (indeks string / resource id / int)

        Attr(Chunk chunk, int attrPos, int nsIdx, int nameIdx,
             int rawIdx, int dataType, int data) {
            this.chunk = chunk;
            this.attrPos = attrPos;
            this.nsIdx = nsIdx;
            this.nameIdx = nameIdx;
            this.rawIdx = rawIdx;
            this.dataType = dataType;
            this.data = data;
        }

        public String name(Axml ax) {
            return ax.strings.get(nameIdx);
        }

        public String ns(Axml ax) {
            return nsIdx == -1 ? null : ax.strings.get(nsIdx);
        }

        /** Nilai string atribut (hanya kalau dataType == VAL_STRING). */
        public String stringValue(Axml ax) {
            if (dataType != VAL_STRING) return null;
            return ax.strings.get(data);
        }
    }

    /** Satu start-element (&lt;activity&gt;, &lt;provider&gt;, dst.). */
    public static final class Element {
        public final Chunk chunk;
        public final String name;
        public final List<Attr> attrs = new ArrayList<Attr>();

        Element(Chunk chunk, String name) {
            this.chunk = chunk;
            this.name = name;
        }

        /** Cari atribut berdasarkan nama lokal + namespace (ns boleh null). */
        public Attr findAttr(Axml ax, String localName, String nsUri) {
            for (Attr a : attrs) {
                if (!a.name(ax).equals(localName)) continue;
                String aNs = a.ns(ax);
                if (nsUri == null) {
                    if (aNs == null) return a;
                } else if (nsUri.equals(aNs)) {
                    return a;
                }
            }
            return null;
        }
    }

    private final List<String> strings = new ArrayList<String>();
    private final Map<String, Integer> stringIndex = new LinkedHashMap<String, Integer>();
    private final boolean utf8;
    private final int poolFlags; // flags asli pool (dipertahankan saat tulis ulang)
    private final List<Chunk> chunks = new ArrayList<Chunk>();
    private final List<Element> elements = new ArrayList<Element>();
    private final Chunk poolChunk;
    private final int poolStringsStart; // offset data string relatif terhadap awal chunk pool

    private Axml(List<String> strings, boolean utf8, int poolFlags, List<Chunk> chunks,
                 List<Element> elements, Chunk poolChunk, int poolStringsStart) {
        this.strings.addAll(strings);
        for (int i = 0; i < this.strings.size(); i++) {
            String s = this.strings.get(i);
            if (!stringIndex.containsKey(s)) stringIndex.put(s, i);
        }
        this.utf8 = utf8;
        this.poolFlags = poolFlags;
        this.chunks.addAll(chunks);
        this.elements.addAll(elements);
        this.poolChunk = poolChunk;
        this.poolStringsStart = poolStringsStart;
    }

    public List<String> getStrings() {
        return strings;
    }

    public List<Element> getElements() {
        return elements;
    }

    public boolean isUtf8() {
        return utf8;
    }

    // ------------------------------------------------------------------
    // Parsing
    // ------------------------------------------------------------------

    public static Axml parse(byte[] data) throws Exception {
        if (data == null || data.length < 8) {
            throw new Exception("AXML terlalu pendek");
        }
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int fileType = u16(buf, 0);
        int headerSize = u16(buf, 2);
        if (fileType != 0x0003 || headerSize != 8) {
            throw new Exception("Bukan file AXML (type=0x"
                    + Integer.toHexString(fileType) + ", headerSize=" + headerSize + ")");
        }

        // Bagi file jadi chunk.
        List<Chunk> chunks = new ArrayList<Chunk>();
        int pos = 8;
        while (pos + 8 <= data.length) {
            int type = u16(buf, pos);
            int hSize = u16(buf, pos + 2);
            int size = u32(buf, pos + 4);
            if (size < 8 || pos + size > data.length) {
                throw new Exception("Chunk rusak di offset " + pos
                        + " (type=0x" + Integer.toHexString(type) + ", size=" + size + ")");
            }
            Chunk c = new Chunk();
            c.type = type;
            c.offset = pos;
            c.size = size;
            c.headerSize = hSize;
            c.bytes = new byte[size];
            System.arraycopy(data, pos, c.bytes, 0, size);
            chunks.add(c);
            pos += size;
        }

        // Chunk pertama harus string pool.
        Chunk pool = null;
        for (Chunk c : chunks) {
            if (c.type == TYPE_STRING_POOL) { pool = c; break; }
        }
        if (pool == null) throw new Exception("String pool tidak ditemukan");

        ByteBuffer pb = ByteBuffer.wrap(pool.bytes).order(ByteOrder.LITTLE_ENDIAN);
        int stringCount = u32(pb, 8);
        int styleCount = u32(pb, 12);
        int flags = u32(pb, 16);
        int stringsStart = u32(pb, 20);
        // int stylesStart = u32(pb, 24);
        if (styleCount != 0) {
            throw new Exception("String pool punya style (" + styleCount
                    + ") — tidak didukung");
        }
        boolean utf8 = (flags & 0x100) != 0;

        List<String> strings = new ArrayList<String>(stringCount);
        for (int i = 0; i < stringCount; i++) {
            int off = u32(pb, 28 + i * 4);
            int abs = stringsStart + off;
            strings.add(readPoolString(pool.bytes, abs, utf8));
        }

        // Parse start-element chunks -> Element + Attr.
        List<Element> elements = new ArrayList<Element>();
        for (Chunk c : chunks) {
            if (c.type != TYPE_START_ELEMENT) continue;
            ByteBuffer eb = ByteBuffer.wrap(c.bytes).order(ByteOrder.LITTLE_ENDIAN);
            // int lineNumber = u32(eb, 8); int comment = u32(eb, 12);
            int nsIdx = u32(eb, 16);
            int nameIdx = u32(eb, 20);
            // ResXMLTree_attrExt: attributeStart/Size/Count adalah u16,
            // BUKAN u32 (idIndex/classIndex/styleIndex juga u16).
            // PENTING: attributeStart diukur dari awal ResXMLTree_attrExt
            // (tepat setelah header node 16 byte), BUKAN dari awal chunk —
            // jadi atribut mulai di offset 16 + attributeStart (biasanya 36).
            int attrStartRel = u16(eb, 24);
            int attrSize = u16(eb, 26);
            int attrCount = u16(eb, 28);
            int attrStart = 16 + attrStartRel;
            if (attrStart + attrCount * attrSize > c.size) {
                // Fallback: sebagian tool menyimpan attributeStart relatif
                // terhadap awal chunk.
                attrStart = attrStartRel;
            }
            if (attrSize != 20) {
                throw new Exception("Ukuran atribut bukan 20 di chunk offset " + c.offset);
            }
            if (nameIdx < 0 || nameIdx >= strings.size()) {
                throw new Exception("Indeks nama elemen di luar pool: " + nameIdx);
            }
            Element el = new Element(c, strings.get(nameIdx));
            for (int i = 0; i < attrCount; i++) {
                int ap = attrStart + i * attrSize;
                int aNs = u32(eb, ap);
                int aName = u32(eb, ap + 4);
                int aRaw = u32(eb, ap + 8);
                // typed value: size u16 (ap+12), res0 u8 (ap+14), type u8 (ap+15), data u32 (ap+16)
                int dataType = c.bytes[ap + 15] & 0xFF;
                int attrData = u32(eb, ap + 16);
                el.attrs.add(new Attr(c, ap, aNs == 0xFFFFFFFF ? -1 : aNs,
                        aName, aRaw == 0xFFFFFFFF ? -1 : aRaw, dataType, attrData));
            }
            elements.add(el);
        }

        return new Axml(strings, utf8, flags, chunks, elements, pool, stringsStart);
    }

    // ---- pembacaan integer little-endian ----
    private static int u16(ByteBuffer b, int pos) {
        return b.getShort(pos) & 0xFFFF;
    }

    private static int u32(ByteBuffer b, int pos) {
        return b.getInt(pos);
    }

    private static int u16(byte[] d, int pos) {
        return (d[pos] & 0xFF) | ((d[pos + 1] & 0xFF) << 8);
    }

    private static int u32(byte[] d, int pos) {
        return (d[pos] & 0xFF) | ((d[pos + 1] & 0xFF) << 8)
                | ((d[pos + 2] & 0xFF) << 16) | ((d[pos + 3] & 0xFF) << 24);
    }

    /** Baca satu string dari data pool pada offset absolut (dalam chunk pool). */
    private static String readPoolString(byte[] pool, int abs, boolean utf8) throws Exception {
        if (utf8) {
            int p = abs;
            int utf16Len = readLen8(pool, p);
            p += len8Size(pool, abs);
            int byteLen = readLen8(pool, p);
            p += len8Size(pool, p);
            if (p + byteLen > pool.length) throw new Exception("String UTF-8 melewati pool");
            return new String(pool, p, byteLen, "UTF-8");
        } else {
            int p = abs;
            int len = u16(pool, p);
            p += 2;
            if ((len & 0x8000) != 0) {
                int hi = len & 0x7FFF;
                int lo = u16(pool, p);
                p += 2;
                len = (hi << 16) | lo;
            }
            if (p + len * 2 > pool.length) throw new Exception("String UTF-16 melewati pool");
            char[] chars = new char[len];
            for (int i = 0; i < len; i++) {
                chars[i] = (char) u16(pool, p + i * 2);
            }
            return new String(chars);
        }
    }

    /** Baca panjang (encoding 1/2 byte) string UTF-8 pada posisi p. */
    private static int readLen8(byte[] d, int p) {
        int b0 = d[p] & 0xFF;
        if ((b0 & 0x80) == 0) return b0;
        int b1 = d[p + 1] & 0xFF;
        return ((b0 & 0x7F) << 8) | b1;
    }

    /** Ukuran field panjang (1 atau 2 byte) string UTF-8 pada posisi p. */
    private static int len8Size(byte[] d, int p) {
        return ((d[p] & 0xFF) & 0x80) == 0 ? 1 : 2;
    }

    // ------------------------------------------------------------------
    // Modifikasi
    // ------------------------------------------------------------------

    /** Intern string ke pool (pakai yang sudah ada kalau sama), kembalikan indeks. */
    public int intern(String s) {
        Integer idx = stringIndex.get(s);
        if (idx != null) return idx.intValue();
        int ni = strings.size();
        strings.add(s);
        stringIndex.put(s, ni);
        return ni;
    }

    /**
     * Set atribut jadi nilai string (dataType=STRING, data=raw=indeks string).
     * Menulis langsung ke byte chunk atribut.
     */
    public void setAttrString(Attr a, String value) {
        int idx = intern(value);
        a.dataType = VAL_STRING;
        a.data = idx;
        a.rawIdx = idx;
        // Tulis ke byte chunk: rawValue u32 di attrPos+8, type u8 di +15, data u32 di +16.
        putU32(a.chunk.bytes, a.attrPos + 8, idx);
        a.chunk.bytes[a.attrPos + 15] = (byte) VAL_STRING;
        putU32(a.chunk.bytes, a.attrPos + 16, idx);
    }

    /** Set atribut jadi int desimal (mis. targetSdkVersion). */
    public void setAttrInt(Attr a, int value) {
        a.dataType = VAL_INT_DEC; a.data = value; a.rawIdx = -1;
        putU32(a.chunk.bytes, a.attrPos + 8, 0xFFFFFFFF);
        a.chunk.bytes[a.attrPos + 15] = (byte) VAL_INT_DEC;
        putU32(a.chunk.bytes, a.attrPos + 16, value);
    }

    /** Set atribut jadi boolean. */
    public void setAttrBool(Attr a, boolean value) {
        a.dataType = VAL_INT_BOOLEAN; a.data = value ? -1 : 0; a.rawIdx = -1;
        putU32(a.chunk.bytes, a.attrPos + 8, 0xFFFFFFFF);
        a.chunk.bytes[a.attrPos + 15] = (byte) VAL_INT_BOOLEAN;
        putU32(a.chunk.bytes, a.attrPos + 16, value ? -1 : 0);
    }

    private static void putU32(byte[] d, int pos, int v) {
        d[pos] = (byte) (v & 0xFF);
        d[pos + 1] = (byte) ((v >> 8) & 0xFF);
        d[pos + 2] = (byte) ((v >> 16) & 0xFF);
        d[pos + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private static void putU16(byte[] d, int pos, int v) {
        d[pos] = (byte) (v & 0xFF);
        d[pos + 1] = (byte) ((v >> 8) & 0xFF);
    }

    /** Elemen &lt;manifest&gt; (start-element pertama bernama "manifest"). */
    public Element manifestElement() {
        for (Element el : elements) {
            if ("manifest".equals(el.name)) return el;
        }
        return null;
    }

    /** Package name saat ini (dari atribut "package" elemen manifest). */
    public String getPackage() {
        Element m = manifestElement();
        if (m == null) return null;
        Attr p = m.findAttr(this, "package", null);
        if (p == null || p.dataType != VAL_STRING) return null;
        return strings.get(p.data);
    }

    // ------------------------------------------------------------------
    // Serialisasi
    // ------------------------------------------------------------------

    /** Tulis ulang string pool (dengan string yang sudah diubah/ditambah). */
    private byte[] buildPoolChunk() throws Exception {
        // Encode semua string dulu (supaya offset bisa dihitung).
        List<byte[]> encoded = new ArrayList<byte[]>(strings.size());
        for (String s : strings) {
            encoded.add(encodePoolString(s, utf8));
        }
        int count = strings.size();
        int stringsStart = 28 + count * 4;
        int total = stringsStart;
        for (byte[] e : encoded) total += e.length;
        // aapt: ukuran chunk HARUS kelipatan 4 byte ("integer boundary").
        // String UTF-16 panjangnya genap tapi belum tentu kelipatan 4,
        // jadi pad data string dengan 0 sampai ukuran chunk kelipatan 4.
        int pad = (4 - (total % 4)) % 4;
        int chunkSize = total + pad;

        ByteArrayOutputStream out = new ByteArrayOutputStream(chunkSize);
        // header chunk: type, headerSize, size
        writeU16(out, TYPE_STRING_POOL);
        writeU16(out, 28);
        writeU32(out, chunkSize);
        writeU32(out, count);       // stringCount
        writeU32(out, 0);           // styleCount
        writeU32(out, poolFlags);   // flags asli (UTF-8 / sorted dipertahankan)
        writeU32(out, stringsStart);
        writeU32(out, 0);           // stylesStart
        // offsets
        int off = 0;
        for (byte[] e : encoded) {
            writeU32(out, off);
            off += e.length;
        }
        // data string
        for (byte[] e : encoded) out.write(e);
        // Padding nol sampai ukuran chunk kelipatan 4 (lihat di atas).
        for (int i = 0; i < pad; i++) out.write(0);
        return out.toByteArray();
    }

    /** Encode satu string pool (tanpa terminator di luar — sudah termasuk). */
    private static byte[] encodePoolString(String s, boolean utf8) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (utf8) {
            byte[] bytes = s.getBytes("UTF-8");
            // panjang UTF-16 (jumlah code unit) lalu panjang byte UTF-8
            int utf16Len = s.length();
            writeLen8(out, utf16Len);
            writeLen8(out, bytes.length);
            out.write(bytes);
            out.write(0); // terminator
        } else {
            int len = s.length();
            if (len < 0x8000) {
                writeU16(out, len);
            } else {
                writeU16(out, 0x8000 | (len >> 16));
                writeU16(out, len & 0xFFFF);
            }
            for (int i = 0; i < len; i++) {
                writeU16(out, s.charAt(i));
            }
            writeU16(out, 0); // terminator
        }
        return out.toByteArray();
    }

    /** Tulis panjang (encoding 1/2 byte) untuk string UTF-8. */
    private static void writeLen8(ByteArrayOutputStream out, int len) {
        if (len < 0x80) {
            out.write(len);
        } else {
            out.write(0x80 | ((len >> 8) & 0x7F));
            out.write(len & 0xFF);
        }
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >> 8) & 0xFF));
        out.write((int) ((v >> 16) & 0xFF));
        out.write((int) ((v >> 24) & 0xFF));
    }

    /** Serialisasi AXML lengkap (header file + pool baru + chunk lain). */
    public byte[] serialize() throws Exception {
        byte[] newPool = buildPoolChunk();
        int total = 8; // header file
        total += newPool.length;
        for (Chunk c : chunks) {
            if (c == poolChunk) continue;
            total += c.size;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(total);
        writeU16(out, 0x0003); // RES_XML_TYPE
        writeU16(out, 8);      // headerSize
        writeU32(out, total);  // file size
        out.write(newPool);
        for (Chunk c : chunks) {
            if (c == poolChunk) continue;
            out.write(c.bytes, 0, c.size);
        }
        return out.toByteArray();
    }
}
