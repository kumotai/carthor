package com.kouzex.ds;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Original DS game-code key schedule. Input table uses little-endian ARM words. */
public final class CartridgeKey1 {
    private final int[] schedule = new int[0x412];

    public CartridgeKey1(byte[] table, int gameCode) {
        this(table,gameCode,2);
    }

    public CartridgeKey1(byte[] table, int gameCode, int level) {
        if (level < 1 || level > 3) throw new IllegalArgumentException("Unsupported key level");
        if (table.length != schedule.length * 4) throw new IllegalArgumentException("Invalid key table length");
        ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(schedule);
        int[] id = {gameCode, gameCode >>> 1, gameCode << 1};
        for (int pass = 0; pass < level; pass++) {
            if (pass == 2) {
                id[1] <<= 1;
                id[2] >>>= 1;
            }
            for (int index = 1; index >= 0; index--) {
                long transformed = encrypt(join(id[index + 1], id[index]));
                id[index] = (int) transformed;
                id[index + 1] = (int) (transformed >>> 32);
            }
            for (int i = 0; i < 18; i++) schedule[i] ^= Integer.reverseBytes(id[i % 2]);
            long block = 0;
            for (int i = 0; i < schedule.length; i += 2) {
                block = encrypt(block);
                schedule[i] = (int) (block >>> 32);
                schedule[i + 1] = (int) block;
            }
        }
    }

    private static long join(int high, int low) {
        return ((long) high << 32) | (low & 0xffffffffL);
    }

    public long encrypt(long block) {
        return transform(block,0,1);
    }

    public long decrypt(long block) {
        return transform(block,17,-1);
    }

    private long transform(long block,int start,int step) {
        int left = (int) (block >>> 32);
        int right = (int) block;
        int i=start;
        for (int round = 0; round < 16; round++, i+=step) {
            int z = left ^ schedule[i];
            int f = schedule[18 + (z >>> 24)] + schedule[274 + ((z >>> 16) & 255)];
            f = (f ^ schedule[530 + ((z >>> 8) & 255)]) + schedule[786 + (z & 255)];
            left = right ^ f;
            right = z;
        }
        return join(right ^ schedule[i+step], left ^ schedule[i]);
    }
}
