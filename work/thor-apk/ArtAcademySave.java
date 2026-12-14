package com.kouzex.thorsms4;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class ArtAcademySave {
    static final int SIZE = 8 * 1024 * 1024;
    private static final int DESMUME_FLASH_TYPE = 10;
    private static final byte[] NOTICE = ("|<--Snip above here to create a raw sav by excluding this "
        + "DeSmuME savedata footer:").getBytes(StandardCharsets.US_ASCII);
    private static final byte[] COOKIE = "|-DESMUME SAVE-|".getBytes(StandardCharsets.US_ASCII);
    private static final int FOOTER_BYTES = 6 * Integer.BYTES + COOKIE.length;

    static void writeDesmume(OutputStream output, byte[] raw) throws IOException {
        if (raw.length != SIZE) throw new IOException("Art Academy EU requires a complete 8 MiB save.");
        output.write(raw);
        output.write(NOTICE);
        output.write(ByteBuffer.allocate(FOOTER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(SIZE).putInt(SIZE).putInt(DESMUME_FLASH_TYPE).putInt(3).putInt(SIZE).putInt(0)
            .put(COOKIE).array());
    }

    static byte[] readReplacement(DataInputStream input) throws IOException {
        byte[] raw = new byte[SIZE];
        try {
            input.readFully(raw);
            int first = input.read();
            if (first == -1) return raw;
            byte[] notice = new byte[NOTICE.length];
            notice[0] = (byte) first;
            input.readFully(notice, 1, notice.length - 1);
            byte[] footer = new byte[FOOTER_BYTES];
            input.readFully(footer);
            ByteBuffer fields = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN);
            int written = fields.getInt();
            int padded = fields.getInt();
            int type = fields.getInt();
            int addressBytes = fields.getInt();
            int capacity = fields.getInt();
            int version = fields.getInt();
            byte[] cookie = new byte[COOKIE.length];
            fields.get(cookie);
            if (Arrays.equals(notice, NOTICE) && Arrays.equals(cookie, COOKIE)
                    && written > 0 && written <= SIZE && padded == SIZE && type == DESMUME_FLASH_TYPE
                    && addressBytes == 3 && capacity == SIZE && version == 0 && input.read() == -1) {
                return raw;
            }
        } catch (EOFException e) {
            throw new IOException("Choose a complete 8 MiB Art Academy EU save or its DeSmuME .dsv export.", e);
        }
        throw new IOException("The selected file has an invalid Art Academy DeSmuME footer.");
    }
}
