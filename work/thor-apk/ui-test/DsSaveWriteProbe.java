package com.kouzex.thorsms4;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;

/** Tests an explicitly identified, archived donor and verifies the original again. */
public final class DsSaveWriteProbe extends Instrumentation {
    private static final int SECTOR = 0x10000;
    private static final int PAGE = 0x100;
    private String sha;
    private String code;
    private byte[] chip;
    private int saveSize;
    private int writeBlock;
    private boolean eeprom;
    private boolean recoverArtAcademy;
    private boolean artAcademy4k;
    private boolean production;
    private boolean bandBrothers;
    private boolean recoverBandBrothers;
    private String candidate;
    private boolean writeCandidate;
    private int flag;
    private Context context;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        sha = args.getString("sha", "");
        flag = Integer.parseInt(args.getString("flag", "7"));
        code = args.getString("code", "AD3E");
        recoverArtAcademy = Boolean.parseBoolean(args.getString("recoverArtAcademy", "false"));
        artAcademy4k = recoverArtAcademy || Boolean.parseBoolean(args.getString("artAcademy4k", "false"));
        production = Boolean.parseBoolean(args.getString("production", "false"));
        candidate = args.getString("candidate", args.getString("candidate128", ""));
        writeCandidate = Boolean.parseBoolean(args.getString("writeCandidate", "false"));
        recoverBandBrothers = Boolean.parseBoolean(args.getString("recoverBandBrothers", "false"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        boolean passed = false;
        try {
            if (!sha.matches("[a-f0-9]{64}") || (flag != 1 && flag != 7 && flag != 15))
                throw new IOException("Supply the verified donor save hash and a supported test flag.");
            if (!candidate.isEmpty()) {
                if (!code.matches("[A-Z0-9]{4}") || production || artAcademy4k ||
                        (!"macronix".equals(candidate) && !"explorers-of-sky".equals(candidate) &&
                            !"alternate-1m".equals(candidate)) ||
                        ("explorers-of-sky".equals(candidate) && !code.matches("C2S[EJP]")))
                    throw new IOException("Select a matching candidate and cartridge code.");
                saveSize = "alternate-1m".equals(candidate) ? 1024 * 1024 : 128 * 1024;
                writeBlock = "alternate-1m".equals(candidate) ? SECTOR : "macronix".equals(candidate) ? 4096 : 16384;
            } else if ("AXBJ".equals(code)) {
                bandBrothers = true;
                saveSize = 8 * 1024 * 1024;
                writeBlock = SECTOR;
                if (flag != 1 && !(flag == 7 && recoverBandBrothers))
                    throw new IOException("Select standard M25P64 write mode or an exact-image recovery.");
            } else if ("AD3E".equals(code)) {
                chip = new byte[]{0x62, 0x16, 0, 0, 0, 0x62, 0x16, 0, 3};
                saveSize = 4 * SECTOR;
                writeBlock = SECTOR;
            } else if ("VAAV".equals(code)) {
                chip = new byte[]{(byte) 0xc2, 0x20, 0x17, 0, 0, (byte) 0xc2, 0x20, 0x17, 3};
                saveSize = 128 * SECTOR;
                writeBlock = SECTOR;
            } else if ("YBNP".equals(code)) {
                chip = new byte[]{0x20, 0x40, 0x14, 0, 0, 0x20, 0x40, 0x14, 3};
                saveSize = 16 * SECTOR;
                writeBlock = SECTOR;
                if (flag != 1) throw new IOException("Select standard M45PE80 write mode.");
            } else if (code.matches("ALW[EPUXYZ]|AQ4[EP]|VT4V|A5FJ|C3JP|BH2P|CMOJ")) {
                eeprom = true;
                saveSize = code.matches("ALW[EPUXYZ]|AQ4[EP]") ? 512 : 65536;
                writeBlock = saveSize == 512 ? 512 : 16384;
                if (flag != 1) throw new IOException("Select standard EEPROM write mode.");
            } else throw new IOException("The game code is outside the supported test profiles.");
            if (artAcademy4k && (!"VAAV".equals(code) || flag != 7))
                throw new IOException("Select the Art Academy 4 KiB test profile.");
            if (production && !"YBNP".equals(code) && !eeprom)
                throw new IOException("Select a verified production profile for this test.");
            if (recoverBandBrothers && (!bandBrothers || !writeCandidate))
                throw new IOException("Select the authorized M25P64 recovery test.");
            context = getTargetContext();
            byte[] original;
            if (candidate.isEmpty()) {
                original = SessionSave.readBackup(context.getFilesDir(), code + "-" + sha + ".sav");
            } else {
                File external = context.getExternalFilesDir(null);
                if (external == null) throw new IOException("App external storage is unavailable.");
                File reference = new File(external, "reference-" + code + ".sav");
                if (!reference.isFile() || reference.length() != saveSize)
                    throw new IOException("Supply the independent " + saveSize / 1024 + " KiB reference " + reference.getName() + ".");
                original = Files.readAllBytes(reference.toPath());
            }
            if (original.length != saveSize || !sha.equals(hash(original)))
                throw new IOException("The donor reference did not match its requested hash.");
            if (artAcademy4k) writeBlock = 4096;
            progress("Verifying the live donor save against the archive.");
            DsSaveReader.Save live = read();
            if (!candidate.isEmpty()) {
                if (!Arrays.equals(original, live.data))
                    throw new IOException("The live save differs from the independent reference.");
                SessionSave.keepBackup(context.getFilesDir(), code, sha, original);
                if (!writeCandidate) {
                    result.putString("verification", "The live save matches the independent reference. No write issued.");
                    passed = true;
                    return;
                }
            }
            int testByte = eeprom ? original.length - 1
                : lastErasedRange(original, !candidate.isEmpty() || "VAAV".equals(code) || "YBNP".equals(code)
                    ? (artAcademy4k ? SECTOR : writeBlock) : PAGE);
            if (testByte < 0) throw new IOException("No erased test range was found in the donor save.");
            if (recoverArtAcademy) {
                byte[] expected = original.clone();
                expected[testByte] ^= 1;
                if (Arrays.equals(live.data, original)) {
                    result.putString("verification", "The live save already matches the verified original.");
                    passed = true;
                    return;
                }
                if (!Arrays.equals(live.data, expected))
                    throw new IOException("The live save is neither the original nor the exact test image.");
                progress("Trying the 4 KiB erase operation on the original Art Academy test block.");
                IOException recoveryFailure = attemptWrite(live, testByte, original);
                DsSaveReader.Save recovered = readAgain();
                result.putString("recovered_sha256", hash(recovered.data));
                if (!Arrays.equals(recovered.data, original))
                    throw new IOException("The recovery operation did not reproduce the original.", recoveryFailure);
                result.putString("verification", "The full Art Academy save matches the original archive.");
                passed = true;
                return;
            }
            if (bandBrothers) {
                testByte = firstErasedSectorInFirstBank(original);
                if (testByte < 0) throw new IOException("No erased M25P64 sector in the first bank.");
            }
            int address = testByte / writeBlock * writeBlock;
            result.putString("test_byte", Integer.toHexString(testByte));
            byte[] changed = original.clone();
            changed[testByte] ^= 1;
            if (recoverBandBrothers) {
                if (!Arrays.equals(live.data, original)) {
                    if (!Arrays.equals(live.data, changed))
                        throw new IOException("The AXBJ save matches neither the archive nor the exact test image.");
                    progress("Trying the M25P64 sector erase with the alternate SMS4 timing.");
                    IOException recoveryFailure = attemptWrite(live, address, original);
                    progress("Reading the full AXBJ save after recovery.");
                    DsSaveReader.Save recovered = readAgain();
                    result.putString("recovered_sha256", hash(recovered.data));
                    if (!Arrays.equals(recovered.data, original))
                        throw new IOException("Could not verify the recovered AXBJ save.", recoveryFailure);
                }
                result.putString("verification", "The AXBJ save matches the verified original.");
                passed = true;
                return;
            }
            if (!Arrays.equals(original, live.data))
                throw new IOException("The donor save differs from the archive.");
            if (bandBrothers && !writeCandidate) {
                result.putString("verification", "The AXBJ save matches the verified original. No write issued.");
                passed = true;
                return;
            }
            progress("Writing the test sector.");
            IOException writeFailure = attemptWrite(live, address, changed);
            progress("Verifying the donor after the test write.");
            DsSaveReader.Save after = readAgain();
            result.putString("after_sha256", hash(after.data));
            if (Arrays.equals(after.data, original))
                throw new IOException("The donor is unchanged. The candidate write did not take effect.", writeFailure);
            byte[] withoutTarget = after.data.clone();
            System.arraycopy(original, address, withoutTarget, address, writeBlock);
            if (!Arrays.equals(withoutTarget, original))
                throw new IOException("The donor changed outside the targeted sector. The verified archive was retained.", writeFailure);
            progress("Returning the test sector to its original contents.");
            IOException recoveryFailure = attemptWrite(after, address, original);
            progress("Verifying the complete original save again.");
            DsSaveReader.Save recovered = readAgain();
            result.putString("recovered_sha256", hash(recovered.data));
            if (!Arrays.equals(recovered.data, original))
                throw new IOException("Could not verify the original donor save after writing it back.", recoveryFailure);
            if (!Arrays.equals(after.data, changed))
                throw new IOException("The test pattern differed. The original donor save was verified after recovery.", writeFailure);
            result.putString("verification", "A single changed byte verified, then the full original donor save verified.");
            passed = true;
        } catch (Exception e) {
            result.putString("error", e.toString());
            if (e.getCause() != null) result.putString("cause", e.getCause().toString());
        } finally {
            finish(passed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }
    }

    private DsSaveReader.Save readAgain() throws Exception {
        try { return read(); }
        catch (IOException first) {
            try { return read(); }
            catch (IOException second) { second.addSuppressed(first); throw second; }
        }
    }

    private DsSaveReader.Save read() throws Exception {
        ReaderUsb port = open();
        try { return read(port); }
        finally { port.close(); }
    }

    private IOException attemptWrite(DsSaveReader.Save expected, int address, byte[] image) throws Exception {
        ReaderUsb port = open();
        try {
            if (production || !candidate.isEmpty()) {
                try {
                    DsSaveReader.Archive archive = original -> {
                        try {
                            SessionSave.keepBackup(context.getFilesDir(), code, hash(original), original);
                        } catch (Exception error) {
                            throw new IOException("Could not archive the donor", error);
                        }
                    };
                    DsSaveReader.Bus writer = bus(port, true);
                    switch (candidate) {
                        case "alternate-1m":
                            DsSaveReader.restoreAlternate1MiBFlashCandidate(writer, this::catalogEepromSize,
                                expected, image, archive, ignored -> {});
                            break;
                        case "macronix":
                            DsSaveReader.restoreMacronix128Candidate(writer, this::catalogEepromSize,
                                expected, image, archive, ignored -> {});
                            break;
                        case "explorers-of-sky":
                            DsSaveReader.restoreExplorersOfSkyCandidate(writer, this::catalogEepromSize,
                                expected, image, archive, ignored -> {});
                            break;
                        default:
                            DsSaveReader.restore(writer, this::catalogEepromSize, expected, image, archive, ignored -> {});
                    }
                    return null;
                } catch (IOException error) { return error; }
            }
            if (!expected.matches(read(port))) throw new IOException("The donor changed before writing.");
            byte[] parameters = expected.parameters.clone();
            parameters[0] = (byte) flag;
            if (artAcademy4k) {
                parameters[2] = 31;
                parameters[13] = 0x20;
            }
            if ("YBNP".equals(code)) parameters[13] = (byte) 0xd8;
            byte[] packet = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put((byte) 0x60)
                .put((byte) 0xa1).putInt(address).putInt(writeBlock).put(parameters).array();
            try { port.writeSavePacket(packet, Arrays.copyOfRange(image, address, address + writeBlock)); }
            catch (IOException transportError) { return transportError; }
            finally { Thread.sleep(bandBrothers ? 5000 : 2000); }
            return null;
        } finally { port.close(); }
    }

    private ReaderUsb open() throws Exception {
        ReaderUsb port = new ReaderUsb(context);
        String state = port.open(true);
        if (!"ready".equals(state)) throw new IOException(state);
        try {
            port.clear(0x81);
            port.clear(2);
            if (!port.control(0xa3, 0).equals("") || android.util.Base64.decode(port.control(0xa2, 8), 0).length != 8)
                throw new IOException("Could not initialize the SMS4.");
            port.romTransfer(new byte[8], 0, true);
            Thread.sleep(1000);
            return port;
        } catch (Exception e) { port.close(); throw e; }
    }

    private DsSaveReader.Save read(ReaderUsb port) throws IOException {
        DsSaveReader.Save save = DsSaveReader.backup(bus(port, false), this::catalogEepromSize, ignored -> {});
        boolean validProfile;
        switch (candidate) {
            case "alternate-1m":
                validProfile = DsSaveReader.isAlternate1MiBFlash(save.jedec);
                break;
            case "macronix":
                validProfile = DsSaveReader.isMacronix128(save.jedec);
                break;
            case "explorers-of-sky":
                validProfile = DsSaveReader.isExplorersOfSkyWriteCandidate(save);
                break;
            default:
                validProfile = bandBrothers ? matchesM25p64(save.jedec) : eeprom
                    ? save.jedec[8] == (saveSize == 512 ? 1 : 2) && (saveSize == 512 || save.restoreSize == writeBlock)
                    : Arrays.equals(chip, save.jedec);
        }
        if (!code.equals(save.code) || !validProfile || save.data == null || save.data.length != saveSize)
            throw new IOException("The connected donor does not match the selected profile.");
        return save;
    }

    private int catalogEepromSize(String liveCode) {
        return eeprom && code.equals(liveCode) ? saveSize : 0;
    }

    private DsSaveReader.Bus bus(ReaderUsb port, boolean writable) {
        return new DsSaveReader.Bus() {
            @Override public byte[] rom(int command, int size) throws IOException {
                byte[] packet = new byte[8];
                packet[0] = (byte) command;
                return port.romTransfer(packet, size, false);
            }
            @Override public byte[] read(byte[] packet, int size) throws IOException { return port.exchange(packet, size); }
            @Override public void write(byte[] packet, byte[] data) throws IOException {
                if (!writable) throw new AssertionError("Read-only bus");
                port.writeSavePacket(packet, data);
            }
            @Override public void waitForWrite() throws IOException {
                try { Thread.sleep("alternate-1m".equals(candidate) ? 5000 : 2000); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("The write wait was interrupted", e);
                }
            }
        };
    }

    private static int lastErasedRange(byte[] data, int range) {
        for (int offset = data.length - range; offset >= 0; offset -= range) {
            boolean erased = true;
            for (int i = offset; i < offset + range && erased; i++) erased = data[i] == (byte) 0xff;
            if (erased) return offset;
        }
        return -1;
    }

    private static boolean matchesM25p64(byte[] id) {
        return id.length == 9 && id[8] == 3 && id[0] == 0x20 && id[1] == 0x20 && id[2] == 0x17 &&
            id[5] == 0x20 && id[6] == 0x20 && id[7] == 0x17;
    }

    private static int firstErasedSectorInFirstBank(byte[] data) {
        for (int offset = SECTOR; offset < 1024 * 1024; offset += SECTOR) {
            boolean erased = true;
            for (int i = offset; i < offset + SECTOR && erased; ++i) erased = data[i] == (byte) 0xff;
            if (erased) return offset;
        }
        return -1;
    }

    private static void progress(String message) {
        android.util.Log.i("CarthorSaveProbe", message);
    }

    private static String hash(byte[] data) throws Exception {
        return CarthorLibrary.hex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}
