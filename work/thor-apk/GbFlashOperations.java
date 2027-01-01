package com.kouzex.thorsms4;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.CRC32;
import org.json.JSONException;
import org.json.JSONObject;

/** Coordinates native Android storage with the GBFlash cartridge bus. */
final class GbFlashOperations {
    private static final String VERIFIED_IMAGES = "verifiedGbFlashImages";
    private static JSONObject gbaProfiles;
    interface Progress { void update(String message, int done, int total); }
    interface DumpDecision {
        int chooseGbaSize(String title) throws IOException;
        boolean keep(String title, String warning, String detail) throws IOException;
    }

    private static final class GameBackup {
        final Uri file;
        final String stem;
        final boolean verified;
        GameBackup(Uri file, String stem, boolean verified) {
            this.file = file;
            this.stem = stem;
            this.verified = verified;
        }
    }

    static final class Result {
        final Uri game, workingSave;
        final String title, identity, message;
        Result(Uri game, Uri workingSave, String title, String identity, String message) {
            this.game = game;
            this.workingSave = workingSave;
            this.title = title;
            this.identity = identity;
            this.message = message;
        }
    }

    private final Context context;
    private final CarthorLibrary storage;
    private final Progress progress;
    private final DumpDecision decision;
    private final SharedPreferences verifiedImages;

    GbFlashOperations(Context context, CarthorLibrary storage, Progress progress, DumpDecision decision) {
        this.context = context;
        this.storage = storage;
        this.progress = progress;
        this.decision = decision;
        this.verifiedImages = context.getSharedPreferences(VERIFIED_IMAGES, Context.MODE_PRIVATE);
    }

    static void verifyArchivedGame(Context context, Uri image) throws IOException {
        String actual;
        try (InputStream stream = context.getContentResolver().openInputStream(image)) {
            actual = CarthorLibrary.streamHash(stream);
        } catch (IOException error) {
            throw new IOException("The last game backup is unavailable. Reconnect the GBFlash to back up the cartridge again.", error);
        }
        String suffix = "/" + image;
        for (java.util.Map.Entry<String, ?> entry : context.getSharedPreferences(VERIFIED_IMAGES, Context.MODE_PRIVATE)
                .getAll().entrySet()) {
            if (entry.getKey().endsWith(suffix) && actual.equals(entry.getValue())) return;
        }
        throw new IOException("The last game backup failed verification. Move it out of Games and back up the cartridge again.");
    }

    Result run(GbFlashProtocol reader, String action, GbFlashProtocol.Bus bus, Uri source, String expected)
            throws Exception {
        bus = reader.configureForCartridge(bus, true);
        GbFlashCartridge.Catalog catalog = bus == GbFlashProtocol.Bus.GBA ? gbaCatalog(context) : id -> null;
        byte[] header = reader.header();
        GbFlashCartridge cart = GbFlashCartridge.identify(bus, header, catalog);
        Uri games = storage.gameBoyFolder(cart.family, true);
        Uri saves = storage.gameBoyFolder(cart.family, false);
        String stem = cart.stem();
        if ("confirm".equals(action) || "restore".equals(action)) {
            cart.checkWriteSupport();
            String name = storage.displayName(source);
            if (!name.equals(stem + ".sav") && !name.equals(stem + ".srm")
                && !(name.startsWith(stem + " ") && name.endsWith(".sav")))
                throw new IOException("Choose a save named for the inserted cartridge: " + stem + ".");
            boolean retroArchSave = name.endsWith(".srm");
            byte[] replacement = cart.restoreImage(readFile(source, cart.restoreFileLimit(retroArchSave)), retroArchSave);
            String identity = cart.identity + "/" + java.util.Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(replacement));
            if ("confirm".equals(action)) {
                return new Result(null, null, cart.title, identity, name + "\n\nCARTHOR backs up the current save before writing and verifies the result.");
            }
            if (!identity.equals(expected)) throw new IOException("The cartridge or selected file changed during confirmation.");
            byte[] before = verifiedSave(reader, cart);
            boolean written = cart.restoreSave(reader, before, replacement, bytes -> snapshot(saves, stem, bytes));
            String message = written ? "Save written and verified. Previous save backed up in " + cart.family + "/Saves."
                : "The cartridge already contains that save.";
            return new Result(null, null, cart.title, identity, message);
        }

        boolean gameRequested = !"save".equals(action);
        GameBackup game = gameRequested ? backupGame(reader, cart, header, games) : null;
        if (gameRequested && game == null) return null;
        String workingStem = gameRequested ? game.stem : stem;
        Uri currentSave = storage.gameBoyFile(games, workingStem + ".sav");
        String gameStatus = !gameRequested ? "" : (game.verified ? "\nVerified game in "
            : "\nUnverified game dump in ") + cart.family + "/Games.";
        boolean takeSave = !("play".equals(action) && currentSave != null)
            && (cart.saveBytes > 0 || !gameRequested);
        if (takeSave) {
            try {
                if (game != null && !game.verified) {
                    reader.configure(cart.bus);
                    reader.requireSameHeader(header);
                }
                byte[] bytes = verifiedSave(reader, cart);
                if (game != null && !game.verified) reader.requireSameHeader(header);
                String name = snapshot(saves, stem, bytes);
                if (gameRequested && currentSave == null) currentSave = publish(games, workingStem + ".sav", bytes);
                return new Result(game == null ? null : game.file, currentSave, cart.title, cart.identity,
                    cart.title + gameStatus + "\nVerified save in " + cart.family + "/Saves/" + name);
            } catch (IOException | SecurityException failure) {
                if (game == null || game.verified) throw failure;
                return new Result(game.file, currentSave, cart.title, cart.identity,
                    cart.title + gameStatus + "\nCould not copy the cartridge save. " + failure.getMessage());
            }
        }
        String saveStatus = cart.bus == GbFlashProtocol.Bus.GBA && cart.gba == null
            ? "\nThis cart's save hardware is unknown. RetroArch can create its own save."
            : "game".equals(action) ? "\nNo save memory was identified." : "";
        return new Result(game == null ? null : game.file, currentSave, cart.title, cart.identity,
            cart.title + gameStatus + saveStatus);
    }

    private GameBackup backupGame(GbFlashProtocol reader, GbFlashCartridge cart, byte[] header, Uri directory)
            throws Exception {
        boolean uncataloguedGba = cart.bus == GbFlashProtocol.Bus.GBA && cart.gba == null;
        if (!uncataloguedGba) {
            Uri existing = storage.gameBoyFile(directory, cart.stem() + cart.extension());
            if (existing != null) {
                verifyExistingGame(reader, cart, existing);
                return new GameBackup(existing, cart.stem(), true);
            }
        }
        String acceptedKey = "acceptedDump/" + directory + "/" + cart.identity;
        String acceptedStem = verifiedImages.getString(acceptedKey, null);
        if (acceptedStem != null) {
            Uri accepted = storage.gameBoyFile(directory, acceptedStem + cart.extension());
            if (accepted != null) {
                verifyArchivedGame(context, accepted);
                return new GameBackup(accepted, acceptedStem, false);
            }
        }
        if (uncataloguedGba) {
            reader.powerDown();
            int size = decision.chooseGbaSize(cart.title);
            if (size == 0) return null;
            cart = cart.withUncataloguedGbaSize(size);
            reader.configure(cart.bus);
            reader.requireSameHeader(header);
        }
        File staged = File.createTempFile("gbflash-game-", ".part", context.getCacheDir());
        try {
            MessageDigest first = MessageDigest.getInstance("SHA-256");
            boolean checksumMatches;
            try (OutputStream out = new FileOutputStream(staged)) {
                checksumMatches = cart.readGame(reader, new DigestOutputStream(
                    progressStream(out, "Backing up " + cart.title, cart.romBytes), first));
            }
            if (staged.length() != cart.romBytes) throw new IOException("The GBFlash game read was incomplete.");
            String digest = CarthorLibrary.hex(first.digest());
            boolean compareReads = cart.bus == GbFlashProtocol.Bus.GB || uncataloguedGba;
            boolean readsMatch = !compareReads || digest.equals(hashInsertedGame(reader, cart));
            if (cart.gba != null && cart.gba.bankedGba) reader.configure(cart.bus);
            reader.requireSameHeader(header);
            if (!checksumMatches || !readsMatch) {
                reader.powerDown();
                String warning = checksumMatches ? cart.family + " game reads differ" : "GBA game catalog mismatch";
                String detail = checksumMatches ? "Two complete reads returned different bytes. Continuing keeps the first read."
                    : "The completed dump differs from CARTHOR’s GBA catalog. This could be a cartridge variant or a read error.";
                if (!decision.keep(cart.title, warning, detail)) return null;
            }
            boolean verified = !uncataloguedGba && checksumMatches && readsMatch;
            String stem = cart.stem();
            if (!verified) stem += " [Unverified " + digest.substring(0, 12) + "]";
            Uri published = storage.publishVerifiedGameBoyImage(directory, staged, stem + cart.extension(), digest);
            SharedPreferences.Editor receipt = verifiedImages.edit().putString(imageKey(cart, published), digest);
            if (!verified) receipt.putString(acceptedKey, stem);
            receipt.apply();
            return new GameBackup(published, stem, verified);
        } finally { Files.deleteIfExists(staged.toPath()); }
    }

    private void verifyExistingGame(GbFlashProtocol reader, GbFlashCartridge cart, Uri existing) throws Exception {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        CRC32 crc = new CRC32();
        long size = 0;
        try (InputStream in = open(existing)) {
            byte[] chunk = new byte[32768];
            for (int count; (count = in.read(chunk)) != -1;) {
                size += count;
                if (size > cart.romBytes) break;
                sha256.update(chunk, 0, count);
                if (cart.gba != null) crc.update(chunk, 0, count);
            }
        }
        if (size != cart.romBytes)
            throw new IOException("The existing game backup has the wrong size. Move it out of Games and retry.");
        String digest = CarthorLibrary.hex(sha256.digest());
        String key = imageKey(cart, existing);
        String known = verifiedImages.getString(key, null);
        boolean verified = known != null ? digest.equals(known) : cart.gba != null
            ? crc.getValue() == cart.gba.crc : digest.equals(hashInsertedGame(reader, cart));
        if (!verified)
            throw new IOException("The existing game backup failed verification. Move it out of Games and retry.");
        if (!digest.equals(known)) verifiedImages.edit().putString(key, digest).apply();
    }

    private static String imageKey(GbFlashCartridge cart, Uri image) {
        return cart.identity + "/" + image;
    }

    private String hashInsertedGame(GbFlashProtocol reader, GbFlashCartridge cart) throws Exception {
        MessageDigest check = MessageDigest.getInstance("SHA-256");
        OutputStream discard = new OutputStream() {
            @Override public void write(int ignored) {}
            @Override public void write(byte[] bytes, int offset, int length) {}
        };
        GbFlashCartridge second = GbFlashCartridge.identify(cart.bus, reader.header(), id -> null);
        if (!cart.identity.equals(second.identity))
            throw new IOException("The cartridge changed during verification.");
        cart.readGame(reader, new DigestOutputStream(progressStream(discard, "Verifying " + cart.title, cart.romBytes), check));
        return CarthorLibrary.hex(check.digest());
    }

    private OutputStream progressStream(OutputStream target, String message, int size) {
        return new FilterOutputStream(target) {
            private int done, last;
            @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                out.write(bytes, offset, count);
                done += count;
                if (done == size || done - last >= 65536) {
                    progress.update(message, done, size);
                    last = done;
                }
            }
        };
    }

    private byte[] verifiedSave(GbFlashProtocol reader, GbFlashCartridge cart) throws IOException {
        progress.update("Reading the cartridge save", 0, cart.saveBytes);
        byte[] first = cart.readSave(reader);
        if (!Arrays.equals(first, cart.readSave(reader))) throw new IOException("The two cartridge save reads differ.");
        progress.update("Verified cartridge save", first.length, first.length);
        return first;
    }

    private String snapshot(Uri directory, String stem, byte[] bytes) throws IOException {
        File source = File.createTempFile("gbflash-save-", ".sav", context.getCacheDir());
        try {
            Files.write(source.toPath(), bytes);
            return storage.snapshot(directory, source, stem);
        } finally { Files.deleteIfExists(source.toPath()); }
    }

    private Uri publish(Uri directory, String filename, byte[] bytes) throws IOException {
        File source = File.createTempFile("gbflash-save-", ".sav", context.getCacheDir());
        try {
            Files.write(source.toPath(), bytes);
            return storage.publish(directory, source, filename, false);
        } finally { Files.deleteIfExists(source.toPath()); }
    }

    private InputStream open(Uri file) throws IOException {
        InputStream stream = context.getContentResolver().openInputStream(file);
        if (stream == null) throw new IOException("Android could not open the selected file.");
        return stream;
    }

    private byte[] readFile(Uri file, int size) throws IOException {
        if (size <= 0) throw new IOException("This cartridge has no verified save size.");
        try (InputStream in = open(file)) {
            ByteArrayOutputStream data = new ByteArrayOutputStream(size);
            byte[] chunk = new byte[8192];
            for (int count; (count = in.read(chunk)) != -1;) {
                if (data.size() + count > size) throw new IOException("The selected file exceeds the cartridge save size.");
                data.write(chunk, 0, count);
            }
            return data.toByteArray();
        }
    }

    static synchronized GbFlashCartridge.Catalog gbaCatalog(Context context) throws IOException {
        if (gbaProfiles == null) {
            try (InputStream in = context.getAssets().open("gbflash-gba-catalog.json");
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                for (int count; (count = in.read(chunk)) != -1;) bytes.write(chunk, 0, count);
                gbaProfiles = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            } catch (JSONException error) {
                throw new IOException("The GBA catalog could not be read.", error);
            }
        }
        JSONObject catalog = gbaProfiles;
        return hash -> {
            JSONObject item = catalog.optJSONObject(hash);
            if (item == null) return null;
            return new GbFlashCartridge.Profile(item.optString("gn"), item.optInt("rs"), item.optInt("st", -1),
                item.optInt("ss"), item.optLong("rc", -1), item.optBoolean("3d"));
        };
    }
}
