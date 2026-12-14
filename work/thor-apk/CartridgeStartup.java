package com.kouzex.ds;

import java.io.IOException;
import java.util.Arrays;

/** Choose secure-area transfers from the cartridge ID after KEY1 entry. */
public final class CartridgeStartup {
    public static final class SecureIdMismatch extends IOException {
        SecureIdMismatch(String message) { super(message); }
    }

    public interface Reader {
        byte[] nextCommand(int opcode, int block) throws IOException;
        byte[] transfer(byte[] command, int responseSize) throws IOException;
        void waitForCard() throws IOException;
        void enableReplyStream() throws IOException;
    }

    private final Reader reader;
    private final int interPageGap;

    public CartridgeStartup(Reader reader, int interPageGap) {
        this.reader = reader;
        this.interPageGap = interPageGap;
    }

    private byte[] prepare(int opcode, int block, boolean normalChip) throws IOException {
        byte[] command = reader.nextCommand(opcode, block);
        if (normalChip) {
            reader.transfer(command, 0);
            reader.waitForCard();
        }
        return command;
    }

    public void verifySecureSession(byte[] expectedChipId) throws IOException {
        if (expectedChipId.length != 4) {
            throw new IOException("Expected a four-byte cartridge ID");
        }
        boolean normalChip = expectedChipId[3] < 0;
        reader.transfer(prepare(4, 0, normalChip), 0);
        reader.enableReplyStream();
        byte[] secureId = reader.transfer(prepare(1, 0, normalChip), 4);
        if (!Arrays.equals(expectedChipId, secureId)) {
            throw new SecureIdMismatch("Secure-session chip ID did not match initial chip ID (expected "
                + chipId(expectedChipId) + ", received " + chipId(secureId) + ")");
        }
    }

    public byte[] enterDataMode(byte[] expectedChipId) throws IOException {
        verifySecureSession(expectedChipId);
        boolean normalChip = expectedChipId[3] < 0;
        byte[] area = new byte[16384];
        int offset = 0;
        for (int block = 4; block <= 7; block++) {
            byte[] command = prepare(2, block, normalChip);
            if (normalChip) {
                for (int page = 0; page < 8; page++) {
                    byte[] reply = reader.transfer(command, 512);
                    if (reply.length != 512) throw new IOException("Incomplete secure-area page");
                    System.arraycopy(reply, 0, area, offset, 512);
                    offset += 512;
                }
            } else {
                int wireSize=4096+7*interPageGap;
                byte[] reply=reader.transfer(command,wireSize);
                if (reply.length != wireSize) throw new IOException("Incomplete secure-area block");
                for (int page=0;page<8;page++) {
                    System.arraycopy(reply,page*(512+interPageGap),area,offset,512);
                    offset+=512;
                }
            }
        }
        reader.transfer(prepare(10, 0, normalChip), 0);
        return area;
    }

    private static String chipId(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(Character.forDigit((value & 255) >>> 4, 16))
            .append(Character.forDigit(value & 15, 16));
        return result.toString().toUpperCase(java.util.Locale.ROOT);
    }
}
