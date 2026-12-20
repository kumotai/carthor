package com.kouzex.thorsms4;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;

public final class DsNandBackupTest {
    private static final int START = 0x7200000;
    private static final int SIZE = 0x40000;

    private static final class Cart implements DsNandBackup.Bus {
        final int start, size;
        final byte[] pageBuffer = new byte[512];
        int window, identities, pages, reads;
        boolean zero, busy, corrupt, shortReply, changed, unplugged, blank, invalidStatus;

        Cart() { this(START, SIZE); }

        Cart(int start, int size) {
            this.start = start;
            this.size = size;
        }

        @Override public byte[] exchange(int opcode, int address, int length) throws IOException {
            switch (opcode) {
                case 0x94:
                    if (window != 0 || length != 512) throw new AssertionError("NAND ID framing");
                    byte[] id = new byte[length];
                    id[0] = (byte) 0xec;
                    id[1] = (byte) (++identities == 2 && changed ? 0xf2 : 0xf1);
                    return id;
                case 0x8b:
                    if (window == 0 || length != 0) throw new AssertionError("NAND ROM mode framing");
                    window = 0;
                    return new byte[0];
                case 0xb2:
                    if (window != 0 || length != 0 || address != start + (reads % (size / 0x20000)) * 0x20000)
                        throw new AssertionError("NAND window framing");
                    window = address;
                    reads++;
                    return new byte[0];
                case 0xd6:
                    if (window == 0 || length != 4) throw new AssertionError("NAND status framing");
                    if (invalidStatus) return new byte[]{0x20, 0x20, 0x20, 0x30};
                    byte value = (byte) (busy ? 0 : 0x20);
                    return new byte[]{value, value, value, value};
                case 0xb7:
                    if (window == 0 || address != start + (pages % (size / 512)) * 512 ||
                            address < window || address >= window + 0x20000 || length != 512)
                        throw new AssertionError("NAND page framing");
                    if (unplugged && pages == 256) throw new IOException("Reader disconnected.");
                    byte[] page = shortReply ? new byte[length - 1] : pageBuffer;
                    Arrays.fill(page, (byte) (zero ? 0 : blank ? 255 : ((address - start) / 512) % 251));
                    if (++pages == 513 && corrupt) page[0] ^= 1;
                    return page;
                default: throw new AssertionError("Unexpected opcode " + opcode);
            }
        }
    }

    private interface Check { void run() throws IOException; }

    private static final class WriteCart implements DsNandBackup.WriteBus {
        final byte[] id = new byte[512], buffer = new byte[2048], data = new byte[2048];
        int window, pages, commits;
        boolean enabled, dropPage, refuseCommit;
        final int start;

        WriteCart() { this(START); }
        WriteCart(int start) {
            this.start = start;
            id[0] = (byte) 0xec;
        }

        @Override public void loadPage(int address, byte[] contents) throws IOException {
            if (!enabled || window != start || address != start || contents.length != 512 || pages >= 4)
                throw new AssertionError("Invalid NAND data-out");
            if (dropPage && pages == 1) throw new IOException("Simulated data-out disconnect");
            System.arraycopy(contents, 0, buffer, pages++ * 512, 512);
        }

        @Override public byte[] exchange(int opcode, int address, int length) {
            switch (opcode) {
                case 0x94:
                    if (length != 512 || window != 0) throw new AssertionError("Invalid NAND ID");
                    return id.clone();
                case 0xb2:
                    if (address != start || window != 0) throw new AssertionError("Invalid NAND window");
                    window = address;
                    break;
                case 0xd6:
                    if (length != 4 || window == 0) throw new AssertionError("Invalid status");
                    byte status = (byte) (enabled ? 0x30 : 0x20);
                    return new byte[]{status, status, status, status};
                case 0x85:
                    if (enabled || window == 0) throw new AssertionError("Invalid write enable");
                    enabled = true;
                    break;
                case 0x82:
                    if (!enabled || pages != 4) throw new AssertionError("Committed an incomplete block");
                    if (!refuseCommit) System.arraycopy(buffer, 0, data, 0, data.length);
                    commits++;
                    enabled = false;
                    break;
                case 0x84:
                    if (enabled || pages != 4) throw new AssertionError("Invalid discard");
                    pages = 0;
                    break;
                case 0xb7:
                    if (length != 512 || window == 0 || enabled || pages != 0)
                        throw new AssertionError("Invalid NAND read-back");
                    return Arrays.copyOfRange(data, address - start, address - start + length);
                case 0x8b:
                    if (enabled || pages != 0 || window == 0) throw new AssertionError("Exited with pending data");
                    window = 0;
                    break;
                default: throw new AssertionError("Unexpected NAND command");
            }
            if (length != 0) throw new AssertionError("Expected a no-data command");
            return new byte[0];
        }
    }

    private static void rejects(Check check, String reason) throws IOException {
        try {
            check.run();
            throw new AssertionError("Accepted " + reason);
        } catch (IOException e) {
            if (!e.getMessage().contains(reason)) throw e;
        }
    }

    public static void main(String[] args) throws IOException {
        byte[] bandHeader = new byte[512];
        bandHeader[20] = 9;
        System.arraycopy(new byte[]{'A', 'X', 'B', 'J'}, 0, bandHeader, 12, 4);
        WriteCart writer = new WriteCart();
        byte[] originalBlock = writer.data.clone();
        byte[] updatedBlock = originalBlock.clone();
        for (int page = 0; page < updatedBlock.length; page += 512) updatedBlock[page] = (byte) (page / 512 + 1);
        rejects(() -> DsNandBackup.writeVerifiedBlockCandidate(writer, "AXBJ", bandHeader,
            (8 << 20) - 2048, writer.id, originalBlock, updatedBlock), "Invalid");
        rejects(() -> DsNandBackup.writeVerifiedBlockCandidate(writer, "AXBJ", bandHeader,
            0, writer.id, updatedBlock, originalBlock), "verification failed");
        if (writer.commits != 0) throw new AssertionError("Unexpected write with a mismatched backup");
        writer.window = 0;
        DsNandBackup.writeVerifiedBlockCandidate(writer, "AXBJ", bandHeader, 0, writer.id, originalBlock, updatedBlock);
        if (!Arrays.equals(updatedBlock, writer.data) || writer.commits != 1 || writer.window != 0)
            throw new AssertionError("NAND edit did not verify");
        DsNandBackup.writeVerifiedBlockCandidate(writer, "AXBJ", bandHeader, 0, writer.id, updatedBlock, originalBlock);
        if (!Arrays.equals(originalBlock, writer.data) || writer.commits != 2 || writer.window != 0)
            throw new AssertionError("NAND original did not verify");
        writer.dropPage = true;
        rejects(() -> DsNandBackup.writeVerifiedBlockCandidate(writer, "AXBJ", bandHeader,
            0, writer.id, originalBlock, updatedBlock), "disconnect");
        if (writer.commits != 2 || !Arrays.equals(originalBlock, writer.data))
            throw new AssertionError("A partial data-out transfer reached NAND");
        WriteCart unprogrammed = new WriteCart();
        unprogrammed.refuseCommit = true;
        rejects(() -> DsNandBackup.writeVerifiedBlockCandidate(unprogrammed, "AXBJ", bandHeader,
            0, unprogrammed.id, originalBlock, updatedBlock), "verification failed");
        System.out.println("NAND candidate round trip passed; protected range, stale backup, short data-out and failed program rejected.");
        byte[] warioHeader = new byte[512];
        warioHeader[20] = 10;
        System.arraycopy(new byte[]{'U', 'O', 'R', 'J'}, 0, warioHeader, 12, 4);
        ByteBuffer.wrap(warioHeader).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x94, (short) 848).putShort(0x96, (short) 848);
        // Exercise the same nonzero NAND window selected in the physical save backup.
        int warioOffset = 0x00fc0000;
        WriteCart wario = new WriteCart(0x079c0000);
        byte[] warioOriginal = wario.data.clone();
        byte[] otherRegion = warioHeader.clone();
        otherRegion[15] = 'E';
        rejects(() -> DsNandBackup.writeVerifiedBlockCandidate(wario, "UORJ", otherRegion,
            warioOffset, wario.id, warioOriginal, updatedBlock), "header does not match");
        byte[] otherChipId = wario.id.clone();
        otherChipId[1] ^= 1;
        rejects(() -> DsNandBackup.writeVerifiedBlockCandidate(wario, "UORJ", warioHeader,
            warioOffset, otherChipId, warioOriginal, updatedBlock), "chip changed before");
        if (wario.window != 0 || wario.enabled || wario.pages != 0 || wario.commits != 0)
            throw new AssertionError("Wrong NAND chip reached the WarioWare write path");
        DsNandBackup.writeVerifiedBlockCandidate(wario, "UORJ", warioHeader,
            warioOffset, wario.id, warioOriginal, updatedBlock);
        if (!Arrays.equals(updatedBlock, wario.data) || wario.commits != 1 || wario.window != 0)
            throw new AssertionError("WarioWare test write did not verify");
        DsNandBackup.writeVerifiedBlockCandidate(wario, "UORJ", warioHeader,
            warioOffset, wario.id, updatedBlock, warioOriginal);
        if (!Arrays.equals(warioOriginal, wario.data) || wario.commits != 2 || wario.window != 0)
            throw new AssertionError("WarioWare original was not restored");
        wario.dropPage = true;
        rejects(() -> DsNandBackup.writeVerifiedBlockCandidate(wario, "UORJ", warioHeader,
            warioOffset, wario.id, warioOriginal, updatedBlock), "disconnect");
        if (wario.commits != 2 || !Arrays.equals(warioOriginal, wario.data))
            throw new AssertionError("Interrupted WarioWare data transfer reached NAND");
        System.out.println("Japanese WarioWare NAND test write and restore passed in simulation.");
        if (args.length == 1 && "--write-only".equals(args[0])) return;
        if (!DsNandBackup.supportsMelonSave("UXBP", 8L << 20) ||
                !DsNandBackup.supportsMelonSave("UORE", 16L << 20) ||
                !DsNandBackup.supportsMelonSave("UORJ", 16L << 20) ||
                !DsNandBackup.supportsMelonSave("UORP", 16L << 20) ||
                !DsNandBackup.supportsMelonSave("USKV", 64L << 20) ||
                DsNandBackup.supportsMelonSave("UXBP", 16L << 20) ||
                DsNandBackup.supportsMelonSave("AXBJ", 8L << 20) ||
                DsNandBackup.supportsMelonSave("UGDJ", 128L << 20))
            throw new AssertionError("Allowed unsupported melonDS save format");
        if (DsNandBackup.saveSize("AXBJ") != 8 << 20 || DsNandBackup.saveSize("UORE") != 16 << 20 ||
                DsNandBackup.saveSize("USKV") != 64 << 20 || DsNandBackup.saveSize("UGDJ") != 128 << 20)
            throw new AssertionError("Wrong sizes");
        rejects(() -> DsNandBackup.saveSize("ABCD"), "Unsupported");
        rejects(() -> DsNandBackup.saveSize("UXBJ"), "Unsupported");
        byte[] header = new byte[512];
        header[20] = 9;
        if (DsNandBackup.saveStart("AXBJ", header, 8 << 20) != START)
            throw new AssertionError("Wrong Japanese NAND start");
        rejects(() -> DsNandBackup.saveStart("AXBJ", header, 16 << 20), "inconsistent");
        rejects(() -> DsNandBackup.saveStart("UXBP", header, 8 << 20), "inconsistent");
        header[20] = 10;
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putShort(0x94, (short) 500).putShort(0x96, (short) 499);
        rejects(() -> DsNandBackup.saveStart("UORE", header, 16 << 20), "inconsistent");
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putShort(0x96, (short) 501);
        if (DsNandBackup.saveStart("UORE", header, 16 << 20) != 501 * 0x20000)
            throw new AssertionError("Wrong DS NAND offset");
        header[18] = 2;
        header[20] = 12;
        if (DsNandBackup.saveStart("USKV", header, 64 << 20) != 501 * 0x80000)
            throw new AssertionError("Wrong DSi NAND offset");
        rejects(() -> DsNandBackup.readVerified(new Cart(), START, SIZE - 1,
                OutputStream.nullOutputStream(), p -> {}), "Invalid");
        for (String code : new String[]{"AXBJ", "UXBP", "UORE", "UORJ", "UORP", "USKV", "UGDJ"}) {
            int size = DsNandBackup.saveSize(code);
            boolean japanBandBrothers = code.equals("AXBJ");
            byte[] profileHeader = japanBandBrothers ? new byte[512] : header.clone();
            profileHeader[20] = (byte) (japanBandBrothers ? 9 : 12);
            profileHeader[18] = (byte) (code.equals("USKV") ? 2 : 0);
            if (code.equals("UORJ")) {
                // The tested Japanese cartridge has a 128 MiB capacity and equal ROM/RW boundaries.
                profileHeader[20] = 10;
                ByteBuffer.wrap(profileHeader).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort(0x94, (short) 848).putShort(0x96, (short) 848);
            }
            int start = DsNandBackup.saveStart(code, profileHeader, size);
            if (code.equals("UORJ") && start != 0x06a00000)
                throw new AssertionError("Wrong Japanese WarioWare NAND start");
            Cart cart = new Cart(start, size);
            int[] lastProgress = {0};
            DsNandBackup.readVerified(cart, start, size, OutputStream.nullOutputStream(), progress -> {
                if (progress < lastProgress[0]) throw new AssertionError("Backup progress went backward");
                lastProgress[0] = progress;
            });
            if (cart.pages != size / 256 || cart.identities != 2 || cart.window != 0 || lastProgress[0] != 100)
                throw new AssertionError("Incomplete full-size backup for " + code);
        }
        for (boolean blank : new boolean[]{false, true}) {
            Cart cart = new Cart();
            cart.blank = blank;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DsNandBackup.readVerified(cart, START, SIZE, out, progress -> {});
            byte[] data = out.toByteArray();
            if (data.length != SIZE || cart.pages != SIZE / 256 || cart.window != 0)
                throw new AssertionError("Incomplete backup or cleanup");
            for (int i = 0; i < data.length; i++)
                if ((data[i] & 255) != (blank ? 255 : i / 512 % 251)) throw new AssertionError("Invalid backup content");
        }
        for (int failure = 0; failure < 7; failure++) {
            Cart cart = new Cart();
            cart.zero = failure == 6;
            cart.busy = failure == 0;
            cart.corrupt = failure == 1;
            cart.shortReply = failure == 2;
            cart.changed = failure == 3;
            cart.unplugged = failure == 4;
            cart.invalidStatus = failure == 5;
            String[] reasons = {"stayed busy", "reads differed", "Incomplete", "chip changed", "disconnected", "invalid status", "only zeroes"};
            rejects(() -> DsNandBackup.readVerified(cart, START, SIZE, new ByteArrayOutputStream(), p -> {}), reasons[failure]);
        }
        File root = Files.createTempDirectory("carthor-nand-backup-").toFile();
        File staged = File.createTempFile("nand-", ".part", root);
        File archive = null;
        try {
            int size = DsNandBackup.saveSize("AXBJ");
            rejects(() -> SessionSave.keepNandBackup(root, "AXBJ", staged), "Invalid");
            try (OutputStream out = new java.io.BufferedOutputStream(new FileOutputStream(staged))) {
                DsNandBackup.readVerified(new Cart(START, size), START, size, out, p -> {});
            }
            archive = SessionSave.keepNandBackup(root, "AXBJ", staged);
            String name = archive.getName();
            if (!archive.equals(SessionSave.keepNandBackup(root, "AXBJ", staged)))
                throw new AssertionError("Identical NAND backups were archived twice");
            Files.delete(staged.toPath());
            File export = SessionSave.verifiedNandBackup(root, name);
            if (!export.equals(archive) || export.length() != size)
                throw new AssertionError("Verified backup could not be reopened for export");
            try (java.io.RandomAccessFile damaged = new java.io.RandomAccessFile(archive, "rw")) {
                damaged.write(42);
            }
            rejects(() -> SessionSave.verifiedNandBackup(root, name), "failed verification");
            rejects(() -> SessionSave.verifiedNandBackup(root, "../" + name), "invalid");
        } finally {
            if (archive != null) Files.deleteIfExists(archive.toPath());
            Files.deleteIfExists(new File(root, "nand-backups").toPath());
            Files.deleteIfExists(staged.toPath());
            Files.deleteIfExists(root.toPath());
        }
        System.out.println("NAND archive reopened without the staging file and rejected corruption.");
        System.out.println("DS NAND profiles and simulated read, blank save, swap, disconnect and invalid replies passed.");
    }
}
