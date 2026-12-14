package com.kouzex.thorsms4;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import android.view.WindowManager;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Hardware test only. Takes the SHA-256 of two verified backups from the same cartridge. */
public final class Card1RestoreProbe extends Instrumentation {
    private static final byte[] EXPECTED_ID = {(byte) 0xc2, (byte) 0xfa, 0, (byte) 0x90};
    private static final byte[] ID_COMMAND = {(byte) 0x90, 0, 0, 0, 0, 0, 0, 0};
    private static final byte[] SECOND_ID_COMMAND = {(byte) 0xa0, 0, 0, 0, 0, 0, 0, 0};
    private static final byte[] EXPECTED_SPI = {(byte) 0xc2, 0x22, 0x13, 0x03};
    private static final int READ_SIZE = 16384;
    private Bundle args;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments;
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        Activity activity = null;
        try {
            if ("true".equals(args.getString("importBoot9FromLibrary"))) {
                importBoot9FromLibrary();
                result.putString("stream", "\nPASS: CARTHOR verified and stored the full boot ROM in private app storage.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if ("true".equals(args.getString("readEarlyIds"))) {
                verifyEarlyIds();
                result.putString("stream", "\nPASS: The Pilotwings profile and its second plaintext ID were stable. Read only.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if ("true".equals(args.getString("verifyPilotwingsAuthentication"))) {
                boolean archived = "true".equals(args.getString("useArchivedPilotwings"));
                boolean edited = "true".equals(args.getString("verifyPilotwingsEditedArchive"));
                boolean write = "true".equals(args.getString("writePilotwingsRoundTrip"));
                if (write && (archived || !edited)) throw new IOException("Write qualification requires live data and an edited archive.");
                verifyPilotwingsAuthentication(result, archived, edited, write);
                result.putString("stream", write
                    ? "\nPASS: The authenticated edited save and the restored original both passed full cartridge read-back.\n"
                    : edited
                    ? "\nPASS: CARTHOR authenticated and rebuilt the Pilotwings archive with changed files. No cartridge write.\n"
                    : "\nPASS: The " + (archived ? "archived" : "live")
                        + " Pilotwings save authenticated and round-tripped unchanged. No cartridge write.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if ("true".equals(args.getString("stagePilotwingsEditedFolder"))) {
                stagePilotwingsEditedFolder();
                result.putString("stream", "\nPASS: The earlier Pilotwings save was staged as an edited-file test folder.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            String candidate = args.getString("candidateSizeKiB");
            if (candidate != null) {
                result.putString("stream", runCandidate(Math.multiplyExact(Integer.parseInt(candidate), 1024)));
                finish(Activity.RESULT_OK, result);
                return;
            }
            byte[] original = archivedSave("originalSha256");
            byte[] alternate = archivedSave("alternateSha256");
            Intent open = new Intent().setClassName(getTargetContext(), Main.class.getName())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int display = Integer.parseInt(args.getString("display", "0"));
            activity = startActivitySync(open, ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle());
            Activity launched = activity;
            runOnMainSync(() -> launched.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            ReaderUsb usb = new ReaderUsb(activity);
            boolean full = Boolean.parseBoolean(args.getString("full", "false"));
            int outcome;
            synchronized (ReaderUsb.SESSION_LOCK) {
                Card1SectorRoundTrip.Cartridge cartridge = new Card1SectorRoundTrip.Cartridge() {
                    @Override public byte[] readVerified() throws IOException {
                        CtrSaveBackup.Result save = CtrSaveBackup.run(usb, ignored -> {});
                        if (!Arrays.equals(EXPECTED_ID, save.chipId))
                            throw new IOException("The Mario Kart 7 cartridge changed.");
                        return save.data;
                    }

                    @Override public void writeSector(int address, byte[] expected, byte[] replacement)
                            throws IOException {
                        writeVerifiedSector(usb, address, expected, replacement);
                    }
                };
                outcome = full ? Card1SectorRoundTrip.runFull(cartridge, original, alternate)
                    : Card1SectorRoundTrip.run(cartridge, original, alternate);
            }
            result.putString("stream", full
                ? String.format("\nPASS: Alternate and original saves both passed full read-back (%d changed sectors).\n", outcome)
                : String.format("\nPASS: Changed sector 0x%06x, verified the full save, restored and verified again.\n", outcome));
        } catch (Exception error) {
            result.putString("error", error.toString());
        } finally {
            if (activity != null) {
                Activity launched = activity;
                runOnMainSync(launched::finish);
            }
        }
        finish(result.containsKey("error") ? Activity.RESULT_CANCELED : Activity.RESULT_OK, result);
    }

    private void verifyEarlyIds() throws IOException {
        CtrSaveBackup.readEarlyIds(new ReaderUsb(getTargetContext()));
    }

    private void importBoot9FromLibrary() throws IOException {
        android.content.Context context = getTargetContext();
        android.net.Uri source = libraryFile("Carthor boot9 import.bin");
        try (java.io.InputStream in = context.getContentResolver().openInputStream(source)) {
            if (in == null) throw new IOException("Cannot open the staged boot ROM.");
            CtrBootRom.importFrom(context, in);
        }
        if (CtrBootRom.file(context).length() != 65536)
            throw new IOException("The private boot ROM could not be reopened after import.");
    }

    private android.net.Uri libraryFile(String name) throws IOException {
        String stored = getTargetContext().getSharedPreferences("Main", 0).getString("library", null);
        if (stored == null) throw new IOException("Set up the CARTHOR library first.");
        android.net.Uri tree = android.net.Uri.parse(stored);
        String root = android.provider.DocumentsContract.getTreeDocumentId(tree);
        return android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, root + "/" + name);
    }

    private void stagePilotwingsEditedFolder() throws IOException {
        android.content.Context context = getTargetContext();
        String tree = context.getSharedPreferences("Main", 0).getString("library", null);
        if (tree == null) throw new IOException("Set up the CARTHOR library first.");
        CarthorLibrary library = new CarthorLibrary(context, android.net.Uri.parse(tree));
        java.nio.file.Path scratch = java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(), "pilotwings-ui-");
        try (java.io.InputStream source = context.getContentResolver().openInputStream(
                libraryFile("3DS/Saves/Carthor Pilotwings alternate test.sav"))) {
            if (source == null) throw new IOException("Cannot open the alternate test archive.");
            java.nio.file.Path edits = scratch.resolve("files");
            LegacyCtrSave.prepare(source, edits);
            library.publishAzaharSave(edits.toFile(), "Carthor Pilotwings write check");
        } finally {
            LegacyCtrSave.deleteStaging(scratch);
        }
    }

    private void verifyPilotwingsAuthentication(Bundle report, boolean archived, boolean edited, boolean write) throws Exception {
        android.content.Context context = getTargetContext();
        ReaderUsb usb = new ReaderUsb(context);
        CtrSaveBackup.Result live;
        if (archived) {
            byte[] data = new byte[CtrSaveBackup.PILOTWINGS_SAVE_SIZE];
            try (java.io.InputStream source = context.getContentResolver().openInputStream(
                    libraryFile("3DS/Saves/Carthor Pilotwings auth test.sav"))) {
                if (source == null) throw new IOException("Cannot open the archived Pilotwings test save.");
                new java.io.DataInputStream(source).readFully(data);
                if (source.read() != -1) throw new IOException("Unexpected Pilotwings archive length.");
            }
            byte[] id = CtrSaveBackup.restoreCardId(data.length);
            live = new CtrSaveBackup.Result(data, id, Arrays.copyOf(id, 8));
        } else {
            live = CtrSaveBackup.readEarlySave(usb, ignored -> {});
        }
        report.putString("card_id", CarthorLibrary.hex(live.earlyIds));
        try {
            report.putString("live_save_sha256", CarthorLibrary.hex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(live.data)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new AssertionError(e); }
        java.nio.file.Path staging = java.nio.file.Files.createTempDirectory(context.getCacheDir().toPath(), "pilotwings-auth-");
        try (android.os.ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(
                libraryFile("3DS/Games/Pilotwings Resort (AWAP).3ds"), "r")) {
            if (descriptor == null) throw new IOException("Cannot open the reference game image.");
            java.nio.file.Path edits = staging.resolve("save");
            if (edited) {
                try (java.io.InputStream alternate = context.getContentResolver().openInputStream(
                        libraryFile("3DS/Saves/Carthor Pilotwings alternate test.sav"))) {
                    if (alternate == null) throw new IOException("Cannot open the alternate Pilotwings archive.");
                    LegacyCtrSave.prepare(alternate, edits);
                }
            } else {
                LegacyCtrSave.prepare(new java.io.ByteArrayInputStream(live.data), edits);
            }
            byte[] rebuilt = LegacyCtrSave.rebuildForCart(live.data, live.earlyIds, CtrBootRom.file(context).toPath(),
                "/proc/self/fd/" + descriptor.getFd(), edits, staging.resolve("rebuilt.sav"));
            boolean changed = !Arrays.equals(rebuilt, live.data);
            if (changed != edited)
                throw new IOException(edited ? "The alternate save did not change the archive."
                    : "The rebuilt save changed without edits.");
            if (edited) {
                byte[] reopened = LegacyCtrSave.rebuildForCart(rebuilt, live.earlyIds, CtrBootRom.file(context).toPath(),
                    "/proc/self/fd/" + descriptor.getFd(), edits, staging.resolve("unexpected.sav"));
                if (!Arrays.equals(rebuilt, reopened))
                    throw new IOException("The rebuilt Pilotwings archive did not reopen with the expected files.");
            }
            if (write) writePilotwingsRoundTrip(usb, live, rebuilt, report);
        } finally {
            LegacyCtrSave.deleteStaging(staging);
        }
    }

    private void writePilotwingsRoundTrip(ReaderUsb usb, CtrSaveBackup.Result original, byte[] changed,
            Bundle report) throws Exception {
        java.io.File recovery = archivePilotwings(original);
        report.putString("recovery_archive", recovery.getName());
        android.util.Log.i("CarthorPilotwings", "Verified recovery backup. Starting authenticated test write.");
        synchronized (ReaderUsb.SESSION_LOCK) {
            CtrSaveBackup.SaveBinding originalBinding = new CtrSaveBackup.SaveBinding(original.data, original.earlyIds);
            if (!CtrSaveBackup.restore(usb, changed, originalBinding, this::archivePilotwings, ignored -> {}))
                throw new IOException("The edited test archive did not change the cartridge.");
            report.putBoolean("edited_write_verified", true);
            android.util.Log.i("CarthorPilotwings", "Full edited save read-back passed. Restoring the original.");
            CtrSaveBackup.SaveBinding changedBinding = new CtrSaveBackup.SaveBinding(changed, original.earlyIds);
            if (!CtrSaveBackup.restore(usb, original.data, changedBinding, this::archivePilotwings, ignored -> {}))
                throw new IOException("The original restoration did not run.");
            CtrSaveBackup.Result finalRead = CtrSaveBackup.readEarlySave(usb, ignored -> {});
            if (!Arrays.equals(finalRead.earlyIds, original.earlyIds) || !Arrays.equals(finalRead.data, original.data))
                throw new IOException("The independent read of the restored save did not match the original.");
            report.putBoolean("original_restored_and_verified", true);
            android.util.Log.i("CarthorPilotwings", "Original save restored. Independent full read matched the backup.");
        }
    }

    private java.io.File archivePilotwings(CtrSaveBackup.Result saved) throws Exception {
        java.io.File files = getTargetContext().getFilesDir();
        String id = CarthorLibrary.hex(saved.chipId).toUpperCase(java.util.Locale.ROOT);
        String hash = CarthorLibrary.hex(java.security.MessageDigest.getInstance("SHA-256").digest(saved.data));
        java.io.File backup = SessionSave.keepCard1Backup(files, id, hash, saved.data);
        if (!Arrays.equals(saved.data, SessionSave.readBackup(files, backup.getName())))
            throw new IOException("The Pilotwings recovery backup could not be verified.");
        return backup;
    }

    private byte[] archivedSave(String argument) throws Exception {
        return archivedSave("C2FA0090", argument);
    }

    private byte[] archivedSave(String chipId, String argument) throws Exception {
        String hash = args.getString(argument, "");
        if (!hash.matches("[0-9a-f]{64}")) throw new IOException("Missing verified backup SHA-256 for " + argument + ".");
        return SessionSave.readBackup(getTargetContext().getFilesDir(), "CARD1-" + chipId + "-" + hash + ".sav");
    }

    private String runCandidate(int size) throws Exception {
        byte[] expectedId = CtrSaveBackup.candidateCardId(size);
        String chipId = CarthorLibrary.hex(expectedId).toUpperCase(java.util.Locale.ROOT);
        boolean write = Boolean.parseBoolean(args.getString("writeCandidate", "false"));
        boolean capture = Boolean.parseBoolean(args.getString("captureCandidate", "false"));
        boolean retainHistorical = Boolean.parseBoolean(args.getString("retainHistorical", "false"));
        if (write && capture) throw new IOException("Capture the alternate save separately before the write test.");
        String libraryFile = args.getString("originalLibraryFile");
        if (write && libraryFile != null)
            throw new IOException("Use two verified private archives for the write test.");
        if (retainHistorical && (!capture || libraryFile == null || !libraryFile.contains("(" + chipId + ")")))
            throw new IOException("Historical retention requires a read-only capture and the profile-named library archive.");
        byte[] original = libraryFile == null ? archivedSave(chipId, "originalSha256") : readLibraryReference(libraryFile, size);
        if (original.length != size) throw new IOException("The original archive has the wrong size.");
        byte[] alternate = write ? archivedSave(chipId, "alternateSha256") : null;
        if (write && (alternate.length != size || Arrays.equals(original, alternate)))
            throw new IOException("The write test requires a distinct verified backup of the same size.");
        ReaderUsb usb = new ReaderUsb(getTargetContext());
        if (!write && Boolean.parseBoolean(args.getString("requestUsb", "false"))) requestUsbAccess(usb);
        synchronized (ReaderUsb.SESSION_LOCK) {
            CtrSaveBackup.Result live = CtrSaveBackup.run(usb, ignored -> {});
            if (capture) {
                if (!Arrays.equals(expectedId, live.chipId) || live.data.length != size)
                    throw new IOException("The inserted cartridge does not match the candidate profile.");
                String digest = CarthorLibrary.hex(java.security.MessageDigest.getInstance("SHA-256").digest(live.data));
                SessionSave.keepCard1Backup(getTargetContext().getFilesDir(), chipId, digest, live.data);
                if (retainHistorical)
                    SessionSave.keepCard1Backup(getTargetContext().getFilesDir(), chipId, args.getString("originalSha256"), original);
                boolean distinct = !Arrays.equals(original, live.data);
                return "\nPASS: Captured a verified candidate save. Read-only check.\nSHA-256: " + digest +
                    "\nDistinct from the original: " + distinct + "\n";
            }
            requireCandidateImage(live, expectedId, original);
            if (!write) {
                SessionSave.keepCard1Backup(getTargetContext().getFilesDir(), chipId, args.getString("originalSha256"), original);
                return "\nPASS: The live candidate save matched its verified archive. Read-only check.\n";
            }
            if (!CtrSaveBackup.restoreCandidate(usb, alternate,
                    before -> requireCandidateImage(before, expectedId, original), ignored -> {}))
                throw new IOException("The cartridge did not change to the alternate save.");
            try {
                if (!CtrSaveBackup.restoreCandidate(usb, original,
                        before -> requireCandidateImage(before, expectedId, alternate), ignored -> {}))
                    throw new IOException("The return to the original save did not run.");
            } catch (Exception failure) {
                throw new IOException("The alternate save verified, but return to the original could not be confirmed. " +
                    "Both verified archives were kept.", failure);
            }
        }
        return "\nPASS: The alternate and original candidate saves each matched the full cartridge read-back.\n";
    }

    private void requestUsbAccess(ReaderUsb usb) throws IOException {
        android.hardware.usb.UsbDevice device = usb.attachedReader();
        if (device == null || usb.hasPermission(device)) return;
        usb.requestPermission(device, getTargetContext().getPackageName() + ".USB." + java.util.UUID.randomUUID());
        android.app.UiAutomation automation = getUiAutomation();
        android.accessibilityservice.AccessibilityServiceInfo config = automation.getServiceInfo();
        config.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS |
            android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(config);
        long deadline = SystemClock.uptimeMillis() + 15000;
        while (SystemClock.uptimeMillis() < deadline) {
            if (usb.hasPermission(device)) return;
            android.util.SparseArray<java.util.List<android.view.accessibility.AccessibilityWindowInfo>> windows = automation.getWindowsOnAllDisplays();
            for (int index = 0; index < windows.size(); index++) {
                for (android.view.accessibility.AccessibilityWindowInfo window : windows.valueAt(index)) {
                    android.view.accessibility.AccessibilityNodeInfo root = window.getRoot();
                    if (root == null || !"com.android.systemui".contentEquals(root.getPackageName()) ||
                            root.findAccessibilityNodeInfosByText("CARTHOR DS").isEmpty()) continue;
                    for (android.view.accessibility.AccessibilityNodeInfo option : root.findAccessibilityNodeInfosByViewId("android:id/button1")) {
                        CharSequence label = option.getText();
                        if (label != null && ("OK".contentEquals(label) || "Allow".contentEquals(label)))
                            option.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                    }
                }
            }
            SystemClock.sleep(200);
        }
        throw new IOException("Android has not granted CARTHOR USB access. Approve the USB prompt on the Thor.");
    }

    private byte[] readLibraryReference(String name, int size) throws Exception {
        String hash = args.getString("originalSha256", "");
        if (!hash.matches("[0-9a-f]{64}")) throw new IOException("Missing verified backup SHA-256 for originalSha256.");
        android.content.Context context = getTargetContext();
        String tree = context.getSharedPreferences("Main", android.content.Context.MODE_PRIVATE).getString("library", null);
        if (tree == null) throw new IOException("Set up the CARTHOR library first.");
        CarthorLibrary library = new CarthorLibrary(context, android.net.Uri.parse(tree));
        android.net.Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(library.ctrSaves,
            android.provider.DocumentsContract.getDocumentId(library.ctrSaves));
        android.net.Uri file = null;
        try (android.database.Cursor cursor = library.resolver.query(children, new String[]{"document_id", "_display_name"}, null, null, null)) {
            while (cursor != null && cursor.moveToNext()) {
                if (!name.equals(cursor.getString(1))) continue;
                if (file != null) throw new IOException("Multiple 3DS archives have this filename.");
                file = android.provider.DocumentsContract.buildDocumentUriUsingTree(library.ctrSaves, cursor.getString(0));
            }
        }
        if (file == null) throw new IOException("The selected 3DS library reference is unavailable.");
        byte[] data = new byte[size];
        try (java.io.InputStream in = library.resolver.openInputStream(file)) {
            if (in == null) throw new IOException("Cannot open the 3DS library reference.");
            java.io.DataInputStream input = new java.io.DataInputStream(in);
            input.readFully(data);
            if (input.read() != -1) throw new IOException("The 3DS library reference has the wrong size.");
        }
        String actual = CarthorLibrary.hex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        if (!hash.equalsIgnoreCase(actual)) throw new IOException("The 3DS library reference checksum does not match.");
        return data;
    }

    private static void requireCandidateImage(CtrSaveBackup.Result live, byte[] expectedId, byte[] expected)
            throws IOException {
        if (!Arrays.equals(expectedId, live.chipId) || !Arrays.equals(expected, live.data))
            throw new IOException("The inserted cartridge or its save does not match the verified archive.");
    }

    private static void writeVerifiedSector(ReaderUsb usb, int address, byte[] expected, byte[] replacement)
            throws IOException {
        String opened = usb.open(true);
        if (!"ready".equals(opened)) throw new IOException(opened);
        try {
            usb.clear(0x81);
            usb.clear(2);
            if (!"".equals(usb.control(0xa3, 0)) || Base64.decode(usb.control(0xa2, 8), 0).length != 8)
                throw new IOException("Could not initialize the SMS4.");
            usb.romTransfer(new byte[8], 0, true);
            SystemClock.sleep(150);
            if (!Arrays.equals(EXPECTED_ID, usb.romTransfer(ID_COMMAND, 4, false)) ||
                    !Arrays.equals(EXPECTED_ID, usb.romTransfer(ID_COMMAND, 4, false)))
                throw new IOException("Expected the Mario Kart 7 Card1 cartridge.");

            byte[] probe = new byte[32];
            probe[0] = 0x60;
            probe[1] = (byte) 0xa0;
            if (!Arrays.equals(EXPECTED_SPI, Arrays.copyOfRange(usb.exchange(probe, 9), 5, 9)))
                throw new IOException("The live save chip does not match the 512 KiB Macronix profile.");
            byte[] readParams = {7, 3, -1, 0, -1, -1, 0, 6, 3, 5, 6, 1, 2, (byte) 0xd8};
            int pageAddress = address - address % READ_SIZE;
            byte[] read = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 0x60).put((byte) 0xa2).putInt(pageAddress).putInt(READ_SIZE).put(readParams).array();
            byte[] page = usb.exchange(read, READ_SIZE);
            int offset = address - pageAddress;
            if (!Arrays.equals(expected, Arrays.copyOfRange(page, offset, offset + expected.length)))
                throw new IOException("The target sector changed before the write.");
            try {
                usb.writeSavePacket(Card1SectorRoundTrip.candidateWritePacket(address), replacement);
            } finally {
                SystemClock.sleep(2000);
            }
        } finally {
            usb.close();
        }
    }
}
