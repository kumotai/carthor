package com.kouzex.thorsms4;

import java.io.*;
import java.util.Arrays;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.zip.GZIPOutputStream;
import java.security.MessageDigest;

final class DsCatalogTest {
    static String hash(byte[] data)throws Exception{
        StringBuilder s=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-1").digest(data))s.append(String.format("%02x",b&255));
        return s.toString();
    }
    static byte[] table(String text)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(GZIPOutputStream zip=new GZIPOutputStream(out)){zip.write(text.getBytes("US-ASCII"));}
        return out.toByteArray();
    }
    static void reject(byte[] table,byte[] data)throws IOException{
        try{DsCatalog.verify(new ByteArrayInputStream(table),new ByteArrayInputStream(data),null);}
        catch(IOException expected){return;}
        throw new AssertionError("Accepted invalid image");
    }
    public static void main(String[] argv)throws Exception{
        try(InputStream catalog=new FileInputStream(argv[0]);InputStream real=new FileInputStream(argv[1])){
            DsCatalog jp=DsCatalog.verify(catalog,real,null);
            if(!jp.sha1.equals(GameCache.SHA1)||jp.size!=GameCache.SIZE)throw new AssertionError();
        }
        byte[] first=new byte[131072];
        System.arraycopy("TESTGAME    TSTE".getBytes("US-ASCII"),0,first,0,16);
        byte[] second=Arrays.copyOf(first,262144);
        second[20] = 1;
        second[30] = 1;
        byte[] catalog=table("TSTE\t"+first.length+"\t"+hash(first)+"\nTSTE\t"+second.length+"\t"+hash(second)+"\n");
        for(byte[] valid:new byte[][]{first,second}){
            ByteArrayOutputStream copy=new ByteArrayOutputStream();
            DsCatalog entry=DsCatalog.verify(new ByteArrayInputStream(catalog),new ByteArrayInputStream(valid),copy);
            if(!Arrays.equals(copy.toByteArray(),valid)||!entry.headerTitle.equals("TESTGAME") ||
                entry.revision != (valid[30] & 255))throw new AssertionError();
        }
        String title = "TESTGAME (TSTE)";
        if (!DsCatalog.cachedStem(title, 0, null).equals(title) ||
                !DsCatalog.cachedStem(title, 1, true).equals(title) ||
                !DsCatalog.cachedStem(title, 0, false).equals(title + " (Rev 0)") ||
                !DsCatalog.cachedStem(title, 1, null).equals(title + " (Rev 1)") ||
                DsCatalog.hasRevision(new ByteArrayInputStream(second), "TSTE", 0) ||
                !DsCatalog.hasRevision(new ByteArrayInputStream(second), "TSTE", 1) ||
                DsCatalog.hasRevision(new ByteArrayInputStream(second), "ABCD", 1) ||
                DsCatalog.hasRevision(new ByteArrayInputStream(Arrays.copyOf(second, 30)), "TSTE", 1))
            throw new AssertionError("Stored game revision or backward-compatible name did not match");
        reject(catalog,Arrays.copyOf(first,first.length - 1));
        reject(catalog,Arrays.copyOf(second,second.length + 1));
        byte[] invalid = second.clone();
        invalid[32] = 42;
        reject(catalog,invalid);
        testRecovery(catalog, invalid, second);
        testFirstReadAndCartridgeSwap(catalog, second);
        testCatalogMismatch(catalog, first, second);
        String[] serials = {"ALWU", "AE3E"};
        String[] hashes = {"66e4b98dfb37c03d57f44ec42b1ccb5601f7b7c7",
            "c5a18d11ea6e057c705cd74a9274b5ee23b70d1f"};
        for (int i = 2; i < argv.length; i++) {
            File capture = new File(argv[i]);
            String code = serials[i - 2];
            byte[] entries = Files.readAllBytes(Paths.get(argv[0]));
            String actual = replay(entries, code, capture, capture, true);
            if (!hashes[i - 2].equals(actual)) throw new AssertionError(actual);
            System.out.println(code + " physical capture recovered after two reads and matched " + actual);
        }
    }

    private static void testRecovery(byte[] legacy, byte[] invalid, byte[] valid) throws Exception {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(valid);
        byte[] entries = table("TSTE\t" + valid.length + "\t" + hash(valid) + "\t"
                + Long.toHexString(crc.getValue()) + "\n");
        File expected = File.createTempFile("ds-expected-", ".nds");
        File damaged = File.createTempFile("ds-damaged-", ".nds");
        try {
            Files.write(expected.toPath(), valid);
            byte[] corrupt = valid.clone();
            corrupt[100] ^= 4;
            Files.write(damaged.toPath(), corrupt);
            if (!hash(valid).equals(replay(entries, "TSTE", damaged, expected, false)))
                throw new AssertionError("Clean retry did not win");
            if (!hash(valid).equals(replay(entries, "TSTE", damaged, damaged, true)))
                throw new AssertionError("One-bit recovery failed");
            // Present a real CRC match with a different SHA-1 to test the final gate.
            byte[] wrongSha = table("TSTE\t" + valid.length + "\t" + hash(invalid) + "\t"
                + Long.toHexString(crc.getValue()) + "\n");
            try {
                replay(wrongSha, "TSTE", damaged, damaged, true);
                throw new AssertionError("Published a CRC-only match");
            } catch (IOException expectedFailure) {}
            corrupt[222] ^= 8;
            Files.write(damaged.toPath(), corrupt);
            try {
                replay(entries, "TSTE", damaged, damaged, true);
                throw new AssertionError("Published a two-bit mismatch");
            } catch (IOException expectedFailure) {}
            try {
                replay(legacy, "TSTE", damaged, damaged, false);
                throw new AssertionError("Recovered without catalog CRC");
            } catch (IOException expectedFailure) {}
        } finally {
            expected.delete();
            damaged.delete();
        }
    }

    private static void testFirstReadAndCartridgeSwap(byte[] entries, byte[] valid) throws Exception {
        File staged = File.createTempFile("ds-check-", ".nds");
        Runnable unexpected = () -> { throw new AssertionError("Unexpected retry or recovery"); };
        try {
            DsCatalog clean = DsCatalog.readForBackup(staged, () -> new ByteArrayInputStream(entries),
                (pages, sink) -> sink.accept("TSTE", new ByteArrayInputStream(valid)), unexpected, unexpected);
            if (!clean.catalogMatch || !clean.sha1.equals(hash(valid))) throw new AssertionError("First read did not verify");

            byte[] corrupt = valid.clone();
            corrupt[100] ^= 4;
            byte[] differentRevision = valid.clone();
            differentRevision[30] = 2;
            int[] reads = {0};
            for (boolean changedCode : new boolean[]{true, false}) {
                reads[0] = 0;
                try {
                    DsCatalog.readForBackup(staged, () -> new ByteArrayInputStream(entries), (pages, sink) -> {
                        if (reads[0]++ == 0) sink.accept("TSTE", new ByteArrayInputStream(corrupt));
                        else sink.accept(changedCode ? "SWAP" : "TSTE", new ByteArrayInputStream(differentRevision));
                    }, () -> {}, unexpected);
                    throw new AssertionError("A swapped cartridge was accepted");
                } catch (IOException rejected) {
                    if (reads[0] != 2) throw new AssertionError("Swap was not exercised", rejected);
                }
            }
            System.out.println("Clean first read passed without retry; cartridge and revision swaps were rejected.");
        } finally {
            staged.delete();
        }
    }

    private static void testCatalogMismatch(byte[] catalog, byte[] smaller, byte[] valid) throws Exception {
        byte[] changed = valid.clone();
        changed[100] = 42;
        byte[] absent = changed.clone();
        absent[12] = 'X';
        byte[] smallCatalog = table("TSTE\t" + smaller.length + "\t" + hash(smaller) + "\n");
        File staged = File.createTempFile("ds-mismatch-", ".part");
        Runnable noRecovery = () -> { throw new AssertionError("Unexpected recovery"); };
        try {
            for (byte[] entries : new byte[][]{catalog, smallCatalog}) {
                for (byte[] dump : new byte[][]{changed, absent}) {
                    String code = dump == absent ? "XSTE" : "TSTE";
                    int[] reads = {0};
                    DsCatalog result = DsCatalog.readForBackup(staged, () -> new ByteArrayInputStream(entries),
                        (pages, sink) -> {
                            byte[] data = dump.clone();
                            if (reads[0]++ == 0) data[101] = 7;
                            sink.accept(code, new ByteArrayInputStream(data));
                        }, () -> {}, noRecovery);
                    if (reads[0] != 2 || result.catalogMatch || !result.code.equals(code) || result.revision != 1
                            || result.size != dump.length || !hash(dump).equals(result.sha1)
                            || !Arrays.equals(dump, Files.readAllBytes(staged.toPath())))
                        throw new AssertionError("The complete retry was not retained as a catalog mismatch");
                    reject(entries, dump);
                }
            }
            for (int length : new int[]{changed.length - 1, changed.length + 1}) {
                try {
                    DsCatalog.readForBackup(staged, () -> new ByteArrayInputStream(catalog),
                        (pages, sink) -> sink.accept("TSTE", new ByteArrayInputStream(Arrays.copyOf(changed, length))),
                        () -> { throw new AssertionError("Unexpected retry after a failed read"); }, noRecovery);
                    throw new AssertionError("An incorrect cartridge length was accepted");
                } catch (IOException e) {
                    if (!e.getMessage().contains("cartridge capacity")) throw e;
                }
            }
            try {
                DsCatalog.readForBackup(staged, () -> new ByteArrayInputStream(catalog), (pages, sink) -> {
                    sink.accept("TSTE", new ByteArrayInputStream(changed));
                    if (pages == 512) throw new IOException("USB reset failed");
                }, () -> {}, noRecovery);
                throw new AssertionError("A reader failure was accepted as a catalog mismatch");
            } catch (IOException e) {
                if (!"USB reset failed".equals(e.getMessage())) throw e;
            }
            System.out.println("Complete mismatches kept the retry bytes; incorrect lengths and reader failures were rejected.");
        } finally {
            staged.delete();
        }
    }

    private static String replay(byte[] entries, String code, File first, File second, boolean recovery) throws Exception {
        File staged = File.createTempFile("ds-recovery-", ".nds");
        int[] reads = {0};
        boolean[] retried = {false};
        boolean[] recovered = {false};
        try {
            DsCatalog result = DsCatalog.readForBackup(staged, () -> new ByteArrayInputStream(entries), (pages, sink) -> {
                int attempt = reads[0]++;
                if (pages != (attempt == 0 ? 4096 : 512)) throw new AssertionError("Wrong retry size");
                try (InputStream image = new FileInputStream(attempt == 0 ? first : second)) {
                    sink.accept(code, image);
                }
            }, () -> retried[0] = true, () -> {
                if (reads[0] != 2 || !retried[0]) throw new AssertionError("Recovery preceded retry");
                recovered[0] = true;
            });
            if (reads[0] != 2 || !retried[0] || recovered[0] != recovery)
                throw new AssertionError("Incorrect recovery path");
            if (!result.catalogMatch && !Arrays.equals(Files.readAllBytes(staged.toPath()), Files.readAllBytes(second.toPath())))
                throw new AssertionError("A failed recovery modified the staged retry bytes");
            try (InputStream image = new FileInputStream(staged)) {
                return DsCatalog.verify(new ByteArrayInputStream(entries), image, null).sha1;
            }
        } finally {
            staged.delete();
        }
    }
}
