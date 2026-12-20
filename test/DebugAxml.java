package id.arul.appcloner.engine;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Debug: dump struktur chunk AXML + hex start-element pertama. */
public class DebugAxml {

    public static void main(String[] args) throws Exception {
        ZipFile zf = new ZipFile(new File(args[0]));
        byte[] data = TestManifest.readAll(zf.getInputStream(zf.getEntry("AndroidManifest.xml")));
        zf.close();
        System.out.println("File: " + data.length + " byte");
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        System.out.println("File type=0x" + Integer.toHexString(buf.getShort(0) & 0xFFFF)
                + " headerSize=" + (buf.getShort(2) & 0xFFFF)
                + " size=" + buf.getInt(4));
        int pos = 8;
        int idx = 0;
        while (pos + 8 <= data.length) {
            int type = buf.getShort(pos) & 0xFFFF;
            int hSize = buf.getShort(pos + 2) & 0xFFFF;
            int size = buf.getInt(pos + 4);
            System.out.println("chunk[" + idx + "] type=0x" + Integer.toHexString(type)
                    + " offset=" + pos + " headerSize=" + hSize + " size=" + size);
            if (type == 0x0102 && idx < 12) {
                // hex dump 64 byte pertama chunk
                StringBuilder sb = new StringBuilder("  hex: ");
                for (int i = 0; i < Math.min(64, size); i++) {
                    sb.append(String.format("%02x ", data[pos + i]));
                }
                System.out.println(sb.toString());
            }
            if (size < 8 || pos + size > data.length) break;
            pos += size;
            idx++;
        }
    }
}
