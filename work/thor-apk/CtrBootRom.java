package com.kouzex.thorsms4;

import android.content.Context;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class CtrBootRom {
    private static final int SIZE = 65536;
    // Full retail ARM9 boot ROM digest, also documented by 3dsconv.
    private static final String SHA256 = "2f88744feed717856386400a44bba4b9ca62e76a32c715d4f309c399bf28166f";

    static File file(Context context) {
        return new File(context.getNoBackupFilesDir(), "boot9.bin");
    }

    static void importFrom(Context context, InputStream stream) throws IOException {
        byte[] bytes = new byte[SIZE];
        try {
            new DataInputStream(stream).readFully(bytes);
            if (stream.read() != -1 || !SHA256.equals(digest(bytes)))
                throw invalidDump();
        } catch (java.io.EOFException e) {
            throw invalidDump();
        }
        AtomicFile target = new AtomicFile(file(context));
        FileOutputStream out = target.startWrite();
        try {
            out.write(bytes);
            out.getFD().sync();
            target.finishWrite(out);
        } catch (IOException | RuntimeException e) {
            target.failWrite(out);
            throw e;
        }
    }

    private static String digest(byte[] bytes) {
        try {
            return CarthorLibrary.hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static IOException invalidDump() {
        return new IOException("Choose the full boot9.bin dump from your 3DS. This file did not match it.");
    }
}
