package com.kouzex.thorsms4;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** A single-sector experiment for the verified 512 KiB Mario Kart 7 Card1 profile. */
final class Card1SectorRoundTrip {
    static final int SECTOR_SIZE = 4096;
    static final int SAVE_SIZE = 512 * 1024;

    interface Cartridge {
        byte[] readVerified() throws IOException;
        void writeSector(int address, byte[] expected, byte[] replacement) throws IOException;
    }

    static int run(Cartridge cartridge, byte[] original, byte[] alternate) throws IOException {
        checkImages(original, alternate);
        int address = smallestChangedSector(original, alternate);
        if (address == -1) throw new IOException("The two saves only differ in wear-leveling metadata.");
        if (!Arrays.equals(original, cartridge.readVerified()))
            throw new IOException("The live save differs from the selected original backup.");

        byte[] oldSector = Arrays.copyOfRange(original, address, address + SECTOR_SIZE);
        byte[] newSector = Arrays.copyOfRange(alternate, address, address + SECTOR_SIZE);
        byte[] expected = original.clone();
        System.arraycopy(newSector, 0, expected, address, SECTOR_SIZE);

        IOException firstWriteFailure = null;
        try {
            cartridge.writeSector(address, oldSector, newSector);
        } catch (IOException error) {
            firstWriteFailure = error;
        }
        byte[] readBack = readAfterWrite(cartridge);
        if (Arrays.equals(original, readBack))
            throw new IOException("The first write did not change the cartridge.", firstWriteFailure);
        if (!Arrays.equals(expected, readBack))
            throw new IOException("Unexpected bytes changed. The original verified backup is retained.", firstWriteFailure);

        IOException recoveryFailure = null;
        try {
            cartridge.writeSector(address, newSector, oldSector);
        } catch (IOException error) {
            recoveryFailure = error;
        }
        if (!Arrays.equals(original, readAfterWrite(cartridge)))
            throw new IOException("The original save could not be verified after restoration.", recoveryFailure);
        return address;
    }

    static int runFull(Cartridge cartridge, byte[] original, byte[] alternate) throws IOException {
        checkImages(original, alternate);
        if (!Arrays.equals(original, cartridge.readVerified()))
            throw new IOException("The live save differs from the selected original backup.");

        int changedSectors = 0;
        IOException alternateFailure = null;
        try {
            changedSectors = replaceImage(cartridge, original, alternate);
        } catch (IOException error) {
            alternateFailure = error;
        }

        byte[] live = readAfterWrite(cartridge);
        if (!Arrays.equals(live, alternate) && alternateFailure == null)
            alternateFailure = new IOException("The alternate image did not match the full cartridge read-back.");
        try {
            if (!Arrays.equals(live, original)) {
                replaceImage(cartridge, live, original);
                if (!Arrays.equals(original, readAfterWrite(cartridge)))
                    throw new IOException("The original image did not match the full cartridge read-back.");
            }
        } catch (IOException recoveryFailure) {
            if (alternateFailure != null) recoveryFailure.addSuppressed(alternateFailure);
            throw new IOException("Could not verify restoration of the original. Both backups are retained.", recoveryFailure);
        }
        if (alternateFailure != null)
            throw new IOException("The alternate image did not verify. The original image was verified on the cartridge.",
                alternateFailure);
        return changedSectors;
    }

    private static void checkImages(byte[] original, byte[] alternate) throws IOException {
        if (original.length != SAVE_SIZE || alternate.length != SAVE_SIZE)
            throw new IOException("Two verified 512 KiB raw backups are required.");
        if (Arrays.equals(original, alternate)) throw new IOException("The two raw backups are identical.");
    }

    private static int replaceImage(Cartridge cartridge, byte[] from, byte[] to) throws IOException {
        int written = 0;
        // Finish with the two allocation and journal sectors.
        for (int i = 0; i < SAVE_SIZE; i += SECTOR_SIZE) {
            int address = (i + 2 * SECTOR_SIZE) % SAVE_SIZE;
            byte[] current = Arrays.copyOfRange(from, address, address + SECTOR_SIZE);
            byte[] target = Arrays.copyOfRange(to, address, address + SECTOR_SIZE);
            if (Arrays.equals(current, target)) continue;
            cartridge.writeSector(address, current, target);
            written++;
        }
        return written;
    }

    private static byte[] readAfterWrite(Cartridge cartridge) throws IOException {
        try {
            return cartridge.readVerified();
        } catch (IOException firstFailure) {
            try {
                return cartridge.readVerified();
            } catch (IOException retryFailure) {
                retryFailure.addSuppressed(firstFailure);
                throw new IOException("Could not read back the save. The original verified backup is retained.", retryFailure);
            }
        }
    }

    private static int smallestChangedSector(byte[] original, byte[] alternate) {
        int bestAddress = -1;
        int fewestChanges = SECTOR_SIZE + 1;
        // The first 8 KiB hold Card1 allocation and journal data.
        for (int address = 2 * SECTOR_SIZE; address < original.length; address += SECTOR_SIZE) {
            int changes = 0;
            for (int i = address; i < address + SECTOR_SIZE; i++) {
                if (original[i] != alternate[i]) changes++;
            }
            if (changes > 0 && changes < fewestChanges) {
                bestAddress = address;
                fewestChanges = changes;
            }
        }
        return bestAddress;
    }

    static byte[] candidateWritePacket(int address) {
        if (address < 0 || address >= SAVE_SIZE || address % SECTOR_SIZE != 0)
            throw new IllegalArgumentException("Expected an aligned Card1 sector address.");
        // The A1 envelope is proven for DS writes. Its Card1 behavior is under test.
        byte[] parameters = {7, 3, 31, 0, -1, -1, 0, 6, 3, 5, 6, 1, 2, 0x20};
        return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            .put((byte) 0x60).put((byte) 0xa1).putInt(address).putInt(SECTOR_SIZE).put(parameters).array();
    }

    private Card1SectorRoundTrip() {}
}
