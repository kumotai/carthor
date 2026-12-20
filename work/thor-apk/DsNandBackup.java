package com.kouzex.thorsms4;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.function.IntConsumer;

final class DsNandBackup {
    private static final int WINDOW = 0x20000;
    private static final int PAGE = 0x200;
    private static final int WRITE_BLOCK = 4 * PAGE;

    interface Bus {
        byte[] exchange(int opcode, int address, int length) throws IOException;
    }

    interface WriteBus extends Bus {
        void loadPage(int address, byte[] data) throws IOException;
    }

    static final class Identity {
        final String code, title;
        final int revision;

        Identity(String code, String title, int revision) {
            this.code = code;
            this.title = title;
            this.revision = revision;
        }
    }

    static boolean supportsMelonSave(String code, long size) {
        // These ROM-list entries use melonDS NAND save types 8, 9 and 10.
        switch (code) {
            case "UXBP": return size == (8L << 20);
            case "UORE": case "UORJ": case "UORP": return size == (16L << 20);
            case "USKV": return size == (64L << 20);
            default: return false;
        }
    }

    static int saveSize(String code) throws IOException {
        if ("AXBJ".equals(code) || "UXBP".equals(code)) return 8 << 20;
        if (code.startsWith("UOR")) return 16 << 20;
        if (code.startsWith("USK")) return 64 << 20;
        if (code.startsWith("UGD")) return 128 << 20;
        throw new IOException("Unsupported DS NAND game " + code + ".");
    }

    static int saveStart(String code, byte[] header, int size) throws IOException {
        int romEnd = (header[0x94] & 255) | ((header[0x95] & 255) << 8);
        int writable = (header[0x96] & 255) | ((header[0x97] & 255) << 8);
        int unit = header[18] == 0 ? WINDOW : 4 * WINDOW;
        long start = (long) writable * unit;
        // Band Brothers DX omits both fields. Its NAND window lies beyond the ROM's declared size.
        if ("AXBJ".equals(code) && header[18] == 0 && romEnd == 0 && writable == 0 && size == (8 << 20))
            return 0x7200000;
        int exponent = header[20] & 255;
        if (exponent > 12 || start == 0 || writable < romEnd ||
                start + size > (0x20000L << exponent))
            throw new IOException("The DS NAND save range is inconsistent with the cartridge header.");
        return (int) start;
    }

    static void readVerified(Bus bus, int start, int size, OutputStream out, IntConsumer progress) throws IOException {
        if (start <= 0 || size <= 0 || (start % WINDOW) != 0 || (size % WINDOW) != 0 ||
                (long) start + size > Integer.MAX_VALUE)
            throw new IOException("Invalid DS NAND backup range.");
        byte[] chip = exchange(bus, 0x94, 0, PAGE);
        checkChipId(chip);
        byte[] first = read(bus, start, size, out, 0, progress);
        byte[] second = read(bus, start, size, null, 1, progress);
        if (!Arrays.equals(first, second)) throw new IOException("The two DS NAND save reads differed.");
        if (!Arrays.equals(chip, exchange(bus, 0x94, 0, PAGE)))
            throw new IOException("The DS NAND chip changed during the backup.");
    }

    // The SMS4's ROM-data-out transport is unverified. This method is exercised by the simulator.
    static void writeVerifiedBlockCandidate(WriteBus bus, String code, byte[] header, int offset,
            byte[] chipId, byte[] original, byte[] replacement) throws IOException {
        if (header.length != PAGE ||
                !code.equals(new String(header, 12, 4, StandardCharsets.US_ASCII)))
            throw new IOException("The DS NAND cartridge header does not match this save.");
        int size = saveSize(code);
        int start = saveStart(code, header, size);
        int writable = "UXBP".equals(code) || "AXBJ".equals(code) ? size - WINDOW : size;
        if (offset < 0 || offset > writable - WRITE_BLOCK || offset % WRITE_BLOCK != 0 ||
                original.length != WRITE_BLOCK || replacement.length != WRITE_BLOCK || chipId.length != PAGE)
            throw new IOException("Invalid DS NAND write range or backup.");
        checkChipId(chipId);
        if (!Arrays.equals(chipId, exchange(bus, 0x94, 0, PAGE)))
            throw new IOException("The DS NAND chip changed before the test.");
        int address = start + offset;
        exchange(bus, 0xb2, address - offset % WINDOW, 0);
        awaitReady(bus, false);
        verifyBlock(bus, address, original);
        if (!Arrays.equals(original, replacement)) {
            exchange(bus, 0x85, 0, 0);
            awaitReady(bus, true);
            for (int page = 0; page < WRITE_BLOCK; page += PAGE)
                bus.loadPage(address, Arrays.copyOfRange(replacement, page, page + PAGE));
            exchange(bus, 0x82, 0, 0);
            awaitReady(bus, false);
            exchange(bus, 0x84, 0, 0);
            verifyBlock(bus, address, replacement);
        }
        exchange(bus, 0x8b, 0, 0);
        if (!Arrays.equals(chipId, exchange(bus, 0x94, 0, PAGE)))
            throw new IOException("The DS NAND chip changed during the test.");
    }

    private static void verifyBlock(Bus bus, int address, byte[] expected) throws IOException {
        for (int page = 0; page < WRITE_BLOCK; page += PAGE) {
            if (!Arrays.equals(Arrays.copyOfRange(expected, page, page + PAGE),
                    exchange(bus, 0xb7, address + page, PAGE)))
                throw new IOException("DS NAND block verification failed.");
        }
    }

    private static void checkChipId(byte[] chip) throws IOException {
        for (byte value : chip) {
            if (value != 0 && value != (byte) 0xff) return;
        }
        throw new IOException("The DS NAND chip did not respond.");
    }

    private static byte[] read(Bus bus, int start, int size, OutputStream target, int pass,
            IntConsumer progress) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        DigestOutputStream output = target == null ? null : new DigestOutputStream(target, digest);
        int displayed = -1;
        boolean hasNonzeroData = false;
        for (int offset = 0; offset < size; offset += WINDOW) {
            if (offset != 0) exchange(bus, 0x8b, 0, 0);
            int base = start + offset;
            exchange(bus, 0xb2, base, 0);
            awaitReady(bus, false);
            for (int page = 0; page < WINDOW; page += PAGE) {
                byte[] bytes = exchange(bus, 0xb7, base + page, PAGE);
                if (!hasNonzeroData) {
                    for (byte value : bytes) {
                        if (value != 0) { hasNonzeroData = true; break; }
                    }
                }
                if (output == null) digest.update(bytes);
                else output.write(bytes);
            }
            int percent = (int) ((pass * (long) size + offset + WINDOW) * 100 / (2L * size));
            if (percent != displayed) progress.accept(percent);
            displayed = percent;
        }
        exchange(bus, 0x8b, 0, 0);
        if (!hasNonzeroData) throw new IOException("The SMS4 returned only zeroes for the NAND save.");
        return digest.digest();
    }

    private static void awaitReady(Bus bus, boolean writeEnabled) throws IOException {
        for (int poll = 0; poll < 50; poll++) {
            byte[] status = exchange(bus, 0xd6, 0, 4);
            int value = status[0] & 255;
            if (status[0] != status[1] || status[0] != status[2] || status[0] != status[3] || (value & 0x80) != 0)
                throw new IOException("The DS NAND chip returned an invalid status.");
            if (((value & 0x10) != 0) != writeEnabled)
                throw new IOException("The DS NAND chip returned an unexpected write-enable state.");
            if ((value & 0x20) != 0) return;
        }
        throw new IOException("The DS NAND chip stayed busy.");
    }

    private static byte[] exchange(Bus bus, int opcode, int address, int length) throws IOException {
        byte[] reply = bus.exchange(opcode, address, length);
        if (reply.length != length) throw new IOException("Incomplete DS NAND reply.");
        return reply;
    }
}
