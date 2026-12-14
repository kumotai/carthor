package com.kouzex.thorsms4;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.Arrays;
public final class DsImageTest {
    public static void main(String[] paths)throws Exception {
        byte[] area=new byte[16384], expected=new byte[32768];
        try(RandomAccessFile raw=new RandomAccessFile(paths[0],"r")){raw.seek(16384);raw.readFully(area);}
        try(DataInputStream verified=new DataInputStream(new FileInputStream(paths[1]))){verified.readFully(expected);}
        byte[] header = Files.readAllBytes(Paths.get(paths[2]));
        byte[] table = Files.readAllBytes(Paths.get(paths[3]));
        byte[] actual=DsImage.prefix(header,area,table);
        if(!Arrays.equals(expected,actual))throw new AssertionError("Canonical prefix mismatch");
        System.out.println("All 32768 prefix bytes match the catalog-verified image.");

        byte[] devHeader = header.clone();
        devHeader[0x12] = 0;
        ByteBuffer words = ByteBuffer.wrap(devHeader).order(ByteOrder.LITTLE_ENDIAN);
        words.putInt(0x20, 0x4000);
        words.putInt(0x2c, 0x1200);
        byte[] devArea = new byte[0x4000];
        devArea[0x800] = 0x5a;
        setSecureCrc(words, devArea);
        byte[] dev = DsImage.prefix(devHeader, devArea, table);
        if (!Arrays.equals(devArea, Arrays.copyOfRange(dev, 0x4000, dev.length))) {
            throw new AssertionError("The development secure area changed during assembly");
        }

        devArea[0x810] = 0x2c;
        requireRejected(devHeader, devArea, table);
        devArea[0x10] = 1;
        setSecureCrc(words, devArea);
        requireRejected(devHeader, devArea, table);
        Arrays.fill(devArea, (byte) 0);
        setSecureCrc(words, devArea);
        requireRejected(devHeader, devArea, table);
        devArea[0x800] = 0x5a;
        setSecureCrc(words, devArea);
        words.putInt(0x20, 0x5000);
        requireRejected(devHeader, devArea, table);
        System.out.println("Nitro development padding was preserved, and invalid or blank secure areas were rejected.");

        if (paths.length >= 5) verifyUncataloguedBackup(new File(paths[4]));
    }

    private static void verifyUncataloguedBackup(File fixture) throws Exception {
        byte[] header = DsImage.checkUncatalogued(fixture);
        if (!"A3TE".equals(new String(header, 12, 4, java.nio.charset.StandardCharsets.US_ASCII)))
            throw new AssertionError("Wrong development cartridge fixture");
        byte[] original = Files.readAllBytes(fixture.toPath());
        byte[] expected = java.security.MessageDigest.getInstance("SHA-256").digest(original);
        if (!Arrays.equals(expected, DsImage.verifySecondRead(fixture, new ByteArrayInputStream(original))))
            throw new AssertionError("Verified digest differs from the development ROM");
        original[0x38000] ^= 1;
        try {
            DsImage.verifySecondRead(fixture, new ByteArrayInputStream(original));
            throw new AssertionError("A conflicting development ROM read was accepted");
        } catch (IOException mismatch) {
            if (!mismatch.getMessage().contains("0x00038000")) throw mismatch;
        }
        try (InputStream shortRead = new ByteArrayInputStream(original, 0, 512)) {
            DsImage.verifySecondRead(fixture, shortRead);
            throw new AssertionError("A truncated development ROM read was accepted");
        } catch (EOFException expectedFailure) {
            // Report a short cartridge read without a verified digest.
        }
        System.out.println("Verified the A3TE development ROM, and rejected differing and truncated reads.");
    }

    private static void setSecureCrc(ByteBuffer header, byte[] area) {
        header.putShort(0x6c, (short) DsSaveReader.crc(area, 0, area.length, 0xa001, false));
    }

    private static void requireRejected(byte[] header, byte[] area, byte[] table) throws IOException {
        try {
            DsImage.prefix(header, area, table);
        } catch (IOException e) {
            if ("Secure-area marker mismatch".equals(e.getMessage())) return;
            throw e;
        }
        throw new AssertionError("An invalid development secure area was accepted");
    }
}
