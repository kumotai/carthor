package com.kouzex.thorsms4;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public final class Card1Check {
    private static void expectFailure(ReaderUsb usb, String message) throws IOException {
        try {
            CtrSaveBackup.run(usb, progress -> {});
            throw new AssertionError("Backup unexpectedly succeeded: " + message);
        } catch (IOException e) {
            if (!e.getMessage().contains(message)) throw e;
        }
        if ("ready".equals(usb.openState) && !usb.closed) throw new AssertionError("Reader left open");
    }

    public static void main(String[] args) throws Exception {
        for (int exponent : new int[] {0x11, 0x13, 0x14}) {
            ReaderUsb usb = new ReaderUsb(exponent);
            List<Integer> progress = new ArrayList<>();
            byte[] backup = CtrSaveBackup.run(usb, progress::add).data;
            if (!Arrays.equals(backup, usb.memory) || progress.get(progress.size() - 1) != 100 || !usb.closed)
                throw new AssertionError("Backup or progress mismatch");
            usb = new ReaderUsb(exponent);
            Arrays.fill(usb.memory, (byte) 0xff);
            if (!Arrays.equals(usb.memory, CtrSaveBackup.run(usb, ignored -> {}).data))
                throw new AssertionError("Erased chip backup mismatch");
            usb = new ReaderUsb(exponent);
            Arrays.fill(usb.memory, (byte) 0);
            expectFailure(usb, "capacity");
            usb = new ReaderUsb(exponent);
            usb.badWrap = true;
            expectFailure(usb, "capacity");
            usb = new ReaderUsb(exponent);
            usb.changedChip = true;
            expectFailure(usb, "probe changed");
            usb = new ReaderUsb(exponent);
            usb.changedData = true;
            expectFailure(usb, "differed");
            usb = new ReaderUsb(exponent);
            usb.disconnected = true;
            expectFailure(usb, "disconnected");
            usb.disconnected = false;
            if (!Arrays.equals(usb.memory, CtrSaveBackup.run(usb, ignored -> {}).data) ||
                    !usb.closed || usb.opens != 2)
                throw new AssertionError("Retry did not open a fresh session on the same reader");
        }
        expectFailure(new ReaderUsb(0x12), "Unsupported");
        ReaderUsb card2 = new ReaderUsb(0x13);
        card2.card2 = true;
        expectFailure(card2, "Card2");
        if (card2.chipReads != 0) throw new AssertionError("Card2 should not use the separate save bus");
        ReaderUsb noChip = new ReaderUsb(0x13);
        noChip.noChip = true;
        expectFailure(noChip, "No separate");
        ReaderUsb denied = new ReaderUsb(0x13);
        denied.openState = "The SMS4 needs USB access. Tap the action again to allow access.";
        expectFailure(denied, "needs USB access");
        ReaderUsb noReader = new ReaderUsb(0x13);
        noReader.openState = "Connect the SMS4 to the Thor and try again.";
        expectFailure(noReader, "Connect the SMS4");
        ReaderUsb empty = new ReaderUsb(0x13);
        empty.cardId = new byte[4];
        expectFailure(empty, "No cartridge responded");
        Arrays.fill(empty.cardId, (byte) 0xff);
        expectFailure(empty, "No cartridge responded");
        ReaderUsb ds = new ReaderUsb(0x13);
        ds.cardId = new byte[]{(byte) 0xc2, 0x07, 0x00, 0x00};
        expectFailure(ds, "Use Back up DS save");
        ReaderUsb swap = new ReaderUsb(0x13);
        swap.changedCart = true;
        expectFailure(swap, "Cartridge changed during the save read");
        System.out.println("33 production 3DS backup checks passed.");
        ReaderUsb restore = new ReaderUsb(0x13);
        restore.cardId = new byte[]{(byte) 0xc2, (byte) 0xfa, 0, (byte) 0x90};
        byte[] original = restore.memory.clone();
        byte[] replacement = original.clone();
        replacement[0] ^= 1;
        replacement[0x3e080] ^= 1;
        if (CtrSaveBackup.restore(restore, original, data -> {
            throw new AssertionError("Identical save did not skip restore");
        }, ignored -> {})) throw new AssertionError("Identical save triggered a write");
        try {
            CtrSaveBackup.restore(restore, replacement, data -> { throw new IOException("Archive failed"); }, ignored -> {});
            throw new AssertionError("Writing without a backup succeeded");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("Archive failed") || restore.writes != 0) throw expected;
        }
        if (!CtrSaveBackup.restore(restore, replacement, data -> {
            if (!Arrays.equals(data.data, original)) throw new AssertionError("Wrong original archived");
        }, ignored -> {}) || !Arrays.equals(replacement, restore.memory) || restore.writes != 2)
            throw new AssertionError("The production write did not verify");
        restore.failOnWrite = 4;
        try {
            CtrSaveBackup.restore(restore, original, data -> {}, ignored -> {});
            throw new AssertionError("An incomplete write passed");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("original save was verified") ||
                    !Arrays.equals(replacement, restore.memory)) throw expected;
        }
        restore.failOnWrite = restore.writes + 2;
        restore.changeOtherSectorOnFailure = true;
        try {
            CtrSaveBackup.restore(restore, original, data -> {
                if (!Arrays.equals(data.data, replacement)) throw new AssertionError("Wrong recovery backup archived");
            }, ignored -> {});
            throw new AssertionError("Unexpected state was recovered automatically");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("unexpected save data") ||
                    restore.writes != restore.failOnWrite || restore.memory[0x2000] == replacement[0x2000])
                throw expected;
        }
        int opens = restore.opens;
        for (int address : new int[]{-4096, 1, 512 * 1024}) {
            try {
                CtrSaveBackup.writeSector(restore, address, new byte[4096], new byte[4096]);
                throw new AssertionError("Invalid sector accepted");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("Invalid Card1") || restore.opens != opens) throw expected;
            }
        }
        System.out.println("3DS restore passed no-op, archive failure, changed save, and rollback checks.");
        System.out.println("Unexpected data halted automatic recovery, and invalid sectors were rejected before USB access.");
        checkCandidate(new ReaderUsb(0x11), new byte[]{(byte) 0xc2, 0x7f, 0, (byte) 0x90});
        checkCandidate(new ReaderUsb(0x14), new byte[]{(byte) 0xae, (byte) 0xf0, (byte) 0xc9, (byte) 0x90});
        System.out.println("128 KiB and 1 MiB Card1 candidates passed restore, full read-back, and wrong-profile rejection.");
        checkAzaharRead();
        checkAzaharBinding();
    }

    private static void checkAzaharRead() throws IOException {
        ReaderUsb supported = new ReaderUsb(0x11);
        supported.cardId = CtrSaveBackup.restoreCardId(CtrSaveBackup.PILOTWINGS_SAVE_SIZE);
        byte[] ids = CtrSaveBackup.readEarlyIds(supported);
        if (supported.pageReads != 0 || supported.chipReads != 1 || !supported.closed)
            throw new AssertionError("Azahar preflight read save pages or left the device open");
        CtrSaveBackup.Result result = CtrSaveBackup.readEarlySave(supported, ignored -> {});
        if (!Arrays.equals(ids, result.earlyIds) || !Arrays.equals(supported.memory, result.data)
                || supported.opens != 2 || !supported.closed || supported.writes != 0)
            throw new AssertionError("Azahar save and IDs were not captured in a single read-only session");

        ReaderUsb incompatible = new ReaderUsb(0x13);
        incompatible.cardId = supported.cardId.clone();
        try {
            CtrSaveBackup.readEarlyIds(incompatible);
            throw new AssertionError("Azahar preflight accepted the wrong save chip");
        } catch (IOException e) {
            if (!e.getMessage().contains("128 KiB") || incompatible.pageReads != 0 || !incompatible.closed)
                throw e;
        }

        supported.changeSecondIdDuringRead = true;
        supported.pageReads = 0;
        try {
            CtrSaveBackup.readEarlySave(supported, ignored -> {});
            throw new AssertionError("Azahar preparation accepted IDs that changed during the save read");
        } catch (IOException e) {
            if (!e.getMessage().contains("IDs changed") || supported.writes != 0 || !supported.closed) throw e;
        }
        System.out.println("Azahar preflight checked the chip without reading any save pages. Same-session capture rejected a changed second ID.");
    }

    private static void checkAzaharBinding() throws Exception {
        byte[] first = CtrSaveBackup.candidateCardId(CtrSaveBackup.PILOTWINGS_SAVE_SIZE);
        byte[] identity = Arrays.copyOf(first, 8);
        ReaderUsb success = new ReaderUsb(0x11);
        success.cardId = first;
        byte[] original = success.memory.clone();
        byte[] replacement = original.clone();
        replacement[0x2000] ^= 1;
        replacement[0x3000] ^= 1;
        CtrSaveBackup.SaveBinding binding = new CtrSaveBackup.SaveBinding(original, identity);
        if (!CtrSaveBackup.restore(success, replacement, binding, backup -> {
            if (!Arrays.equals(original, backup.data)) throw new AssertionError("Wrong base save archived");
        }, ignored -> {}) || success.writes != 2 || !Arrays.equals(success.memory, replacement))
            throw new AssertionError("Bound Azahar save did not verify");

        try {
            CtrSaveBackup.restore(success, replacement, binding, backup -> {
                throw new AssertionError("A stale binding reached pre-write backup");
            }, ignored -> {});
            throw new AssertionError("A stale binding was accepted as a no-op");
        } catch (IOException e) {
            if (!e.getMessage().contains("Prepare the Azahar save again")) throw e;
        }

        for (int swapAt : new int[]{3, 4}) {
            ReaderUsb swapped = new ReaderUsb(0x11);
            swapped.cardId = first;
            swapped.changeSecondIdAtOpen = swapAt;
            try {
                CtrSaveBackup.restore(swapped, replacement, binding, backup -> {}, ignored -> {});
                throw new AssertionError("A cartridge ID2 change was accepted");
            } catch (IOException e) {
                if (swapped.writes != swapAt - 3 || !e.getMessage().contains("cartridge IDs changed"))
                    throw e;
            }
        }
        System.out.println("Azahar restore rejected stale saves and detected ID2 changes before sector writes or recovery.");
    }

    private static void checkCandidate(ReaderUsb usb, byte[] cardId) throws Exception {
        byte[] original = usb.memory.clone();
        byte[] replacement = original.clone();
        replacement[0] ^= 1;
        replacement[0x8000] ^= 1;
        replacement[replacement.length - 1] ^= 1;
        usb.cardId = new byte[]{(byte) 0xc2, (byte) 0xfa, 0, (byte) 0x90};
        try {
            CtrSaveBackup.restoreCandidate(usb, replacement, backup -> {
                throw new AssertionError("Wrong cartridge reached the pre-write backup");
            }, ignored -> {});
            throw new AssertionError("Candidate accepted the wrong cartridge profile");
        } catch (IOException e) {
            if (!e.getMessage().contains("selected save profile") || usb.writes != 0) throw e;
        }
        usb.cardId = cardId;
        CtrSaveBackup.RestoreSource archive = backup -> {
            if (!Arrays.equals(backup.data, original)) throw new AssertionError("Wrong original candidate save");
        };
        boolean changed = CtrSaveBackup.restore(usb, replacement, archive, ignored -> {});
        if (!changed || !Arrays.equals(usb.memory, replacement) || usb.writes != 3)
            throw new AssertionError("The candidate write did not verify");
        if (!CtrSaveBackup.restoreCandidate(usb, original, backup -> {
            if (!Arrays.equals(backup.data, replacement)) throw new AssertionError("Wrong modified candidate save");
        }, ignored -> {}) || !Arrays.equals(usb.memory, original) || usb.writes != 6)
            throw new AssertionError("The candidate return to original did not verify");
    }
}

final class ReaderUsb {
    static final Object SESSION_LOCK = new Object();
    final byte[] memory;
    final int exponent;
    boolean badWrap, changedChip, changedData, card2, closed, noChip, disconnected, changedCart;
    boolean changeOtherSectorOnFailure, changeSecondIdDuringRead;
    int chipReads, pageReads, idReads, opens, writes, failOnWrite;
    int changeSecondIdAtOpen = Integer.MAX_VALUE;
    String openState = "ready";
    byte[] cardId = {(byte) 0xae, (byte) 0xf0, (byte) 0xc9, (byte) 0x90};

    ReaderUsb(int exponent) {
        this.exponent = exponent;
        memory = new byte[1 << exponent];
        new Random(21).nextBytes(memory);
    }

    String open(boolean configure) {
        if (!configure) throw new AssertionError("Card1 requires the reader's USB configuration");
        if (opens > 0 && "ready".equals(openState) && !closed)
            throw new AssertionError("The previous USB session was not closed");
        opens++;
        closed = false;
        return openState;
    }
    String control(int request, int length) { return length == 0 ? "" : "AAAAAAAAAAA="; }
    int clear(int endpoint) { return 0; }
    void close() { closed = true; }

    void writeSavePacket(byte[] packet, byte[] data) throws IOException {
        ByteBuffer fields = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
        int address = fields.getInt(2);
        if (packet[0] != 0x60 || packet[1] != (byte) 0xa1 || packet[12] != 31 || packet[23] != 0x20 ||
                address % 4096 != 0 || data.length != 4096 || fields.getInt(6) != data.length)
            throw new AssertionError("Unexpected SMS4 Card1 write framing");
        if (++writes == failOnWrite) {
            if (changeOtherSectorOnFailure) memory[0x2000] ^= 1;
            throw new IOException("Simulated interruption");
        }
        System.arraycopy(data, 0, memory, address, data.length);
    }

    byte[] romTransfer(byte[] command, int length, boolean reset) {
        if (reset) return new byte[0];
        if ((command[0] & 255) == 0xa0 && length == 4)
            return new byte[]{(byte)(opens >= changeSecondIdAtOpen || (changeSecondIdDuringRead && pageReads > 0)
                ? 1 : 0), 0, 0, 0};
        if ((command[0] & 255) != 0x90 || length != 4) throw new AssertionError("Unexpected ROM request");
        byte[] id = cardId.clone();
        if (card2) id[3] = (byte) 0x98;
        if (++idReads == 3 && changedCart) id[0] ^= 1;
        return id;
    }

    byte[] exchange(byte[] command, int length) throws IOException {
        if (command.length != 32 || command[0] != 0x60) throw new AssertionError("Invalid USB command");
        if ((command[1] & 255) == 0xa0 && length == 9) {
            if (noChip) return new byte[] {-1,-1,-1,0,0,-1,-1,-1,0};
            int chipSize = ++chipReads > 1 && changedChip ? 0x12 : exponent;
            return new byte[] {0, 0, 0, 0, 0, (byte) 0xc2, 0x22, (byte) chipSize, 3};
        }
        if ((command[1] & 255) != 0xa2 || length != 16384) throw new AssertionError("Expected a save read");
        if (disconnected) throw new IOException("The reader disconnected during the transfer.");
        ByteBuffer fields = ByteBuffer.wrap(command).order(ByteOrder.LITTLE_ENDIAN);
        int address = fields.getInt(2);
        if (fields.getInt(6) != length || address < 0 || address > memory.length || address % length != 0)
            throw new AssertionError("Invalid save read range");
        int start = address % memory.length;
        byte[] page = Arrays.copyOfRange(memory, start, start + length);
        pageReads++;
        if ((badWrap && address == memory.length) || (changedData && pageReads == memory.length / length + 1))
            page[0] ^= 1;
        return page;
    }
}
