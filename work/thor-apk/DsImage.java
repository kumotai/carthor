package com.kouzex.thorsms4;

import com.kouzex.ds.CartridgeKey1;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Assemble the standard decrypted NTR prefix using the header read from the cart. */
final class DsImage {
    static byte[] prefix(byte[] header, byte[] area, byte[] table) throws IOException {
        if (header.length != 4096 || area.length != 16384) throw new IOException("Incomplete cartridge prefix");
        byte[] prefix = Arrays.copyOf(header, 32768);
        System.arraycopy(area, 0, prefix, 16384, area.length);
        ByteBuffer words = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN);
        int start = 0x4000;
        // Nitro SDK builds can reserve the first 2 KiB as zero padding before ARM9 code.
        if (hasPlainSecureArea(header, area)) {
            return prefix;
        }
        int gameCode = words.getInt(12);
        CartridgeKey1 level2 = new CartridgeKey1(table, gameCode);
        CartridgeKey1 level3 = new CartridgeKey1(table, gameCode, 3);
        long first = level3.decrypt(level2.decrypt(words.getLong(start)));
        if (first != 0x6a624f7972636e65L) throw new IOException("Secure-area marker mismatch");
        words.putLong(start, 0xe7ffdeffe7ffdeffL);
        for (int i = start + 8; i < start + 2048; i += 8) {
            words.putLong(i, level3.decrypt(words.getLong(i)));
        }
        return prefix;
    }

    static boolean canHavePlainSecureArea(byte[] header) {
        ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        return header[0x12] == 0 && fields.getInt(0x20) == 0x4000 && fields.getInt(0x2c) > 0x800;
    }

    static boolean hasPlainSecureArea(byte[] header, byte[] area) {
        return canHavePlainSecureArea(header) && zeroPaddedSecureArea(area)
            && (ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getShort(0x6c) & 0xffff)
                == DsSaveReader.crc(area, 0, area.length, 0xa001, false);
    }

    static byte[] checkUncatalogued(File image) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(image, "r")) {
            byte[] header = new byte[512];
            in.readFully(header);
            DsSaveReader.checkDsHeader(header);
            ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            int exponent = header[0x14] & 255;
            if (exponent > 12 || in.length() != (131072L << exponent))
                throw new IOException("Backup size differs from the cartridge capacity.");
            for (int arm : new int[]{0x20, 0x30}) {
                long size = unsigned(fields, arm + 12);
                long load = unsigned(fields, arm + 8);
                long entry = unsigned(fields, arm + 4) & ~1L;
                if (size == 0 || entry < load || entry - load >= size)
                    throw new IOException("Program entry point is outside its load range.");
                checkRange(unsigned(fields, arm), size, in.length());
            }
            checkRange(unsigned(fields, 0x40), unsigned(fields, 0x44), in.length());
            long fatStart = unsigned(fields, 0x48);
            long fatSize = unsigned(fields, 0x4c);
            checkRange(fatStart, fatSize, in.length());
            if (fatSize % 8 != 0 || fatSize > 65536L * 8)
                throw new IOException("Invalid cartridge file allocation table.");
            if (fatSize > 0) {
                in.seek(fatStart);
                byte[] record = new byte[8];
                ByteBuffer extent = ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN);
                for (long offset = 0; offset < fatSize; offset += record.length) {
                    in.readFully(record);
                    long start = unsigned(extent, 0), end = unsigned(extent, 4);
                    if (end < start || end > in.length())
                        throw new IOException("A file extent is outside the cartridge image.");
                }
            }
            return header;
        }
    }

    private static long unsigned(ByteBuffer fields, int offset) {
        return Integer.toUnsignedLong(fields.getInt(offset));
    }

    private static void checkRange(long offset, long length, long total) throws IOException {
        if (length > 0 && (offset < 0x200 || offset + length > total))
            throw new IOException("A section is outside the cartridge image.");
    }

    static byte[] verifySecondRead(File firstImage, InputStream secondImage) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        try (DataInputStream first = new DataInputStream(new BufferedInputStream(new FileInputStream(firstImage)))) {
            DataInputStream second = new DataInputStream(secondImage);
            byte[] original = new byte[65536], comparison = new byte[original.length];
            long length = firstImage.length();
            for (long offset = 0; offset < length;) {
                int count = (int) Math.min(original.length, length - offset);
                first.readFully(original, 0, count);
                second.readFully(comparison, 0, count);
                for (int i = 0; i < count; i++) {
                    if (original[i] != comparison[i])
                        throw new IOException(String.format(java.util.Locale.ROOT,
                            "The two cartridge reads differ at 0x%08X. Reseat the cartridge and try again.", offset + i));
                }
                digest.update(original, 0, count);
                offset += count;
            }
            if (second.read() != -1) throw new IOException("The two cartridge reads have different lengths.");
        }
        return digest.digest();
    }

    private static boolean zeroPaddedSecureArea(byte[] area) {
        for (int i = 0; i < 0x800; i++) {
            if (area[i] != 0) return false;
        }
        for (int i = 0x800; i < area.length; i++) {
            if (area[i] != 0 && area[i] != (byte) 0xff) return true;
        }
        return false;
    }
}
