package com.kouzex.thorsms4;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class DsSaveContentTest {
    private static void rejects(String target, byte[] data, String reason) throws IOException {
        try {
            DsSaveReader.checkSaveContent(target, data);
            throw new AssertionError("Incorrect save accepted for " + target);
        } catch (IOException e) {
            if (!e.getMessage().contains(reason)) throw e;
        }
    }

    private static void buildSinnohBlock(byte[] data, int start, int length, int magic) {
        ByteBuffer fields = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int end = start + length;
        fields.putInt(end - 0xc, length);
        fields.putInt(end - 8, magic);
        fields.putShort(end - 2, (short) DsSaveReader.crc(data, start, length - 0x14, 0x1021, true));
    }

    public static void main(String[] args) throws IOException {
        byte[] physical = Files.readAllBytes(Paths.get(args[0]));
        if (physical.length != 512 * 1024) throw new AssertionError("Wrong fixture length");
        DsSaveReader.checkSaveContent("IPGJ", physical);
        DsSaveReader.checkSaveContent("IPKE", physical);
        rejects("IREO", physical, "This is a Pokémon HeartGold or SoulSilver save");
        byte[] korean = physical.clone();
        ByteBuffer bytes = ByteBuffer.wrap(korean).order(ByteOrder.LITTLE_ENDIAN);
        for (int offset : new int[]{0, 0x40000}) {
            for (int footer : new int[]{0xf628 - 8, 0xf700 + 0x12310 - 8}) {
                if (bytes.getInt(offset + footer) == 0x20060623)
                    bytes.putInt(offset + footer, 0x20070903);
            }
        }
        DsSaveReader.checkSaveContent("IPGK", korean);
        rejects("IREO", korean, "This is a Pokémon HeartGold or SoulSilver save");
        physical[0] ^= 1;
        physical[0x40000] ^= 1;
        rejects("IPGJ", physical, "needs valid game-data and PC-box checksums");
        DsSaveReader.checkSaveContent("CLJE", new byte[512 * 1024]);
        System.out.println("HeartGold/SoulSilver content guard passed a real archive, wrong target, Korean footer and corrupt blocks.");

        byte[] black2 = Files.readAllBytes(Paths.get(args[1]));
        if (black2.length != 512 * 1024) throw new AssertionError("Wrong Black 2 fixture length");
        DsSaveReader.checkSaveContent("IREO", black2);
        DsSaveReader.checkSaveContent("IRDJ", black2);
        rejects("IRBJ", black2, "This is a Pokémon Black 2 or White 2 save");
        rejects("CLJE", black2, "This is a Pokémon Black 2 or White 2 save");
        rejects("IPGJ", black2, "This is a Pokémon Black 2 or White 2 save");
        black2[0x19400] ^= 1;
        DsSaveReader.checkSaveContent("IREO", black2);
        black2[0x26000 + 0x19400] ^= 1;
        rejects("IREO", black2, "needs valid trainer and checksum-table data");

        byte[] black = new byte[512 * 1024];
        new java.util.Random(461).nextBytes(black);
        // Create the trainer and checksum table of one Black/White partition.
        ByteBuffer footer = ByteBuffer.wrap(black).order(ByteOrder.LITTLE_ENDIAN);
        short trainerChecksum = (short) DsSaveReader.crc(black, 0x19400, 0x68, 0x1021, true);
        footer.putShort(0x1946a, trainerChecksum);
        footer.putShort(0x23f36, trainerChecksum);
        footer.putShort(0x23f9a, (short) DsSaveReader.crc(black, 0x23f00, 0x8c, 0x1021, true));
        DsSaveReader.checkSaveContent("IRAJ", black);
        rejects("IREO", black, "This is a Pokémon Black or White save");
        black[0x23f00] ^= 1;
        rejects("IRAJ", black, "needs valid trainer and checksum-table data");
        System.out.println("Black/White format guard passed a Black 2 archive, alternate partition, simulated Black/White and wrong targets.");

        byte[] diamond = new byte[512 * 1024];
        new java.util.Random(412).nextBytes(diamond);
        buildSinnohBlock(diamond, 0, 0xc100, 0x20060623);
        buildSinnohBlock(diamond, 0x40000 + 0xc100, 0x121e0, 0x20060623);
        DsSaveReader.checkSaveContent("ADAE", diamond);
        DsSaveReader.checkSaveContent("APAJ", diamond);
        rejects("CPUE", diamond, "This is a Pokémon Diamond or Pearl save");
        rejects("IREO", diamond, "This is a Pokémon Diamond or Pearl save");

        byte[] platinum = new byte[512 * 1024];
        new java.util.Random(511).nextBytes(platinum);
        buildSinnohBlock(platinum, 0x40000, 0xcf2c, 0x20070903);
        buildSinnohBlock(platinum, 0xcf2c, 0x121e4, 0x20070903);
        DsSaveReader.checkSaveContent("CPUK", platinum);
        rejects("IPGJ", platinum, "This is a Pokémon Platinum save");
        platinum[0xcf2c] ^= 1;
        rejects("CPUK", platinum, "needs valid game-data and PC-box checksums");
        System.out.println("Diamond/Pearl and Platinum checks passed split partitions, wrong targets and corrupt PC storage.");
    }
}
