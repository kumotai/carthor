package com.kouzex.thorsms4;

import java.io.IOException;
import java.util.Arrays;

final class CartridgePagesTest {
    public static void main(String[] args) throws IOException {
        for (int pageSize : new int[]{512,4096}) verifyReads(pageSize);
        System.out.println("512-byte and 4 KiB pages passed mixed reads, EOF, short transfer and disconnect checks.");
    }

    private static void verifyReads(int pageSize) throws IOException {
        byte[] original = new byte[3*pageSize];
        new java.util.Random(42).nextBytes(original);
        int[] calls = {0};
        CartridgePages pages = new CartridgePages(pageSize,4*pageSize,pageSize,address -> {
            if (address != pageSize + pageSize * calls[0]++) throw new AssertionError("Page order");
            return Arrays.copyOfRange(original,address-pageSize,address);
        });
        byte[] actual = new byte[original.length];
        actual[0] = (byte) pages.read();
        int offset = 1;
        while (offset < actual.length) {
            int count = pages.read(actual, offset, Math.min(73, actual.length - offset));
            if (count <= 0) throw new AssertionError("Early EOF");
            offset += count;
        }
        if (!Arrays.equals(original, actual) || pages.read() != -1 ||
                pages.read(actual, 0, 0) != 0 || calls[0] != 3) throw new AssertionError("Read mismatch");
        for (boolean disconnect : new boolean[]{false, true}) {
            calls[0] = 0;
            CartridgePages failed = new CartridgePages(0,pageSize,pageSize,address -> {
                calls[0]++;
                if (disconnect) throw new IOException("SMS4 disconnected");
                return new byte[pageSize-1];
            });
            IOException first = null;
            for (int i = 0; i < 2; i++) {
                try { failed.read(); throw new AssertionError("Accepted failed transfer"); }
                catch (IOException e) {
                    if (i == 1 && first != e) throw new AssertionError("Lost first error");
                    first = e;
                }
            }
            if (calls[0] != 1) throw new AssertionError("Retried desynchronized stream");
        }
    }
}
