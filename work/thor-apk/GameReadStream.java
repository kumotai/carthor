package com.kouzex.ds;

/** DS cartridge KEY2 stream in the shift-register orientation used by the reference dumper. */
public final class GameReadStream {
    private long x;
    private long y;

    public GameReadStream(long x, long y) {
        long mask = (1L << 39) - 1;
        this.x = x & mask;
        this.y = y & mask;
    }

    public void transform(byte[] bytes) {
        for (int i = 0; i < bytes.length; i++) {
            long nextX = (x ^ (x >>> 13) ^ (x >>> 14) ^ (x >>> 26)) & 255;
            long nextY = (y ^ (y >>> 8) ^ (y >>> 13) ^ (y >>> 26)) & 255;
            x = (x >>> 8) | (nextX << 31);
            y = (y >>> 8) | (nextY << 31);
            int keyByte = Integer.reverse((int) (nextX ^ nextY)) >>> 24;
            bytes[i] ^= (byte) keyByte;
        }
    }
}
