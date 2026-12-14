package com.kouzex.thorsms4;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;

/** Exercises the production archive on Android with synthetic data and no reader. */
public final class NandArchiveProbe extends Instrumentation {
    @Override public void onCreate(Bundle arguments) {
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            verifyArchive(getTargetContext().getFilesDir());
            result.putString("stream", "\nPASS: Thor stored, reopened and copied a 128 MiB NAND archive. Corruption was rejected.\n");
            finish(Activity.RESULT_OK, result);
        } catch (Exception | AssertionError e) {
            result.putString("stream", "\nFAIL: " + e + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void verifyArchive(File filesDir) throws IOException {
        File root = Files.createTempDirectory(filesDir.toPath(), "nand-probe-").toFile();
        File staged = new File(root, "fixture.part");
        File exported = new File(root, "export.sav");
        File archive = null;
        try {
            String code = "UGDJ";
            int size = DsNandBackup.saveSize(code);
            byte[] block = new byte[65536];
            new java.util.Random(197).nextBytes(block);
            try (FileOutputStream out = new FileOutputStream(staged)) {
                for (int offset = 0; offset < size; offset += block.length) {
                    block[0] = (byte) (offset / block.length);
                    out.write(block);
                }
                out.getFD().sync();
            }
            String hash = CarthorLibrary.fileHash(staged);
            archive = SessionSave.keepNandBackup(root, code, staged);
            Files.delete(staged.toPath());
            File verified = SessionSave.verifiedNandBackup(root, archive.getName());
            try (FileOutputStream out = new FileOutputStream(exported)) {
                if (Files.copy(verified.toPath(), out) != size) throw new AssertionError("Short export");
            }
            if (!hash.equals(CarthorLibrary.fileHash(exported))) throw new AssertionError("Export changed the save");
            try (RandomAccessFile damaged = new RandomAccessFile(archive, "rw")) {
                damaged.seek(size - 1);
                int value = damaged.readUnsignedByte();
                damaged.seek(size - 1);
                damaged.write(value ^ 1);
            }
            try {
                SessionSave.verifiedNandBackup(root, archive.getName());
                throw new AssertionError("Corrupt backup was accepted");
            } catch (IOException e) {
                if (!e.getMessage().contains("failed verification")) throw e;
            }
        } finally {
            Files.deleteIfExists(exported.toPath());
            Files.deleteIfExists(staged.toPath());
            if (archive != null) Files.deleteIfExists(archive.toPath());
            Files.deleteIfExists(new File(root, "nand-backups").toPath());
            Files.deleteIfExists(root.toPath());
        }
    }
}
