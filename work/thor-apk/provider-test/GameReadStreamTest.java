package com.kouzex.thortest;

import com.kouzex.ds.*;

import java.security.MessageDigest;

final class GameReadStreamTest {
    public static void main(String[] args) throws Exception {
        GameReadStream stream = new GameReadStream(0x123456789aL, 0x73a085bcdfL);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        int offset = 0;
        for (int length : new int[]{8, 256, 256}) {
            byte[] block = new byte[length];
            for (int i = 0; i < length; i++) block[i] = (byte) (offset + i);
            stream.transform(block);
            digest.update(block);
            offset += length;
        }
        StringBuilder actual = new StringBuilder();
        for (byte value : digest.digest()) actual.append(String.format("%02x", value & 255));
        if (!actual.toString().equals("0ac58774f71b42d07f5557eb22c8cf51c680357bdf037fbabd393d99cfd8ea3c")) {
            throw new AssertionError(actual);
        }
        System.out.println("520 transformed bytes match the emulated reference across three calls");
    }
}
