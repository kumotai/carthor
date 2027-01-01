package com.kouzex.thorsms4;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;

/** Hardware-independent cartridge operations for GBFlash. */
final class GbFlashCartridge {
    interface Catalog { Profile find(String headerHash) throws IOException; }
    interface SaveArchive { String keep(byte[] savedata) throws IOException; }

    static final class Profile {
        final String name;
        final int size, saveType, saveBytes;
        final long crc;
        final boolean bankedGba;

        Profile(String name, int size, int saveType, int saveBytes, long crc, boolean bankedGba) {
            this.name = name;
            this.size = size;
            this.saveType = saveType;
            this.saveBytes = saveBytes;
            this.crc = crc;
            this.bankedGba = bankedGba;
        }
    }

    enum Mapper { ROM, MBC1, MBC1M, MBC2, MBC3, MBC5, MBC7, HUC1, HUC3, TAMA5, UNSUPPORTED }

    final GbFlashProtocol.Bus bus;
    final String family, title, code, identity;
    final int romBytes, saveBytes, saveType;
    final Mapper mapper;
    final int mapperType;
    final Profile gba;
    private final byte[] header;
    private static final int ROM_BANK = 0x4000, SAVE_BANK = 0x2000;

    private GbFlashCartridge(GbFlashProtocol.Bus bus, String family, String title, String code,
                             byte[] header, int romBytes, int saveBytes, int saveType,
                             Mapper mapper, int mapperType, Profile gba) throws IOException {
        this.bus = bus;
        this.family = family;
        this.title = title;
        this.code = code;
        this.header = header.clone();
        this.identity = sha1(header);
        this.romBytes = romBytes;
        this.saveBytes = saveBytes;
        this.saveType = saveType;
        this.mapper = mapper;
        this.mapperType = mapperType;
        this.gba = gba;
    }

    static GbFlashCartridge identify(GbFlashProtocol.Bus bus, byte[] header, Catalog catalog) throws IOException {
        if (!validHeader(bus, header))
            throw new IOException("Cartridge header failed validation. Check the contacts and reader.");
        if (bus == GbFlashProtocol.Bus.GBA) {
            String name = text(header, 0xa0, 12);
            String code = text(header, 0xac, 4);
            int start = "YJencrypted".equals(name) ? 10 : 0;
            int end = code.startsWith("M") ? 0x100 : 0x180;
            Profile profile = catalog.find(sha1(Arrays.copyOfRange(header, start, end)));
            return new GbFlashCartridge(bus, "GBA", profile == null ? name : profile.name, code, header,
                profile == null ? 0 : profile.size, profile == null ? 0 : profile.saveBytes,
                profile == null ? -1 : profile.saveType, Mapper.ROM, 0, profile);
        }
        int type = byteAt(header, 0x147);
        int color = byteAt(header, 0x143);
        boolean gbc = color == 0x80 || color == 0xc0;
        int romCode = byteAt(header, 0x148);
        int banks = romCode <= 8 ? 2 << romCode : romCode >= 0x52 && romCode <= 0x54
            ? 64 + (8 << (romCode - 0x52)) : 0;
        int[] ramSizes = {0, 2048, 8192, 32768, 131072, 65536};
        int ramCode = byteAt(header, 0x149);
        String title = text(header, 0x134, gbc ? 15 : 16);
        Mapper mapper = mapper(type, title, byteAt(header, 0x14d));
        int ram = mapper == Mapper.MBC2 ? 512 : ramCode < ramSizes.length ? ramSizes[ramCode] : 0;
        if (mapper == Mapper.MBC7) {
            if ("CMASTER".equals(title)) ram = 512;
            else if ("KORO2 KIRBY".equals(title) || "KIRBY TNT".equals(title)) ram = 256;
            else ram = 0;
        }
        if (mapper == Mapper.TAMA5) ram = 32;
        return new GbFlashCartridge(bus, gbc ? "GBC" : "GB", title, "", header,
            banks * ROM_BANK, ram, 0, mapper, type, null);
    }

    static boolean validHeader(GbFlashProtocol.Bus bus, byte[] header) throws IOException {
        if (bus == GbFlashProtocol.Bus.GBA) {
            return header.length == 0x180 && byteAt(header, 0xb2) == 0x96
                && validChecksum(header, 0xa0, 0xbd, 0x19);
        }
        return header.length == 0x150 && validChecksum(header, 0x134, 0x14d, 0x19)
            && sha1(Arrays.copyOfRange(header, 0x104, 0x134)).equals("0745fdef34132d1b3d488cfbdf0379a39fd54b4c");
    }

    private static Mapper mapper(int type, String title, int checksum) {
        if (type == 0 || type == 8 || type == 9) return Mapper.ROM;
        if (type >= 1 && type <= 3) {
            if (type == 3 && title.equals("MOMOCOL") && checksum == 0x28) return Mapper.MBC1M;
            if (type == 1 && (title.equals("BOMCOL") && checksum == 0x86
                || title.equals("BOMSEL") && checksum == 0x9c || title.equals("GENCOL") && checksum == 0x8a
                || title.equals("SUPERCHINESE 123") && checksum == 0xe4 || title.equals("MORTALKOMBATI&II") && checksum == 0xb9
                || title.equals("MORTALKOMBAT DUO") && checksum == 0xa7)) return Mapper.MBC1M;
            return Mapper.MBC1;
        }
        if (type == 5 || type == 6) return Mapper.MBC2;
        if (type >= 0x0f && type <= 0x13) return Mapper.MBC3;
        if (type >= 0x19 && type <= 0x1e) return Mapper.MBC5;
        if (type == 0x22) return Mapper.MBC7;
        if (type == 0xfd) return Mapper.TAMA5;
        if (type == 0xfe) return Mapper.HUC3;
        if (type == 0xff) return Mapper.HUC1;
        return Mapper.UNSUPPORTED;
    }

    String stem() {
        String safe = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (safe.isEmpty()) safe = family + " cartridge";
        if (safe.length() > 64) safe = safe.substring(0, 64).trim();
        return safe + " [" + (code.isEmpty() ? identity.substring(0, 8) : code + "-" + byteAt(header, 0xbc)) + "]";
    }

    String extension() { return "." + family.toLowerCase(Locale.ROOT); }

    GbFlashCartridge withUncataloguedGbaSize(int size) throws IOException {
        if (bus != GbFlashProtocol.Bus.GBA || gba != null || size < 256 * 1024 || size > 32 * 1024 * 1024
                || Integer.bitCount(size) != 1)
            throw new IOException("Choose a standard GBA ROM size from 256 KiB to 32 MiB.");
        return new GbFlashCartridge(bus, family, title, code, header, size, 0, -1, mapper, mapperType, null);
    }

    /** Reads the entire ROM and reports whether it passes the catalog checksum, when available. */
    boolean readGame(GbFlashProtocol reader, OutputStream output) throws IOException {
        if (romBytes <= 0) throw new IOException("The cartridge's game size could not be confirmed.");
        if (mapper == Mapper.UNSUPPORTED) throw new IOException(String.format("Unsupported GB/GBC mapper %02X.", mapperType));
        if (bus == GbFlashProtocol.Bus.GB && romBytes > gbRomLimit())
            throw new IOException("The game size reported by this cartridge exceeds its mapper's ROM capacity.");
        if (bus == GbFlashProtocol.Bus.GBA) {
            if (gba == null) {
                reader.readRom(0, romBytes, output);
                return true;
            }
            CRC32 crc = new CRC32();
            CheckedOutputStream checked = new CheckedOutputStream(output, crc);
            if (gba.bankedGba) reader.readGba3dRom(romBytes, checked);
            else reader.readRom(0, romBytes, checked);
            return crc.getValue() == gba.crc;
        } else {
            if (mapper == Mapper.TAMA5) enableTama(reader);
            for (int bank = 0; bank < romBytes / ROM_BANK; bank++)
                reader.readRom(selectRomBank(reader, bank), ROM_BANK, output);
            return true;
        }
    }

    private int gbRomLimit() {
        switch (mapper) {
            case ROM: return 2 * ROM_BANK;
            case MBC1: return 128 * ROM_BANK;
            case MBC1M: return 64 * ROM_BANK;
            case MBC2: return 16 * ROM_BANK;
            case MBC3: return 256 * ROM_BANK;
            default: return 512 * ROM_BANK;
        }
    }

    private int selectRomBank(GbFlashProtocol reader, int bank) throws IOException {
        if (bank == 0 || mapper == Mapper.ROM) return bank * ROM_BANK;
        switch (mapper) {
            case MBC1:
            case MBC1M:
                int shift = mapper == Mapper.MBC1M ? 4 : 5;
                int mask = (1 << shift) - 1;
                reader.gbRegister(0x6000, 1);
                reader.gbRegister(0x2000, bank & mask);
                reader.gbRegister(0x4000, bank >>> shift);
                return (bank & mask) == 0 ? 0 : 0x4000;
            case MBC5:
                reader.gbRegister(0x3000, bank >>> 8);
                break;
            case TAMA5:
                tamaRegister(reader, 0, bank & 15);
                tamaRegister(reader, 1, bank >>> 4);
                return 0x4000;
            default:
                break;
        }
        reader.gbRegister(0x2100, bank & 255);
        return 0x4000;
    }

    byte[] readSave(GbFlashProtocol reader) throws IOException {
        checkSaveSupport();
        ByteArrayOutputStream data = new ByteArrayOutputStream(saveBytes);
        if (bus == GbFlashProtocol.Bus.GBA) {
            if (saveType <= 2) {
                for (int pos = 0; pos < saveBytes; pos += 256)
                    reader.readSave(pos / 8, 256, GbFlashProtocol.READ_GBA_EEPROM, saveType, data);
            } else if (saveType == 5) {
                for (int bank = 0; bank < 2; bank++) {
                    selectGbaFlashBank(reader, bank);
                    reader.readSave(0, 65536, GbFlashProtocol.READ_GBA_SRAM, data);
                }
                selectGbaFlashBank(reader, 0);
            } else if (saveType == 6) {
                reader.readRom(0x1f00000, saveBytes, data);
            } else {
                reader.readSave(0, saveBytes, GbFlashProtocol.READ_GBA_SRAM, data);
            }
        } else if (mapper == Mapper.TAMA5) {
            enableTama(reader);
            for (int i = 0; i < saveBytes; i++) {
                tamaRegister(reader, 6, (i >>> 4) | 2);
                tamaRegister(reader, 7, i & 15);
                reader.gbPeripheralRegister(1, 13);
                int high = stableTamaData(reader);
                reader.gbPeripheralRegister(1, 12);
                data.write((high << 4) | stableTamaData(reader));
            }
        } else {
            enableGbRam(reader);
            try {
                if (mapper == Mapper.MBC7) reader.readMbc7Save(saveBytes, data);
                else {
                    for (int offset = 0; offset < saveBytes; offset += SAVE_BANK) {
                        selectRamBank(reader, offset / SAVE_BANK);
                        reader.readSave(0, Math.min(SAVE_BANK, saveBytes - offset), GbFlashProtocol.READ_GB, data);
                    }
                }
            } finally { disableGbRam(reader); }
        }
        byte[] bytes = data.toByteArray();
        if (mapper == Mapper.MBC2) for (int i = 0; i < bytes.length; i++) bytes[i] &= 0x0f;
        return bytes;
    }

    boolean restoreSave(GbFlashProtocol reader, byte[] previous, byte[] replacement, SaveArchive archive) throws IOException {
        checkWriteSupport();
        if (previous.length != saveBytes || replacement.length != saveBytes)
            throw new IOException("The save size doesn't match the cartridge.");
        reader.requireSameHeader(header);
        if (Arrays.equals(previous, replacement)) return false;
        String backup = archive.keep(previous);
        try {
            reader.requireSameHeader(header);
            writeSave(reader, replacement);
            reader.requireSameHeader(header);
        } catch (IOException e) {
            throw new IOException(e.getMessage() + "\nPrevious save in " + family + "/Saves/" + backup, e);
        }
        return true;
    }

    void writeSave(GbFlashProtocol reader, byte[] bytes) throws IOException {
        checkWriteSupport();
        if (bytes.length != saveBytes) throw new IOException("The save size doesn't match the cartridge.");
        if (bus == GbFlashProtocol.Bus.GBA) {
            if (saveType >= 4) {
                writeGbaFlash(reader, bytes);
            } else if (saveType <= 2) {
                for (int pos = 0; pos < saveBytes; pos += 64)
                    reader.writeSave(pos / 8, Arrays.copyOfRange(bytes, pos, pos + 64), GbFlashProtocol.WRITE_GBA_EEPROM, saveType);
            } else {
                reader.writeSave(0, bytes, GbFlashProtocol.WRITE_GBA_SRAM);
            }
        } else if (mapper == Mapper.TAMA5) {
            enableTama(reader);
            for (int i = 0; i < bytes.length; i++) {
                tamaRegister(reader, 5, (bytes[i] & 255) >>> 4);
                tamaRegister(reader, 4, bytes[i] & 15);
                tamaRegister(reader, 6, i >>> 4);
                tamaRegister(reader, 7, i & 15);
                stableTamaData(reader);
            }
        } else {
            enableGbRam(reader);
            try {
                if (mapper == Mapper.MBC7) reader.writeMbc7Save(bytes);
                else {
                    for (int offset = 0; offset < bytes.length; offset += SAVE_BANK) {
                        selectRamBank(reader, offset / SAVE_BANK);
                        reader.writeSave(0, Arrays.copyOfRange(bytes, offset, Math.min(offset + SAVE_BANK, bytes.length)), GbFlashProtocol.WRITE_GB_SRAM);
                    }
                }
            } finally { disableGbRam(reader); }
        }
        byte[] written = readSave(reader);
        byte[] expected = bytes.clone();
        if (mapper == Mapper.MBC2) for (int i = 0; i < expected.length; i++) expected[i] &= 0x0f;
        if (!Arrays.equals(expected, written)) throw new IOException("The cartridge save did not verify after writing.");
    }

    private void checkSaveSupport() throws IOException {
        if (saveType < 0 || mapper == Mapper.UNSUPPORTED || saveType > 6)
            throw new IOException("The cartridge's save hardware is not supported yet.");
        if (saveBytes <= 0) throw new IOException("This cartridge has no catalogued save memory.");
        if (bus == GbFlashProtocol.Bus.GB && saveBytes > gbSaveLimit())
            throw new IOException("The save size reported by this cartridge exceeds its addressable RAM banks.");
    }

    private int gbSaveLimit() {
        switch (mapper) {
            case ROM:
            case MBC1M: return SAVE_BANK;
            case MBC1: return romBytes > 32 * ROM_BANK ? SAVE_BANK : 4 * SAVE_BANK;
            case MBC3: return 8 * SAVE_BANK; // Banks 8–12 address the clock.
            case MBC5: return (mapperType >= 0x1c ? 8 : 16) * SAVE_BANK; // Bit 3 controls the rumble motor.
            default: return 16 * SAVE_BANK;
        }
    }

    void checkWriteSupport() throws IOException {
        checkSaveSupport();
        if (bus == GbFlashProtocol.Bus.GBA && saveType == 6)
            throw new IOException("Writing a GBA DACS save is not supported.");
    }

    int restoreFileLimit(boolean retroArchSave) {
        return retroArchSave && bus == GbFlashProtocol.Bus.GBA ? Math.max(saveBytes, 128 * 1024) : saveBytes;
    }

    byte[] restoreImage(byte[] image, boolean retroArchSave) throws IOException {
        if (image.length == saveBytes) return image;
        if (image.length == restoreFileLimit(retroArchSave) && image.length > saveBytes) {
            byte padding = image[saveBytes];
            if (padding == 0 || padding == (byte) 0xff) {
                int end = saveBytes + 1;
                while (end < image.length && image[end] == padding) end++;
                if (end == image.length) return Arrays.copyOf(image, saveBytes);
            }
        }
        throw new IOException("The selected save size does not match the cartridge.");
    }

    private static void selectGbaFlashBank(GbFlashProtocol reader, int bank) throws IOException {
        reader.gbaFlashCommands(0x5555, 0xaa, 0x2aaa, 0x55, 0x5555, 0xb0, 0, bank);
    }

    private void writeGbaFlash(GbFlashProtocol reader, byte[] bytes) throws IOException {
        if (saveType == 5) selectGbaFlashBank(reader, 0);
        int chip = flashChip(reader);
        boolean atmel = chip == 0x1f3d;
        boolean compatible = saveType == 4
            ? (atmel || chip == 0xbfd4 || chip == 0xc21c || chip == 0x321b)
            : (chip == 0xc209 || chip == 0x6213);
        if (!compatible) throw new IOException(String.format("Unrecognized GBA flash save chip %04X.", chip));
        reader.variable(2, 5, 0x80);
        reader.variable(2, 6, 0x80);
        int block = atmel ? 128 : 4096;
        for (int bank = 0; bank < bytes.length / 65536; bank++) {
            if (saveType == 5) selectGbaFlashBank(reader, bank);
            for (int address = 0; address < 65536; address += block) {
                int start = bank * 65536 + address;
                byte[] section = Arrays.copyOfRange(bytes, start, start + block);
                if (Arrays.equals(section, readGbaRam(reader, address, block))) continue;
                if (atmel) {
                    reader.writeSave(address / 128, section, 0xc7, 2);
                } else {
                    reader.gbaFlashCommands(0x5555, 0xaa, 0x2aaa, 0x55, 0x5555, 0x80,
                        0x5555, 0xaa, 0x2aaa, 0x55, address, 0x30);
                    awaitErase(reader, address);
                    boolean hasData = false;
                    for (byte value : section) if (value != (byte) 0xff) { hasData = true; break; }
                    if (hasData) reader.writeSave(address, section, 0xc7, 1);
                }
                if (!Arrays.equals(section, readGbaRam(reader, address, block)))
                    throw new IOException("GBA flash save sector did not verify.");
            }
        }
        if (saveType == 5) selectGbaFlashBank(reader, 0);
    }

    private static int flashChip(GbFlashProtocol reader) throws IOException {
        byte[] before = readGbaRam(reader, 0, 2);
        int high = byteAt(readGbaRam(reader, 0x5555, 1), 0);
        int low = byteAt(readGbaRam(reader, 0x2aaa, 1), 0);
        reader.gbaFlashCommands(0x5555, 0xaa, 0x2aaa, 0x55, 0x5555, 0x90);
        byte[] identifier = readGbaRam(reader, 0, 2);
        boolean reflected = byteAt(readGbaRam(reader, 0x5555, 1), 0) == 0x90
            && byteAt(readGbaRam(reader, 0x2aaa, 1), 0) == 0x55 && Arrays.equals(before, identifier);
        reader.gbaFlashCommands(0x5555, 0xaa, 0x2aaa, 0x55, 0x5555, 0xf0);
        if (reflected) {
            reader.gbaFlashCommands(0x5555, high, 0x2aaa, low);
            throw new IOException("The save bus behaves like SRAM; no flash erase was started.");
        }
        return byteAt(identifier, 0) << 8 | byteAt(identifier, 1);
    }

    private static void awaitErase(GbFlashProtocol reader, int address) throws IOException {
        for (int i = 0; i < 50; i++) {
            try { Thread.sleep(10); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for GBA flash erase.", e);
            }
            byte[] status = readGbaRam(reader, address, 2);
            if (status[0] == (byte) 0xff && status[1] == (byte) 0xff) return;
        }
        throw new IOException("GBA flash save sector did not erase.");
    }

    private static byte[] readGbaRam(GbFlashProtocol reader, int address, int length) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream(length);
        reader.readSave(address, length, GbFlashProtocol.READ_GBA_SRAM, result);
        return result.toByteArray();
    }

    private void enableGbRam(GbFlashProtocol reader) throws IOException {
        if (mapper == Mapper.ROM) return;
        if (mapper == Mapper.MBC1 || mapper == Mapper.MBC1M) reader.gbRegister(0x6000, 1);
        reader.gbRegister(0, 10);
        if (mapper == Mapper.MBC7) reader.gbRegister(0x4000, 0x40);
    }

    private void disableGbRam(GbFlashProtocol reader) throws IOException {
        if (mapper == Mapper.ROM) return;
        reader.gbRegister(0, mapper == Mapper.HUC1 ? 14 : 0);
        if (mapper == Mapper.MBC1 || mapper == Mapper.MBC1M) reader.gbRegister(0x6000, 0);
    }

    private void selectRamBank(GbFlashProtocol reader, int bank) throws IOException {
        if (mapper == Mapper.MBC1 || mapper == Mapper.MBC1M || mapper == Mapper.MBC3 || mapper == Mapper.MBC5
            || mapper == Mapper.HUC1 || mapper == Mapper.HUC3)
            reader.gbRegister(0x4000, bank);
    }

    private static void enableTama(GbFlashProtocol reader) throws IOException {
        for (int i = 0; i < 20; i++) {
            reader.gbPeripheralRegister(1, 10);
            if ((reader.readGbPeripheralRegister() & 3) == 1) return;
        }
        throw new IOException("TAMA5 did not respond to its mapper enable sequence.");
    }

    private static void tamaRegister(GbFlashProtocol reader, int register, int value) throws IOException {
        reader.gbPeripheralRegister(1, register);
        reader.gbPeripheralRegister(0, value);
    }

    private static int stableTamaData(GbFlashProtocol reader) throws IOException {
        int previous = -1;
        for (int attempt = 0; attempt < 20; attempt++) {
            int current = reader.readGbPeripheralRegister() & 15;
            if (current == previous) return current;
            previous = current;
        }
        throw new IOException("TAMA5 data did not stabilize.");
    }

    private static String text(byte[] data, int offset, int length) {
        return new String(data, offset, length, StandardCharsets.US_ASCII).split("\\x00", 2)[0].trim();
    }

    private static int byteAt(byte[] data, int offset) { return data[offset] & 255; }

    private static boolean validChecksum(byte[] data, int start, int end, int adjustment) {
        int sum = -adjustment;
        for (int offset = start; offset < end; offset++) sum -= byteAt(data, offset);
        return (sum & 255) == byteAt(data, end);
    }

    private static String sha1(byte[] data) throws IOException {
        try {
            StringBuilder result = new StringBuilder();
            for (byte value : MessageDigest.getInstance("SHA-1").digest(data))
                result.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
            return result.toString();
        } catch (NoSuchAlgorithmException e) { throw new IOException("SHA-1 unavailable", e); }
    }
}
