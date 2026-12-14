package com.kouzex.thorsms4;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class DsReadProbe extends Instrumentation {
    private int limit;
    private int flag;
    private boolean backup;
    private String romCode;
    private boolean publish;
    private boolean launch;
    private boolean capture;
    private int romPageBytes;
    private String benchmarkGame;
    private boolean temporaryLibrary;
    private boolean uncataloguedFixture;
    private java.io.File verifiedBackup;
    private String verifiedSaveHash;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        limit = Integer.parseInt(args.getString("limit", "512"));
        flag = Integer.parseInt(args.getString("flag", "-1"));
        backup = Boolean.parseBoolean(args.getString("backup", "false"));
        romCode = args.getString("romCode");
        publish = Boolean.parseBoolean(args.getString("publish", "false"));
        launch = Boolean.parseBoolean(args.getString("launch", "false"));
        capture = Boolean.parseBoolean(args.getString("capture", "false"));
        romPageBytes = Integer.parseInt(args.getString("romPageBytes", "4096"));
        benchmarkGame = args.getString("benchmarkGame");
        temporaryLibrary = Boolean.parseBoolean(args.getString("temporaryLibrary", "false"));
        uncataloguedFixture = Boolean.parseBoolean(args.getString("uncataloguedFixture", "false"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        if (uncataloguedFixture) {
            try {
                verifyUncataloguedFixture();
                result.putString("stream", "\nPASS: The uncatalogued Tak 3 ROM published with the verified digest.\n");
                finish(Activity.RESULT_OK, result);
            } catch (Exception e) {
                result.putString("status", e.toString());
                finish(Activity.RESULT_CANCELED, result);
            }
            return;
        }
        if (romCode != null && !backup) {
            verifyRom(result);
            return;
        }
        ReaderUsb usb = null;
        try {
            Context context = getTargetContext();
            ReaderUsb port = new ReaderUsb(context);
            usb = port;
            String state = port.open(true);
            if (!"ready".equals(state)) throw new IOException(state);
            port.clear(0x81);
            port.clear(2);
            port.control(0xa3, 0);
            port.control(0xa2, 8);
            port.romTransfer(new byte[8], 0, true);
            Thread.sleep(1000);
            org.json.JSONObject capacities;
            try (java.io.InputStream input = context.getAssets().open("eeprom-capacities.json")) {
                java.io.ByteArrayOutputStream json = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) json.write(buffer, 0, count);
                capacities = new org.json.JSONObject(json.toString("UTF-8"));
            }
            DsSaveReader.Save save = DsSaveReader.backup(new DsSaveReader.Bus() {
                @Override public byte[] rom(int command, int size) throws IOException {
                    byte[] packet = new byte[8];
                    packet[0] = (byte) command;
                    byte[] data = port.romTransfer(packet, size, false);
                    if (command == 0x90) result.putString("cart_id", CarthorLibrary.hex(data));
                    if (command == 0) result.putString("game", new String(data, 12, 4,
                        java.nio.charset.StandardCharsets.US_ASCII));
                    return data;
                }
                @Override public byte[] read(byte[] packet, int size) throws IOException {
                    if ((packet[1] & 255) == 0xa0) {
                        byte[] probe = port.exchange(packet, size);
                        result.putString("chip", CarthorLibrary.hex(probe));
                        if (!backup && limit == 0) throw new IOException("Identification complete.");
                        return probe;
                    }
                    if (backup) return port.exchange(packet, size);
                    byte[] request = packet.clone();
                    int length = Math.min(size, limit);
                    ByteBuffer.wrap(request).order(ByteOrder.LITTLE_ENDIAN).putInt(6, length);
                    if (flag >= 0) request[10] = (byte) flag;
                    result.putString("request", CarthorLibrary.hex(request));
                    byte[] data = port.exchange(request, length);
                    boolean uniform = true;
                    for (byte value : data) uniform &= data[0] == value;
                    result.putString("read", data.length + " bytes, uniform=" + uniform);
                    throw new IOException("Read probe complete.");
                }
                @Override public void write(byte[] packet, byte[] data) {
                    throw new AssertionError("The read probe cannot write.");
                }
                @Override public void waitForWrite() {
                    throw new AssertionError("The read probe cannot write.");
                }
            }, code -> capacities.optInt(code, 0), ignored -> {});
            if (backup && save.data != null) {
                if (romCode != null && !romCode.equals(save.code))
                    throw new IOException("Found " + save.code + "; expected " + romCode + ".");
                String digest = CarthorLibrary.hex(java.security.MessageDigest.getInstance("SHA-256").digest(save.data));
                java.io.File verified = SessionSave.keepBackup(context.getFilesDir(), save.code, digest, save.data);
                verifiedBackup = verified;
                verifiedSaveHash = digest;
                String tree = context.getSharedPreferences("Main", 0).getString("library", null);
                if (tree != null) {
                    CarthorLibrary lib = new CarthorLibrary(context, Uri.parse(tree));
                    result.putString("file", lib.snapshot(verified, CarthorLibrary.title(save.code, save.title)));
                }
                result.putString("verified_sha256", digest);
                result.putInt("bytes", save.data.length);
                result.putInt("restore_block_bytes", save.restoreSize);
            }
        } catch (Exception e) {
            result.putString("status", e.getMessage());
        } finally {
            if (usb != null) usb.close();
            boolean complete = backup ? result.containsKey("verified_sha256")
                : result.containsKey("read") || (limit == 0 && result.containsKey("chip"));
            if (complete && backup && romCode != null) {
                verifyRom(result);
            } else finish(complete ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }
    }

    private void verifyUncataloguedFixture() throws IOException {
        Context context = getTargetContext();
        String grant = context.getSharedPreferences("Main", 0).getString("library", null);
        if (grant == null) throw new IOException("Set up the CARTHOR library first.");
        Uri tree = Uri.parse(grant);
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        android.content.ContentResolver resolver = context.getContentResolver();
        Uri scratch = DocumentsContract.createDocument(resolver, root, DocumentsContract.Document.MIME_TYPE_DIR,
            "CARTHOR dev test " + java.util.UUID.randomUUID());
        if (scratch == null) throw new IOException("Could not create the temporary library.");
        java.io.File staged = java.io.File.createTempFile("ds-dev-test-", ".part", context.getCacheDir());
        try {
            CarthorLibrary current = new CarthorLibrary(context, tree);
            Uri fixture = current.findGame("Tak 3 DS development cart (A3TE)");
            if (fixture == null) throw new IOException("The Tak 3 capture is missing.");
            try (java.io.InputStream image = resolver.openInputStream(fixture)) {
                if (image == null) throw new IOException("Could not open the Tak 3 capture.");
                java.nio.file.Files.copy(image, staged.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            byte[] header = DsImage.checkUncatalogued(staged);
            byte[] hash;
            try (java.io.InputStream image = resolver.openInputStream(fixture)) {
                if (image == null) throw new IOException("Could not verify the Tak 3 capture.");
                hash = DsImage.verifySecondRead(staged, image);
            }
            if (!"e76c02d506484892b911b9823193fa4cf0409de3a0b5bb3c299c9d765dd09ab1".equals(CarthorLibrary.hex(hash)))
                throw new IOException("The capture no longer matches the verified Tak 3 dump.");
            CarthorLibrary temporary = new CarthorLibrary(context, tree, scratch);
            Uri published = temporary.publishUncataloguedDsImage(staged, header, CarthorLibrary.hex(hash), false);
            String name = temporary.displayName(published);
            if (!name.contains("A3TE") || !name.endsWith("[Uncatalogued e76c02d50648].nds"))
                throw new IOException("Unexpected published name: " + name);
            if (!published.equals(temporary.publishUncataloguedDsImage(staged, header, CarthorLibrary.hex(hash), true))) throw new IOException("Verified cache lookup failed.");
        } finally {
            staged.delete();
            if (!DocumentsContract.deleteDocument(resolver, scratch))
                throw new IOException("Could not remove the temporary library.");
        }
    }

    private void verifyRom(Bundle result) {
        Uri scratch = null;
        Context context = getTargetContext();
        try {
            if (!romCode.matches("[A-Z0-9]{4}")) throw new IOException("Supply the expected DS game code.");
            if (romPageBytes != 512 && romPageBytes != 4096) throw new IOException("Use 512 or 4096 byte ROM pages.");
            if (capture && publish) throw new IOException("Use capture only for an unpublished verification read.");
            if (launch && (!publish || verifiedBackup == null))
                throw new IOException("A published ROM and verified save are required for this launch test.");
            if (temporaryLibrary && (!publish || launch || backup || benchmarkGame != null))
                throw new IOException("Use a temporary library only for a read-only ROM publication test.");
            android.content.SharedPreferences preferences = context.getSharedPreferences("Main", 0);
            String tree = preferences.getString("library", null);
            if (benchmarkGame != null) {
                if (publish || capture || launch || backup || tree == null)
                    throw new IOException("Benchmarking requires an existing library ROM and no other actions.");
                benchmarkRom(context, new CarthorLibrary(context, Uri.parse(tree)), result);
                return;
            }
            if (publish && tree == null) throw new IOException("Set up the CARTHOR library before publishing a dump.");
            Uri grant = tree == null ? null : Uri.parse(tree);
            if (temporaryLibrary) {
                Uri parent = DocumentsContract.buildDocumentUriUsingTree(grant, DocumentsContract.getTreeDocumentId(grant));
                scratch = DocumentsContract.createDocument(context.getContentResolver(), parent,
                    DocumentsContract.Document.MIME_TYPE_DIR, "CARTHOR test " + java.util.UUID.randomUUID());
                if (scratch == null) throw new IOException("Could not create a temporary library folder.");
            }
            CarthorLibrary lib = !publish ? null : scratch == null ? new CarthorLibrary(context, grant)
                : new CarthorLibrary(context, grant, scratch);
            long started = android.os.SystemClock.elapsedRealtime();
            DsCartridgeDump.run(new ReaderUsb(context), readTable(context, "nds-reference-table.bin"),
                readTable(context, "twl-reference-table.bin"), romPageBytes, (mib, total) -> {
                    if (mib % 8 == 0 || mib == total)
                        android.util.Log.i("CarthorRomProbe", "Read " + mib + "/" + total + " MiB");
                }, (inserted, image) -> {
                    if (!romCode.equals(inserted)) throw new IOException("Found " + inserted + "; expected " + romCode + ".");
                    DsCatalog verified;
                    if (lib == null) {
                        java.io.File destination = capture
                            ? new java.io.File(context.getExternalFilesDir("cartridge-diagnostics"),
                                inserted + "-" + romPageBytes + ".part")
                            : null;
                        if (destination != null) result.putString("diagnostic_image", destination.getAbsolutePath());
                        try (java.io.InputStream catalog = context.getAssets().open("nds-checksums.bin");
                                java.io.OutputStream copy = destination == null ? null : new java.io.FileOutputStream(destination)) {
                            verified = DsCatalog.verify(catalog, image, copy);
                        }
                    } else {
                        verified = lib.publishDsImage(image, romCode, -1);
                        String stem = lib.workingTitle(verified.code, verified.headerTitle, verified.revision);
                        result.putString("game_file", stem + ".nds");
                        if (launch) {
                            String baselineCode = stem.equals(CarthorLibrary.title(verified.code, verified.headerTitle))
                                ? verified.code : verified.code + "-r" + verified.revision;
                            SessionSave.Result working = lib.prepareWorking(preferences, verifiedBackup,
                                stem, baselineCode, verifiedSaveHash, true);
                            result.putString("working_save", working.message);
                            if (!working.playable()) throw new IOException(working.message);
                        }
                    }
                    result.putString("game", verified.code);
                    result.putString("verified_sha1", verified.sha1);
                    result.putLong("rom_bytes", verified.size);
                });
            result.putLong("read_and_publish_ms", android.os.SystemClock.elapsedRealtime() - started);
            if (scratch != null) {
                String name = result.getString("game_file");
                Uri published = lib.findGame(name.substring(0, name.length() - 4));
                if (published == null) throw new IOException("The verified ROM did not reach the temporary library.");
                try (java.io.InputStream in = context.getContentResolver().openInputStream(published);
                        java.io.InputStream catalog = context.getAssets().open("nds-checksums.bin")) {
                    if (!result.getString("verified_sha1").equals(DsCatalog.verify(catalog, in, null).sha1))
                        throw new IOException("The published ROM did not match the cartridge.");
                }
                result.putString("temporary_copy", "Verified after publication.");
            }
            if (launch) {
                Uri game = EmulatorLibrary.gameUri(result.getString("game_file"));
                Intent play = new Intent(Intent.ACTION_VIEW, game)
                    .setClassName("me.magnum.melonds", "me.magnum.melonds.ui.emulator.EmulatorActivity")
                    .putExtra("uri", game.toString()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(play);
                result.putString("emulator_handoff", "Requested melonDS launch.");
            }
        } catch (Exception e) {
            result.putString("status", e.toString());
        } finally {
            if (scratch != null) {
                try {
                    if (!DocumentsContract.deleteDocument(context.getContentResolver(), scratch))
                        throw new IOException("Could not remove the temporary library folder.");
                    result.putString("temporary_cleanup", "Removed.");
                } catch (Exception e) {
                    result.putString("status", e.toString());
                }
            }
        }
        finish(result.containsKey("verified_sha1") && !result.containsKey("status")
            ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private void benchmarkRom(Context context, CarthorLibrary library, Bundle result) throws Exception {
        if (benchmarkGame.contains("/") || !benchmarkGame.endsWith(".nds"))
            throw new IOException("Supply the exact library ROM filename.");
        Uri verified = library.findGame(benchmarkGame.substring(0, benchmarkGame.length() - 4));
        if (verified == null) throw new IOException("The reference ROM is missing.");
        byte[] expected = new byte[2 * 1024 * 1024];
        final int firstDataBlock = 0x8000;
        try (java.io.DataInputStream input = new java.io.DataInputStream(context.getContentResolver().openInputStream(verified))) {
            byte[] header = new byte[firstDataBlock];
            input.readFully(header);
            String code = new String(header, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if (!romCode.equals(code)) throw new IOException("The reference ROM code differs from the requested game.");
            input.readFully(expected);
        }
        byte[] ntr = readTable(context, "nds-reference-table.bin");
        byte[] twl = readTable(context, "twl-reference-table.bin");
        for (int pageLimit : new int[]{512, 4096, 4096, 512}) {
            DsCartridgeDump.run(new ReaderUsb(context), ntr, twl, pageLimit, (mib, total) -> {}, (inserted, image) -> {
                if (!romCode.equals(inserted)) throw new IOException("Found " + inserted + "; expected " + romCode + ".");
                java.io.DataInputStream input = new java.io.DataInputStream(image);
                input.readFully(new byte[firstDataBlock]);
                byte[] actual = new byte[expected.length];
                long start = android.os.SystemClock.elapsedRealtimeNanos();
                input.readFully(actual);
                double seconds = (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1e9;
                if (!java.util.Arrays.equals(expected, actual)) throw new IOException("Benchmark data differs from the verified ROM.");
                result.putString("stream", result.getString("stream", "\n") + String.format(java.util.Locale.ROOT,
                    "%d-byte page limit: %.3f MiB/s, 2 MiB matched the verified ROM.\n", pageLimit, 2 / seconds));
            });
        }
        result.putString("verified_sha1", "Benchmark matched the published ROM slice in all four runs.");
        finish(Activity.RESULT_OK, result);
    }

    private static byte[] readTable(Context context, String name) throws IOException {
        byte[] table = new byte[0x1048];
        try (java.io.DataInputStream input = new java.io.DataInputStream(context.getAssets().open(name))) {
            input.readFully(table);
        }
        return table;
    }
}
