package com.kouzex.thorsms4;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

final class LegacyCtrSave {
    private static final int MAX_RAW_SIZE = 1024 * 1024;

    static int prepare(InputStream input, Path output) throws IOException {
        byte[] raw = new byte[MAX_RAW_SIZE + 1];
        int length = 0;
        while (length < raw.length) {
            int count = input.read(raw, length, raw.length - length);
            if (count == -1) break;
            length += count;
        }
        if (length != 128 * 1024 && length != 512 * 1024 && length != MAX_RAW_SIZE)
            throw new IOException("Choose a raw 128 KiB, 512 KiB, or 1 MiB 3DS save backup.");
        int count;
        try {
            System.loadLibrary("carthor_save");
            count = extract(Arrays.copyOf(raw, length), output.toString().getBytes(StandardCharsets.UTF_8));
        } catch (LinkageError e) {
            throw new IOException("The 3DS decoder requires an ARM64 Android build.", e);
        }
        if (count == -2) throw new IOException("Could not write the staged Azahar save.");
        if (count <= 0) throw new IOException(
            "This backup could not be verified as a supported early-format 3DS save.");
        return count;
    }

    private static native int extract(byte[] raw, byte[] path);

    static byte[] rebuildForCart(byte[] original, byte[] ids, Path boot, String game, Path edited, Path output)
            throws IOException {
        int result;
        try {
            System.loadLibrary("carthor_save");
            result = rebuild(original, ids, boot.toString(), game, edited.toString(), output.toString());
        } catch (LinkageError e) {
            throw new IOException("The 3DS converter requires an ARM64 Android build.", e);
        }
        if (result == 0) return original;
        if (result == -3) throw new IOException("These game data and cartridge IDs could not authenticate the current save.");
        if (result == -4) throw new IOException("Choose a matching early-format Card1 game image.");
        if (result == -2) throw new IOException("Could not read the game image or stage the rebuilt save.");
        if (result != 1 || java.nio.file.Files.size(output) != original.length)
            throw new IOException("The edited folder did not rebuild into a verified cartridge save.");
        return java.nio.file.Files.readAllBytes(output);
    }

    private static native int rebuild(byte[] raw, byte[] ids, String boot, String game, String edited, String destination);

    static void stageEdits(ContentResolver resolver, Uri tree, Path destination, int maxBytes) throws IOException {
        stageEdits(resolver, tree, DocumentsContract.getTreeDocumentId(tree), destination, maxBytes);
    }

    static void stageEdits(ContentResolver resolver, Uri tree, String rootDocument, Path destination, int maxBytes)
            throws IOException {
        Files.createDirectory(destination);
        stageEdits(resolver, tree, rootDocument, destination, 0, new EditBudget(maxBytes));
    }

    private static final class EditBudget {
        int bytes;
        int entries = 2048;
        EditBudget(int bytes) { this.bytes = bytes; }
    }

    private static void stageEdits(ContentResolver resolver, Uri tree, String parent, Path destination,
            int depth, EditBudget budget) throws IOException {
        if (depth > 32) throw new IOException("The selected save folder has too many nested folders.");
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
        try (Cursor entries = resolver.query(children,
                new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE},
                null, null, null)) {
            if (entries == null) throw new IOException("Cannot list the selected Azahar save folder.");
            while (entries.moveToNext()) {
                String id = entries.getString(0);
                String name = entries.getString(1);
                if (--budget.entries < 0 || name == null || !name.matches("[^/\\\\:\\p{Cntrl}]+")
                        || ".".equals(name) || "..".equals(name)
                        || name.getBytes(StandardCharsets.UTF_8).length > 16)
                    throw new IOException("Choose the game's save data folder containing the individual save files.");
                Path target = destination.resolve(name);
                if (Document.MIME_TYPE_DIR.equals(entries.getString(2))) {
                    Files.createDirectory(target);
                    stageEdits(resolver, tree, id, target, depth + 1, budget);
                } else {
                    Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                    try (InputStream in = resolver.openInputStream(file);
                            OutputStream out = Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                        if (in == null) throw new IOException("Could not open " + name + ".");
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = in.read(buffer)) != -1) {
                            budget.bytes -= count;
                            if (budget.bytes < 0) throw new IOException("The selected save files exceed the cartridge capacity.");
                            out.write(buffer, 0, count);
                        }
                    }
                }
            }
        }
    }

    static void deleteStaging(Path staging) throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(staging)) {
            for (Path entry : paths.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new))
                Files.deleteIfExists(entry);
        }
    }
}
