package com.kouzex.thorsms4;

import android.app.*;
import android.content.*;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.*;
import java.io.*;

public class Main extends Activity {
    private ReaderUsb usb;
    private TextView status, cartridge, usbStatus, slotStatus, lastDsStatus;
    private CarthorProgress transfer;
    private ScrollView actionScroll;
    private Button export;
    private final java.util.List<Button> actions = new java.util.ArrayList<>();
    private DsSaveReader.Save selected;
    private String selectedBackup, exportTitle, pendingExport;
    private boolean pendingDesmumeExport;
    private boolean busy;
    private AlertDialog ctrBackupDialog;
    private AlertDialog dumpWarningDialog;
    private static final String CONNECT_SMS4 = "Connect the SMS4 to the Thor and try again.";
    private static final String CONNECT_GBFLASH = "Connect the GeekSimon GBFlash reader to the Thor.";
    private static final long GB_PROBE_INTERVAL_MS = 1200;
    private static final long GB_PROBE_RETRY_MS = 350;
    private static final String NO_OFFLINE_GAME = "Connect the SMS4 to play a cartridge or use Open DS game to pick a copy.";
    private static final int SET_UP_LIBRARY = 5;
    private static final int IMPORT_CTR_RESTORE = 7;
    private static final int SET_UP_LIBRARY_AND_PLAY = 8;
    private static final int SET_UP_LIBRARY_AND_PREPARE = 9;
    private static final int PREPARE_AZAHAR = 10;
    private static final int SET_UP_LIBRARY_AND_AZAHAR = 11;
    private static final int IMPORT_BOOT_ROM = 12;
    private static final int CHOOSE_AZAHAR_GAME_IMAGE = 13;
    private static final int CHOOSE_AZAHAR_EDITS = 14;
    private static final int CHOOSE_GB_SAVE = 15;
    private static final int SET_UP_RETROARCH_SAVES = 16;
    private static final int SET_UP_LIBRARY_AND_GBFLASH = 17;
    private Uri pendingRetroArchGame, pendingRetroArchSave;
    private String pendingGbAction;
    private Intent retryRetroArchLaunch;
    private long retroArchLaunchTime;
    private TextView gbStatus, gbCartridge, lastGbStatus;
    private String gbReaderName;
    private int gbProbeMisses;
    private boolean gbProbeRunning, automaticGbPermissionRequested;
    private final Object gbFlashLock = new Object();
    private final Runnable gbProbe = this::probeGbFlash;
    private Uri pendingAzaharGame;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private BroadcastReceiver usbPermissionResult;
    private UsbDevice usbPermissionDevice;
    private Runnable usbPermissionTimeout;
    private String readerName;
    private String idlePrompt;
    private boolean resumed, probeRunning, automaticPermissionRequested;
    private boolean probeNeedsRecovery;
    private int probeGeneration;
    private final Runnable probeCartridge = this::probeCartridge;
    private final BroadcastReceiver usbConnection = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refreshUsbConnection(); }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        usb = new ReaderUsb(this);
        if (state != null) {
            pendingExport = state.getString("pendingExport");
            pendingDesmumeExport = state.getBoolean("pendingDesmumeExport");
            selectedBackup = state.getString("selectedBackup");
            exportTitle = state.getString("exportTitle");
            pendingAzaharGame = state.getParcelable("pendingAzaharGame");
            pendingRetroArchGame = state.getParcelable("pendingRetroArchGame");
            pendingRetroArchSave = state.getParcelable("pendingRetroArchSave");
            pendingGbAction = state.getString("pendingGbAction");
        }
        loadDisplayTitles();
        buildScreen();
        refreshLibraryLabels();
        if (selectedBackup != null) {
            showReaderDetail(status, "Verified backup ready to export.");
        }
        IntentFilter usbEvents = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        usbEvents.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            registerReceiver(usbConnection, usbEvents, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbConnection, usbEvents);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        refreshUsbConnection();
        scheduleProbe(0);
        Intent retry = retryRetroArchLaunch;
        retryRetroArchLaunch = null;
        if (retry != null && android.os.SystemClock.elapsedRealtime() - retroArchLaunchTime < 2500) {
            // Some RetroArch builds exit their process while switching content.
            // Retry once from the foreground after Android returns here.
            ui.post(() -> {
                if (resumed && !isFinishing() && !isDestroyed() && !busy) startGbEmulator(retry);
            });
        }
    }

    @Override protected void onPause() {
        resumed = false;
        probeGeneration++;
        ui.removeCallbacks(probeCartridge);
        ui.removeCallbacks(gbProbe);
        super.onPause();
    }

    private UsbDevice refreshUsbConnection() {
        UsbDevice gbFlash = attachedGbFlash();
        String currentGbReader = gbFlash == null ? null : gbFlash.getDeviceName();
        if (gbStatus != null && !java.util.Objects.equals(gbReaderName, currentGbReader)) {
            gbReaderName = currentGbReader;
            automaticGbPermissionRequested = false;
            gbProbeMisses = 0;
            gbStatus.setText(gbFlash == null ? "GBFlash disconnected" : "GBFlash connected");
            showReaderDetail(gbCartridge, gbFlash == null ? "" : "Checking cartridge…");
        }
        scheduleGbProbe(0);
        UsbDevice device = usb.attachedReader();
        updateUsbConnection(device == null ? null : device.getDeviceName());
        if (usbPermissionDevice != null) {
            boolean gbPermission = GbFlashUsb.supports(usbPermissionDevice);
            if (!usbPermissionDevice.equals(gbPermission ? gbFlash : device)) {
                clearUsbPermissionRequest();
                setBusy(false);
                report((gbPermission ? "The GBFlash" : "The SMS4") + " was disconnected. Reconnect it and try again.");
            }
        }
        CharSequence current = status.getText();
        if (idlePrompt.contentEquals(current) || CONNECT_SMS4.contentEquals(current)
                || NO_OFFLINE_GAME.contentEquals(current) || CONNECT_GBFLASH.contentEquals(current)) {
            showReaderDetail(status, idlePrompt = readerPrompt());
        }
        return device;
    }

    private void updateUsbConnection(String deviceName) {
        if (java.util.Objects.equals(readerName, deviceName)) return;
        readerName = deviceName;
        probeGeneration++;
        automaticPermissionRequested = false;
        probeNeedsRecovery = false;
        usbStatus.setText(deviceName == null ? "SMS4 disconnected" : "SMS4 connected");
        showReaderDetail(cartridge, deviceName == null ? "" : "Checking cartridge…");
        showReaderDetail(slotStatus, "");
        selected = null;
        scheduleProbe(0);
    }

    private void scheduleProbe(long delay) {
        ui.removeCallbacks(probeCartridge);
        if (resumed && readerName != null) ui.postDelayed(probeCartridge, delay);
    }

    private void probeCartridge() {
        if (!resumed || busy || probeRunning || ctrBackupDialog != null) {
            scheduleProbe(1500);
            return;
        }
        UsbDevice device = usb.attachedReader();
        if (device == null || !device.getDeviceName().equals(readerName)) return;
        if (!usb.hasPermission(device)) {
            showReaderDetail(slotStatus, "Allow USB access to identify the cartridge.");
            if (!automaticPermissionRequested) {
                automaticPermissionRequested = true;
                requestReaderPermission(device, null, () -> scheduleProbe(0));
            }
            return;
        }
        int generation = probeGeneration;
        boolean recover = probeNeedsRecovery;
        probeRunning = true;
        new Thread(() -> {
            String title = null;
            String hint = "No cartridge detected. Insert or reseat it.";
            boolean failed = false;
            try {
                title = usb.readInsertedCartridge(recover);
            } catch (IOException ex) {
                failed = true;
                hint = "Could not identify the cartridge. Check that it is seated.";
            }
            String found = title;
            String message = hint;
            boolean retryWithRecovery = failed && !recover;
            runOnUiThread(() -> {
                probeRunning = false;
                if (isDestroyed() || isFinishing() || !resumed) return;
                if (!busy && generation == probeGeneration) {
                    probeNeedsRecovery = retryWithRecovery;
                    if (!retryWithRecovery) showInsertedCartridge(found, message);
                }
                scheduleProbe(probeNeedsRecovery ? 0 : 1500);
            });
        }, "CARTHOR cartridge detection").start();
    }

    private void showInsertedCartridge(String title, String emptyHint) {
        showReaderDetail(cartridge, title == null ? "" : displayTitle(title));
        showReaderDetail(slotStatus, title == null ? emptyHint : "");
    }

    private void refreshLibraryLabels() {
        android.content.SharedPreferences prefs = getPreferences(0);
        String ds = prefs.getString("lastDsGame", null);
        showReaderDetail(lastDsStatus, ds == null ? "" : "Last DS game · " + displayTitle(ds));
        String gb = prefs.getString("lastGbFlashTitle", null);
        String lastBackup = prefs.getString("lastGbFlashGame", null);
        if (gb == null && lastBackup != null) {
            String path = Uri.parse(lastBackup).getLastPathSegment();
            if (path != null) gb = path.substring(path.lastIndexOf('/') + 1)
                .replaceFirst(" \\[[A-Za-z0-9-]+\\]\\.(gb|gbc|gba)$", "")
                .replaceFirst("\\.(gb|gbc|gba)$", "");
        }
        showReaderDetail(lastGbStatus, gb == null ? "" : "Last GB game · " + gb);
    }

    private static void showReaderDetail(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
        view.setVisibility(text.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private final java.util.Map<String, String> dsTitles = new java.util.HashMap<>();

    private void loadDisplayTitles() {
        try (java.io.BufferedReader rows = new java.io.BufferedReader(new java.io.InputStreamReader(
                getResources().openRawResource(R.raw.ds_titles), java.nio.charset.StandardCharsets.UTF_8))) {
            String row;
            while ((row = rows.readLine()) != null) {
                int tab = row.indexOf('\t');
                if (tab == 4) dsTitles.put(row.substring(0, tab), row.substring(tab + 1));
            }
        } catch (IOException ex) {
            android.util.Log.w("CARTHOR", "Could not read display titles", ex);
        }
    }

    private String displayTitle(String title) {
        if (!title.contains("[Uncatalogued") && title.endsWith(")") && title.length() >= 6) {
            int start = title.length() - 6;
            if (title.charAt(start) == '(') {
                String known = dsTitles.get(title.substring(start + 1, start + 5));
                if (known != null) return known;
            }
        }
        return title;
    }

    private String readerPrompt() {
        return readerName == null && gbReaderName == null
            ? "Connect a reader to use a cartridge. Games in your library can still be opened." : "";
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("pendingExport", pendingExport);
        state.putBoolean("pendingDesmumeExport", pendingDesmumeExport);
        state.putString("selectedBackup", selectedBackup);
        state.putString("exportTitle", exportTitle);
        state.putParcelable("pendingAzaharGame", pendingAzaharGame);
        state.putParcelable("pendingRetroArchGame", pendingRetroArchGame);
        state.putParcelable("pendingRetroArchSave", pendingRetroArchSave);
        state.putString("pendingGbAction", pendingGbAction);
    }

    private void buildScreen() {
        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(new TopographicBackground(getResources().getDisplayMetrics().density));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        top.setPadding(dp(24), dp(8), dp(24), dp(8));
        root.addView(top);
        TextView wordmark = label("CARTHOR", wide ? 30 : 34, 0xffffffff);
        wordmark.setTypeface(android.graphics.Typeface.create("sans-serif-black", 0));
        wordmark.setLetterSpacing(-0.05f);
        top.addView(wordmark);
        LinearLayout shortcuts = new LinearLayout(this);
        shortcuts.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams navSize = new LinearLayout.LayoutParams(wide ? 0 : -1, -2, wide ? 1f : 0f);
        if (wide) navSize.setMarginStart(dp(20));
        top.addView(shortcuts, navSize);

        ScrollView scroll = new ScrollView(this);
        actionScroll = scroll;
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), 0, dp(24), dp(24));
        scroll.addView(page);

        section(page, "READERS");

        LinearLayout dashboard = new LinearLayout(this);
        dashboard.setOrientation(LinearLayout.VERTICAL);
        dashboard.setPadding(dp(16), dp(15), dp(16), dp(15));
        android.graphics.drawable.GradientDrawable panel = new android.graphics.drawable.GradientDrawable();
        panel.setColor(0xff121212);
        panel.setStroke(dp(1), 0xff424242);
        dashboard.setBackground(panel);
        LinearLayout readers = row(dashboard);
        if (!wide) readers.setOrientation(LinearLayout.VERTICAL);
        LinearLayout dsReader = readerColumn(readers, wide, false);
        LinearLayout gbReader = readerColumn(readers, wide, true);
        usbStatus = readerLine(dsReader, "SMS4 disconnected", 14, 0xffffffff);
        readerDivider(dsReader);
        cartridge = readerLine(dsReader, "", 17, 0xffffffff);
        slotStatus = readerLine(dsReader, "", 13, 0xffc8c8c8);
        lastDsStatus = readerLine(dsReader, "", 13, 0xffc8c8c8);
        gbStatus = readerLine(gbReader, "GBFlash disconnected", 14, 0xffffffff);
        readerDivider(gbReader);
        gbCartridge = readerLine(gbReader, "", 17, 0xffffffff);
        lastGbStatus = readerLine(gbReader, "", 13, 0xffc8c8c8);
        transfer = new CarthorProgress(this);
        LinearLayout.LayoutParams meter = new LinearLayout.LayoutParams(-1, dp(8));
        meter.topMargin = dp(12);
        dashboard.addView(transfer, meter);
        transfer.setVisibility(android.view.View.GONE);
        idlePrompt = readerPrompt();
        status = label(idlePrompt, 14, 0xffc8c8c8);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0, dp(8), 0, 0);
        showReaderDetail(status, idlePrompt);
        dashboard.addView(status);
        page.addView(dashboard);

        TextView dsSection = section(page, "DS");
        LinearLayout play = row(page);
        button(play, "Play DS cartridge", R.drawable.ic_play, true, () -> prepareDsSession(true));
        button(play, "Open DS game", R.drawable.ic_play, false, () -> startActivityForResult(document(), 1));
        LinearLayout games = row(page);
        button(games, "Back up DS game + save", R.drawable.ic_cartridge_ds, false, this::backupDsGameAndSave);
        button(games, "Back up DS save", R.drawable.ic_save, false, this::readDsSave);
        LinearLayout saves = row(page);
        button(saves, "Write DS save to cart", R.drawable.ic_restore, false, this::chooseDsRestore);
        button(saves, "Prepare melonDS save", R.drawable.ic_save, false, () -> prepareDsSession(false));
        button(row(page), "Back up DS dev cart", R.drawable.ic_cartridge_ds, false, this::backupUncataloguedDsGame);

        section(page, "3DS");
        page.addView(label("Use the cartridge actions for raw backups. Prepare an Azahar save to use a supported backup in the emulator.", 13, 0xffc8c8c8));
        LinearLayout ctrSaves = row(page);
        button(ctrSaves, "Back up 3DS save", R.drawable.ic_cartridge_3ds, false, this::chooseCtrBackup);
        button(ctrSaves, "Write 3DS save to cart", R.drawable.ic_restore, false, this::chooseCtrRestore);
        LinearLayout azahar = row(page);
        button(azahar, "Prepare Azahar save", R.drawable.ic_save, false, this::chooseAzaharSave);
        button(azahar, "Write Azahar save to cart", R.drawable.ic_restore, false, this::chooseAzaharWrite);

        TextView gbSection = section(page, "GB / GBC / GBA");
        LinearLayout gbPlay = row(page);
        button(gbPlay, "Play GB cartridge", R.drawable.ic_play, true, () -> chooseGbAction("play"));
        button(gbPlay, "Open last game backup", R.drawable.ic_library, false, this::openLastGbGame);
        LinearLayout gbBackups = row(page);
        button(gbBackups, "Back up game + save", R.drawable.ic_cartridge_gb, false, () -> chooseGbAction("game"));
        button(gbBackups, "Back up save", R.drawable.ic_save, false, () -> chooseGbAction("save"));
        button(row(page), "Write save to cart", R.drawable.ic_restore, false, () -> chooseGbAction("restore"));

        TextView storageSection = section(page, "STORAGE & SETUP");
        LinearLayout storage = row(page);
        button(storage, "Set up library", R.drawable.ic_library, false, this::chooseLibrary);
        export = button(storage, "Export DS / 3DS save", R.drawable.ic_export, false, this::chooseSaveExport);
        LinearLayout setup = row(page);
        button(setup, "Set RetroArch save folder", R.drawable.ic_library, false, this::chooseRetroArchSaves);
        button(setup, "Import 3DS boot ROM", R.drawable.ic_library, false, this::chooseCtrBootRom);
        shortcut(shortcuts, "DS / 3DS", R.drawable.ic_cartridge_ds, dsSection);
        shortcut(shortcuts, "GB / GBC / GBA", R.drawable.ic_cartridge_gb, gbSection);
        shortcut(shortcuts, "Setup", R.drawable.ic_library, storageSection);
        setContentView(root);
        updateControls();
    }

    private LinearLayout readerColumn(LinearLayout parent, boolean wide, boolean second) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(wide ? 0 : -1, -2, wide ? 1 : 0);
        if (second && wide) size.setMarginStart(dp(16));
        if (second && !wide) size.topMargin = dp(12);
        parent.addView(column, size);
        return column;
    }

    private void readerDivider(LinearLayout parent) {
        android.view.View divider = new android.view.View(this);
        divider.setBackgroundColor(0xff424242);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(1));
        size.topMargin = dp(6);
        size.bottomMargin = dp(6);
        parent.addView(divider, size);
    }

    private TextView readerLine(LinearLayout parent, String text, int size, int color) {
        TextView line = label(text, size, color);
        line.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        showReaderDetail(line, text);
        parent.addView(line);
        return line;
    }

    private void shortcut(LinearLayout row, String title, int icon, TextView target) {
        Button link = button(row, title, icon, false, () -> actionScroll.smoothScrollTo(0, target.getTop()));
        LinearLayout.LayoutParams size = (LinearLayout.LayoutParams) link.getLayoutParams();
        size.topMargin = 0;
        link.setLayoutParams(size);
        link.setTag("section-shortcut");
        link.setContentDescription("Jump to " + title);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private TextView mono(String text, int color) {
        TextView view = label(text, 12, color);
        view.setTypeface(android.graphics.Typeface.MONOSPACE);
        view.setLetterSpacing(0.10f);
        return view;
    }

    private TextView section(LinearLayout page, String title) {
        TextView header = mono(title, 0xffb8b8b8);
        header.setPadding(0, dp(18), 0, dp(7));
        page.addView(header);
        return header;
    }

    private LinearLayout row(LinearLayout column) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        column.addView(row);
        return row;
    }

    private Button button(LinearLayout parent, String title, int iconRes, boolean primary, Runnable click) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextSize(12);
        button.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        button.setLetterSpacing(0.03f);
        int foreground = primary ? 0xff111111 : 0xffffffff;
        button.setTextColor(foreground);
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0);
        button.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(foreground));
        button.setCompoundDrawablePadding(dp(10));
        button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPaddingRelative(dp(14), dp(6), dp(10), dp(6));
        android.graphics.Path outline = new android.graphics.Path();
        outline.moveTo(0, 0);
        outline.lineTo(96, 0);
        outline.lineTo(100, 12);
        outline.lineTo(100, 100);
        outline.lineTo(4, 100);
        outline.lineTo(0, 88);
        outline.close();
        android.graphics.drawable.ShapeDrawable box = new android.graphics.drawable.ShapeDrawable(
            new android.graphics.drawable.shapes.PathShape(outline, 100, 100));
        box.getPaint().setColor(primary ? 0xffffffff : 0xff202020);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(primary ? 0x33000000 : 0x33ffffff), box, null));
        boolean horizontal = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(horizontal ? 0 : -1, -2, horizontal ? 1f : 0f);
        params.topMargin = dp(8);
        if (horizontal && parent.getChildCount() != 0) params.leftMargin = dp(8);
        parent.addView(button, params);
        button.setOnClickListener(v -> click.run());
        actions.add(button);
        return button;
    }

    private void chooseLibrary() {
        report("Choose Documents to create the CARTHOR library there, or select an existing CARTHOR folder.");
        chooseLibrary(SET_UP_LIBRARY);
    }

    private void chooseLibrary(int request) {
        Intent choose = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        choose.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
            android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents"));
        try {
            startActivityForResult(choose, request);
        } catch (ActivityNotFoundException e) {
            showFailure("Library setup stopped", new IOException("Android's folder picker is unavailable.", e));
        }
    }

    private void chooseCtrBackup() {
        if (busy || ctrBackupDialog != null) return;
        if (connectedReaderOrExplain("3DS save backup stopped") == null) return;
        EditText title = new EditText(this);
        title.setSingleLine();
        title.setHint("Game title (optional)");
        ctrBackupDialog = new AlertDialog.Builder(this).setTitle("Back up 3DS cartridge save").setView(title)
            .setNegativeButton("Cancel", null).setPositiveButton("Back up", (dialog, which) -> {
                if (busy) return;
                selected = null;
                selectedBackup = null;
                backupCtrSave(title.getText().toString());
            }).create();
        ctrBackupDialog.setOnDismissListener(dialog -> ctrBackupDialog = null);
        ctrBackupDialog.show();
    }

    private Intent saveDocument() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        String folder = getPreferences(0).getString("savesFolder", null);
        if (folder != null) picker.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(folder));
        return picker;
    }

    private void chooseCtrRestore() {
        if (busy || connectedReaderOrExplain("3DS save restore stopped") == null) return;
        chooseCtrSave(IMPORT_CTR_RESTORE);
    }

    private void chooseAzaharSave() {
        if (busy) return;
        String tree = getPreferences(0).getString("library", null);
        if (tree == null || !hasLibraryGrant(Uri.parse(tree))) {
            report("Choose the CARTHOR folder for the Azahar save files.");
            chooseLibrary(SET_UP_LIBRARY_AND_AZAHAR);
            return;
        }
        chooseCtrSave(PREPARE_AZAHAR);
    }

    private void chooseCtrBootRom() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        picker.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
            android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"));
        try {
            startActivityForResult(picker, IMPORT_BOOT_ROM);
        } catch (ActivityNotFoundException e) {
            showFailure("Could not import 3DS boot ROM", new IOException("Android's file picker is unavailable.", e));
        }
    }

    private void importCtrBootRom(Uri file) {
        task("Verifying the 3DS boot ROM.", "Could not import 3DS boot ROM", () -> {
            try (InputStream in = getContentResolver().openInputStream(file)) {
                if (in == null) throw new IOException("Cannot open the selected boot ROM.");
                CtrBootRom.importFrom(this, in);
            }
            report("3DS boot ROM verified and stored on this Thor. You only need to import it once.");
        });
    }

    private void chooseAzaharWrite() {
        readerTask("Checking whether this cartridge supports Azahar write-back.", "Could not prepare cartridge save",
            () -> CtrSaveBackup.readEarlyIds(usb), this::promptAzaharWriteInputs);
    }

    private void promptAzaharWriteInputs() {
        if (!CtrBootRom.file(this).isFile()) {
            new AlertDialog.Builder(this).setTitle("Import the 3DS boot ROM first")
                .setMessage("Select boot9.bin from your own 3DS. CARTHOR keeps it on this Thor for future conversions.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Import boot ROM", (dialog, which) -> chooseCtrBootRom()).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Choose the matching 3DS game image")
            .setMessage("Select the original game image for the inserted cartridge. Next, select that game's Azahar save folder. "
                + "CARTHOR checks both against the cartridge before offering to write.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Choose game image", (dialog, which) -> chooseAzaharWriteInput(
                Intent.ACTION_OPEN_DOCUMENT, CHOOSE_AZAHAR_GAME_IMAGE)).show();
    }

    private void chooseAzaharWriteInput(String action, int request) {
        Intent picker = new Intent(action);
        if (Intent.ACTION_OPEN_DOCUMENT.equals(action)) picker.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(picker, request);
        } catch (ActivityNotFoundException e) {
            pendingAzaharGame = null;
            showFailure("Could not prepare cartridge save", new IOException("Android's file picker is unavailable.", e));
        }
    }

    private void prepareAzaharWrite(Uri game, Uri folder) {
        String sourceName = saveDisplayName(game);
        readerTask("Verifying the inserted 3DS cartridge.", "Could not prepare cartridge save", () -> {
            CtrSaveBackup.Result live = CtrSaveBackup.readEarlySave(usb,
                percent -> reportProgress("Reading the cartridge save twice · " + percent + "%", percent, 100));
            report("Authenticating and rebuilding the Azahar save.");
            java.nio.file.Path staging = java.nio.file.Files.createTempDirectory(getCacheDir().toPath(), "azahar-write-");
            byte[] replacement;
            try (android.os.ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(game, "r")) {
                if (descriptor == null) throw new IOException("Could not open the selected 3DS game image.");
                java.nio.file.Path edits = staging.resolve("save");
                LegacyCtrSave.stageEdits(getContentResolver(), folder, edits, live.data.length);
                replacement = LegacyCtrSave.rebuildForCart(live.data, live.earlyIds, CtrBootRom.file(this).toPath(),
                    "/proc/self/fd/" + descriptor.getFd(), edits, staging.resolve("rebuilt.sav"));
            } finally {
                LegacyCtrSave.deleteStaging(staging);
            }
            if (java.util.Arrays.equals(replacement, live.data)) {
                report("The Azahar files already match the cartridge save.");
                return;
            }
            String id = CarthorLibrary.hex(live.chipId).toUpperCase(java.util.Locale.ROOT);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this).setTitle("Write this Azahar save?")
                    .setMessage(sourceName + "\n\nThe rebuilt save passed cartridge authentication. "
                        + "CARTHOR will back up the current save before writing and verify the result.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Write save", (dialog, which) ->
                        writeCtrSave(replacement, id, "Azahar 3DS save",
                            new CtrSaveBackup.SaveBinding(live.data, live.earlyIds))).show();
            });
        });
    }

    private void chooseCtrSave(int request) {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            CarthorLibrary lib = library();
            if (lib != null) picker.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, lib.ctrSaves);
        } catch (IOException | SecurityException ignored) {
            // Android can still open the picker when the CARTHOR folder is unavailable.
        }
        try {
            startActivityForResult(picker, request);
        } catch (ActivityNotFoundException e) {
            showFailure("3DS save selection stopped", new IOException("Android's file picker is unavailable.", e));
        }
    }

    private void prepareAzaharSave(Uri file) {
        String name = saveDisplayName(file).replaceFirst("(?i)\\.sav$", "")
            .replaceAll("[^a-zA-Z0-9 ()_-]", " ").trim();
        String stem = name.isEmpty() ? "3DS save" : name.substring(0, Math.min(48, name.length()));
        task("Verifying and decrypting the selected 3DS backup.", "Could not prepare Azahar save", () -> {
            CarthorLibrary lib = library();
            if (lib == null) throw new IOException("Use Set up library to choose your CARTHOR folder.");
            java.nio.file.Path staging = java.nio.file.Files.createTempDirectory(getCacheDir().toPath(), "azahar-");
            try {
                java.nio.file.Path output = staging.resolve("save");
                int count;
                try (InputStream in = getContentResolver().openInputStream(file)) {
                    if (in == null) throw new IOException("Cannot open the selected 3DS backup.");
                    count = LegacyCtrSave.prepare(in, output);
                }
                String stamp = new java.text.SimpleDateFormat("yyMMdd-HHmmss-SSS", java.util.Locale.ROOT)
                    .format(new java.util.Date());
                String folder = stem + " Azahar " + stamp;
                lib.publishAzaharSave(output.toFile(), folder);
                report("Prepared " + count + (count == 1 ? " save file" : " save files")
                    + " in CARTHOR/3DS/Saves/" + folder + ". Copy the files into the matching game's Azahar save folder.");
            } finally {
                LegacyCtrSave.deleteStaging(staging);
            }
        });
    }

    private void updateControls() {
        for (Button action : actions) {
            action.setEnabled(!busy);
            action.setAlpha(busy ? 0.4f : 1f);
        }
        enable(export, !busy && selectedBackup != null && pendingExport == null);
    }

    private static void enable(Button button, boolean enabled) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.4f);
    }

    private void setBusy(boolean active) {
        busy = active;
        if (active) {
            probeGeneration++;
            actionScroll.scrollTo(0, 0);
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            transfer.setVisibility(android.view.View.GONE);
            scheduleGbProbe(0);
        }
        updateControls();
    }

    private void report(String message) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            transfer.setVisibility(android.view.View.GONE);
            showReaderDetail(status, message);
        });
    }

    private void reportProgress(String message, int current, int total) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            transfer.setProgress(current * transfer.getMax() / total);
            transfer.setVisibility(android.view.View.VISIBLE);
            transfer.invalidate();
            showReaderDetail(status, message);
        });
    }

    private void showFailure(String title, Exception error) {
        if (isFinishing() || isDestroyed()) return;
        String detail = error.getMessage();
        if (detail == null || detail.trim().isEmpty()) detail = "Try the action again.";
        if (error instanceof SecurityException)
            detail = "Android denied access. Select the file again or reconnect the reader and grant access.";
        showReaderDetail(status, detail);
        new AlertDialog.Builder(this).setTitle(title).setMessage(detail)
            .setPositiveButton("OK", null).show();
    }

    private interface Work { void run() throws Exception; }

    private void readerTask(String message, String failureTitle, Work work) {
        readerTask(message, failureTitle, work, null);
    }

    private void readerTask(String message, String failureTitle, Work work, Runnable onSuccess) {
        if (busy) return;
        UsbDevice device = connectedReaderOrExplain(failureTitle);
        if (device == null) return;
        if (usb.hasPermission(device)) {
            task(message, failureTitle, work, onSuccess);
            return;
        }
        automaticPermissionRequested = true;
        requestReaderPermission(device, failureTitle, () -> task(message, failureTitle, work, onSuccess));
    }

    private void requestReaderPermission(UsbDevice device, String failureTitle, Runnable granted) {
        String action = getPackageName() + ".USB." + java.util.UUID.randomUUID();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (!action.equals(intent.getAction()) || usbPermissionResult != this) return;
                clearUsbPermissionRequest();
                setBusy(false);
                boolean gameBoy = GbFlashUsb.supports(device);
                UsbDevice current = gameBoy ? attachedGbFlash() : usb.attachedReader();
                if (device.equals(current) && usb.hasPermission(current)) {
                    if (failureTitle == null) showReaderDetail(status, idlePrompt = readerPrompt());
                    granted.run();
                    return;
                }
                if (failureTitle == null) {
                    showReaderDetail(status, idlePrompt = readerPrompt());
                    scheduleProbe(0);
                    return;
                }
                showFailure(failureTitle, new IOException(device.equals(current)
                    ? "USB access was denied. Tap the action again to allow access."
                    : (gameBoy ? "The GBFlash" : "The SMS4") + " was removed or changed. Connect it and try again."));
            }
        };
        IntentFilter filter = new IntentFilter(action);
        setBusy(true);
        showReaderDetail(status, "Waiting for Android to grant USB access.");
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(receiver, filter);
            usbPermissionResult = receiver;
            usbPermissionDevice = device;
            usbPermissionTimeout = () -> {
                clearUsbPermissionRequest();
                setBusy(false);
                if (failureTitle == null) {
                    showReaderDetail(status, idlePrompt = readerPrompt());
                    return;
                }
                showFailure(failureTitle, new IOException("The USB permission request timed out. Try again."));
            };
            ui.postDelayed(usbPermissionTimeout, 120000);
            usb.requestPermission(device, action);
        } catch (RuntimeException e) {
            clearUsbPermissionRequest();
            setBusy(false);
            if (failureTitle == null) showReaderDetail(status, idlePrompt = readerPrompt());
            else showFailure(failureTitle, e);
        }
    }

    private UsbDevice connectedReaderOrExplain(String failureTitle) {
        UsbDevice device = refreshUsbConnection();
        if (device == null)
            showFailure(failureTitle, new IOException(CONNECT_SMS4));
        return device;
    }

    private UsbDevice attachedGbFlash() {
        UsbManager manager = (UsbManager) getSystemService(USB_SERVICE);
        for (UsbDevice device : manager.getDeviceList().values())
            if (GbFlashUsb.supports(device)) return device;
        return null;
    }

    private void chooseGbAction(String action) {
        if (busy) return;
        if (attachedGbFlash() == null) {
            showFailure("GBFlash unavailable", new IOException(CONNECT_GBFLASH));
            return;
        }
        String libraryTree = getPreferences(0).getString("library", null);
        if (libraryTree == null || !hasLibraryGrant(Uri.parse(libraryTree))) {
            new AlertDialog.Builder(this).setTitle("Set up the CARTHOR library")
                .setMessage("Choose Documents to create the library there, or select an existing CARTHOR folder.")
                .setNegativeButton("Cancel", null).setPositiveButton("Choose folder", (dialog, which) -> {
                    pendingGbAction = action;
                    chooseLibrary(SET_UP_LIBRARY_AND_GBFLASH);
                }).show();
            return;
        }
        if ("restore".equals(action)) {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            Uri folder = retroArchSaveFolder();
            if (folder != null) picker.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, folder);
            startActivityForResult(picker, CHOOSE_GB_SAVE);
        } else {
            runGbAction(action, null, null);
        }
    }

    private void scheduleGbProbe(long delay) {
        ui.removeCallbacks(gbProbe);
        if (resumed && !busy && gbReaderName != null) ui.postDelayed(gbProbe, delay);
    }

    private void probeGbFlash() {
        UsbDevice device = attachedGbFlash();
        if (!resumed || busy || gbProbeRunning || device == null) return;
        if (!usb.hasPermission(device)) {
            showReaderDetail(gbCartridge, "Allow USB access to identify the cartridge.");
            if (!automaticGbPermissionRequested) {
                automaticGbPermissionRequested = true;
                requestReaderPermission(device, null, () -> scheduleGbProbe(0));
            }
            return;
        }
        gbProbeRunning = true;
        new Thread(() -> {
            String label;
            UsbManager manager = (UsbManager) getSystemService(USB_SERVICE);
            synchronized (gbFlashLock) {
                try (GbFlashUsb serial = new GbFlashUsb(manager, device);
                        GbFlashProtocol reader = new GbFlashProtocol(serial)) {
                    GbFlashProtocol.Bus bus = reader.configureForCartridge(null, false);
                    byte[] header = reader.header();
                    reader.requireSameHeader(header);
                    GbFlashCartridge.Catalog catalog = bus == GbFlashProtocol.Bus.GBA
                        ? GbFlashOperations.gbaCatalog(this) : id -> null;
                    GbFlashCartridge card = GbFlashCartridge.identify(bus, header, catalog);
                    label = card.family + " cartridge · " + card.title;
                } catch (IOException | RuntimeException e) {
                    label = null;
                }
            }
            String current = label;
            runOnUiThread(() -> {
                gbProbeRunning = false;
                if (isFinishing() || isDestroyed()) return;
                if (resumed && device.equals(attachedGbFlash()) && !busy) {
                    if (current != null) {
                        gbProbeMisses = 0;
                        showReaderDetail(gbCartridge, current);
                    } else if (gbProbeMisses < 2 && ++gbProbeMisses == 2) {
                        showReaderDetail(gbCartridge, "No cartridge identified. Insert or reseat it.");
                    }
                }
                scheduleGbProbe(gbProbeMisses == 1 ? GB_PROBE_RETRY_MS : GB_PROBE_INTERVAL_MS);
            });
        }, "CARTHOR GBFlash detection").start();
    }

    private void openLastGbGame() {
        if (busy) return;
        String game = getPreferences(0).getString("lastGbFlashGame", null);
        if (game == null) {
            showFailure("No backup yet", new IOException("Connect the GBFlash and choose Back up game + save under GB / GBC / GBA."));
            return;
        }
        Uri image = Uri.parse(game);
        String save = getPreferences(0).getString("lastGbFlashSave", null);
        String previousStatus = status.getText().toString();
        task("Verifying the last game backup…", "Could not open the backup",
            () -> GbFlashOperations.verifyArchivedGame(this, image), () -> {
                report(previousStatus);
                openGbGame(image, save == null ? null : Uri.parse(save));
            });
    }

    private void openGbGame(Uri game, Uri workingSave) {
        if (isFinishing() || isDestroyed()) return;
        android.content.pm.ApplicationInfo retroArch = GbRetroArch.installed(this);
        if (retroArch != null) {
            Uri folder = retroArchSaveFolder();
            if (workingSave != null && folder == null) {
                new AlertDialog.Builder(this).setTitle("Choose the RetroArch save folder")
                    .setMessage("Choose the directory where RetroArch puts mGBA saves. If RetroArch sorts saves by core, choose its mGBA subfolder. CARTHOR copies the cartridge save on the first launch and keeps any existing RetroArch save.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Choose folder", (dialog, which) -> {
                        pendingRetroArchGame = game;
                        pendingRetroArchSave = workingSave;
                        chooseRetroArchSaves();
                    }).show();
                return;
            }
            android.content.Intent[] play = new android.content.Intent[1];
            String previousStatus = status.getText().toString();
            task("Preparing the RetroArch game…", "Could not open the backup", () -> {
                CarthorLibrary lib = library();
                if (lib == null) throw new IOException("Set up the CARTHOR library first.");
                play[0] = GbRetroArch.launch(this, retroArch, game);
                if (workingSave != null) GbRetroArch.prepareSave(this, folder, workingSave, lib.displayName(game));
            }, () -> {
                report(previousStatus);
                retryRetroArchLaunch = play[0];
                retroArchLaunchTime = android.os.SystemClock.elapsedRealtime();
                if (!startGbEmulator(play[0])) retryRetroArchLaunch = null;
            });
            return;
        }
        Intent play = new Intent(Intent.ACTION_VIEW).setDataAndType(game, "application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startGbEmulator(play);
    }

    private boolean startGbEmulator(Intent play) {
        try {
            startActivity(play);
            return true;
        }
        catch (ActivityNotFoundException e) {
            showFailure("Open the game from your emulator", new IOException(
                "No emulator accepts this file directly. Add its CARTHOR Games folder to your emulator and open it there."));
        } catch (SecurityException e) { showFailure("Could not open the backup", e); }
        return false;
    }

    private Uri retroArchSaveFolder() {
        String saved = getPreferences(0).getString("gbRetroArchSaves", null);
        if (saved == null) return null;
        Uri tree = Uri.parse(saved);
        return hasLibraryGrant(tree) ? tree : null;
    }

    private void chooseRetroArchSaves() {
        if (busy) return;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        Uri initial = retroArchSaveFolder();
        if (initial == null) initial = android.provider.DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:RetroArch/saves");
        picker.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, initial);
        startActivityForResult(picker, SET_UP_RETROARCH_SAVES);
    }

    private void runGbAction(String action, Uri source, String expectedIdentity) {
        if (busy) return;
        UsbDevice device = attachedGbFlash();
        if (device == null) {
            showFailure("GBFlash unavailable", new IOException(CONNECT_GBFLASH));
            return;
        }
        GbFlashOperations.Result[] completed = new GbFlashOperations.Result[1];
        String progressMessage = "confirm".equals(action) ? "Checking the selected save…" : "Reading the cartridge…";
        Runnable launch = () -> task(progressMessage, "GBFlash operation stopped", () -> {
            UsbManager manager = (UsbManager) getSystemService(USB_SERVICE);
            CarthorLibrary storage = library();
            if (storage == null) throw new IOException("Set up the CARTHOR library first.");
            GbFlashOperations operations = new GbFlashOperations(this, storage,
                (message, done, total) -> reportProgress(message, total > 0 ? (int) (100L * done / total) : 0, 100),
                new GbFlashOperations.DumpDecision() {
                    @Override public int chooseGbaSize(String title) throws IOException {
                        return chooseUncataloguedGbaSize(title);
                    }

                    @Override public boolean keep(String title, String warning, String detail) throws IOException {
                        return awaitDumpDecision(warning, title + "\n\n" + detail
                            + " The game may fail to boot or play correctly. Continue to keep this dump.", null) >= 0;
                    }
                });
            GbFlashOperations.Result result;
            synchronized (gbFlashLock) {
                try (GbFlashUsb serial = new GbFlashUsb(manager, device);
                        GbFlashProtocol reader = new GbFlashProtocol(serial)) {
                    result = operations.run(reader, action, null, source, expectedIdentity);
                }
            }
            if (result == null) {
                report("Game backup cancelled.");
                return;
            }
            if (result.game != null) getPreferences(0).edit().putString("lastGbFlashGame", result.game.toString())
                .putString("lastGbFlashTitle", result.title)
                .putString("lastGbFlashSave", result.workingSave == null ? null : result.workingSave.toString()).apply();
            if (!"confirm".equals(action)) report(result.message);
            completed[0] = result;
        }, () -> {
            GbFlashOperations.Result result = completed[0];
            if (result == null) return;
            if (result.game != null) refreshLibraryLabels();
            if ("confirm".equals(action)) {
                report(idlePrompt = readerPrompt());
                new AlertDialog.Builder(this).setTitle("Write save to " + result.title + "?")
                    .setMessage(result.message).setNegativeButton("Cancel", null)
                    .setPositiveButton("Write and verify", (dialog, which) ->
                        runGbAction("restore", source, result.identity)).show();
            } else if ("play".equals(action) && result.game != null) {
                openGbGame(result.game, result.workingSave);
            }
        });
        if (usb.hasPermission(device)) launch.run();
        else requestReaderPermission(device, "GBFlash USB access stopped", launch);
    }

    private void clearUsbPermissionRequest() {
        usbPermissionDevice = null;
        if (usbPermissionTimeout != null) {
            ui.removeCallbacks(usbPermissionTimeout);
            usbPermissionTimeout = null;
        }
        if (usbPermissionResult != null) {
            unregisterReceiver(usbPermissionResult);
            usbPermissionResult = null;
        }
    }

    @Override protected void onDestroy() {
        if (ctrBackupDialog != null) ctrBackupDialog.dismiss();
        if (dumpWarningDialog != null) dumpWarningDialog.dismiss();
        unregisterReceiver(usbConnection);
        clearUsbPermissionRequest();
        super.onDestroy();
    }

    private void task(String message, String failureTitle, Work work) {
        task(message, failureTitle, work, null);
    }

    private void task(String message, String failureTitle, Work work, Runnable onSuccess) {
        if (busy) return;
        setBusy(true);
        showReaderDetail(status, message);
        new Thread(() -> {
            try { work.run(); }
            catch (Exception e) {
                runOnUiThread(() -> {
                    showFailure(failureTitle, e);
                });
                return;
            }
            finally { runOnUiThread(() -> setBusy(false)); }
            if (onSuccess != null) runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) onSuccess.run();
            });
        }, "CARTHOR cartridge operation").start();
    }

    private Intent document(){
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        String games=getPreferences(0).getString("gamesFolder",null);
        if(games!=null)picker.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,Uri.parse(games));
        return picker;
    }
    private void notice(String message){Toast.makeText(this,message,Toast.LENGTH_LONG).show();}
    private void backupCtrSave(String title) {
        readerTask("Leave the 3DS cartridge and SMS4 connected.", "3DS save backup stopped", () -> {
            CtrSaveBackup.Result backup = CtrSaveBackup.run(usb,
                percent -> reportProgress("Reading the save twice · " + percent + "%", percent, 100));
            String id = CarthorLibrary.hex(backup.chipId).toUpperCase(java.util.Locale.ROOT);
            String clean = title.replaceAll("[^\\p{L}\\p{N} -]", " ").trim().replaceAll(" +", " ");
            String name = (clean.isEmpty() ? "Card1" : clean.substring(0, Math.min(24, clean.length()))) + " (" + id + ")";
            File archive = SessionSave.keepCard1Backup(getFilesDir(), id, hash(backup.data), backup.data);
            String detail = "Raw 3DS save verified in app storage. Tap Export DS / 3DS save to choose where to save it.";
            try {
                CarthorLibrary lib = library();
                if (lib != null) detail = "Verified raw cartridge save in CARTHOR/3DS/Saves\n" +
                    lib.snapshot(lib.ctrSaves, archive, name);
            } catch (IOException | SecurityException e) {
                detail += "\nThe CARTHOR library is unavailable. Choose its folder again to restore library access.";
            }
            String message = detail;
            runOnUiThread(() -> {
                selectedBackup = archive.getName();
                exportTitle = name;
                showReaderDetail(status, message);
                updateControls();
            });
        });
    }
    private CarthorLibrary library()throws IOException{
        String uri=getPreferences(0).getString("library",null);
        if (uri == null) return null;
        Uri tree = Uri.parse(uri);
        if (!hasLibraryGrant(tree))
            throw new IOException("Android removed access to the library. Use Set up library to select your folder again.");
        try {
            return new CarthorLibrary(this, tree);
        } catch (SecurityException e) {
            throw new IOException("Android denied access to the library. Use Set up library to select your folder again.", e);
        }
    }

    private boolean hasLibraryGrant(Uri tree) {
        for (android.content.UriPermission permission : getContentResolver().getPersistedUriPermissions()) {
            if (tree.equals(permission.getUri()) && permission.isReadPermission() && permission.isWritePermission())
                return true;
        }
        return false;
    }
    private interface DsWork<T> {
        T run(DsSaveReader.Bus bus, java.util.function.ToIntFunction<String> capacities) throws Exception;
    }

    private <T> T withDs(DsWork<T> work) throws Exception {
        synchronized (ReaderUsb.SESSION_LOCK) {
            if (isFinishing() || isDestroyed()) throw new IOException("The reader screen was closed.");
            CarthorLibrary lib = library();
            String state = usb.open(true);
            if (!"ready".equals(state)) throw new IOException(state);
            try {
                usb.clear(0x81);
                usb.clear(2);
                if (!usb.control(0xa3, 0).equals("") || android.util.Base64.decode(usb.control(0xa2, 8), 0).length != 8)
                    throw new IOException("Could not initialize the SMS4.");
                usb.romTransfer(new byte[8], 0, true);
                Thread.sleep(1000);
                final org.json.JSONObject capacities;
                try (InputStream stream = getAssets().open("eeprom-capacities.json")) {
                    ByteArrayOutputStream contents = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = stream.read(buffer)) != -1) contents.write(buffer, 0, count);
                    capacities = new org.json.JSONObject(contents.toString("UTF-8"));
                }
                DsSaveReader.Bus bus = new DsSaveReader.Bus() {
                    @Override public byte[] rom(int opcode, int count) throws IOException {
                        byte[] command = new byte[8];
                        command[0] = (byte) opcode;
                        byte[] reply = usb.romTransfer(command, count, false);
                        if (opcode == 0 && count == 512 && lib != null && lib.hasUncataloguedHeader(reply))
                            throw new IOException("DS dev carts are read-only. Use Play DS cartridge or Back up DS dev cart.");
                        return reply;
                    }
                    @Override public byte[] read(byte[] packet, int count) throws IOException {
                        return usb.exchange(packet, count);
                    }
                    @Override public void write(byte[] packet, byte[] data) throws IOException {
                        usb.writeSavePacket(packet, data);
                    }
                    @Override public void waitForWrite() throws IOException {
                        waitForWrite(2000);
                    }
                    @Override public void waitForWrite(int millis) throws IOException {
                        try { Thread.sleep(millis); }
                        catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException("Save write interrupted. The original backup was kept.", e);
                        }
                    }
                };
                return work.run(bus, code -> capacities.optInt(code, 0));
            } finally { usb.close(); }
        }
    }

    private static String hash(byte[] data) throws java.security.NoSuchAlgorithmException {
        return CarthorLibrary.hex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
    }

    private void readDsSave() {
        selected = null;
        selectedBackup = null;
        readerTask("Identifying the game and save chip.", "DS save read stopped", () -> {
            backupDsSave(null, "");
        });
    }

    private void backupDsSave(DsCatalog game, String gameStatus) throws Exception {
        DsSaveReader.Save save;
        try {
            save = readDsSessionSave();
        } catch (DsSaveReader.NandDetected e) {
            backupNandSave(NandAction.BACKUP, game, gameStatus);
            return;
        }
        if (game != null) checkBackupCartridge(game, save.code, save.revision);
        String detail = save.data == null ? "This game has no cartridge save." : save.chip;
        String backupName = null;
        if (save.data != null) {
            String digest = hash(save.data);
            File backup = SessionSave.keepBackup(getFilesDir(), save.code, digest, save.data);
            backupName = backup.getName();
            try {
                CarthorLibrary lib = library();
                if (lib != null) {
                    String title = CarthorLibrary.title(save.code, save.title);
                    String file = lib.snapshot(backup, title);
                    detail += "\n" + save.data.length + " bytes verified · " + file;
                    if (game == null) {
                        try {
                            String stem = dsSessionStem(lib, save.code, save.title, save.revision);
                            lib.prepareWorking(getPreferences(0), backup, stem,
                                saveBaselineCode(save.code, save.title, save.revision, stem), digest, false);
                        } catch (IOException ex) {
                            detail += "\nWorking save: " + ex.getMessage();
                        }
                    }
                } else detail += "\nVerified in app storage. Export the save or set up the CARTHOR library.";
            } catch (IOException | SecurityException e) {
                detail += "\nBackup verified in app storage. Export it or choose the library folder again.";
            }
        }
        final DsSaveReader.Save result = save;
        final String validated = save.data != null && save.restoreSize == 0
            ? detail + "\nSave backup supported. Writing this save chip is unavailable." : detail;
        final String archive = backupName;
        runOnUiThread(() -> {
            selected = result;
            selectedBackup = archive;
            exportTitle = CarthorLibrary.title(result.code, result.title);
            showReaderDetail(status, gameStatus + validated);
            updateControls();
        });
    }

    private static void checkBackupCartridge(DsCatalog game, String code, int revision) throws IOException {
        if (!game.code.equals(code) || game.revision != revision)
            throw new IOException("The cartridge changed after the game backup. Reinsert the original cartridge.");
    }

    private enum NandAction { BACKUP, PREPARE, PLAY }

    private void backupNandSave(NandAction action, DsCatalog gameBackup, String gameStatus) throws IOException {
        boolean launch = action == NandAction.PLAY;
        File staged = File.createTempFile("ds-nand-", ".part", getFilesDir());
        try {
            DsNandBackup.Identity card;
            try (FileOutputStream file = new FileOutputStream(staged);
                    OutputStream out = new BufferedOutputStream(file)) {
                card = DsCartridgeDump.backupNand(usb, readTable("nds-reference-table.bin"),
                    readTable("twl-reference-table.bin"), out,
                    percent -> reportProgress("Verifying two NAND reads · " + percent + "%", percent, 100));
                out.flush();
                file.getFD().sync();
            }
            if (gameBackup != null) checkBackupCartridge(gameBackup, card.code, card.revision);
            String title = CarthorLibrary.title(card.code, card.title);
            File archive = SessionSave.keepNandBackup(getFilesDir(), card.code, staged);
            runOnUiThread(() -> {
                selectedBackup = archive.getName();
                exportTitle = title;
                updateControls();
            });
            String statusLine = "Verified NAND save in app storage. You can export it.";
            CarthorLibrary lib;
            try {
                lib = library();
                if (lib != null) {
                    String file = lib.snapshot(archive, title);
                    statusLine = "Verified NAND save in CARTHOR/DS/Saves\n" + file;
                }
            } catch (IOException | SecurityException ex) {
                lib = null;
            }
            statusLine += "\nWriting NAND saves is unavailable.";
            report(gameStatus + statusLine);
            if (gameBackup != null) return;
            if (lib == null) {
                if (launch) throw new IOException("The NAND backup was kept. Set up the CARTHOR library to play.");
                return;
            }
            if (!DsNandBackup.supportsMelonSave(card.code, archive.length())) {
                report(statusLine + "\nNo matching melonDS NAND save profile.");
                if (launch) throw new IOException("The NAND backup was kept. No matching melonDS NAND save profile.");
                return;
            }
            String stem = dsSessionStem(lib, card.code, card.title, card.revision);
            Uri game = launch ? cachedDsGameForPlay(lib, stem, card.code, card.revision) : null;
            if (launch && game == null) {
                stem = dumpGameForSession(lib, stem, card.code, card.revision);
                if (stem == null) return;
                game = EmulatorLibrary.gameUri(stem + ".nds");
            }
            if (action == NandAction.BACKUP && lib.findGame(stem) == null) return;
            String baselineCode = saveBaselineCode(card.code, card.title, card.revision, stem);
            String digest = CarthorLibrary.fileHash(archive);
            SessionSave.Result result = lib.prepareWorking(getPreferences(0), archive, stem, baselineCode, digest,
                action != NandAction.BACKUP);
            report(statusLine + "\n" + result.message);
            if (game != null) {
                if (result.playable()) launchCachedGame(game, true);
                else resolvePlaySaveConflict(lib, archive, stem, baselineCode, digest, result, game);
            }
        } finally { staged.delete(); }
    }

    private void backupDsGameAndSave() {
        selected = null;
        selectedBackup = null;
        readerTask("Reading the inserted DS game.", "DS game and save backup stopped", () -> {
            CarthorLibrary lib = library();
            DsCatalog game = readDsGame(lib, null, -1, null);
            if (game == null) return;
            String gameStatus;
            if (!game.catalogMatch) {
                String stem = CarthorLibrary.catalogMismatchStem(game.code, game.headerTitle, game.revision, game.sha1);
                runOnUiThread(() -> rememberDsGame(EmulatorLibrary.gameUri(stem + ".nds"), false));
                gameStatus = "Game saved in CARTHOR/DS/Games with a catalog mismatch.\n";
            } else {
                gameStatus = lib != null ? "Verified game saved in CARTHOR/DS/Games.\n"
                    : "Verified game cached in the reader.\n";
            }
            report(gameStatus + "Reading the cartridge save.");
            try {
                backupDsSave(game, gameStatus);
            } catch (Exception failure) {
                throw new IOException(gameStatus + failure.getMessage(), failure);
            }
        });
    }

    private void backupUncataloguedDsGame() {
        readerTask("Reading the DS dev cart.", "DS dev cart backup stopped", () -> {
            CarthorLibrary lib = library();
            if (lib == null) throw new IOException("Use Set up library to choose your CARTHOR folder first.");
            byte[] ntr = readTable("nds-reference-table.bin");
            byte[] twl = readTable("twl-reference-table.bin");
            File staged = File.createTempFile("ds-uncatalogued-", ".part", getCacheDir());
            try {
                DsCartridgeDump.readUncatalogued(usb, ntr, twl, 4096,
                    (mib, total) -> reportProgress("Reading DS dev cart 1 of 2 · " + mib + "/" + total + " MiB", mib, total),
                    (code, image) -> stageDevImage(image, staged));
                Uri game = verifyAndPublishDevGame(lib, staged, DsImage.checkUncatalogued(staged), ntr, twl);
                String name = lib.displayName(game);
                report("Verified backup saved in CARTHOR/DS/Games/Uncatalogued.\n" + name);
            } finally {
                staged.delete();
            }
        });
    }

    private static void stageDevImage(InputStream image, File staged) throws IOException {
        java.nio.file.Files.copy(image, staged.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private Uri verifyAndPublishDevGame(CarthorLibrary lib, File staged, byte[] header, byte[] ntr, byte[] twl)
            throws IOException {
        reportProgress("Reading DS dev cart 2 of 2 · verifying against the first read", 0, 100);
        byte[][] digest = new byte[1][];
        DsCartridgeDump.readUncatalogued(usb, ntr, twl, 512,
            (mib, total) -> reportProgress("Reading DS dev cart 2 of 2 · " + mib + "/" + total + " MiB", mib, total),
            (code, image) -> digest[0] = DsImage.verifySecondRead(staged, image));
        return lib.publishUncataloguedDsImage(staged, header, CarthorLibrary.hex(digest[0]), false);
    }

    private boolean playInsertedDevGame(CarthorLibrary lib) throws IOException {
        byte[] ntr = readTable("nds-reference-table.bin");
        byte[] twl = readTable("twl-reference-table.bin");
        File staged = File.createTempFile("ds-uncatalogued-", ".part", getCacheDir());
        try {
            if (!DsCartridgeDump.readDevForPlay(usb, ntr, twl, lib::hasUncataloguedHeader,
                    (mib, total) -> reportProgress("Reading DS dev cart · " + mib + "/" + total + " MiB", mib, total),
                    (code, image) -> stageDevImage(image, staged))) return false;
            byte[] header = DsImage.checkUncatalogued(staged);
            Uri game = lib.publishUncataloguedDsImage(staged, header, CarthorLibrary.fileHash(staged), true);
            if (game == null) game = verifyAndPublishDevGame(lib, staged, header, ntr, twl);
            report("Verified dev cart game ready. The cartridge was read-only.");
            launchDevGame(game, lib.displayName(game));
            return true;
        } finally {
            staged.delete();
        }
    }

    private byte[] readTable(String name) throws IOException {
        byte[] table = new byte[0x1048];
        try (DataInputStream in = new DataInputStream(getAssets().open(name))) { in.readFully(table); }
        return table;
    }

    private void prepareDsSession(boolean launch) {
        if (busy) return;
        if (refreshUsbConnection() == null) {
            if (launch) playLastDsGame();
            else showFailure("Could not prepare save", new IOException(CONNECT_SMS4));
            return;
        }
        String tree = getPreferences(0).getString("library", null);
        if (tree == null || !hasLibraryGrant(Uri.parse(tree))) {
            String guidance = tree == null
                ? "In the next screen, choose or create the CARTHOR folder in Documents and tap Use this folder."
                : "Select your CARTHOR folder again and tap Use this folder to restore access.";
            showReaderDetail(status, guidance);
            new AlertDialog.Builder(this).setTitle("Choose CARTHOR library").setMessage(guidance
                    + (launch ? " The cartridge backup and launch will continue after you select it."
                        : " Save preparation will continue after you select it."))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Choose folder", (dialog, which) ->
                    chooseLibrary(launch ? SET_UP_LIBRARY_AND_PLAY : SET_UP_LIBRARY_AND_PREPARE))
                .show();
            return;
        }
        if (launch) {
            selected = null;
            selectedBackup = null;
        }
        readerTask("Reading the inserted cartridge.", launch ? "Could not open DS game" : "Could not prepare save", () -> {
            CarthorLibrary lib = library();
            if (lib == null) throw new IOException("Use Set up library to choose your CARTHOR folder.");
            if (launch && playInsertedDevGame(lib)) return;
            DsSaveReader.Save live;
            try {
                live = readDsSessionSave();
            } catch (DsSaveReader.NandDetected e) {
                backupNandSave(launch ? NandAction.PLAY : NandAction.PREPARE, null, "");
                return;
            }
            String title = CarthorLibrary.title(live.code, live.title);
            runOnUiThread(() -> showInsertedCartridge(title, ""));
            String digest = live.data == null ? null : hash(live.data);
            File backup = digest == null ? null : SessionSave.keepBackup(getFilesDir(), live.code, digest, live.data);
            if (backup != null) runOnUiThread(() -> {
                selectedBackup = backup.getName();
                exportTitle = title;
            });
            String stem = dsSessionStem(lib, live.code, live.title, live.revision);
            Uri game = launch ? cachedDsGameForPlay(lib, stem, live.code, live.revision) : null;
            boolean newGame = launch && game == null;
            if (newGame) {
                stem = dumpGameForSession(lib, stem, live.code, live.revision);
                if (stem == null) return;
                game = EmulatorLibrary.gameUri(stem + ".nds");
                if (!live.matchesAfterGameRead(readDsSessionSave()))
                    throw new IOException("The cartridge or its save changed while backing up the game. Try again.");
            }
            if (game != null && backup != null && "VAAV".equals(live.code) && live.data.length == ArtAcademySave.SIZE) {
                report(acceptedDsDumpHash(stem) == null ? "Art Academy game and cartridge save verified."
                    : "Art Academy cartridge save verified. The game has a catalog mismatch.");
                showArtAcademyHandoff(game, stem);
                return;
            }
            if (live.data != null) {
                String baselineCode = saveBaselineCode(live.code, live.title, live.revision, stem);
                SessionSave.Result result = lib.prepareWorking(getPreferences(0), backup, stem, baselineCode, digest, true);
                if (!result.playable() && game != null)
                    resolvePlaySaveConflict(lib, backup, stem, baselineCode, digest, result, game);
                report(result.message);
                if (!result.playable()) return;
            } else report("This cartridge has no save chip.");
            if (game != null) launchCachedGame(game, live.data != null);
        });
    }

    private void showArtAcademyHandoff(Uri game, String stem) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            new AlertDialog.Builder(this).setTitle("Art Academy save ready")
                .setMessage("melonDS can show a save access error for this cartridge. For DeSmuME, export the .dsv "
                    + "with the same base name as the game and place it in your DeSmuME save folder.")
                .setNegativeButton("Open melonDS", (dialog, which) -> {
                    rememberDsGame(game, false);
                    openMelonDs(melonDsGameIntent(game));
                })
                .setPositiveButton("Export .dsv", (dialog, which) -> chooseSaveDestination(true, stem + ".dsv"))
                .show();
        });
    }

    private void resolvePlaySaveConflict(CarthorLibrary lib, File backup, String stem, String code, String digest,
            SessionSave.Result conflict, Uri game) {
        if (conflict.conflictingWorkingHash == null) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            new AlertDialog.Builder(this).setTitle("Use the cartridge save?")
                .setMessage("The cartridge and melonDS have different saves for " + stem +
                    ". CARTHOR will keep a copy of the melonDS save before using the cartridge save.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Use cartridge save", (dialog, which) ->
                    task("Preparing the cartridge save.", "Could not prepare save", () -> {
                        SessionSave.Result updated = lib.prepareWorking(getPreferences(0), backup, stem, code,
                            digest, true, conflict.conflictingWorkingHash);
                        if (!updated.playable()) throw new IOException(updated.message);
                        report(updated.message);
                        launchCachedGame(game, true);
                    }))
                .show();
        });
    }

    private DsSaveReader.Save readDsSessionSave() throws Exception {
        DsWork<DsSaveReader.Save> read = (bus, catalog) -> DsSaveReader.backup(bus, catalog,
            percent -> reportProgress("Verifying two save reads · " + percent + "%", percent, 100));
        try {
            return withDs(read);
        } catch (IOException e) {
            if (e.getMessage() == null || !e.getMessage().matches(
                    "(?i).*(incomplete SMS4|SMS4 command|Unsupported save chip|could not verify the infrared save|DS header did not pass its checksums|save reads differed).*"))
                throw e;
            report("Reopening the SMS4 and retrying the read.");
            return withDs(read);
        }
    }

    private String saveBaselineCode(String code, String title, int revision, String stem) {
        if (acceptedDsDumpHash(stem) != null) return stem;
        if (stem.equals(CarthorLibrary.title(code, title))) return code;
        return code + "-r" + revision;
    }

    private void chooseSaveExport() {
        if (selectedBackup == null || pendingExport != null) return;
        if (selectedBackup.startsWith("VAAV-")) {
            new AlertDialog.Builder(this).setTitle("Export Art Academy save")
                .setItems(new String[]{"Raw cartridge save (.sav)", "DeSmuME save (.dsv)"},
                    (dialog, choice) -> chooseSaveDestination(choice == 1))
                .setNegativeButton("Cancel", null).show();
            return;
        }
        chooseSaveDestination(false);
    }

    private void chooseSaveDestination(boolean desmume) {
        String stamp = new java.text.SimpleDateFormat("yyMMdd-HHmmss", java.util.Locale.ROOT).format(new java.util.Date());
        chooseSaveDestination(desmume, exportTitle + " " + stamp + (desmume ? ".dsv" : ".sav"));
    }

    private void chooseSaveDestination(boolean desmume, String name) {
        pendingExport = selectedBackup;
        pendingDesmumeExport = desmume;
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, name), 3);
        } catch (ActivityNotFoundException e) {
            pendingExport = null;
            pendingDesmumeExport = false;
            showFailure("Save export stopped", new IOException("Android's file picker is unavailable.", e));
        }
        updateControls();
    }

    private void chooseDsRestore() {
        if (busy) return;
        selected = null;
        refreshUsbConnection();
        String expectedReader = readerName;
        readerTask("Identifying the game and save chip.", "DS save selection stopped", () -> {
            DsSaveReader.Save live;
            try {
                live = readDsSessionSave();
            } catch (DsSaveReader.NandDetected e) {
                throw new IOException("Writing DS NAND saves is unavailable.", e);
            }
            if (live.data == null) throw new IOException("This game has no save chip.");
            if (live.restoreSize == 0) throw new IOException("Writing this DS save chip is unavailable.");
            runOnUiThread(() -> {
                selected = live;
            });
            report("Choose the save you want to write to this cartridge.");
        }, () -> {
            UsbDevice attached = refreshUsbConnection();
            if (attached == null || !attached.getDeviceName().equals(expectedReader) || selected == null) {
                selected = null;
                showFailure("DS save selection stopped", new IOException("The SMS4 connection changed. Tap the action again."));
                return;
            }
            try {
                startActivityForResult(saveDocument(), 2);
            } catch (android.content.ActivityNotFoundException e) {
                showFailure("DS save selection stopped", new IOException("Android's file picker is unavailable.", e));
            }
        });
    }

    private void confirmRestore(Uri file) {
        DsSaveReader.Save expected = selected;
        if (expected == null || expected.restoreSize == 0) {
            notice("Read a supported cartridge before writing a save.");
            return;
        }
        String title = CarthorLibrary.title(expected.code, expected.title);
        task("Checking the selected save.", "DS save selection stopped", () -> {
            byte[] replacement = readDsReplacement(file, expected);
            DsSaveReader.checkSaveContent(expected.code, replacement);
            boolean knownBackup = SessionSave.checkRestoreSource(
                getFilesDir(), expected.code, hash(replacement), replacement);
            CarthorLibrary lib = library();
            String owner = lib == null ? null : lib.workingSaveOwner(getPreferences(0), file);
            if (owner != null && !expected.code.equals(owner))
                throw new IOException("This is the melonDS working save for " + owner + ". Choose a save for " + expected.code + ".");
            String match;
            if (knownBackup) match = "Matches a CARTHOR backup for this game.";
            else if (owner != null) match = "This is the melonDS working save for this game.";
            else match = "CARTHOR can’t identify the game from this file. Confirm it belongs to " + title + ".";
            String description = saveDisplayName(file) + "\n\n" + match;
            boolean needsAcknowledgment = !knownBackup && owner == null;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                AlertDialog.Builder confirmation = new AlertDialog.Builder(this).setTitle("Write save to " + title + "?")
                    .setMessage(description + "\n\nCARTHOR will keep the current save and verify the write.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Write save", (dialog, which) -> writeDsSave(expected, replacement, title));
                if (needsAcknowledgment) {
                    CheckBox acknowledgment = new CheckBox(this);
                    acknowledgment.setText("I verified this save belongs to " + title + ".");
                    FrameLayout content = new FrameLayout(this);
                    content.setPadding(dp(20), 0, dp(20), 0);
                    content.addView(acknowledgment);
                    AlertDialog dialog = confirmation.setView(content).show();
                    Button write = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                    write.setEnabled(false);
                    acknowledgment.setOnCheckedChangeListener((button, checked) -> write.setEnabled(checked));
                } else confirmation.show();
            });
        });
    }

    private String saveDisplayName(Uri file) {
        try (android.database.Cursor cursor = getContentResolver().query(file,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null)
                return cursor.getString(0).replaceAll("[\\p{Cntrl}]", " ");
        } catch (RuntimeException ignored) {
            // Some providers allow file reads but omit display metadata.
        }
        return "Selected save file";
    }

    private byte[] readDsReplacement(Uri file, DsSaveReader.Save expected) throws IOException {
        try (InputStream source = getContentResolver().openInputStream(file)) {
            if (source == null) throw new IOException("Cannot open the selected save.");
            DataInputStream in = new DataInputStream(source);
            if ("VAAV".equals(expected.code) && expected.data.length == ArtAcademySave.SIZE)
                return ArtAcademySave.readReplacement(in);
            byte[] replacement = new byte[expected.data.length];
            try { in.readFully(replacement); }
            catch (EOFException e) { throw new IOException("The selected save file is too short.", e); }
            if (in.read() != -1) throw new IOException("The selected save file is too large.");
            return replacement;
        }
    }

    private void writeDsSave(DsSaveReader.Save expected, byte[] replacement, String title) {
        selected = null;
        readerTask("Checking the original cartridge save.", "DS save write stopped", () -> {
            CarthorLibrary lib = library();
            if (lib == null) throw new IOException("Set up the CARTHOR library before writing a save.");
            String[] archivedFile = new String[1];
            boolean changed;
            try {
                changed = withDs((bus, catalog) -> DsSaveReader.restore(bus, catalog, expected, replacement,
                    original -> {
                        try {
                            File backup = SessionSave.keepBackup(getFilesDir(), expected.code, hash(original), original);
                            runOnUiThread(() -> {
                                selectedBackup = backup.getName();
                                exportTitle = title;
                            });
                            archivedFile[0] = lib.snapshot(backup, title);
                        } catch (java.security.NoSuchAlgorithmException impossible) {
                            throw new AssertionError(impossible);
                        }
                    }, percent -> reportProgress("Writing DS save · " + percent + "%", percent, 100)));
            } catch (IOException e) {
                if (archivedFile[0] == null) throw e;
                throw new IOException(e.getMessage() + "\n\nPre-write backup in CARTHOR/DS/Saves\n" +
                    archivedFile[0] + "\nReconnect the same cartridge and read it before trying another write.", e);
            }
            report(changed ? "Save written and verified. The previous save is in CARTHOR/DS/Saves."
                : "The cartridge already matches that save file.");
        });
    }

    private void confirmCtrRestore(Uri file) {
        task("Checking the selected 3DS backup.", "3DS save selection stopped", () -> {
            byte[] buffer = new byte[CtrSaveBackup.ULTRA_MOON_SAVE_SIZE + 1];
            int length = 0;
            try (InputStream source = getContentResolver().openInputStream(file)) {
                if (source == null) throw new IOException("Cannot open the selected backup.");
                while (length < buffer.length) {
                    int count = source.read(buffer, length, buffer.length - length);
                    if (count == -1) break;
                    length += count;
                }
            }
            String id = CarthorLibrary.hex(CtrSaveBackup.restoreCardId(length)).toUpperCase(java.util.Locale.ROOT);
            byte[] replacement = java.util.Arrays.copyOf(buffer, length);
            String game;
            switch (length) {
                case CtrSaveBackup.PILOTWINGS_SAVE_SIZE: game = "Pilotwings Resort"; break;
                case CtrSaveBackup.ULTRA_MOON_SAVE_SIZE: game = "Pokémon Ultra Moon"; break;
                default: game = "Mario Kart 7 JP"; break;
            }
            String reference = "CARD1-" + id + "-" + hash(replacement) + ".sav";
            try {
                if (!java.util.Arrays.equals(replacement, SessionSave.readBackup(getFilesDir(), reference)))
                    throw new IOException("The selected backup differs from the verified copy.");
            } catch (IOException e) {
                throw new IOException("Choose a save already backed up by CARTHOR for this cartridge profile.", e);
            }
            String displayName = saveDisplayName(file);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this).setTitle("Write save to " + game + "?")
                    .setMessage(displayName + "\n\nCARTHOR matched this backup to the supported cartridge profile. " +
                        "Confirm you’re using the same physical copy that made the backup. " +
                        "CARTHOR will keep the current save and verify the write.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Write save", (dialog, which) -> writeCtrSave(replacement, id, game))
                    .show();
            });
        });
    }

    private void writeCtrSave(byte[] replacement, String id, String game) {
        writeCtrSave(replacement, id, game, null);
    }

    private void writeCtrSave(byte[] replacement, String id, String game, CtrSaveBackup.SaveBinding binding) {
        readerTask("Checking the 3DS cartridge and backup.", "3DS save restore stopped", () -> {
            String title = game + " pre-restore";
            String[] archived = {"in app storage. Tap Export DS / 3DS save to save a copy."};
            boolean changed = CtrSaveBackup.restore(usb, replacement, binding, original -> {
                File backup = SessionSave.keepCard1Backup(getFilesDir(), id, hash(original.data), original.data);
                runOnUiThread(() -> {
                    selected = null;
                    selectedBackup = backup.getName();
                    exportTitle = title;
                });
                try {
                    CarthorLibrary lib = library();
                    if (lib != null) archived[0] = "in CARTHOR/3DS/Saves.\n" + lib.snapshot(lib.ctrSaves, backup, title);
                } catch (IOException | SecurityException ignored) {
                    // The verified private backup remains available through Export DS / 3DS save.
                }
            }, percent -> reportProgress("Restoring 3DS save · " + percent + "%", percent, 100));
            report(changed ? "3DS save restored and verified. Original kept " + archived[0]
                : "The 3DS cartridge already matches that backup.");
        });
    }


    private static String acceptedDsDumpKey(String code, int revision) {
        return "acceptedDsDump/" + code + "/" + revision;
    }

    private String acceptedDsDumpHash(String stem) {
        return getPreferences(0).getString("acceptedDsDumpHash/" + stem, null);
    }

    private String dsSessionStem(CarthorLibrary lib, String code, String title, int revision) throws IOException {
        String stem = lib.workingTitle(code, title, revision);
        if (lib.findGame(stem) != null) return stem;
        String accepted = getPreferences(0).getString(acceptedDsDumpKey(code, revision), null);
        return accepted != null && lib.findGame(accepted) != null ? accepted : stem;
    }

    private Uri cachedDsGameForPlay(CarthorLibrary lib, String stem, String code, int revision) throws IOException {
        if (lib != null) {
            Uri shared = lib.findGame(stem);
            if (shared == null) return null;
            String acceptedHash = acceptedDsDumpHash(stem);
            if (acceptedHash != null) {
                lib.verifyAcceptedDsDump(shared, acceptedHash);
                return EmulatorLibrary.gameUri(stem + ".nds");
            }
            try (InputStream in = getContentResolver().openInputStream(shared);
                    InputStream catalog = getAssets().open("nds-checksums.bin")) {
                if (in == null) throw new IOException("Cannot open game.");
                DsCatalog match = DsCatalog.verify(catalog, in, null);
                if (!code.equals(match.code) || revision != match.revision)
                    throw new IOException("The cached game code or revision differs from the cartridge.");
            }
            return EmulatorLibrary.gameUri(stem + ".nds");
        }
        if (!"IPGJ".equals(code) || revision != 0) throw new IOException("Set up the CARTHOR library first.");
        if (!GameCache.game(getFilesDir()).isFile()) return null;
        try (InputStream in = new FileInputStream(GameCache.game(getFilesDir()))) { GameCache.verifyStream(in, null); }
        Uri tree = android.provider.DocumentsContract.buildTreeDocumentUri("com.kouzex.thorsms4.saves", "saves");
        return android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, GameCache.NAME);
    }

    private String dumpGameForSession(CarthorLibrary lib, String stem, String code, int revision) throws IOException {
        if (lib == null) throw new IOException("Set up the CARTHOR library before playing a new cartridge.");
        report("This game is new to the library. Reading it from the cartridge.");
        DsCatalog game = readDsGame(lib, code, revision, stem);
        if (game == null) return null;
        String saved = game.catalogMatch ? stem
            : CarthorLibrary.catalogMismatchStem(game.code, game.headerTitle, game.revision, game.sha1);
        if (lib.findGame(saved) == null) throw new IOException("Could not open the game in the CARTHOR library.");
        return saved;
    }

    private DsCatalog readDsGame(CarthorLibrary lib, String code, int revision, String stem)
            throws IOException {
        byte[] table = readTable("nds-reference-table.bin");
        byte[] twlTable = readTable("twl-reference-table.bin");
        File staged = File.createTempFile("ds-read-", ".part", getCacheDir());
        try {
            DsCatalog match = DsCatalog.readForBackup(staged, () -> getAssets().open("nds-checksums.bin"),
                (pageSize, check) -> DsCartridgeDump.run(usb, table, twlTable, pageSize,
                    (mib, total) -> reportProgress("Reading DS game · " + mib + "/" + total + " MiB", mib, total),
                    (inserted, image) -> {
                        if (code != null && !code.equals(inserted))
                            throw new IOException("The cartridge changed. Reinsert the game and try again.");
                        if (lib == null && !"IPGJ".equals(inserted))
                            throw new IOException("Set up the CARTHOR library first.");
                        check.accept(inserted, image);
                    }),
                () -> report("Checksum mismatch. Retrying the game read with smaller transfers."),
                () -> report("Checking for a single-bit read error against the catalog."));
            if (!match.catalogMatch) {
                if (code != null) checkBackupCartridge(match, code, revision);
                if (lib == null) throw new IOException("Set up the CARTHOR library to keep a game with a catalog mismatch.");
                if (!confirmDsCatalogMismatch(match)) {
                    report("Game dump discarded.");
                    return null;
                }
                String saved = lib.publishDsCatalogMismatch(staged, match);
                getPreferences(0).edit().putString(acceptedDsDumpKey(match.code, match.revision), saved)
                    .putString("acceptedDsDumpHash/" + saved, match.sha1).apply();
            } else if (lib != null) {
                lib.publishVerifiedDsImage(staged, match, code, revision, stem);
            } else {
                try (InputStream image = new BufferedInputStream(new FileInputStream(staged))) {
                    GameCache.importGame(getFilesDir(), image);
                }
            }
            return match;
        } finally {
            staged.delete();
        }
    }

    private boolean confirmDsCatalogMismatch(DsCatalog image) throws IOException {
        String title = CarthorLibrary.title(image.code, image.headerTitle);
        return awaitDumpDecision("DS game catalog mismatch", title + "\n\nThe completed dump differs from CARTHOR’s DS catalog. "
            + "This could be a cartridge variant or a read error. The game may fail to boot or play correctly. "
            + "Continue to keep this dump in your library.", null) >= 0;
    }

    private int chooseUncataloguedGbaSize(String title) throws IOException {
        String[] labels = {"32 MiB (full standard range)", "16 MiB", "8 MiB", "4 MiB", "2 MiB", "1 MiB", "512 KiB", "256 KiB"};
        int choice = awaitDumpDecision("GBA game missing from catalog", title + "\n\nCARTHOR can’t confirm the ROM size. "
            + "Select the size if you know it, or read the full standard range. A full-range dump may include extra data "
            + "after the game, and the result may fail to boot or play correctly.", labels);
        return choice < 0 ? 0 : (32 * 1024 * 1024) >> choice;
    }

    private int awaitDumpDecision(String title, String message, String[] options) throws IOException {
        report(title);
        java.util.concurrent.CountDownLatch dismissed = new java.util.concurrent.CountDownLatch(1);
        int[] accepted = {-1};
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                dismissed.countDown();
                return;
            }
            AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(title);
            Spinner size = options == null ? null : new Spinner(this);
            if (size == null) {
                builder.setMessage(message);
            } else {
                LinearLayout content = new LinearLayout(this);
                content.setOrientation(LinearLayout.VERTICAL);
                int padding = (int) (24 * getResources().getDisplayMetrics().density);
                content.setPadding(padding, padding / 2, padding, 0);
                TextView description = new TextView(this);
                description.setText(message);
                content.addView(description);
                ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, options);
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                size.setAdapter(adapter);
                size.setContentDescription("GBA ROM size");
                content.addView(size);
                builder.setView(content);
            }
            dumpWarningDialog = builder
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue anyway", (dialog, which) -> accepted[0] = size == null ? 0 : size.getSelectedItemPosition())
                .setOnDismissListener(dialog -> {
                    dumpWarningDialog = null;
                    dismissed.countDown();
                }).show();
        });
        try {
            dismissed.await();
            return accepted[0];
        } catch (InterruptedException e) {
            runOnUiThread(() -> { if (dumpWarningDialog != null) dumpWarningDialog.dismiss(); });
            Thread.currentThread().interrupt();
            throw new IOException("Game backup interrupted.", e);
        }
    }

    private void playLastDsGame() {
        String stem = getPreferences(0).getString("lastDsGame", null);
        if (stem == null) {
            showFailure("Could not open DS game", new IOException(NO_OFFLINE_GAME));
            return;
        }
        boolean hasWorkingSave = getPreferences(0).getBoolean("lastDsGameHasSave", false);
        task("Opening " + stem + " from the library.", "Could not open DS game", () -> {
            CarthorLibrary lib = library();
            if (getPreferences(0).getBoolean("lastDsGameIsDev", false)) {
                Uri game = lib == null ? null : lib.findUncataloguedGame(stem + ".nds");
                if (game != null) {
                    report("Dev cart backup ready from the CARTHOR library.");
                    launchDevGame(game, stem + ".nds");
                    return;
                }
            }
            Uri shared = lib == null ? null : lib.findGame(stem);
            if (shared == null)
                throw new IOException("The last game is no longer available in the CARTHOR library. "
                    + "Reconnect the SMS4 or use Open DS game to pick a copy.");
            String acceptedHash = acceptedDsDumpHash(stem);
            if (acceptedHash != null) lib.verifyAcceptedDsDump(shared, acceptedHash);
            report(acceptedHash == null ? "Game ready from the CARTHOR library."
                : "Game ready from the CARTHOR library with a catalog mismatch.");
            launchCachedGame(EmulatorLibrary.gameUri(stem + ".nds"), hasWorkingSave);
        });
    }

    private void launchDevGame(Uri game, String filename) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            String stem = filename.substring(0, filename.length() - 4);
            getPreferences(0).edit().putString("lastDsGame", stem).putBoolean("lastDsGameIsDev", true)
                .putBoolean("lastDsGameHasSave", false).apply();
            refreshLibraryLabels();
            openMelonDs(melonDsGameIntent(game));
        });
    }

    private void rememberDsGame(Uri game, boolean hasWorkingSave) {
        if (!EmulatorLibrary.AUTHORITY.equals(game.getAuthority())) return;
        String name;
        try {
            name = EmulatorLibrary.name(android.provider.DocumentsContract.getDocumentId(game));
        } catch (IOException | IllegalArgumentException e) {
            return;
        }
        if (!name.endsWith(".nds")) return;
        String stem = name.substring(0, name.length() - 4);
        getPreferences(0).edit().putString("lastDsGame", stem)
            .putBoolean("lastDsGameHasSave", hasWorkingSave).remove("lastDsGameIsDev").apply();
        refreshLibraryLabels();
    }

    private void launchCachedGame(Uri game, boolean hasWorkingSave) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            rememberDsGame(game, hasWorkingSave);
            boolean indexed = EmulatorLibrary.melonDsOpenedSave(this, game);
            if (!indexed && launchUnindexedBetaGame(game)) return;
            if (hasWorkingSave && !indexed) {
                new AlertDialog.Builder(this).setTitle("Game and save ready")
                    .setMessage("In melonDS, add CARTHOR DS Library to your ROM folders if needed. "
                        + "Choose Refresh ROM list and open the game from that library to use its cartridge save.")
                    .setNegativeButton("Later", null)
                    .setPositiveButton("Open melonDS", (dialog, which) -> openMelonDs(new Intent(Intent.ACTION_MAIN)
                        .setClassName(EmulatorLibrary.MELONDS_PACKAGE, "me.magnum.melonds.ui.romlist.RomListActivity")))
                    .show();
                return;
            }
            openMelonDs(melonDsGameIntent(game));
        });
    }

    private boolean launchUnindexedBetaGame(Uri game) {
        if (!EmulatorLibrary.AUTHORITY.equals(game.getAuthority())) return false;
        String filename;
        try {
            android.content.pm.PackageInfo melon = getPackageManager().getPackageInfo(EmulatorLibrary.MELONDS_PACKAGE, 0);
            if (melon.versionCode != 37 || !"Beta 1.10.0 GH".equals(melon.versionName)) return false;
            if (!"579c5dfb261cd72e676faa333f8a3230f29adf8ddb497d3fbc11eca644746913"
                    .equals(CarthorLibrary.fileHash(new File(melon.applicationInfo.sourceDir)))) return false;
            filename = EmulatorLibrary.name(android.provider.DocumentsContract.getDocumentId(game));
        } catch (android.content.pm.PackageManager.NameNotFoundException | IOException | IllegalArgumentException e) {
            return false;
        }
        if (!filename.endsWith(".nds")) return false;
        Uri parent = EmulatorLibrary.playTree(filename);
        Uri rom = EmulatorLibrary.playGame(parent, filename);
        Intent intent = new Intent(Intent.ACTION_VIEW, rom).setClassName(EmulatorLibrary.MELONDS_PACKAGE,
            "me.magnum.melonds.ui.emulator.EmulatorActivity");
        intent.putExtra("rom", new f7.f(filename, rom.toString(), parent.toString()));
        intent.setClipData(ClipData.newRawUri("CARTHOR game and save", parent));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        openMelonDs(intent);
        return true;
    }

    private Intent melonDsGameIntent(Uri game) {
        Intent play = new Intent(Intent.ACTION_VIEW, game).setClassName(EmulatorLibrary.MELONDS_PACKAGE,
            "me.magnum.melonds.ui.emulator.EmulatorActivity");
        play.putExtra("uri", game.toString()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // Stable melonDS can identify an indexed ROM by the path behind the document descriptor.
        try (android.os.ParcelFileDescriptor handle = getContentResolver().openFileDescriptor(game, "r")) {
            if (handle != null) {
                String path = android.system.Os.readlink("/proc/self/fd/" + handle.getFd());
                if (path.startsWith("/storage/") || path.startsWith("/mnt/")) play.putExtra("PATH", path);
            }
        } catch (IOException | android.system.ErrnoException | SecurityException ignored) {
            // Providers that do not expose a filesystem path can still support URI launch.
        }
        return play;
    }

    private void openMelonDs(Intent intent) {
        try { startActivity(intent); }
        catch (ActivityNotFoundException e) {
            showFailure("Could not open DS game", new IOException("Install melonDS to launch this game.", e));
        } catch (SecurityException e) {
            showFailure("Could not open DS game", new IOException(
                "Android denied the launch. In melonDS, open the game from CARTHOR DS Library.", e));
        }
    }
    protected void onActivityResult(int request,int result,Intent intent){
        super.onActivityResult(request,result,intent);
        Uri file=result==RESULT_OK && intent!=null ? intent.getData() : null;
        boolean resumeDs = request == SET_UP_LIBRARY_AND_PLAY || request == SET_UP_LIBRARY_AND_PREPARE;
        boolean resumeGb = request == SET_UP_LIBRARY_AND_GBFLASH;
        String gbAction = resumeGb ? pendingGbAction : null;
        if (resumeGb) pendingGbAction = null;
        if ((request == SET_UP_LIBRARY || resumeDs || resumeGb || request == SET_UP_LIBRARY_AND_AZAHAR) && file != null)
            task("Setting up CARTHOR folders.", "Library setup stopped", () -> {
            synchronized(Main.this){
                    getContentResolver().takePersistableUriPermission(file,intent.getFlags() &
                        (Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
                    CarthorLibrary lib=new CarthorLibrary(this,file);
                    String title=CarthorLibrary.title("IPGJ","");
                    File cached=GameCache.game(getFilesDir());
                    if(cached.isFile())lib.publish(lib.games,cached,title+".nds",true);
                    File save=new File(new File(getFilesDir(),"session-saves"),"IPGJ.sav");
                    if(save.isFile())lib.publish(lib.saves,save,title+".sav",false);
                    getPreferences(0).edit().putString("library",file.toString())
                        .putString("gamesFolder",lib.games.toString()).putString("savesFolder",lib.saves.toString()).apply();
                    report(resumeDs ? "Library ready. Add CARTHOR DS Library to your melonDS ROM folders."
                        : "CARTHOR library ready.");
            }
        }, resumeDs ? () -> prepareDsSession(request == SET_UP_LIBRARY_AND_PLAY)
            : gbAction != null ? () -> chooseGbAction(gbAction)
            : request == SET_UP_LIBRARY_AND_AZAHAR ? this::chooseAzaharSave : null);
        if (resumeDs && file == null) {
            String tree = getPreferences(0).getString("library", null);
            report(tree == null ? "Use Set up library to choose the CARTHOR folder."
                : "Select your CARTHOR folder again to restore access.");
        }
        if(request==2 && file!=null)confirmRestore(file);
        if(request==3){
            String backup = pendingExport;
            boolean desmume = pendingDesmumeExport;
            pendingExport = null;
            pendingDesmumeExport = false;
            updateControls();
            if(file!=null && backup!=null) task("Exporting the save.", "Save export stopped", () -> {
                File nand = backup.startsWith("NAND-") ? SessionSave.verifiedNandBackup(getFilesDir(), backup) : null;
                byte[] bytes = nand == null ? SessionSave.readBackup(getFilesDir(), backup) : null;
                try(OutputStream out=getContentResolver().openOutputStream(file,"wt")){
                    if (out == null) throw new IOException("Android could not open the destination. Choose another folder.");
                    if (nand != null) java.nio.file.Files.copy(nand.toPath(), out);
                    else if (desmume) ArtAcademySave.writeDesmume(out, bytes);
                    else out.write(bytes);
                }
                report("Save exported.");
            });
        }
        if(request==IMPORT_CTR_RESTORE && file!=null)confirmCtrRestore(file);
        if (request == CHOOSE_GB_SAVE && file != null) runGbAction("confirm", file, null);
        if (request == SET_UP_RETROARCH_SAVES) {
            Uri game = pendingRetroArchGame, save = pendingRetroArchSave;
            pendingRetroArchGame = null;
            pendingRetroArchSave = null;
            if (file != null) {
                try {
                    int flags = intent.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    getContentResolver().takePersistableUriPermission(file, flags);
                    if (!hasLibraryGrant(file)) throw new IOException("Choose a RetroArch save folder with write access.");
                    getPreferences(0).edit().putString("gbRetroArchSaves", file.toString()).apply();
                    if (game != null) openGbGame(game, save);
                    else report("RetroArch save folder ready.");
                } catch (IOException | SecurityException e) {
                    showFailure("RetroArch save folder setup stopped", e);
                }
            }
        }
        if(request==PREPARE_AZAHAR && file!=null)prepareAzaharSave(file);
        if(request==IMPORT_BOOT_ROM && file!=null)importCtrBootRom(file);
        if (request == CHOOSE_AZAHAR_GAME_IMAGE && file != null) {
            pendingAzaharGame = file;
            chooseAzaharWriteInput(Intent.ACTION_OPEN_DOCUMENT_TREE, CHOOSE_AZAHAR_EDITS);
        }
        if (request == CHOOSE_AZAHAR_EDITS) {
            Uri game = pendingAzaharGame;
            pendingAzaharGame = null;
            if (game != null && file != null) prepareAzaharWrite(game, file);
        }
        if (request == 1 && file != null) openMelonDs(melonDsGameIntent(file));
    }
}





