package com.kouzex.thorsms4;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class Card1SectorRoundTripCheck {
    private static final class Cart implements Card1SectorRoundTrip.Cartridge {
        final byte[] data;
        boolean corruptAdjacentSector, ignoreWrite, reportWriteError, interruptReadBack;
        int writes;
        int reads;
        int failOnWrite;
        final List<Integer> addresses = new ArrayList<>();

        Cart(byte[] data) {
            this.data = data.clone();
        }

        @Override public byte[] readVerified() throws IOException {
            if (++reads == 2 && interruptReadBack) throw new IOException("Simulated short USB reply");
            return data.clone();
        }

        @Override public void writeSector(int address, byte[] expected, byte[] replacement) throws IOException {
            if (!Arrays.equals(expected, Arrays.copyOfRange(data, address, address + replacement.length)))
                throw new AssertionError("Write used a stale expected sector");
            byte[] packet = Card1SectorRoundTrip.candidateWritePacket(address);
            ByteBuffer fields = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
            if (packet[0] != 0x60 || packet[1] != (byte) 0xa1 || fields.getInt(2) != address ||
                    fields.getInt(6) != replacement.length || packet[12] != 31 || packet[23] != 0x20)
                throw new AssertionError("Unexpected Card1 write framing");
            addresses.add(address);
            writes++;
            if (writes == failOnWrite) throw new IOException("Simulated interruption before programming");
            if (!ignoreWrite) System.arraycopy(replacement, 0, data, address, replacement.length);
            if (corruptAdjacentSector) data[address - 1] ^= 1;
            if (reportWriteError) throw new IOException("Simulated USB error after programming");
        }
    }

    public static void main(String[] args) throws IOException {
        byte[] original = new byte[Card1SectorRoundTrip.SAVE_SIZE];
        byte[] alternate = original.clone();
        alternate[0] ^= 1;
        alternate[8500] ^= 1;
        alternate[8501] ^= 1;
        alternate[12800] ^= 1;
        Cart clean = new Cart(original);
        if (Card1SectorRoundTrip.run(clean, original, alternate) != 12288 ||
                clean.writes != 2 || !Arrays.equals(original, clean.data))
            throw new AssertionError("The original image was not restored");
        Cart collateral = new Cart(original);
        collateral.corruptAdjacentSector = true;
        try {
            Card1SectorRoundTrip.run(collateral, original, alternate);
            throw new AssertionError("Collateral damage was accepted");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("Unexpected bytes") || collateral.writes != 1) throw expected;
        }
        Cart noChange = new Cart(original);
        noChange.ignoreWrite = true;
        try {
            Card1SectorRoundTrip.run(noChange, original, alternate);
            throw new AssertionError("An unchanged cartridge was reported as written");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("did not change") || noChange.writes != 1) throw expected;
        }
        Cart transportError = new Cart(original);
        transportError.reportWriteError = true;
        transportError.interruptReadBack = true;
        if (Card1SectorRoundTrip.run(transportError, original, alternate) != 12288 ||
                transportError.writes != 2 || transportError.reads != 4 ||
                !Arrays.equals(original, transportError.data))
            throw new AssertionError("The temporary write error prevented a verified restoration");
        Cart full = new Cart(original);
        if (Card1SectorRoundTrip.runFull(full, original, alternate) != 3 ||
                !full.addresses.equals(Arrays.asList(8192, 12288, 0, 8192, 12288, 0)) ||
                !Arrays.equals(original, full.data))
            throw new AssertionError("Full restore did not finish with the metadata sector");
        Cart interrupted = new Cart(original);
        interrupted.failOnWrite = 2;
        try {
            Card1SectorRoundTrip.runFull(interrupted, original, alternate);
            throw new AssertionError("An incomplete alternate image passed");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("original image was verified") ||
                    !Arrays.equals(original, interrupted.data)) throw expected;
        }
        System.out.println("Card1 sector and full-image round trips, failure handling, and read-back retry passed.");
    }
}
