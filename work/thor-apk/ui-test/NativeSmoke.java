package com.kouzex.carthorsmoke;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;

/** Read-only first-run and recovery checks. Requires an attached test device. */
public final class NativeSmoke extends Instrumentation {
    private static final String APP = "com.kouzex.thorsms4";
    private final List<java.io.File> temporaryReferences = new java.util.ArrayList<>();
    private String expected;
    private String expectedGameBoy;
    private boolean verifyCard1;
    private boolean layoutOnly;
    private boolean auditArchives;
    private boolean verifyFirstGame;
    private boolean verifyDsSaveSelection;
    private boolean verifyDirectDsSaveActions;
    private boolean verifyDsPublication;
    private boolean verifyCtrSaveSelection;
    private String knownRom;
    private String launchIndexedGame;
    private String offlineGame;
    private boolean verifyOfflineDirect;
    private boolean verifyAzaharPrepare;
    private boolean playPhysicalDs;
    private String expectedPhysicalGame;
    private boolean verifyBootRomImport;
    private boolean verifyAzaharRebuild;
    private int display;
    private volatile Activity carthor;

    @Override public void callActivityOnResume(Activity activity) {
        super.callActivityOnResume(activity);
        if ((APP + ".Main").equals(activity.getClass().getName())) carthor = activity;
    }

    @Override public void onCreate(Bundle arguments) {
        expected = arguments.getString("expected", "disconnected");
        expectedGameBoy = arguments.getString("expectedGameBoy");
        verifyCard1 = Boolean.parseBoolean(arguments.getString("verifyCard1", "false"));
        layoutOnly = Boolean.parseBoolean(arguments.getString("layoutOnly", "false"));
        auditArchives = Boolean.parseBoolean(arguments.getString("auditArchives", "false"));
        verifyFirstGame = Boolean.parseBoolean(arguments.getString("verifyFirstGame", "false"));
        verifyDsSaveSelection = Boolean.parseBoolean(arguments.getString("verifyDsSaveSelection", "false"));
        verifyDirectDsSaveActions = Boolean.parseBoolean(arguments.getString("verifyDirectDsSaveActions", "false"));
        verifyDsPublication = Boolean.parseBoolean(arguments.getString("verifyDsPublication", "false"));
        verifyCtrSaveSelection = Boolean.parseBoolean(arguments.getString("verifyCtrSaveSelection", "false"));
        knownRom = arguments.getString("knownRom");
        launchIndexedGame = arguments.getString("launchIndexedGame");
        offlineGame = arguments.getString("offlineGame");
        verifyOfflineDirect = Boolean.parseBoolean(arguments.getString("verifyOfflineDirect", "false"));
        verifyAzaharPrepare = Boolean.parseBoolean(arguments.getString("verifyAzaharPrepare", "false"));
        expectedPhysicalGame = arguments.getString("expectedPhysicalGame");
        playPhysicalDs = Boolean.parseBoolean(arguments.getString("playPhysicalDs", "false"));
        verifyBootRomImport = Boolean.parseBoolean(arguments.getString("verifyBootRomImport", "false"));
        verifyAzaharRebuild = Boolean.parseBoolean(arguments.getString("verifyAzaharRebuild", "false"));
        display = Integer.parseInt(arguments.getString("display", "0"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        Activity activity = null;
        boolean passed = false;
        try {
            String expectedError;
            switch (expected) {
                case "disconnected": expectedError = "Connect the SMS4 to the Thor and try again."; break;
                case "empty": expectedError = "No cartridge responded. Reseat it and try again."; break;
                case "3ds": expectedError = "3DS cartridge detected. Use Back up 3DS save."; break;
                default: throw new IllegalArgumentException("Expected disconnected, empty or 3ds.");
            }
            if (display != 0 && Build.VERSION.SDK_INT < 30)
                throw new IllegalArgumentException("Secondary display testing requires Android 11 or later.");
            UiAutomation automation = getUiAutomation();
            android.accessibilityservice.AccessibilityServiceInfo service = automation.getServiceInfo();
            service.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            automation.setServiceInfo(service);
            Intent launch = new Intent().setClassName(APP, APP + ".Main")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            activity = startActivitySync(launch, ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle());
            await(automation, "CARTHOR", false);
            Activity launched = activity;
            runOnMainSync(() -> verifyActionOrder(launched));
            runOnMainSync(() -> {
                for (String label : new String[]{"Write DS save to cart", "Prepare melonDS save"}) {
                    android.view.View action = button(launched.getWindow().getDecorView(), label);
                    if (action == null || !action.isEnabled())
                        throw new AssertionError(label + " must be available before a manual backup.");
                }
            });
            if (offlineGame != null) {
                verifyOfflineGame(launched, automation);
                result.putString("stream", verifyOfflineDirect
                    ? "\nPASS: Cached Play DS cartridge opened the matching working save in melonDS with the SMS4 disconnected.\n"
                    : "\nPASS: Last game stayed visible across USB state changes and reached melonDS setup offline.\n");
                passed = true;
                return;
            }
            if (verifyAzaharPrepare) {
                verifyAzaharPreparation(launched, automation);
                result.putString("stream", "\nPASS: In-app Azahar preparation published the Pilotwings save and rejected the two unsupported archives.\n");
                passed = true;
                return;
            }
            if (playPhysicalDs) {
                String opened = verifyPhysicalDsPlay(launched);
                result.putString("stream", "\nPASS: Play DS cartridge reached melonDS, which opened the CARTHOR working save for "
                    + opened + ".\n");
                passed = true;
                return;
            }
            if (verifyBootRomImport) {
                verifyBootRomRejection(launched, automation);
                result.putString("stream", "\nPASS: Boot ROM import rejected an invalid full-size dump without changing private storage.\n");
                passed = true;
                return;
            }
            if (verifyAzaharRebuild) {
                verifyAzaharRebuildOnAndroid(launched);
                result.putString("stream", "\nPASS: Android/JNI rebuilt the Azahar fixture, skipped an unchanged save and rejected mismatched game and cartridge inputs.\n");
                passed = true;
                return;
            }
            if (launchIndexedGame != null) {
                verifyGameIntent(launched, launchIndexedGame);
                android.net.Uri game = libraryGameUri(launchIndexedGame);
                Class<?> provider = launched.getClassLoader().loadClass(APP + ".EmulatorLibrary");
                java.lang.reflect.Method saveAccess = provider.getDeclaredMethod("melonDsOpenedSave",
                    android.content.Context.class, android.net.Uri.class);
                saveAccess.setAccessible(true);
                if (!(boolean) saveAccess.invoke(null, launched, game))
                    throw new AssertionError("melonDS has not opened the working save for this game");
                java.lang.reflect.Method handoff = launched.getClass().getDeclaredMethod(
                    "launchCachedGame", android.net.Uri.class, boolean.class);
                handoff.setAccessible(true);
                handoff.invoke(launched, game, true);
                waitForIdleSync();
                result.putString("stream", "\nPASS: The indexed game reached the direct melonDS handoff with its working save.\n");
                passed = true;
                return;
            }
            if (verifyCtrSaveSelection) {
                verifyCtrSaveSelection(launched, automation);
                result.putString("stream", "\nPASS: Pilotwings, Mario Kart 7 JP and Ultra Moon archives reached their own confirmations. Unsupported and unknown backups were rejected.\n");
                passed = true;
                return;
            }
            if (verifyDsPublication) {
                String fileName = "ELE PLANKTON (ATIJ).nds";
                verifyNewDsLibraryCopy(launched, libraryGameUri(fileName), fileName,
                    "0b30b0fdb2240cabfc2ff9c3a6a11f0312f76227");
                result.putString("stream", "\nPASS: The physical ROM published with its catalog hash. An incorrect hash was rejected.\n");
                passed = true;
                return;
            }
            if (verifyDsSaveSelection) {
                verifyDsSaveSelection(launched, automation);
                result.putString("stream",
                    "\nPASS: Matching DS save recognized, same-size cross-game save rejected, unidentified save requires acknowledgment, " +
                    "and changed working save matched by game.\n" +
                    "PASS: Save conflict preserved both copies and rejected a stale confirmation.\n");
                passed = true;
                return;
            }
            if (verifyDirectDsSaveActions) {
                android.content.IntentFilter filter = new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
                filter.addCategory(Intent.CATEGORY_OPENABLE);
                filter.addDataType("*/*");
                ActivityMonitor picker = addMonitor(filter, new ActivityResult(Activity.RESULT_CANCELED, null), true);
                try {
                    reveal(launched, "Write DS save to cart");
                    click(automation, "Write DS save to cart");
                    awaitStatus(launched, "Choose the save you want to write to this cartridge.");
                    if (!checkMonitorHit(picker, 1))
                        throw new AssertionError("The save picker did not open after cartridge identification.");
                } finally {
                    removeMonitor(picker);
                }
                reveal(launched, "Prepare melonDS save");
                click(automation, "Prepare melonDS save");
                awaitStatus(launched, " matches the cartridge.");
                result.putString("stream", "\nPASS: The save picker and melonDS save preparation worked without tapping Back up DS save.\n");
                passed = true;
                return;
            }
            if (verifyFirstGame) {
                java.lang.reflect.Method launchGame = launched.getClass().getDeclaredMethod(
                    "launchCachedGame", android.net.Uri.class, boolean.class);
                launchGame.setAccessible(true);
                launchGame.invoke(launched, android.net.Uri.EMPTY, true);
                await(automation, "Game and save ready", false);
                await(automation, "Open melonDS", true);
                click(automation, "Later");
                await(automation, "Play DS cartridge", true);
                String message = "\nPASS: New game and save guidance opens and can be dismissed.\n";
                if (knownRom != null) {
                    verifyMelonDsSaveAccess(launched, launchGame, automation);
                    message += "PASS: Canceling the first handoff keeps the library guidance available on retry.\n";
                    verifyGameIntent(launched, knownRom);
                    message += "PASS: Library ROM has an indexed path and URI grant. URI fallback retained.\n";
                    verifyLibraryGrantRecovery(launched, automation);
                    message += "PASS: Missing library grant reopens folder selection and cancellation preserves the library.\n";
                    verifyArtAcademyHandoff(launched, automation);
                    message += "PASS: Art Academy offers a DeSmuME export and the Android destination picker.\n";
                }
                result.putString("stream", message);
                passed = true;
                return;
            }
            if (layoutOnly) {
                verifySectionShortcuts(launched, automation);
                result.putString("stream", "\nPASS: Platform and setup shortcuts reach the correct action groups.\n");
                passed = true;
                return;
            }
            if (auditArchives) {
                verifyGbArchives(launched);
                result.putString("stream", "\nPASS: Verified backup, changed backup, missing backup, and unverified backup.\n"
                    + "PASS: RetroArch save copy, existing save preservation, and empty save rejection.\n");
                passed = true;
                return;
            }
            if (verifyCard1) {
                if (!"3ds".equals(expected)) throw new IllegalArgumentException("Card1 backup requires a 3DS cartridge.");
                verifyCard1Backup(launched, automation);
                result.putString("stream", "\nPASS: Physical Card1 backup published and export state survived recreation.\n");
                passed = true;
                return;
            }
            if ("disconnected".equals(expected)) {
                await(automation, "SMS4 disconnected", false);
                if (expectedGameBoy == null) {
                    await(automation, "GBFlash disconnected", false);
                    await(automation, "Connect a reader to use a cartridge. Games in your library can still be opened.", false);
                } else {
                    await(automation, "GBFlash connected", false);
                    await(automation, expectedGameBoy, false);
                    verifyGbLibraryPrompt(launched, automation);
                }
                verifyDisconnectedAction(launched, automation, "Back up 3DS save", "3DS save backup stopped", expectedError);
                verifyDisconnectedAction(launched, automation, "Write 3DS save to cart", "3DS save restore stopped", expectedError);
                verifyDisconnectedAction(launched, automation, "Write Azahar save to cart", "Could not prepare cartridge save", expectedError);
                verifyDisconnectedAction(launched, automation, "Prepare melonDS save", "Could not prepare save", expectedError);
                verifyDisconnectedAction(launched, automation, "Back up DS game + save",
                    "DS game and save backup stopped", expectedError);
                verifyDisconnectedAction(launched, automation, "Back up DS save", "DS save read stopped", expectedError);
                verifyDisconnectedAction(launched, automation, "Write DS save to cart", "DS save selection stopped", expectedError);
                result.putString("stream", "\nPASS: Disconnected startup and cartridge actions explain how to connect the SMS4.\n");
            } else {
                runOnMainSync(() -> {
                    android.view.View backup = button(launched.getWindow().getDecorView(), "Back up 3DS save");
                    if (backup == null) throw new AssertionError("3DS backup button was missing.");
                    backup.performClick();
                    backup.performClick();
                });
                String backupPrompt = "Back up 3DS cartridge save";
                await(automation, backupPrompt, false);
                click(automation, "Cancel");
                automation.waitForIdle(500, 5000);
                if (find(automation, backupPrompt, false) != null)
                    throw new AssertionError("A duplicate 3DS backup prompt remained after cancellation.");
                reveal(launched, "Back up 3DS save");
                click(automation, "Back up 3DS save");
                await(automation, backupPrompt, false);
                click(automation, "Cancel");
            }
            reveal(launched, "Back up DS save");
            click(automation, "Back up DS save");
            await(automation, "DS save read stopped", false);
            await(automation, expectedError, false);
            click(automation, "OK");
            await(automation, "Back up DS save", true);
            if (!"disconnected".equals(expected) || !launched.getPreferences(0).contains("lastDsGame")) {
                verifyDisconnectedAction(launched, automation, "Play DS cartridge", "Could not open DS game",
                    "disconnected".equals(expected)
                        ? "Connect the SMS4 to play a cartridge or use Open DS game to pick a copy." : expectedError);
            }
            passed = true;
            String earlier = result.getString("stream", "");
            result.putString("stream", earlier + "\nPASS: DS save actions initially enabled, " + expected
                + " error and retry state on display " + display + ".\n");
        } catch (Exception | AssertionError e) {
            Throwable cause = e;
            while (cause.getCause() != null) cause = cause.getCause();
            result.putString("stream", "\nFAIL: " + cause + "\n");
        } finally {
            for (java.io.File reference : temporaryReferences) reference.delete();
            if (carthor != null || activity != null) {
                Activity launched = carthor == null ? activity : carthor;
                runOnMainSync(launched::finish);
            }
            finish(passed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }
    }

    private void verifyCard1Backup(Activity activity, UiAutomation automation) throws Exception {
        reveal(activity, "Back up 3DS save");
        click(automation, "Back up 3DS save");
        click(automation, "Back up");
        reveal(activity, "Export DS / 3DS save");
        await(automation, "Export DS / 3DS save", true);
        java.lang.reflect.Field field = activity.getClass().getDeclaredField("status");
        field.setAccessible(true);
        android.widget.TextView status = (android.widget.TextView) field.get(activity);
        runOnMainSync(() -> {
            if (!status.getText().toString().startsWith("Verified raw cartridge save in CARTHOR/3DS/Saves\n"))
                throw new AssertionError("The verified backup did not publish to the 3DS save library");
        });
        runOnMainSync(activity::recreate);
        await(automation, "Verified backup ready to export.", false);
        reveal(carthor, "Export DS / 3DS save");
        await(automation, "Export DS / 3DS save", true);
    }

    private void verifyCtrSaveSelection(Activity activity, UiAutomation automation) throws Exception {
        android.content.ContentResolver resolver = activity.getContentResolver();
        java.lang.reflect.Method openLibrary = activity.getClass().getDeclaredMethod("library");
        openLibrary.setAccessible(true);
        Object library = openLibrary.invoke(activity);
        if (library == null) throw new AssertionError("The CARTHOR library is unavailable");
        java.lang.reflect.Field ctrSaves = library.getClass().getDeclaredField("ctrSaves");
        ctrSaves.setAccessible(true);
        android.net.Uri folder = (android.net.Uri) ctrSaves.get(library);
        android.net.Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(folder,
            android.provider.DocumentsContract.getDocumentId(folder));
        android.net.Uri marioKart = null, pilotwings = null, ultraMoon = null;
        try (android.database.Cursor cursor = resolver.query(children, new String[]{"document_id", "_display_name"}, null, null, null)) {
            while (cursor != null && cursor.moveToNext()) {
                String name = cursor.getString(1);
                if ("Card1 (C2FA0090) 261209-104802.sav".equals(name))
                    marioKart = android.provider.DocumentsContract.buildDocumentUriUsingTree(folder, cursor.getString(0));
                if ("Card1 (C27F0090) 261209-010730.sav".equals(name))
                    pilotwings = android.provider.DocumentsContract.buildDocumentUriUsingTree(folder, cursor.getString(0));
                if ("Card1 (AEF0C990) 261209-003835.sav".equals(name))
                    ultraMoon = android.provider.DocumentsContract.buildDocumentUriUsingTree(folder, cursor.getString(0));
            }
        }
        if (marioKart == null || pilotwings == null || ultraMoon == null)
            throw new AssertionError("Expected physical 3DS backups in the library");
        stageReference(activity, marioKart, "CARD1-C2FA0090");
        stageReference(activity, pilotwings, "CARD1-C27F0090");
        stageReference(activity, ultraMoon, "CARD1-AEF0C990");
        java.lang.reflect.Method select = activity.getClass().getDeclaredMethod("confirmCtrRestore", android.net.Uri.class);
        select.setAccessible(true);
        java.util.function.Consumer<android.net.Uri> choose = uri -> runOnMainSync(() -> {
            try { select.invoke(activity, uri); }
            catch (ReflectiveOperationException e) { throw new AssertionError("Could not select a Card1 backup", e); }
        });
        choose.accept(marioKart);
        await(automation, "Write save to Mario Kart 7 JP?", false);
        click(automation, "Cancel");
        choose.accept(pilotwings);
        await(automation, "Write save to Pilotwings Resort?", false);
        click(automation, "Cancel");
        choose.accept(ultraMoon);
        await(automation, "Write save to Pokémon Ultra Moon?", false);
        click(automation, "Cancel");
        java.io.File unknown = java.io.File.createTempFile("carthor-card1-", ".sav", activity.getCacheDir());
        try {
            try (java.io.RandomAccessFile out = new java.io.RandomAccessFile(unknown, "rw")) {
                out.setLength(512 * 1024);
            }
            choose.accept(android.net.Uri.fromFile(unknown));
            await(automation, "3DS save selection stopped", false);
            click(automation, "OK");
            try (java.io.RandomAccessFile out = new java.io.RandomAccessFile(unknown, "rw")) {
                out.setLength(1024 * 1024 + 1);
            }
            choose.accept(android.net.Uri.fromFile(unknown));
            await(automation, "3DS save selection stopped", false);
            click(automation, "OK");
        } finally { unknown.delete(); }
    }

    private void verifyArtAcademyHandoff(Activity activity, UiAutomation automation) throws Exception {
        java.lang.reflect.Method handoff = activity.getClass().getDeclaredMethod(
            "showArtAcademyHandoff", android.net.Uri.class, String.class);
        handoff.setAccessible(true);
        android.content.IntentFilter picker = new android.content.IntentFilter(Intent.ACTION_CREATE_DOCUMENT, "application/octet-stream");
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        ActivityMonitor monitor = addMonitor(picker, new ActivityResult(Activity.RESULT_CANCELED, null), true);
        try {
            handoff.invoke(activity, libraryGameUri("ARTACADEMYRT (VAAV).nds"), "ARTACADEMYRT (VAAV)");
            await(automation, "Art Academy save ready", false);
            await(automation, "Open melonDS", true);
            click(automation, "Export .dsv");
            waitForIdleSync();
            if (monitor.getHits() != 1) throw new AssertionError("DeSmuME export did not request an Android destination");
        } finally { removeMonitor(monitor); }
    }

    private void verifyNewDsLibraryCopy(Activity activity, android.net.Uri source, String fileName, String expectedHash)
            throws Exception {
        android.content.ContentResolver resolver = activity.getContentResolver();
        android.net.Uri grant = android.net.Uri.parse(activity.getPreferences(0).getString("library", null));
        String rootId = android.provider.DocumentsContract.getTreeDocumentId(grant);
        android.net.Uri root = android.provider.DocumentsContract.buildDocumentUriUsingTree(grant, rootId);
        android.net.Uri scratch = android.provider.DocumentsContract.createDocument(resolver, root,
            android.provider.DocumentsContract.Document.MIME_TYPE_DIR, "CARTHOR test " + java.util.UUID.randomUUID());
        if (scratch == null) throw new AssertionError("Could not create a temporary library folder");
        Class<?> libraryClass = activity.getClassLoader().loadClass(APP + ".CarthorLibrary");
        try {
            // Use the same verified-copy publisher with an empty destination under the existing grant.
            java.lang.reflect.Method openLibrary = activity.getClass().getDeclaredMethod("library");
            openLibrary.setAccessible(true);
            Object library = openLibrary.invoke(activity);
            java.lang.reflect.Method publish = libraryClass.getDeclaredMethod("publish", android.net.Uri.class,
                java.io.File.class, String.class, boolean.class, String.class);
            publish.setAccessible(true);
            java.io.File staged = java.io.File.createTempFile("carthor-copy-", ".nds", activity.getCacheDir());
            try {
                try (java.io.InputStream in = resolver.openInputStream(source)) {
                    java.nio.file.Files.copy(in, staged.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                android.net.Uri published = (android.net.Uri) publish.invoke(library, scratch, staged, fileName, false, expectedHash);
                if (published == null || !android.provider.DocumentsContract.getDocumentId(published).endsWith("/" + fileName))
                    throw new AssertionError("Verified ROM was not published under its final name");
                try {
                    publish.invoke(library, scratch, staged, "wrong-checksum.nds", false, "0000000000000000000000000000000000000000");
                    throw new AssertionError("Mismatched staged ROM reached the destination");
                } catch (java.lang.reflect.InvocationTargetException e) {
                    if (!(e.getCause() instanceof java.io.IOException)) throw e;
                }
            } finally { staged.delete(); }
        } finally { android.provider.DocumentsContract.deleteDocument(resolver, scratch); }
    }

    private void verifyLibraryGrantRecovery(Activity activity, UiAutomation automation) throws Exception {
        android.content.SharedPreferences prefs = activity.getPreferences(0);
        String previous = prefs.getString("library", null);
        if (previous == null) throw new AssertionError("Expected an existing library for the recovery test");
        String inaccessible = "content://com.android.externalstorage.documents/tree/primary%3A" + java.util.UUID.randomUUID();
        ActivityMonitor monitor = addMonitor(new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT_TREE),
            new ActivityResult(Activity.RESULT_CANCELED, null), true);
        try {
            prefs.edit().putString("library", inaccessible).apply();
            reveal(activity, "Play DS cartridge");
            click(automation, "Play DS cartridge");
            await(automation, "Choose CARTHOR library", false);
            click(automation, "Choose folder");
            if (monitor.getHits() != 1 || !inaccessible.equals(prefs.getString("library", null)))
                throw new AssertionError("Grant recovery failed to offer reselection or changed the saved folder");
        } finally {
            prefs.edit().putString("library", previous).commit();
            removeMonitor(monitor);
        }
    }

    private android.net.Uri libraryGameUri(String fileName) throws Exception {
        java.lang.reflect.Method gameUri = Class.forName(APP + ".EmulatorLibrary")
            .getDeclaredMethod("gameUri", String.class);
        gameUri.setAccessible(true);
        return (android.net.Uri) gameUri.invoke(null, fileName);
    }

    private void verifyMelonDsSaveAccess(Activity activity, java.lang.reflect.Method launchGame,
            UiAutomation automation) throws Exception {
        String name = "CARTHOR test " + java.util.UUID.randomUUID() + ".nds";
        android.net.Uri game = libraryGameUri(name);
        String key = "melonDSSaveAccess/" + name;
        android.content.SharedPreferences prefs = activity.getPreferences(0);
        String saves = prefs.getString("savesFolder", null);
        if (saves == null) throw new AssertionError("The DS save folder fixture is missing");
        Class<?> provider = activity.getClassLoader().loadClass(APP + ".EmulatorLibrary");
        java.lang.reflect.Method saveAccess = provider.getDeclaredMethod("melonDsOpenedSave",
            android.content.Context.class, android.net.Uri.class);
        saveAccess.setAccessible(true);
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                launchGame.invoke(activity, game, true);
                await(automation, "Game and save ready", false);
                click(automation, "Later");
                await(automation, "Play DS cartridge", true);
            }
            prefs.edit().putString(key, saves + "/other-folder").apply();
            if ((boolean) saveAccess.invoke(null, activity, game))
                throw new AssertionError("A different save folder counted as opened");
            prefs.edit().putString(key, saves).apply();
            if (!(boolean) saveAccess.invoke(null, activity, game))
                throw new AssertionError("Recognized save access was ignored");
        } finally {
            prefs.edit().remove(key).apply();
        }
    }

    private void verifyGameIntent(Activity activity, String fileName) throws Exception {
        android.net.Uri game = libraryGameUri(fileName);
        java.lang.reflect.Method buildIntent = activity.getClass().getDeclaredMethod("melonDsGameIntent", android.net.Uri.class);
        buildIntent.setAccessible(true);
        Intent launch = (Intent) buildIntent.invoke(activity, game);
        String path = launch.getStringExtra("PATH");
        if (!game.equals(launch.getData()) || !game.toString().equals(launch.getStringExtra("uri")) ||
                (launch.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0 ||
                path == null || !path.endsWith("/" + fileName))
            throw new AssertionError("Incorrect melonDS launch for the verified library ROM: " + path);
        Intent fallback = (Intent) buildIntent.invoke(activity, android.net.Uri.EMPTY);
        if (!android.net.Uri.EMPTY.equals(fallback.getData()) || fallback.hasExtra("PATH"))
            throw new AssertionError("The URI-only launch fallback was lost");
    }

    // Recreate the private reference normally produced alongside each shared test archive.
    private void stageReference(Activity activity, android.net.Uri shared, String identity) throws Exception {
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream input = activity.getContentResolver().openInputStream(shared)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) data.write(buffer, 0, count);
        }
        byte[] bytes = data.toByteArray();
        StringBuilder hash = new StringBuilder();
        for (byte value : java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
            hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        java.io.File dir = new java.io.File(activity.getFilesDir(),
            identity.startsWith("CARD1-") ? "card1-backups" : "cartridge-backups");
        java.nio.file.Files.createDirectories(dir.toPath());
        java.io.File file = new java.io.File(dir, identity + "-" + hash + ".sav");
        if (file.createNewFile()) {
            temporaryReferences.add(file);
            java.nio.file.Files.write(file.toPath(), bytes);
        }
    }

    private void verifyDsSaveSelection(Activity activity, UiAutomation automation) throws Exception {
        String matchingName = "LAYTON1 (A5FJ) 261209-121318.sav";
        String otherName = "TOUCHMASTER4 (VT4V) 261209-121900.sav";
        java.lang.reflect.Method openLibrary = activity.getClass().getDeclaredMethod("library");
        openLibrary.setAccessible(true);
        Object library = openLibrary.invoke(activity);
        if (library == null) throw new AssertionError("The CARTHOR library is unavailable");
        java.lang.reflect.Field saves = library.getClass().getDeclaredField("saves");
        saves.setAccessible(true);
        java.lang.reflect.Method child = library.getClass().getDeclaredMethod(
            "child", android.net.Uri.class, String.class, boolean.class);
        child.setAccessible(true);
        android.net.Uri matching = (android.net.Uri) child.invoke(library, saves.get(library), matchingName, false);
        android.net.Uri other = (android.net.Uri) child.invoke(library, saves.get(library), otherName, false);
        if (matching == null || other == null) throw new AssertionError("The 64 KiB save fixtures are missing");
        stageReference(activity, matching, "A5FJ");
        stageReference(activity, other, "VT4V");

        // The physical reader is unnecessary here. Inject the last-read cartridge identity and
        // exercise only the real preflight and dialog. Never confirm a write.
        Class<?> saveClass = activity.getClassLoader().loadClass(APP + ".DsSaveReader$Save");
        java.lang.reflect.Constructor<?> create = saveClass.getDeclaredConstructor(String.class, String.class,
            String.class, int.class, byte[].class, byte[].class, byte[].class, byte[].class, byte[].class, int.class);
        create.setAccessible(true);
        Object selected = create.newInstance("LAYTON1", "A5FJ", "EEPROM", 2, new byte[4],
            new byte[512], new byte[9], new byte[14], new byte[65536], 16384);
        java.lang.reflect.Field selection = activity.getClass().getDeclaredField("selected");
        selection.setAccessible(true);
        java.lang.reflect.Method verify = activity.getClass().getDeclaredMethod("confirmRestore", android.net.Uri.class);
        verify.setAccessible(true);

        inspectSave(activity, verify, selection, selected, matching);
        await(automation, "Write save to LAYTON1 (A5FJ)?", false);
        await(automation, matchingName + "\n\nMatches a CARTHOR backup for this game.\n\n" +
            "CARTHOR will keep the current save and verify the write.", false);
        await(automation, "Write save", true);
        click(automation, "Cancel");

        inspectSave(activity, verify, selection, selected, other);
        await(automation, "DS save selection stopped", false);
        await(automation, "That file matches a backup of another DS game. Choose a save for A5FJ.", false);
        click(automation, "OK");

        java.io.File external = java.io.File.createTempFile("synthetic-ds-", ".sav", activity.getCacheDir());
        try {
            byte[] unknown = new byte[65536];
            new java.util.Random(412).nextBytes(unknown);
            java.nio.file.Files.write(external.toPath(), unknown);
            inspectSave(activity, verify, selection, selected, android.net.Uri.fromFile(external));
            await(automation, "Write save to LAYTON1 (A5FJ)?", false);
            await(automation, "Selected save file\n\nCARTHOR can’t identify the game from this file. " +
                "Confirm it belongs to LAYTON1 (A5FJ).\n\nCARTHOR will keep the current save and verify the write.", false);
            if (await(automation, "Write save", false).isEnabled())
                throw new AssertionError("Unknown save can be written without acknowledging its target");
            String acknowledgment = "I verified this save belongs to LAYTON1 (A5FJ).";
            click(automation, acknowledgment);
            await(automation, "Write save", true);
            click(automation, acknowledgment);
            if (await(automation, "Write save", false).isEnabled())
                throw new AssertionError("Removing the acknowledgment did not disable the write");
            click(automation, "Cancel");
        } finally {
            java.nio.file.Files.deleteIfExists(external.toPath());
        }

        android.net.Uri soulSilver = (android.net.Uri) child.invoke(library, saves.get(library),
            "Pokemon SoulSilver (JP) 261208-215001.sav", false);
        if (soulSilver == null) throw new AssertionError("The SoulSilver save fixture is missing");
        Object black2 = create.newInstance("POKEMON B2", "IREO", "Flash", 0, new byte[4],
            new byte[512], new byte[9], new byte[14], new byte[512 * 1024], 65536);
        inspectSave(activity, verify, selection, black2, soulSilver);
        await(automation, "DS save selection stopped", false);
        await(automation, "This is a Pokémon HeartGold or SoulSilver save. Choose a save for IREO.", false);
        click(automation, "OK");

        android.net.Uri black2Save = (android.net.Uri) child.invoke(library, saves.get(library),
            "POKEMON B2 (IREO) 261208-223530.sav", false);
        if (black2Save == null) throw new AssertionError("The Black 2 save fixture is missing");
        Object soulSilverTarget = create.newInstance("POKEMON SS", "IPGJ", "Flash", 0, new byte[4],
            new byte[512], new byte[9], new byte[14], new byte[512 * 1024], 65536);
        inspectSave(activity, verify, selection, soulSilverTarget, black2Save);
        await(automation, "DS save selection stopped", false);
        await(automation, "This is a Pokémon Black 2 or White 2 save. Choose a save for IPGJ.", false);
        click(automation, "OK");

        String stem = "CARTHOR test " + java.util.UUID.randomUUID();
        String code = "TST1";
        String filename = stem + ".sav";
        java.io.File backup = java.io.File.createTempFile("working-test-", ".sav", activity.getCacheDir());
        android.content.SharedPreferences prefs = activity.getPreferences(0);
        android.net.Uri saveFolder = (android.net.Uri) saves.get(library);
        android.net.Uri working = null;
        android.net.Uri preserved = null;
        try {
            byte[] data = new byte[65536];
            new java.util.Random(913).nextBytes(data);
            java.nio.file.Files.write(backup.toPath(), data);
            StringBuilder digest = new StringBuilder();
            for (byte value : java.security.MessageDigest.getInstance("SHA-256").digest(data))
                digest.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            java.lang.reflect.Method prepare = library.getClass().getDeclaredMethod("prepareWorking",
                android.content.SharedPreferences.class, java.io.File.class, String.class,
                String.class, String.class, boolean.class);
            prepare.setAccessible(true);
            prepare.invoke(library, prefs, backup, stem, code, digest.toString(), false);
            working = (android.net.Uri) child.invoke(library, saveFolder, filename, false);
            if (working == null) throw new AssertionError("The temporary working save was not created");
            data[0] ^= 1;
            try (java.io.OutputStream out = activity.getContentResolver().openOutputStream(working, "wt")) {
                if (out == null) throw new AssertionError("Could not edit the temporary working save");
                out.write(data);
            }
            inspectSave(activity, verify, selection, selected, working);
            await(automation, "This is the melonDS working save for TST1. Choose a save for A5FJ.", false);
            click(automation, "OK");
            Object matchingTarget = create.newInstance("TEST GAME", code, "EEPROM", 0, new byte[4],
                new byte[512], new byte[9], new byte[14], new byte[65536], 16384);
            android.net.Uri picked = android.provider.DocumentsContract.buildDocumentUri(working.getAuthority(),
                android.provider.DocumentsContract.getDocumentId(working));
            java.lang.reflect.Method owner = library.getClass().getDeclaredMethod("workingSaveOwner",
                android.content.SharedPreferences.class, android.net.Uri.class);
            owner.setAccessible(true);
            if (!code.equals(owner.invoke(library, prefs, picked)))
                throw new AssertionError("The file picker URI lost the working save's identity");
            inspectSave(activity, verify, selection, matchingTarget, working);
            await(automation, filename + "\n\nThis is the melonDS working save for this game.\n\n" +
                "CARTHOR will keep the current save and verify the write.", false);
            click(automation, "Cancel");

            byte[] secondCartridgeSave = java.nio.file.Files.readAllBytes(backup.toPath());
            secondCartridgeSave[2] ^= 1;
            java.nio.file.Files.write(backup.toPath(), secondCartridgeSave);
            digest.setLength(0);
            for (byte value : java.security.MessageDigest.getInstance("SHA-256").digest(secondCartridgeSave))
                digest.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            Object conflict = prepare.invoke(library, prefs, backup, stem, code, digest.toString(), true);
            java.lang.reflect.Field conflictHash = conflict.getClass().getDeclaredField("conflictingWorkingHash");
            conflictHash.setAccessible(true);
            String previouslyConfirmed = (String) conflictHash.get(conflict);
            if (previouslyConfirmed == null) throw new AssertionError("Differing saves did not produce a conflict");
            data[1] ^= 1;
            try (java.io.OutputStream out = activity.getContentResolver().openOutputStream(working, "wt")) {
                if (out == null) throw new AssertionError("Could not change the working save again");
                out.write(data);
            }
            java.lang.reflect.Method useCartridge = library.getClass().getDeclaredMethod("prepareWorking",
                android.content.SharedPreferences.class, java.io.File.class, String.class, String.class,
                String.class, boolean.class, String.class);
            useCartridge.setAccessible(true);
            try {
                useCartridge.invoke(library, prefs, backup, stem, code, digest.toString(), true, previouslyConfirmed);
                throw new AssertionError("Accepted stale save confirmation");
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (!e.getCause().getMessage().contains("changed after confirmation")) throw e;
            }
            Object updatedConflict = prepare.invoke(library, prefs, backup, stem, code, digest.toString(), true);
            Object resolved = useCartridge.invoke(library, prefs, backup, stem, code, digest.toString(), true,
                conflictHash.get(updatedConflict));
            java.lang.reflect.Field message = resolved.getClass().getDeclaredField("message");
            message.setAccessible(true);
            String text = (String) message.get(resolved);
            String prefix = "Prior copy: ";
            int marker = text.indexOf(prefix);
            if (marker < 0) throw new AssertionError("Preserved copy was not reported");
            preserved = (android.net.Uri) child.invoke(library, saveFolder, text.substring(marker + prefix.length()), false);
            working = (android.net.Uri) child.invoke(library, saveFolder, filename, false);
            checkSaveBytes(activity, preserved, data);
            checkSaveBytes(activity, working, secondCartridgeSave);
        } finally {
            android.content.SharedPreferences.Editor cleanup = prefs.edit().remove("saveBaseline/" + saveFolder + "/" + code);
            if (working == null) working = (android.net.Uri) child.invoke(library, saveFolder, filename, false);
            if (working != null) {
                cleanup.remove("workingSaveOwner/" + working.getAuthority() + "/" +
                    android.provider.DocumentsContract.getDocumentId(working));
                android.provider.DocumentsContract.deleteDocument(activity.getContentResolver(), working);
            }
            if (preserved != null) android.provider.DocumentsContract.deleteDocument(activity.getContentResolver(), preserved);
            cleanup.apply();
            java.nio.file.Files.deleteIfExists(backup.toPath());
        }
    }

    private static void checkSaveBytes(Activity activity, android.net.Uri file, byte[] expected)
            throws java.io.IOException {
        if (file == null) throw new AssertionError("Expected save copy is missing");
        byte[] actual = new byte[expected.length];
        try (java.io.DataInputStream input = new java.io.DataInputStream(
                activity.getContentResolver().openInputStream(file))) {
            input.readFully(actual);
            if (input.read() != -1 || !java.util.Arrays.equals(expected, actual))
                throw new AssertionError("Preserved save content differs");
        }
    }

    private void inspectSave(Activity activity, java.lang.reflect.Method verify, java.lang.reflect.Field selection,
            Object selected, android.net.Uri file) throws Exception {
        java.util.concurrent.FutureTask<Object> task = new java.util.concurrent.FutureTask<>(() -> {
            selection.set(activity, selected);
            return verify.invoke(activity, file);
        });
        runOnMainSync(task);
        task.get();
    }

    private static void verifyActionOrder(Activity activity) {
        java.util.ArrayList<String> actual = new java.util.ArrayList<>();
        readActionLabels(activity.getWindow().getDecorView(), actual);
        List<String> expected = java.util.Arrays.asList("DS", "Play DS cartridge", "Open DS game",
            "Back up DS game + save", "Back up DS save", "Write DS save to cart", "Prepare melonDS save", "Back up DS dev cart",
            "3DS", "Back up 3DS save", "Write 3DS save to cart", "Prepare Azahar save",
            "Write Azahar save to cart",
            "GB / GBC / GBA", "Play GB cartridge", "Open last game backup", "Back up game + save",
            "Back up save", "Write save to cart",
            "STORAGE & SETUP", "Set up library", "Export DS / 3DS save", "Set RetroArch save folder", "Import 3DS boot ROM");
        if (!expected.equals(actual)) throw new AssertionError("Unexpected action order: " + actual);
    }

    private void verifySectionShortcuts(Activity activity, UiAutomation automation) {
        String[][] sections = {
            {"DS / 3DS", "Play DS cartridge"},
            {"GB / GBC / GBA", "Play GB cartridge"},
            {"Setup", "Set up library"},
        };
        for (String[] section : sections) {
            runOnMainSync(() -> {
                android.view.View link = button(activity.getWindow().getDecorView(), section[0]);
                if (link == null) throw new AssertionError("Missing shortcut: " + section[0]);
                link.requestRectangleOnScreen(new android.graphics.Rect(0, 0, link.getWidth(), link.getHeight()), true);
                if (!link.performClick()) throw new AssertionError("Could not open: " + section[0]);
            });
            await(automation, section[1], true);
        }
    }

    private void verifyGbLibraryPrompt(Activity activity, UiAutomation automation) {
        android.content.SharedPreferences prefs = activity.getPreferences(0);
        String library = prefs.getString("library", null);
        try {
            prefs.edit().remove("library").commit();
            reveal(activity, "Write save to cart");
            click(automation, "Write save to cart");
            await(automation, "Set up the CARTHOR library", false);
            await(automation, "Choose folder", true);
            click(automation, "Cancel");
            await(automation, "Write save to cart", true);
        } finally {
            prefs.edit().putString("library", library).commit();
        }
    }

    private void verifyGbArchives(Activity activity) throws Exception {
        ClassLoader types = activity.getClassLoader();
        java.lang.reflect.Method verify = types.loadClass(APP + ".GbFlashOperations").getDeclaredMethod(
            "verifyArchivedGame", android.content.Context.class, android.net.Uri.class);
        verify.setAccessible(true);
        java.lang.reflect.Method prepare = types.loadClass(APP + ".GbRetroArch").getDeclaredMethod(
            "prepareSave", android.content.Context.class, android.net.Uri.class, android.net.Uri.class, String.class);
        prepare.setAccessible(true);
        java.io.File scratch = java.io.File.createTempFile("carthor-audit-", ".bin", activity.getCacheDir());
        android.net.Uri source = android.net.Uri.fromFile(scratch);
        android.content.SharedPreferences verified = activity.getSharedPreferences("verifiedGbFlashImages", 0);
        String key = "audit/" + source;
        String folder = activity.getPreferences(0).getString("gbRetroArchSaves", null);
        if (folder == null) throw new AssertionError("Configure the RetroArch save folder before running this test.");
        android.net.Uri tree = android.net.Uri.parse(folder);
        android.net.Uri dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(
            tree, android.provider.DocumentsContract.getTreeDocumentId(tree));
        android.content.ContentResolver resolver = activity.getContentResolver();
        String stem = scratch.getName();
        android.net.Uri published = null, empty = null;
        byte[] original = {1, 2, 3};
        try {
            java.nio.file.Files.write(scratch.toPath(), original);
            expectAuditError(verify, "failed verification", activity, source);
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(original);
            StringBuilder hash = new StringBuilder();
            for (byte value : digest) hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            verified.edit().putString(key, hash.toString()).commit();
            verify.invoke(null, activity, source);
            java.nio.file.Files.write(scratch.toPath(), new byte[]{1, 2});
            expectAuditError(verify, "failed verification", activity, source);
            java.nio.file.Files.delete(scratch.toPath());
            expectAuditError(verify, "unavailable", activity, source);

            java.nio.file.Files.write(scratch.toPath(), original);
            prepare.invoke(null, activity, tree, source, stem + ".gba");
            published = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,
                android.provider.DocumentsContract.getDocumentId(dir) + "/" + stem + ".srm");
            java.nio.file.Files.write(scratch.toPath(), new byte[]{9, 8, 7});
            prepare.invoke(null, activity, tree, source, stem + ".gba");
            try (java.io.InputStream stream = resolver.openInputStream(published)) {
                if (stream == null || stream.read() != 1 || stream.read() != 2 || stream.read() != 3 || stream.read() != -1)
                    throw new AssertionError("RetroArch working save was replaced or truncated.");
            }
            empty = android.provider.DocumentsContract.createDocument(resolver, dir, "application/octet-stream", stem + "-empty.srm");
            if (empty == null) throw new AssertionError("Could not create empty save fixture.");
            expectAuditError(prepare, "save is empty", activity, tree, source, stem + "-empty.gba");
        } finally {
            verified.edit().remove(key).commit();
            scratch.delete();
            if (published != null) android.provider.DocumentsContract.deleteDocument(resolver, published);
            if (empty != null) android.provider.DocumentsContract.deleteDocument(resolver, empty);
        }
    }

    private static void expectAuditError(java.lang.reflect.Method action, String message, Object... arguments) throws Exception {
        try {
            action.invoke(null, arguments);
            throw new AssertionError("Expected an error containing " + message);
        } catch (java.lang.reflect.InvocationTargetException wrapped) {
            Throwable error = wrapped.getCause();
            if (!(error instanceof java.io.IOException) || error.getMessage() == null || !error.getMessage().contains(message))
                throw wrapped;
        }
    }

    private static void readActionLabels(android.view.View view, List<String> labels) {
        if ("section-shortcut".equals(view.getTag())) return;
        if (view instanceof android.widget.TextView) {
            String text = ((android.widget.TextView) view).getText().toString();
            if (view instanceof android.widget.Button || text.equals("DS")
                    || text.equals("3DS") || text.equals("GB / GBC / GBA") || text.equals("STORAGE & SETUP")) labels.add(text);
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup parent = (android.view.ViewGroup) view;
            for (int index = 0; index < parent.getChildCount(); index++)
                readActionLabels(parent.getChildAt(index), labels);
        }
    }

    private void reveal(Activity activity, String label) {
        runOnMainSync(() -> {
            android.view.View target = button(activity.getWindow().getDecorView(), label);
            if (target != null) target.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, target.getWidth(), target.getHeight()), true);
        });
    }

    private static android.view.View button(android.view.View root, String label) {
        if (root instanceof android.widget.Button &&
                label.equalsIgnoreCase(((android.widget.Button) root).getText().toString())) return root;
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) root;
            for (int index = 0; index < group.getChildCount(); index++) {
                android.view.View match = button(group.getChildAt(index), label);
                if (match != null) return match;
            }
        }
        return null;
    }

    private void click(UiAutomation automation, String label) {
        AccessibilityNodeInfo node = await(automation, label, true);
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            throw new AssertionError("Could not click " + label + ".");
    }

    private void verifyAzaharRebuildOnAndroid(Activity activity) throws Exception {
        String library = activity.getPreferences(0).getString("library", null);
        if (library == null) throw new AssertionError("A shared Android fixture folder is required.");
        android.net.Uri tree = android.net.Uri.parse(library);
        String fixtureId = "primary:Documents/CARTHOR/3DS/Saves/Carthor-Rebuild-Test";
        java.nio.file.Path scratch = java.nio.file.Files.createTempDirectory(activity.getCacheDir().toPath(), "native-ctr-test-");
        Class<?> decoder = activity.getClassLoader().loadClass(APP + ".LegacyCtrSave");
        java.lang.reflect.Method cleanup = decoder.getDeclaredMethod("deleteStaging", java.nio.file.Path.class);
        cleanup.setAccessible(true);
        try {
            for (String file : new String[]{"boot.bin", "original.sav", "expected.sav"}) {
                android.net.Uri input = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, fixtureId + "/" + file);
                try (java.io.InputStream in = activity.getContentResolver().openInputStream(input)) {
                    if (in == null) throw new AssertionError("Missing test fixture.");
                    java.nio.file.Files.copy(in, scratch.resolve(file));
                }
            }
            java.lang.reflect.Method stage = decoder.getDeclaredMethod("stageEdits", android.content.ContentResolver.class,
                android.net.Uri.class, String.class, java.nio.file.Path.class, int.class);
            stage.setAccessible(true);
            stage.invoke(null, activity.getContentResolver(), tree, fixtureId + "/edited", scratch.resolve("edited"), 131072);
            java.lang.reflect.Method rebuild = decoder.getDeclaredMethod("rebuildForCart", byte[].class, byte[].class,
                java.nio.file.Path.class, String.class, java.nio.file.Path.class, java.nio.file.Path.class);
            rebuild.setAccessible(true);
            android.net.Uri image = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, fixtureId + "/game.cci");
            try (android.os.ParcelFileDescriptor descriptor = activity.getContentResolver().openFileDescriptor(image, "r")) {
                if (descriptor == null) throw new AssertionError("Missing synthetic game image.");
                byte[] original = java.nio.file.Files.readAllBytes(scratch.resolve("original.sav"));
                byte[] ids = "TESTCARD".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                String gamePath = "/proc/self/fd/" + descriptor.getFd();
                java.nio.file.Path boot = scratch.resolve("boot.bin");
                java.nio.file.Path edited = scratch.resolve("edited");
                byte[] actual = (byte[]) rebuild.invoke(null, original, ids, boot, gamePath, edited,
                    scratch.resolve("rebuilt.sav"));
                if (!java.util.Arrays.equals(actual, java.nio.file.Files.readAllBytes(scratch.resolve("expected.sav"))))
                    throw new AssertionError("Android output differs from the verified host fixture.");
                java.nio.file.Path unexpected = scratch.resolve("unexpected.sav");
                byte[] unchanged = (byte[]) rebuild.invoke(null, actual, ids, boot, gamePath, edited, unexpected);
                if (!java.util.Arrays.equals(actual, unchanged) || java.nio.file.Files.exists(unexpected))
                    throw new AssertionError("An unchanged Azahar save produced a new archive.");
                byte[] wrongIds = ids.clone();
                wrongIds[0] ^= 1;
                expectAzaharAuthFailure(rebuild, original, wrongIds, boot, gamePath, edited, unexpected);

                byte[] wrongGame = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(gamePath));
                wrongGame[0x4600] ^= 1;
                java.nio.file.Path wrongImage = java.nio.file.Files.write(scratch.resolve("wrong.cci"), wrongGame);
                expectAzaharAuthFailure(rebuild, original, ids, boot, wrongImage.toString(), edited, unexpected);
            }
        } finally {
            cleanup.invoke(null, scratch);
        }
    }

    private static void expectAzaharAuthFailure(java.lang.reflect.Method rebuild, byte[] original, byte[] ids,
            java.nio.file.Path boot, String game, java.nio.file.Path edited, java.nio.file.Path output)
            throws Exception {
        try {
            rebuild.invoke(null, original, ids, boot, game, edited, output);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable reason = e.getCause();
            if (reason instanceof java.io.IOException && reason.getMessage().contains("could not authenticate")
                    && !java.nio.file.Files.exists(output)) return;
            throw e;
        }
        throw new AssertionError("Azahar produced a save with mismatched authentication inputs.");
    }

    private void verifyBootRomRejection(Activity activity, UiAutomation automation) throws Exception {
        String treeValue = activity.getPreferences(0).getString("library", null);
        if (treeValue == null) throw new AssertionError("The boot ROM fixture requires the shared CARTHOR library.");
        android.net.Uri file = android.provider.DocumentsContract.buildDocumentUriUsingTree(
            android.net.Uri.parse(treeValue), "primary:Documents/CARTHOR/3DS/Saves/Carthor test bad boot9.bin");
        java.io.File privateBoot = new java.io.File(activity.getNoBackupFilesDir(), "boot9.bin");
        byte[] before = privateBoot.isFile() ? java.nio.file.Files.readAllBytes(privateBoot.toPath()) : null;
        android.content.IntentFilter filter = new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("*/*");
        ActivityMonitor picker = addMonitor(filter, new ActivityResult(Activity.RESULT_OK, new Intent().setData(file)), true);
        try {
            reveal(activity, "Import 3DS boot ROM");
            click(automation, "Import 3DS boot ROM");
            await(automation, "Could not import 3DS boot ROM", false);
            await(automation, "Choose the full boot9.bin dump from your 3DS. This file did not match it.", false);
            click(automation, "OK");
            byte[] after = privateBoot.isFile() ? java.nio.file.Files.readAllBytes(privateBoot.toPath()) : null;
            if (!java.util.Arrays.equals(before, after) || !checkMonitorHit(picker, 1))
                throw new AssertionError("Invalid import affected installed Boot9 state.");
        } finally {
            removeMonitor(picker);
        }
    }

    private String verifyPhysicalDsPlay(Activity activity) throws Exception {
        android.content.SharedPreferences prefs = activity.getPreferences(0);
        if (expectedPhysicalGame == null) throw new AssertionError("Supply the inserted game's library name.");
        String accessKey = "melonDSDirectSaveAccess/" + expectedPhysicalGame + ".nds";
        String previousAccess = prefs.getString(accessKey, null);
        if (!prefs.edit().remove(accessKey).commit()) throw new AssertionError("Cannot reset the launch observation.");
        try {
        FieldStatus start = new FieldStatus(activity);
        runOnMainSync(() -> {
            android.view.View play = button(activity.getWindow().getDecorView(), "Play DS cartridge");
            if (play == null || !play.performClick()) throw new AssertionError("Play DS cartridge was unavailable.");
        });
        long deadline = SystemClock.uptimeMillis() + 360000;
        while (SystemClock.uptimeMillis() < deadline) {
            String stem = prefs.getString("lastDsGame", null);
            if (expectedPhysicalGame.equals(stem) && prefs.contains(accessKey)) return stem;
            runOnMainSync(start::read);
            if (start.value.contains("Connect the SMS4") || start.value.contains("did not pass")
                    || start.value.contains("reselect") || start.value.contains("failed"))
                throw new AssertionError(start.value);
            SystemClock.sleep(400);
        }
        throw new AssertionError("melonDS did not open the working save. CARTHOR status: " + start.value);
        } finally {
            if (previousAccess != null && !prefs.contains(accessKey)) prefs.edit().putString(accessKey, previousAccess).commit();
        }
    }

    private static final class FieldStatus {
        private final android.widget.TextView text;
        private String value = "";

        FieldStatus(Activity activity) throws ReflectiveOperationException {
            java.lang.reflect.Field field = activity.getClass().getDeclaredField("status");
            field.setAccessible(true);
            text = (android.widget.TextView) field.get(activity);
        }
        void read() { value = text.getText().toString(); }
    }

    private void verifyAzaharPreparation(Activity activity, UiAutomation automation) throws Exception {
        String treeValue = activity.getPreferences(0).getString("library", null);
        if (treeValue == null) throw new AssertionError("The test requires the shared CARTHOR library.");
        android.net.Uri tree = android.net.Uri.parse(treeValue);
        for (String title : new String[]{"Pilotwings", "Mario Kart 7 JP", "Ultra Moon"}) {
            android.net.Uri file = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,
                "primary:Documents/CARTHOR/3DS/Saves/Carthor test " + title + ".sav");
            android.content.IntentFilter filter = new android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
            filter.addCategory(Intent.CATEGORY_OPENABLE);
            filter.addDataType("*/*");
            ActivityMonitor picker = addMonitor(filter, new ActivityResult(Activity.RESULT_OK, new Intent().setData(file)), true);
            try {
                reveal(activity, "Prepare Azahar save");
                click(automation, "Prepare Azahar save");
                if ("Pilotwings".equals(title)) awaitStatus(activity, "Prepared 3 save files in CARTHOR/3DS/Saves/");
                else {
                    await(automation, "Could not prepare Azahar save", false);
                    await(automation, "This backup could not be verified as a supported early-format 3DS save.", false);
                    click(automation, "OK");
                }
                if (!checkMonitorHit(picker, 1)) throw new AssertionError("The archive picker did not open.");
            } finally {
                removeMonitor(picker);
            }
        }
    }

    private void verifyDisconnectedAction(Activity activity, UiAutomation automation, String action,
            String title, String message) throws Exception {
        reveal(activity, action);
        click(automation, action);
        await(automation, title, false);
        await(automation, message, false);
        click(automation, "OK");
    }

    private void verifyOfflineGame(Activity activity, UiAutomation automation) throws Exception {
        await(automation, "SMS4 disconnected", false);
        java.lang.reflect.Method remember = activity.getClass().getDeclaredMethod("rememberDsGame", android.net.Uri.class, boolean.class);
        remember.setAccessible(true);
        java.lang.reflect.Method update = activity.getClass().getDeclaredMethod("updateUsbConnection", String.class);
        update.setAccessible(true);
        android.content.SharedPreferences prefs = activity.getPreferences(0);
        String previous = prefs.getString("lastDsGame", null);
        boolean previousSave = prefs.getBoolean("lastDsGameHasSave", false);
        String directKey = "melonDSDirectSaveAccess/" + offlineGame + ".nds";
        String previousAccess = prefs.getString(directKey, null);
        android.net.Uri game = libraryGameUri(offlineGame + ".nds");
        try {
            java.lang.reflect.Method title = activity.getClass().getDeclaredMethod("displayTitle", String.class);
            title.setAccessible(true);
            String expectedLastGame = "Last DS game · " + title.invoke(activity, offlineGame);
            runOnMainSync(() -> {
                try {
                    remember.invoke(activity, game, true);
                    update.invoke(activity, "/dev/bus/usb/001/999");
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            await(automation, "SMS4 connected", false);
            await(automation, expectedLastGame, false);
            runOnMainSync(() -> {
                try { update.invoke(activity, new Object[]{null}); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            await(automation, "SMS4 disconnected", false);
            await(automation, expectedLastGame, false);
            if (verifyOfflineDirect) prefs.edit().remove(directKey).commit();
            click(automation, "Play DS cartridge");
            if (verifyOfflineDirect) {
                long deadline = SystemClock.uptimeMillis() + 15000;
                while (!prefs.contains(directKey) && SystemClock.uptimeMillis() < deadline) {
                    if (find(automation, "Stop emulation and load new ROM?", false) != null) {
                        click(automation, "NO");
                        throw new AssertionError("melonDS already has an active session. The cached ROM reached melonDS, "
                            + "but save loading must be verified after that session ends.");
                    }
                    SystemClock.sleep(100);
                }
                if (!prefs.contains(directKey)) throw new AssertionError("melonDS did not open the cached working save.");
            } else {
                await(automation, "Game and save ready", false);
                click(automation, "Later");
            }
        } finally {
            android.content.SharedPreferences.Editor edit = prefs.edit();
            if (previous == null) edit.remove("lastDsGame").remove("lastDsGameHasSave");
            else edit.putString("lastDsGame", previous).putBoolean("lastDsGameHasSave", previousSave);
            if (verifyOfflineDirect && !prefs.contains(directKey) && previousAccess != null)
                edit.putString(directKey, previousAccess);
            edit.commit();
        }
    }

    private void awaitStatus(Activity activity, String fragment) throws ReflectiveOperationException {
        java.lang.reflect.Field field = activity.getClass().getDeclaredField("status");
        field.setAccessible(true);
        android.widget.TextView status = (android.widget.TextView) field.get(activity);
        String[] message = {""};
        long deadline = SystemClock.uptimeMillis() + 15000;
        while (SystemClock.uptimeMillis() < deadline) {
            runOnMainSync(() -> message[0] = status.getText().toString());
            if (message[0].contains(fragment)) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError("Expected status containing " + fragment + " but got " + message[0]);
    }

    private AccessibilityNodeInfo await(UiAutomation automation, String label, boolean enabled) {
        long deadline = SystemClock.uptimeMillis() + 15000;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo match = find(automation, label, enabled);
            if (match != null) return match;
            SystemClock.sleep(100);
        }
        throw new AssertionError("Missing or disabled on display " + display + ": " + label);
    }

    private AccessibilityNodeInfo find(UiAutomation automation, String label, boolean enabled) {
        List<AccessibilityWindowInfo> windows = Build.VERSION.SDK_INT >= 30
            ? automation.getWindowsOnAllDisplays().get(display) : automation.getWindows();
        if (windows != null) for (AccessibilityWindowInfo window : windows) {
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !APP.contentEquals(root.getPackageName())) continue;
            for (AccessibilityNodeInfo match : root.findAccessibilityNodeInfosByText(label)) {
                if (match.getText() != null && label.equalsIgnoreCase(match.getText().toString()) &&
                        match.isVisibleToUser() && (!enabled || match.isEnabled()))
                    return match;
            }
        }
        return null;
    }
}
