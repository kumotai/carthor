package com.kouzex.thorsms4;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.ToIntFunction;

final class DsSaveReader {
    private static final int CHUNK = 16384;
    private static final int MAX_EEPROM = 128 * 1024;
    private static final int SECTOR = 64 * 1024;
    private static final int FLASH_4K_SECTOR = 4 * 1024;

    interface Bus {
        byte[] rom(int opcode, int count) throws IOException;
        byte[] read(byte[] packet, int count) throws IOException;
        void write(byte[] packet, byte[] data) throws IOException;
        void waitForWrite() throws IOException;
        default void waitForWrite(int millis) throws IOException { waitForWrite(); }
    }

    interface Archive {
        void save(byte[] original) throws IOException;
    }

    static final class NandDetected extends IOException {
        NandDetected() { super("This cartridge uses a DS NAND save. Use Back up DS save."); }
    }

    static final class Save {
        final String title, code, chip;
        final int revision;
        final byte[] id, header, jedec, parameters, data;
        final int restoreSize;

        Save(String title, String code, String chip, int revision, byte[] id, byte[] header,
                byte[] jedec, byte[] parameters, byte[] data, int restoreSize) {
            this.title = title;
            this.code = code;
            this.chip = chip;
            this.revision = revision;
            this.id = id;
            this.header = header;
            this.jedec = jedec;
            this.parameters = parameters;
            this.data = data;
            this.restoreSize = restoreSize;
        }

        boolean matchesAfterGameRead(Save other) {
            if (chip.equals("Verified infrared save (read only)") || other.chip.equals("Verified infrared save (read only)"))
                return Arrays.equals(id, other.id) && Arrays.equals(header, other.header) && Arrays.equals(data, other.data);
            return matches(other);
        }

        boolean matches(Save other) {
            return sameProfile(other) && Arrays.equals(data, other.data);
        }

        private boolean sameProfile(Save other) {
            return Arrays.equals(id, other.id) && Arrays.equals(header, other.header)
                && Arrays.equals(Arrays.copyOfRange(jedec,5,9), Arrays.copyOfRange(other.jedec,5,9))
                && Arrays.equals(parameters, other.parameters);
        }
    }

    static Save backup(Bus bus, ToIntFunction<String> catalogSize, IntConsumer progress) throws IOException {
        byte[] id = bus.rom(0x90, 4);
        checkDsId(id);
        if ((id[3] & 0x08) != 0) throw new NandDetected();
        byte[] header = bus.rom(0, 512);
        requireLength(header, 512);
        checkDsHeader(header);
        String title = new String(header, 0, 12, StandardCharsets.US_ASCII).trim();
        String code = new String(header, 12, 4, StandardCharsets.US_ASCII);
        int revision = header[30] & 255;
        if (!code.matches("[A-Z0-9]{4}") || (header[18] != 0 && header[18] != 2 && header[18] != 3))
            throw new IOException("Invalid DS game code or cartridge mode.");
        byte[] chip = probe(bus);
        // A noisy SMS4 probe can look like an entirely different manufacturer.
        // Only accept a retry against the same physical game and header.
        for (int attempt = 0; attempt < 3 && !recognizableProbe(chip); attempt++) {
            if (!Arrays.equals(id, bus.rom(0x90, 4)) || !Arrays.equals(header, bus.rom(0, 512)))
                throw new IOException("The cartridge changed during save detection.");
            chip = probe(bus);
        }
        if (!recognizableProbe(chip) && (code.startsWith("IPG") || code.startsWith("IPK")))
            return readInfraredSave(bus, id, header, chip, code, title, revision, progress);
        int manufacturer = chip[5] & 255, kind = chip[6] & 255, capacity = chip[7] & 255, family = chip[8] & 255;
        boolean agrees = chip[0] == chip[5] && chip[1] == chip[6] && chip[2] == chip[7];
        boolean electroplankton = "ATIJ".equals(code) && revision == 0 &&
            Arrays.equals(id, new byte[]{(byte) 0xc2, 0x0f, 0, 0});
        if (agrees && manufacturer == 255 && kind == 255 && capacity == 255 && family == 0 &&
                (electroplankton || (hasNoSaveInCatalog(code) && catalogSize.applyAsInt(code) <= 0))) {
            checkIdentity(bus, id, header, chip);
            return new Save(title, code, "No save chip", revision, id, header, chip, null, null, 0);
        }
        byte[] parameters;
        int size;
        int restoreSize = 0;
        String profile;
        boolean catalogOnlyEeprom = false;
        boolean erasedSkyEeprom = false;
        boolean macronix128 = isMacronix128(chip);
        boolean micron128 = manufacturer == 0x20 && (kind == 0x40 || kind == 0x80)
            && capacity == 0x11 && family == 3 && agrees;
        if (has128KiBEepromProfile(code) && manufacturer == 255 && kind == 255 && capacity == 255 &&
                agrees && (family == 2 || family == 3)) {
            // A title can suggest 24-bit addressing, but a nonblank save has to wrap at 128 KiB.
            parameters = parameters(1, 3, 255, 6, 3, 1, 2, 0xc7);
            int measured = measureEeprom(bus, parameters);
            erasedSkyEeprom = measured == 0 && family == 3 && code.matches("C2S[EJP]");
            if (measured != MAX_EEPROM && !erasedSkyEeprom)
                throw new IOException("Could not verify the 128 KiB save capacity for " + code + ".");
            size = MAX_EEPROM;
            profile = erasedSkyEeprom ? "24-bit EEPROM • erased • title-based capacity" : "24-bit serial save";
        } else if ((manufacturer == 0 || manufacturer == 255) && agrees && (family == 1 || family == 2)) {
            int expected = catalogSize.applyAsInt(code);
            boolean plausible = expected >= 512 && expected <= MAX_EEPROM && (expected & (expected - 1)) == 0
                && (family == 1 ? expected == 512 : expected > 512);
            parameters = parameters(1, family == 1 ? 1 : expected == MAX_EEPROM ? 3 : 2,
                family == 1 ? 15 : expected == MAX_EEPROM ? 255 : 127, 6, family == 1 ? 0x0b : 3, 1, 2, 0xc7);
            int measured = measureEeprom(bus, parameters);
            if (plausible && measured > 0 && measured < expected)
                throw new IOException("The EEPROM returned " + measured + " bytes before wrapping, but the game expects " + expected + ".");
            catalogOnlyEeprom = plausible && measured == 0;
            size = catalogOnlyEeprom ? expected : measured;
            if (measured == 512 && family == 1) restoreSize = size;
            if (size == 8192 && measured == 8192 && family == 2) restoreSize = size;
            if (size == 65536 && measured == expected && family == 2) restoreSize = CHUNK;
            profile = "EEPROM";
        } else if (macronix128) {
            size = 128 * 1024;
            parameters = parameters(7, 3, 255, 6, 3, 1, 2, 0xd8);
            profile = "Macronix flash";
        } else if (manufacturer == 0x20 || manufacturer == 0x62 || (manufacturer == 0xc2 && kind == 0x20 && capacity == 0x17)) {
            size = capacity >= 0x11 && capacity <= 0x18 ? 1 << capacity : 0;
            if (manufacturer == 0x62 && capacity == 0) {
                if (kind == 0x16 || kind == 0x42) size = 262144;
                if (kind == 0x11) size = 524288;
                if (kind == 0x26) size = 1048576;
            }
            boolean sanyo = manufacturer == 0x62;
            boolean flashPages = sanyo || (manufacturer == 0x20 && (kind == 0x40 || kind == 0x80));
            boolean m45_40 = manufacturer == 0x20 && kind == 0x40 && capacity == 0x13;
            boolean m45_80 = manufacturer == 0x20 && kind == 0x40 && capacity == 0x14 && family == 3 && agrees;
            // LE25FW203 on these cartridges responds to the standard read timing.
            boolean standardSanyo = sanyo && ("YJ9E".equals(code) || "AD3E".equals(code))
                && kind == 0x16 && capacity == 0 && family == 3 && agrees;
            int defaultFlag = sanyo && !standardSanyo ? 15 : 1;
            int erase = sanyo || m45_40 || (kind == 0x20 && capacity == 0x17) ? 0xd8 : 0xc7;
            if (manufacturer == 0x20 && kind == 0x40 && capacity == 0x14) erase = m45_80 ? 0xd8 : 0xdb;
            parameters = parameters(defaultFlag, 3, 255, sanyo || m45_40 ? 0 : 6,
                3, sanyo ? 0 : 1, flashPages ? 0x0a : 2, erase);
            if (!agrees && size > 0) {
                int primary = timingScore(bus, parameters, size);
                parameters[0] = (byte) (parameters[0] == 15 ? 7 : 15);
                int alternate = timingScore(bus, parameters, size);
                if (primary <= 0 && alternate <= 0 && (primary != -1 || alternate != -1))
                    throw new IOException("The infrared save bus returned inconsistent or unreadable data.");
                if (alternate <= 0 || (primary > 0 && alternate <= primary * 2))
                    parameters[0] = (byte) defaultFlag;
            }
            if (standardSanyo || m45_40 || m45_80 || (manufacturer == 0x20 && kind == 0x40 && capacity == 0x12))
                restoreSize = SECTOR;
            if ("VAAV".equals(code) && manufacturer == 0xc2 && kind == 0x20 && capacity == 0x17 && family == 3 && agrees)
                restoreSize = FLASH_4K_SECTOR;
            if (isBandBrothersFlash(code, chip)) restoreSize = SECTOR;
            profile = sanyo ? "Sanyo flash" : kind == 0x40 ? "M45PE flash" : "SPI flash";
        } else throw new IOException("Unsupported save chip " + hexId(chip) + ". No save was written.");
        if (size <= 0) throw new IOException("Could not determine this cartridge's save capacity.");

        byte[] data = contents(bus, parameters, size, 0, progress);
        if (catalogOnlyEeprom && !uniform(data, data[0] & 255))
            throw new IOException("Could not verify the EEPROM capacity for this nonblank save.");
        if (erasedSkyEeprom && !uniform(data, 255))
            throw new IOException("Could not verify the 128 KiB Explorers of Sky save chip.");
        if (macronix128 || micron128 || isAlternate1MiBFlash(chip)) checkFlashCapacity(bus, parameters, data);
        try {
            if (code.startsWith("IPG") || code.startsWith("IPK")) {
                if (data.length != 512 * 1024) throw new IOException("Unexpected infrared save size.");
                checkSaveContent(code, data);
            }
            if (uniform(data, 0))
                throw new IOException("The SMS4 returned only zeroes. The cartridge save could not be verified.");
            checkIdentity(bus, id, header, chip);
            if (!Arrays.equals(data, contents(bus, parameters, size, size, progress)))
                throw new IOException("The two cartridge save reads differed.");
            checkIdentity(bus, id, header, chip);
        } catch (IOException unstable) {
            if (!code.startsWith("IPG") && !code.startsWith("IPK")) throw unstable;
            if (!Arrays.equals(id, bus.rom(0x90, 4)) || !Arrays.equals(header, bus.rom(0, 512))) throw unstable;
            return readInfraredSave(bus, id, header, chip, code, title, revision, progress);
        }
        return new Save(title, code, profile + " • " + hexId(chip), revision, id, header, chip,
            parameters, data, restoreSize);
    }

    private static boolean recognizableProbe(byte[] chip) {
        int maker = chip[5] & 255, family = chip[8] & 255;
        return maker == 0x20 || maker == 0x62 || maker == 0xc2 ||
            ((maker == 0 || maker == 255) && (family == 1 || family == 2 || family == 3 ||
            (maker == 255 && family == 0)));
    }

    private static Save readInfraredSave(Bus bus, byte[] id, byte[] header, byte[] chip,
            String code, String title, int revision, IntConsumer progress) throws IOException {
        int size = 512 * 1024;
        for (int flag : new int[]{1, 15}) {
            byte[] params = parameters(flag, 3, 255, 0, 3, 1, 0x0a, 0xd8);
            byte[] first = contents(bus, params, size, 0, progress);
            try { checkSaveContent(code, first); }
            catch (IOException invalid) { continue; }
            if (!Arrays.equals(first, contents(bus, params, size, size, progress)))
                continue;
            if (!Arrays.equals(id, bus.rom(0x90, 4)) || !Arrays.equals(header, bus.rom(0, 512)))
                throw new IOException("The cartridge changed during save verification.");
            byte[] confirmed = probe(bus);
            if (confirmed[5] == 0x20 && confirmed[6] == 0x40 && confirmed[7] == 0x13 && confirmed[8] == 3) {
                // Bind writes only to a repeatedly identified M45PE40 and the timing
                // that returned two identical checksum-valid cartridge images.
                byte[] repeated = probe(bus);
                if (Arrays.equals(Arrays.copyOfRange(confirmed, 5, 9), Arrays.copyOfRange(repeated, 5, 9))
                        && Arrays.equals(id, bus.rom(0x90, 4)) && Arrays.equals(header, bus.rom(0, 512)))
                    return new Save(title, code, "M45PE flash - " + hexId(confirmed), revision,
                            id, header, confirmed, params, first, SECTOR);
            }
            return new Save(title, code, "Verified infrared save (read only)", revision, id, header,
                    chip, params, first, 0);
        }
        throw new IOException("The SMS4 could not verify the infrared save after retrying the chip and data reads.");
    }

    private static void checkFlashCapacity(Bus bus, byte[] parameters, byte[] image) throws IOException {
        int size = image.length;
        // Start inside the chip's address range and check the sequential counter's rollover.
        byte[] rollover = new byte[512];
        System.arraycopy(image, size - 256, rollover, 0, 256);
        System.arraycopy(image, 0, rollover, 256, 256);
        if (!Arrays.equals(rollover, read(bus, parameters, size - 256, rollover.length)))
            throw new IOException("Could not verify the flash save capacity.");
        int half = size / 2;
        for (int i = 0; i < half; i++) {
            if (image[i] != image[half + i]) return;
        }
        if (!uniform(image, 255)) throw new IOException("The flash save returned mirrored data.");
    }

    static void checkDsId(byte[] id) throws IOException {
        requireLength(id, 4);
        if (uniform(id, 0) || uniform(id, 255)) throw new IOException("No cartridge responded. Reseat it and try again.");
        if ((id[3] & 0x10) != 0) throw new IOException("3DS cartridge detected. Use Back up 3DS save.");
    }

    private static boolean hasNoSaveInCatalog(String code) {
        // melonDS save type 0, with a matching entry in the bundled image checksum catalog.
        switch (code) {
            case "AAQE": case "TF2E": case "TQNJ":
            case "Y44E": case "Y58E": case "Y6OE": case "Y6XE":
            case "Y82E": case "Y83E": case "Y85P": case "Y86P":
            case "Y8IE": case "Y8QP": case "Y8SE":
            case "Y9OE": case "Y9OP": case "Y9OZ":
                return true;
            default:
                return false;
        }
    }

    private static boolean has128KiBEepromProfile(String code) {
        // melonDS ROMList save type 4. This selects the read probe, not a physical chip model.
        switch (code) {
            case "AAFA": case "C2SE": case "C2SJ": case "C2SP": case "CDLG": case "CDLS":
            case "TAAJ": case "TAQJ": case "TQAJ": case "TQCJ": case "TQGJ": case "TQHJ": case "TQMJ":
                return true;
            default:
                return false;
        }
    }

    static void checkDsHeader(byte[] header) throws IOException {
        if (header.length < 512 || crc(header, 0, 0x15e, 0xa001, false) != little16(header, 0x15e) ||
                crc(header, 0xc0, 156, 0xa001, false) != 0xcf56 || little16(header, 0x15c) != 0xcf56)
            throw new IOException("The DS header did not pass its checksums.");
    }

    static boolean restore(Bus bus, ToIntFunction<String> catalogSize, Save expected,
            byte[] replacement, Archive archive, IntConsumer progress) throws IOException {
        return restore(bus, catalogSize, expected, replacement, archive, progress, expected.restoreSize);
    }

    // Keep this candidate separate from the app's hardware-verified write profiles.
    static boolean restoreExplorersOfSkyCandidate(Bus bus, ToIntFunction<String> catalogSize, Save expected,
            byte[] replacement, Archive archive, IntConsumer progress) throws IOException {
        if (!isExplorersOfSkyWriteCandidate(expected))
            throw new IOException("The Explorers of Sky EEPROM profile could not be verified.");
        return restore(bus, catalogSize, expected, replacement, archive, progress, CHUNK);
    }

    static boolean isExplorersOfSkyWriteCandidate(Save save) {
        return save.code.matches("C2S[EJP]") && save.data != null && save.data.length == MAX_EEPROM &&
            !uniform(save.data, 255) && Arrays.equals(save.parameters, parameters(1, 3, 255, 6, 3, 1, 2, 0xc7));
    }

    static boolean restoreMacronix128Candidate(Bus bus, ToIntFunction<String> catalogSize, Save expected,
            byte[] replacement, Archive archive, IntConsumer progress) throws IOException {
        if (!isMacronix128(expected.jedec) || expected.data == null || expected.data.length != 128 * 1024)
            throw new IOException("The 128 KiB Macronix flash profile could not be verified.");
        return restore(bus, catalogSize, expected, replacement, archive, progress, FLASH_4K_SECTOR);
    }

    static boolean restoreAlternate1MiBFlashCandidate(Bus bus, ToIntFunction<String> catalogSize, Save expected,
            byte[] replacement, Archive archive, IntConsumer progress) throws IOException {
        if (!isAlternate1MiBFlash(expected.jedec) || expected.data == null || expected.data.length != 1024 * 1024)
            throw new IOException("The alternate 1 MiB flash profile could not be verified.");
        return restore(bus, catalogSize, expected, replacement, archive, progress, SECTOR);
    }

    static boolean isMacronix128(byte[] chip) {
        return chip[5] == (byte) 0xc2 && chip[6] == 0x22 && chip[7] == 0x11 && chip[8] == 3 &&
            chip[0] == chip[5] && chip[1] == chip[6] && chip[2] == chip[7];
    }

    static boolean isAlternate1MiBFlash(byte[] chip) {
        if (chip[8] != 3 || chip[0] != chip[5] || chip[1] != chip[6] || chip[2] != chip[7]) return false;
        boolean micron = chip[5] == 0x20 && (chip[6] == 0x20 || chip[6] == (byte) 0x80) && chip[7] == 0x14;
        boolean sanyo = chip[5] == 0x62 && chip[6] == 0x26 && chip[7] == 0;
        return micron || sanyo;
    }

    private static boolean isBandBrothersFlash(String code, byte[] chip) {
        return "AXBJ".equals(code) && chip[8] == 3 && chip[0] == 0x20 && chip[1] == 0x20 && chip[2] == 0x17
            && chip[5] == 0x20 && chip[6] == 0x20 && chip[7] == 0x17;
    }

    private static boolean restore(Bus bus, ToIntFunction<String> catalogSize, Save expected,
            byte[] replacement, Archive archive, IntConsumer progress, int blockSize) throws IOException {
        if (blockSize == 0 || replacement.length != expected.data.length)
            throw new IOException("This cartridge and save file are incompatible for restore.");
        checkSaveContent(expected.code, replacement);
        Save current = backup(bus, catalogSize, ignored -> {});
        if (!expected.matches(current)) throw new IOException("The cartridge or its save changed. Read it again.");
        if (Arrays.equals(current.data, replacement)) return false;
        archive.save(current.data.clone());
        if (!current.matches(backup(bus, catalogSize, ignored -> {})))
            throw new IOException("The cartridge changed after archiving. No write started.");
        byte[] params = current.parameters.clone();
        if (blockSize == FLASH_4K_SECTOR) {
            params[0] = 7;
            params[2] = 31;
            params[13] = 0x20;
        } else if (isAlternate1MiBFlash(current.jedec)) {
            params[0] = current.jedec[5] == 0x62 ? readFlag(params) : (byte) 1;
            params[13] = (byte) 0xd8;
        } else if (current.jedec[8] == 2 && current.parameters[1] == 2) {
            params[0] = 1;
            params[2] = (byte) (current.data.length == 8192 ? 31 : 127);
        } else if ((current.jedec[7] & 255) == 0x13 || (current.jedec[5] & 255) == 0x62) {
            params[0] = readFlag(params);
        } else params[0] = 1;
        byte[] expectedData = current.data.clone();
        boolean verifyByBlock = expectedData.length > 1024 * 1024;
        boolean bandBrothers = isBandBrothersFlash(current.code, current.jedec);
        for (int address = 0; address < replacement.length; address += blockSize) {
            int end = address + blockSize;
            byte[] sector = Arrays.copyOfRange(replacement, address, end);
            byte[] previous = Arrays.copyOfRange(expectedData, address, end);
            if (!Arrays.equals(sector, previous)) {
                checkIdentity(bus, current.id, current.header, current.jedec);
                if (verifyByBlock && !matchesRange(bus, current.parameters, expectedData, address, end))
                    throw new IOException("A save block changed before writing. The pre-write backup was kept.");
                if (bandBrothers) writeBandBrothersSector(bus, current, address, params, previous, sector);
                else {
                    bus.write(packet(0xa1, address, sector.length, params), sector);
                    bus.waitForWrite();
                }
                System.arraycopy(sector, 0, expectedData, address, sector.length);
                checkIdentity(bus, current.id, current.header, current.jedec);
                int checkStart = verifyByBlock ? address : 0;
                int checkEnd = verifyByBlock ? end : expectedData.length;
                if (!matchesRange(bus, current.parameters, expectedData, checkStart, checkEnd))
                    throw new IOException("Restore read-back differed. The pre-restore backup was kept.");
            }
            progress.accept(end * 100 / replacement.length);
        }
        Save verified = backup(bus, catalogSize, ignored -> {});
        if (!current.sameProfile(verified) || !Arrays.equals(verified.data, replacement))
            throw new IOException("Final restore verification failed. The pre-restore backup was kept.");
        return true;
    }

    private static void writeBandBrothersSector(Bus bus, Save current, int address, byte[] programParams,
            byte[] previous, byte[] sector) throws IOException {
        boolean needsErase = false;
        for (int i = 0; i < sector.length; i++) {
            if ((previous[i] & sector[i]) != sector[i]) {
                needsErase = true;
                break;
            }
        }
        if (needsErase) {
            byte[] erased = new byte[SECTOR];
            Arrays.fill(erased, (byte) 0xff);
            byte[] eraseParams = programParams.clone();
            eraseParams[0] = 7;
            bus.write(packet(0xa1, address, erased.length, eraseParams), erased);
            bus.waitForWrite(5000);
            checkIdentity(bus, current.id, current.header, current.jedec);
            for (int offset = 0; offset < erased.length; offset += CHUNK) {
                if (!uniform(read(bus, current.parameters, address + offset, CHUNK), 255))
                    throw new IOException("Band Brothers DX flash erase did not verify. The pre-write backup was kept.");
            }
        }
        if (!uniform(sector, 255)) {
            bus.write(packet(0xa1, address, sector.length, programParams), sector);
            bus.waitForWrite(5000);
        }
    }

    private static boolean matchesRange(Bus bus, byte[] params, byte[] expected, int start, int end)
            throws IOException {
        for (int address = start; address < end; address += CHUNK) {
            int count = Math.min(CHUNK, end - address);
            byte[] block = read(bus, params, address, count);
            if (!Arrays.equals(block, Arrays.copyOfRange(expected, address, address + count))) return false;
        }
        return true;
    }

    private static byte[] contents(Bus bus, byte[] params, int size, int base, IntConsumer progress) throws IOException {
        byte[] data = new byte[size];
        for (int address = 0; address < size; address += CHUNK) {
            int count = Math.min(CHUNK, size - address);
            byte[] block = read(bus, params, address, count);
            System.arraycopy(block, 0, data, address, count);
            if ((address & 0x1ffff) == 0 || address + count == size)
                progress.accept((base + address + count) * 100 / (2 * size));
        }
        return data;
    }

    private static int measureEeprom(Bus bus, byte[] params) throws IOException {
        int offset = 0;
        byte[] base = read(bus, params, 0, 512);
        if (uniform(base, base[0] & 255)) {
            boolean found = false;
            for (int address = 0; address < MAX_EEPROM && !found; address += CHUNK) {
                byte[] block = read(bus, params, address, CHUNK);
                for (int i = 0; i < block.length; i++) {
                    if (block[i] == base[0]) continue;
                    offset = Math.max(0, address + i - 1);
                    found = true;
                    break;
                }
            }
            if (!found) return 0;
            base = read(bus, params, offset, 512);
            if (uniform(base, base[0] & 255)) return 0;
        }
        for (int size = 512; size <= MAX_EEPROM; size *= 2) {
            byte[] next = read(bus, params, offset + size - 1, 512);
            if (!Arrays.equals(Arrays.copyOfRange(next, 1, 512), Arrays.copyOf(base, 511))) continue;
            int quarter = size / 4;
            int thirdQuarter = 3 * quarter;
            if (Arrays.equals(read(bus, params, quarter, 64), read(bus, params, quarter + size, 64))
                    && Arrays.equals(read(bus, params, thirdQuarter, 64), read(bus, params, thirdQuarter + size, 64)))
                return size;
        }
        return 0;
    }

    private static int timingScore(Bus bus, byte[] params, int size) throws IOException {
        int score = 0;
        boolean allErased = true;
        for (int address : new int[]{0, 0x80, 0x100, size / 2, size - 16}) {
            byte[] sample = read(bus, params, address, 16);
            allErased &= uniform(sample, 255);
            if (!uniform(sample, 0) && !uniform(sample, 255)) score++;
        }
        return allErased ? -1 : score;
    }

    static void checkSaveContent(String code, byte[] data) throws IOException {
        if (data.length != 512 * 1024) return;
        String diamondPearl = "Diamond or Pearl";
        String platinum = "Platinum";
        String heartGoldSoulSilver = "HeartGold or SoulSilver";
        String blackWhite = "Black or White";
        String blackWhite2 = "Black 2 or White 2";
        String expected = null;
        switch (code.substring(0, 3)) {
            case "ADA": case "APA": expected = diamondPearl; break;
            case "CPU": expected = platinum; break;
            case "IPK": case "IPG": expected = heartGoldSoulSilver; break;
            case "IRB": case "IRA": expected = blackWhite; break;
            case "IRE": case "IRD": expected = blackWhite2; break;
        }
        String detected = null;
        if (validGen4Block(data, 0, 0xc100, 0x14) && validGen4Block(data, 0xc100, 0x121e0, 0x14))
            detected = diamondPearl;
        else if (validGen4Block(data, 0, 0xcf2c, 0x14) && validGen4Block(data, 0xcf2c, 0x121e4, 0x14))
            detected = platinum;
        else if (validGen4Block(data, 0, 0xf628, 0x10) && validGen4Block(data, 0xf700, 0x12310, 0x10))
            detected = heartGoldSoulSilver;
        else if (validGen5Save(data, 0x24000, 0x8c, 0x68)) detected = blackWhite;
        else if (validGen5Save(data, 0x26000, 0x94, 0xb0)) detected = blackWhite2;
        if (detected != null && !detected.equals(expected))
            throw new IOException("This is a Pokémon " + detected + " save. Choose a save for " + code + ".");
        if (detected == null && (diamondPearl.equals(expected) || platinum.equals(expected) ||
                heartGoldSoulSilver.equals(expected)))
            throw new IOException("The " + expected + " save needs valid game-data and PC-box checksums.");
        if (detected == null && expected != null)
            throw new IOException("The " + expected + " save needs valid trainer and checksum-table data.");
    }

    private static boolean validGen5Save(byte[] data, int partitionSize, int tableLength, int trainerLength) {
        for (int partition : new int[]{0, partitionSize}) {
            int table = partition + partitionSize - 0x100;
            int trainer = partition + 0x19400;
            int trainerChecksum = little16(data, trainer + trainerLength + 2);
            if (trainerChecksum == little16(data, table + 0x36) &&
                    trainerChecksum == crc(data, trainer, trainerLength, 0x1021, true) &&
                    little16(data, table + tableLength + 0x0e) == crc(data, table, tableLength, 0x1021, true))
                return true;
        }
        return false;
    }

    private static boolean validGen4Block(byte[] data, int start, int length, int footerSize) {
        ByteBuffer fields = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int offset = start; offset < data.length; offset += 0x40000) {
            int end = offset + length;
            if (end > data.length) return false;
            int magic = fields.getInt(end - 8);
            if ((magic == 0x20060623 || magic == 0x20070903)
                    && fields.getInt(end - 0xc) == length
                    && crc(data, offset, length - footerSize, 0x1021, true) == little16(data, end - 2)) return true;
        }
        return false;
    }

    static int crc(byte[] bytes, int offset, int size, int polynomial, boolean forward) {
        int crc = 0xffff;
        for (int i = offset; i < offset + size; i++) {
            crc ^= (bytes[i] & 255) << (forward ? 8 : 0);
            for (int bit = 0; bit < 8; bit++) {
                if (forward) crc = ((crc << 1) ^ ((crc & 0x8000) != 0 ? polynomial : 0)) & 0xffff;
                else crc = (crc >>> 1) ^ ((crc & 1) != 0 ? polynomial : 0);
            }
        }
        return crc;
    }

    private static int little16(byte[] data, int offset) {
        return (data[offset] & 255) | ((data[offset + 1] & 255) << 8);
    }

    private static String hexId(byte[] probe) {
        return String.format(Locale.ROOT, "%02X %02X %02X", probe[5] & 255, probe[6] & 255, probe[7] & 255);
    }

    private static boolean uniform(byte[] data, int value) {
        for (byte actual : data) if ((actual & 255) != value) return false;
        return true;
    }

    private static void checkIdentity(Bus bus, byte[] id, byte[] header, byte[] chip) throws IOException {
        byte[] current = probe(bus);
        if (!Arrays.equals(id, bus.rom(0x90, 4)) || !Arrays.equals(header, bus.rom(0, 512))
                || !Arrays.equals(Arrays.copyOfRange(chip, 5, 9), Arrays.copyOfRange(current, 5, 9)))
            throw new IOException("The cartridge changed during verification.");
    }

    private static byte[] probe(Bus bus) throws IOException {
        byte[] packet = new byte[32];
        packet[0] = 0x60;
        packet[1] = (byte) 0xa0;
        packet[6] = 9;
        byte[] reply = bus.read(packet, 9);
        requireLength(reply, 9);
        return reply;
    }

    private static byte[] read(Bus bus, byte[] params, int address, int size) throws IOException {
        byte[] packet = packet(0xa2, address, size, params);
        packet[10] = readFlag(params);
        byte[] reply = bus.read(packet, size);
        requireLength(reply, size);
        return reply;
    }

    private static byte readFlag(byte[] params) {
        return (byte) (params[0] == 15 ? 15 : 7);
    }

    private static byte[] packet(int opcode, int address, int size, byte[] params) {
        return ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put((byte) 0x60)
            .put((byte) opcode).putInt(address).putInt(size).put(params).array();
    }

    private static byte[] parameters(int flag, int mode, int mask, int setup, int read, int write, int program, int erase) {
        return new byte[]{(byte) flag, (byte) mode, (byte) mask, 0, -1, -1, 0, (byte) setup,
            (byte) read, 5, 6, (byte) write, (byte) program, (byte) erase};
    }

    private static void requireLength(byte[] data, int length) throws IOException {
        if (data.length != length) throw new IOException("Incomplete SMS4 response.");
    }
}
