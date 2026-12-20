package com.kouzex.thorsms4;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.system.Os;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;

final class GbRetroArch {
    private static final String ACTIVITY = "com.retroarch.browser.retroactivity.RetroActivityFuture";
    private static final String CORE = "mgba_libretro_android.so";

    static ApplicationInfo installed(Context context) {
        for (String name : new String[]{"com.retroarch.aarch64", "com.retroarch", "com.retroarch.ra32"}) {
            try { return context.getPackageManager().getApplicationInfo(name, 0); }
            catch (PackageManager.NameNotFoundException ignored) {}
        }
        return null;
    }

    static Intent launch(Context context, ApplicationInfo app, Uri game) throws IOException {
        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(game, "r")) {
            if (fd == null) throw new IOException("The game backup is unavailable.");
            String path = Os.readlink("/proc/self/fd/" + fd.getFd());
            if (!path.startsWith("/storage/") && !path.startsWith("/mnt/"))
                throw new IOException("RetroArch requires a local backup file.");
            File config = new File(Environment.getExternalStorageDirectory(),
                "Android/data/" + app.packageName + "/files/retroarch.cfg");
            return new Intent(Intent.ACTION_VIEW).setClassName(app.packageName, ACTIVITY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("ROM", path)
                .putExtra("CONFIGFILE", config.getAbsolutePath())
                .putExtra("LIBRETRO", app.dataDir + "/cores/" + CORE);
        } catch (ErrnoException e) {
            throw new IOException("Cannot resolve the game backup path for RetroArch.", e);
        }
    }

    static void prepareSave(Context context, Uri tree, Uri workingSave, String romName) throws IOException {
        android.content.ContentResolver resolver = context.getContentResolver();
        Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        String name = romName.substring(0, romName.lastIndexOf('.')) + ".srm";
        if (find(resolver, tree, folder, name)) return;
        byte[] contents = read(resolver, workingSave);
        Uri temp = DocumentsContract.createDocument(resolver, folder, "application/octet-stream",
            "carthor-" + UUID.randomUUID() + ".part");
        if (temp == null) throw new IOException("Could not create a save in the RetroArch folder.");
        try {
            try (OutputStream out = resolver.openOutputStream(temp, "w")) {
                if (out == null) throw new IOException("Could not write the RetroArch save.");
                out.write(contents);
            }
            if (!Arrays.equals(contents, read(resolver, temp))) throw new IOException("RetroArch save copy failed verification.");
            if (find(resolver, tree, folder, name)) return;
            if (DocumentsContract.renameDocument(resolver, temp, name) == null)
                throw new IOException("Could not finish the RetroArch save copy.");
            temp = null;
        } finally {
            if (temp != null) DocumentsContract.deleteDocument(resolver, temp);
        }
    }

    private static boolean find(android.content.ContentResolver resolver, Uri tree, Uri folder, String name)
            throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder));
        String[] columns = {DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = resolver.query(children, columns, null, null, null)) {
            if (cursor == null) throw new IOException("Could not inspect the RetroArch save folder.");
            while (cursor.moveToNext()) {
                if (!name.equals(cursor.getString(0))) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))
                        || (!cursor.isNull(1) && cursor.getLong(1) == 0))
                    throw new IOException("The RetroArch save is empty or its name is used by a folder. Move "
                        + name + " out of the RetroArch save folder and try again.");
                return true;
            }
            return false;
        }
    }

    private static byte[] read(android.content.ContentResolver resolver, Uri source) throws IOException {
        try (InputStream in = resolver.openInputStream(source);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) throw new IOException("Could not read the save file.");
            byte[] buffer = new byte[8192];
            for (int count; (count = in.read(buffer)) != -1;) {
                if (out.size() + count > 1048576) throw new IOException("The save file exceeds its expected size.");
                out.write(buffer, 0, count);
            }
            if (out.size() == 0) throw new IOException("The selected save is empty.");
            return out.toByteArray();
        }
    }
}
