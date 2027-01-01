package com.kouzex.thorsms4;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Simulates the GBFlash command stream and cartridge bus state. */
public final class GbFlashSimulation {
    private static final byte[] LOGO = hex("CEED6666CC0D000B03730083000C000D0008111F8889000EDCCC6EE6DDDDD999BBBB67636E0EECCCDDDC999FBBB9333E");

    public static void main(String[] args) throws Exception {
        simulateGb(0x00, 0, 0, 0, false);
        simulateGb(0x09, 0, 2, 8192, false);
        simulateGb(0x03, 4, 3, 32768, false);
        simulateGb(0x03, 5, 2, 8192, false);
        simulateGbMbc1Multicart();
        simulateGb(0x06, 3, 0, 512, false);
        simulateGb(0x10, 4, 3, 32768, true);
        simulateGb(0x10, 7, 5, 65536, true);
        simulateGb(0x1b, 8, 4, 131072, true);
        simulateGb(0x1e, 4, 3, 32768, true);
        simulateGb(0x22, 2, 0, 256, true);
        simulateGb(0xfd, 2, 0, 32, false);
        simulateGb(0xfe, 2, 3, 32768, true);
        simulateGb(0xff, 2, 3, 32768, false);
        simulateGba(0, 0);
        simulateGba(1, 512);
        simulateGba(2, 8192);
        simulateGba(3, 32768);
        simulateGba(4, 65536);
        simulateGba(5, 131072);
        simulateGbaVideo();
        simulateUncataloguedGba();
        simulateDifferentGbReads();
        simulateDacsRead();
        rejectBadData();
        verifyVoltageGate();
        simulateAutomaticSwap();
        simulateInterruptedRestore();
        rejectImpossibleSaveBanks(0x09, 0, 3, 32768);
        rejectImpossibleSaveBanks(0x03, 5, 3, 32768);
        rejectImpossibleSaveBanks(0x10, 4, 4, 131072);
        rejectImpossibleSaveBanks(0x1e, 4, 4, 131072);
        rejectImpossibleRomBanks();
        System.out.println("GBFlash simulation passed GB, GBC and GBA game reads, supported save round trips, and rejection paths.");
    }

    private static void simulateAutomaticSwap() throws Exception {
        Fake reader = new Fake(gbImage(0, 0, 0, false), 0, 0, 0, false);
        reader.legacy = true;
        try (GbFlashProtocol link = new GbFlashProtocol(reader)) {
            check(link.configureForCartridge(null, false) == GbFlashProtocol.Bus.GB, "GB detected at idle");
            link.requireSameHeader(link.header());
        }
        check(!reader.power, "the slot powers down automatically between probes");
        reader.rom = new byte[0x8000];
        try (GbFlashProtocol link = new GbFlashProtocol(reader)) {
            expectFailure(() -> link.configureForCartridge(null, false));
        }
        reader.rom = gbaImage();
        reader.gba = true;
        try (GbFlashProtocol link = new GbFlashProtocol(reader)) {
            check(link.configureForCartridge(null, false) == GbFlashProtocol.Bus.GBA, "GBA detected after a swap");
            link.requireSameHeader(link.header());
        }
        check(!reader.power && reader.highVoltageCommands == 0, "all idle probes finish powered down and use 3.3 V");
    }

    private static void rejectImpossibleSaveBanks(int mapper, int romCode, int ramCode, int size) throws Exception {
        byte[] image = gbImage(mapper, romCode, ramCode, true);
        Fake firmware = new Fake(image, size, mapper, 0, false);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            link.configureForCartridge(null, true);
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GB, link.header(), ignored -> null);
            expectFailure(() -> card.readSave(link));
            expectFailure(() -> card.writeSave(link, new byte[size]));
            check(Arrays.equals(firmware.save, pattern(size)), "impossible bank count leaves save memory intact");
        }
    }

    private static void rejectImpossibleRomBanks() throws Exception {
        byte[] image = gbImage(0x00, 1, 0, false);
        Fake firmware = new Fake(image, 0, 0x00, 0, false);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            link.configureForCartridge(null, true);
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GB, link.header(), ignored -> null);
            expectFailure(() -> dump(card, link));
        }
    }

    private static void simulateGbMbc1Multicart() throws Exception {
        byte[] image = gbImage(0x03, 5, 2, false);
        Arrays.fill(image, 0x134, 0x144, (byte) 0);
        byte[] title = "MOMOCOL".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(title, 0, image, 0x134, title.length);
        updateChecksum(image, 0x134, 0x14d);
        image[0x14c] += (byte) ((image[0x14d] & 255) - 0x28);
        updateChecksum(image, 0x134, 0x14d);
        Fake firmware = new Fake(image, 8192, 0x03, 0, false);
        firmware.multicart = true;
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            link.configureForCartridge(null, true);
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GB, link.header(), ignored -> null);
            check(card.mapper == GbFlashCartridge.Mapper.MBC1M, "MBC1 multicart identified");
            check(Arrays.equals(dump(card, link), image), "MBC1 multicart banks");
            byte[] replacement = card.readSave(link);
            for (int offset = 0; offset < replacement.length; offset++) replacement[offset] ^= 0x2a;
            card.writeSave(link, replacement);
            check(Arrays.equals(replacement, card.readSave(link)), "MBC1 multicart save banks");
        }
    }

    private static void simulateInterruptedRestore() throws Exception {
        byte[] image = gbaImage();
        byte[] replacement = pattern(512);
        for (int offset = 0; offset < replacement.length; offset++) replacement[offset] ^= 0x2a;
        Fake firmware = new Fake(image, replacement.length, 0, 1, true);
        byte[] previous;
        byte[][] archived = new byte[1][];
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            link.configure(GbFlashProtocol.Bus.GBA);
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, link.header(),
                ignored -> new GbFlashCartridge.Profile("Test GBA", image.length, 1, replacement.length, 0, false));
            previous = card.readSave(link);
            check(!card.restoreSave(link, previous, previous, bytes -> {
                throw new AssertionError("an unchanged save does not need another archive");
            }), "skip a save already on the cartridge");
            expectFailure(() -> card.restoreSave(link, previous, replacement, bytes -> {
                throw new IOException("storage unavailable");
            }));
            check(Arrays.equals(previous, card.readSave(link)), "archive failure leaves save untouched");
            expectFailure(() -> card.restoreSave(link, previous, replacement, bytes -> {
                image[0xbd] ^= 1;
                return "before.sav";
            }));
            check(Arrays.equals(previous, card.readSave(link)), "cartridge change during archiving leaves save untouched");
            image[0xbd] ^= 1;
            firmware.rejectEepromWrite = 2;
            try {
                card.restoreSave(link, previous, replacement, bytes -> {
                    check(Arrays.equals(bytes, firmware.save), "archive runs before the cartridge write");
                    archived[0] = bytes.clone();
                    return "before.sav";
                });
                throw new AssertionError("interrupted write must fail");
            } catch (IOException error) {
                check(error.getMessage().contains("GBA/Saves/before.sav"), "interrupted write reports the recovery archive");
            }
            check(Arrays.equals(Arrays.copyOf(replacement, 64), Arrays.copyOf(firmware.save, 64)),
                "first EEPROM write reached the cartridge before the interruption");
            check(Arrays.equals(Arrays.copyOfRange(previous, 64, previous.length),
                Arrays.copyOfRange(firmware.save, 64, previous.length)), "rejected write stops subsequent chunks");
            expectFailure(() -> card.writeSave(link, previous));
        }
        Fake reconnected = new Fake(image, previous.length, 0, 1, true);
        System.arraycopy(firmware.save, 0, reconnected.save, 0, previous.length);
        try (GbFlashProtocol link = new GbFlashProtocol(reconnected)) {
            link.configure(GbFlashProtocol.Bus.GBA);
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, link.header(),
                ignored -> new GbFlashCartridge.Profile("Test GBA", image.length, 1, previous.length, 0, false));
            check(card.restoreSave(link, card.readSave(link), archived[0], bytes -> "interrupted.sav"),
                "recovery wrote the original archived save");
            check(Arrays.equals(previous, card.readSave(link)), "verified recovery after reconnecting");
        }
    }

    private static void simulateGb(int mapper, int romSize, int ramCode, int ramSize, boolean gbc) throws Exception {
        byte[] image = gbImage(mapper, romSize, ramCode, gbc);
        Fake firmware = new Fake(image, ramSize, mapper, 0, false);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            check(link.configureForCartridge(null, true) == GbFlashProtocol.Bus.GB, "automatic GB family detection");
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GB, link.header(), ignored -> null);
            check(card.family.equals(gbc ? "GBC" : "GB"), "GB family");
            check(Arrays.equals(dump(card, link), image), "GB ROM banks");
            if (ramSize > 0) {
                byte[] replacement = pattern(ramSize);
                for (int offset = 0; offset < replacement.length; offset++) replacement[offset] ^= 0x2a;
                card.writeSave(link, replacement);
                if (mapper == 6) for (int i = 0; i < replacement.length; i++) replacement[i] &= 0x0f;
                check(Arrays.equals(replacement, card.readSave(link)), "GB save banks");
            } else expectFailure(() -> card.readSave(link));
        }
        check(!firmware.power && firmware.closed, "GB connection and power cleanup");
    }

    private static byte[] gbImage(int mapper, int romSize, int ramCode, boolean gbc) {
        byte[] image = pattern(32768 << romSize);
        byte[] header = Arrays.copyOf(image, 0x150);
        System.arraycopy(LOGO, 0, header, 0x104, LOGO.length);
        Arrays.fill(header, 0x134, 0x143, (byte) 0);
        byte[] name = (mapper == 0x22 ? "KIRBY TNT" : "TEST CART").getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(name, 0, header, 0x134, name.length);
        header[0x143] = (byte) (gbc ? 0x80 : 0);
        header[0x147] = (byte) mapper;
        header[0x148] = (byte) romSize;
        header[0x149] = (byte) ramCode;
        updateChecksum(header, 0x134, 0x14d);
        System.arraycopy(header, 0, image, 0, header.length);
        return image;
    }

    private static void simulateGba(int saveType, int saveSize) throws Exception {
        byte[] image = gbaImage();
        CRC32 checksum = new CRC32();
        checksum.update(image);
        GbFlashCartridge.Profile profile = new GbFlashCartridge.Profile("Test GBA", image.length, saveType, saveSize, checksum.getValue(), false);
        Fake firmware = new Fake(image, saveSize, 0, saveType, true);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            check(link.configureForCartridge(null, true) == GbFlashProtocol.Bus.GBA, "automatic GBA family detection");
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, link.header(), ignored -> profile);
            check(card.family.equals("GBA"), "GBA family");
            check(Arrays.equals(dump(card, link), image), "GBA ROM including final partial block");
            if (saveType == 0) expectFailure(() -> card.readSave(link));
            else {
                byte[] replacement = pattern(saveSize);
                for (int offset = 0; offset < replacement.length; offset++) replacement[offset] ^= 0x2a;
                if (saveType >= 4) check(Arrays.equals(card.readSave(link), firmware.save), "GBA flash banks");
                card.writeSave(link, replacement);
                check(Arrays.equals(replacement, card.readSave(link)), "GBA save readback");
                expectFailure(() -> card.writeSave(link, new byte[saveSize + 1]));
                check(Arrays.equals(replacement, card.restoreImage(replacement, false)), "exact cartridge save");
                if (saveSize < 128 * 1024) {
                    byte[] padded = Arrays.copyOf(replacement, 128 * 1024);
                    check(Arrays.equals(replacement, card.restoreImage(padded, true)), "zero-padded mGBA save");
                    expectFailure(() -> card.restoreImage(padded, false));
                    Arrays.fill(padded, saveSize, padded.length, (byte) 0xff);
                    check(Arrays.equals(replacement, card.restoreImage(padded, true)), "erased-byte-padded mGBA save");
                    padded[padded.length - 1] = 12;
                    expectFailure(() -> card.restoreImage(padded, true));
                    expectFailure(() -> card.restoreImage(Arrays.copyOf(replacement, saveSize + 1), true));
                }
            }
        }
    }

    private static void rejectBadData() throws Exception {
        byte[] image = gbaImage();
        Fake firmware = new Fake(image, 0, 0, 0, true);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            expectFailure(() -> link.configure(GbFlashProtocol.Bus.GB));
            link.configure(GbFlashProtocol.Bus.GBA);
            byte[] header = link.header();
            header[0xbc] ^= 1;
            expectFailure(() -> GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, header, ignored -> null));
            GbFlashCartridge unknown = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, link.header(), ignored -> null);
            expectFailure(() -> unknown.readGame(link, new ByteArrayOutputStream()));
            GbFlashCartridge mismatch = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, link.header(),
                ignored -> new GbFlashCartridge.Profile("Test", image.length, 0, 0, 0, false));
            ByteArrayOutputStream staged = new ByteArrayOutputStream();
            check(!mismatch.readGame(link, staged), "catalog mismatch flagged after a complete game read");
            check(Arrays.equals(staged.toByteArray(), image), "mismatched GBA bytes available for the user's decision");
            firmware.shortReply = true;
            expectFailure(() -> mismatch.readGame(link, new ByteArrayOutputStream()));
        }
    }

    private static void simulateUncataloguedGba() throws Exception {
        byte[] image = Arrays.copyOf(gbaImage(), 512 * 1024);
        image[image.length - 1] = 42;
        Fake firmware = new Fake(image, 0, 0, 0, true);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            link.configure(GbFlashProtocol.Bus.GBA);
            byte[] header = link.header();
            GbFlashCartridge unknown = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, header, ignored -> null);
            link.powerDown();
            check(!firmware.power, "slot powers off for the dump decision");
            expectFailure(() -> unknown.withUncataloguedGbaSize(384 * 1024));
            expectFailure(() -> unknown.withUncataloguedGbaSize(64 * 1024 * 1024));
            check(unknown.withUncataloguedGbaSize(32 * 1024 * 1024).romBytes == 32 * 1024 * 1024,
                "full-range option is available without a catalog entry");
            GbFlashCartridge card = unknown.withUncataloguedGbaSize(image.length);
            link.configure(GbFlashProtocol.Bus.GBA);
            link.requireSameHeader(header);
            check(Arrays.equals(image, dump(card, link)) && Arrays.equals(image, dump(card, link)),
                "uncatalogued GBA backs up the chosen size on two reads");
            expectFailure(() -> card.readSave(link));
            expectFailure(card::checkWriteSupport);
            image[0xbc] ^= 1;
            expectFailure(() -> link.requireSameHeader(header));
        }
        check(firmware.highVoltageCommands == 0, "GBA fallback stays at 3.3 V");
    }

    private static void simulateDifferentGbReads() throws Exception {
        for (boolean color : new boolean[]{false, true}) {
            byte[] image = gbImage(0, 0, 0, color);
            Fake firmware = new Fake(image, 0, 0, 0, false);
            try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
                link.configure(GbFlashProtocol.Bus.GB);
                byte[] header = link.header();
                GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GB, header, ignored -> null);
                byte[] first = dump(card, link);
                image[image.length - 1] ^= 1;
                byte[] second = dump(card, link);
                link.requireSameHeader(header);
                check(first.length == second.length && !Arrays.equals(first, second),
                    "two complete " + card.family + " reads can differ with an unchanged header");
            }
        }
    }

    private static void simulateGbaVideo() throws Exception {
        byte[] image = Arrays.copyOf(gbaImage(), 0x6000);
        CRC32 crc = new CRC32();
        crc.update(image);
        Fake firmware = new Fake(image, 0, 0, 0, true);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            link.configure(GbFlashProtocol.Bus.GBA);
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, link.header(),
                ignored -> new GbFlashCartridge.Profile("Test GBA Video", image.length, 0, 0, crc.getValue(), true));
            check(Arrays.equals(image, dump(card, link)), "GBA Video buffered read");
        }
    }

    private static void simulateDacsRead() throws Exception {
        byte[] image = Arrays.copyOf(gbaImage(), 0x2000000);
        byte[] referenceSave = pattern(1048576);
        System.arraycopy(referenceSave, 0, image, 0x1f00000, referenceSave.length);
        Fake firmware = new Fake(image, 0, 0, 6, true);
        try (GbFlashProtocol link = new GbFlashProtocol(firmware)) {
            link.configure(GbFlashProtocol.Bus.GBA);
            GbFlashCartridge card = GbFlashCartridge.identify(GbFlashProtocol.Bus.GBA, link.header(),
                ignored -> new GbFlashCartridge.Profile("Test DACS", image.length, 6, referenceSave.length, 0, false));
            check(Arrays.equals(referenceSave, card.readSave(link)), "DACS read from the mapped ROM region");
            expectFailure(() -> card.writeSave(link, referenceSave));
        }
    }

    private static byte[] dump(GbFlashCartridge cart, GbFlashProtocol link) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!cart.readGame(link, bytes)) throw new IOException("GBA checksum did not match.");
        return bytes.toByteArray();
    }

    private static void verifyVoltageGate() throws Exception {
        Fake missing = new Fake(new byte[0x8000], 0, 0, 0, true);
        missing.switchState = 0;
        try (GbFlashProtocol link = new GbFlashProtocol(missing)) {
            expectFailure(() -> link.configureForCartridge(null, true));
        }
        check(missing.highVoltageCommands == 0, "empty slot must never request 5 V");

        Fake unreadable = new Fake(new byte[0x8000], 0, 0, 0, true);
        unreadable.legacy = true;
        try (GbFlashProtocol link = new GbFlashProtocol(unreadable)) {
            expectFailure(() -> link.configureForCartridge(null, true));
        }
        check(unreadable.highVoltageCommands == 0, "legacy invalid header must never request 5 V");

        Fake legacyGba = new Fake(gbaImage(), 0, 0, 0, true);
        legacyGba.legacy = true;
        try (GbFlashProtocol link = new GbFlashProtocol(legacyGba)) {
            check(link.configureForCartridge(null, true) == GbFlashProtocol.Bus.GBA, "legacy GBA detection");
        }
        check(legacyGba.highVoltageCommands == 0, "identified GBA must never request 5 V");

        Fake legacyGb = new Fake(gbImage(0, 0, 0, false), 0, 0, 0, false);
        legacyGb.legacy = true;
        try (GbFlashProtocol link = new GbFlashProtocol(legacyGb)) {
            check(link.configureForCartridge(null, false) == GbFlashProtocol.Bus.GB, "legacy GB low-voltage detection");
        }
        check(legacyGb.highVoltageCommands == 0, "polling must stay at 3.3 V even for a verified GB cartridge");
        legacyGb = new Fake(gbImage(0, 0, 0, false), 0, 0, 0, false);
        legacyGb.legacy = true;
        legacyGb.dirtyThirdHeader = true;
        try (GbFlashProtocol link = new GbFlashProtocol(legacyGb)) {
            expectFailure(() -> link.configureForCartridge(null, true));
        }
        check(legacyGb.highVoltageCommands == 0, "a third header mismatch must prevent 5 V");
    }

    private static byte[] gbaImage() {
        byte[] image = pattern(0x5002);
        System.arraycopy("SIMULATED   TS1E".getBytes(StandardCharsets.US_ASCII), 0, image, 0xa0, 16);
        image[0xb2] = (byte) 0x96;
        updateChecksum(image, 0xa0, 0xbd);
        return image;
    }

    private static void updateChecksum(byte[] data, int start, int end) {
        int sum = -0x19;
        for (int i = start; i < end; i++) sum -= data[i] & 255;
        data[end] = (byte) sum;
    }

    private static byte[] pattern(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) data[i] = (byte) (17 * i + (i >>> 13) + (i >>> 22));
        return data;
    }

    private static byte[] hex(String input) {
        byte[] result = new byte[input.length() / 2];
        for (int i = 0; i < result.length; i++) result[i] = (byte) Integer.parseInt(input.substring(i * 2, i * 2 + 2), 16);
        return result;
    }

    private interface Action { void run() throws IOException; }
    private static void expectFailure(Action action) throws IOException {
        try { action.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError("expected operation to fail");
    }
    private static void check(boolean ok, String description) {
        if (!ok) throw new AssertionError(description);
    }

    private static final class Fake implements GbFlashProtocol.Transport {
        private byte[] rom;
        private final byte[] save;
        private final int mapper, saveType;
        private boolean gba;
        private final ArrayDeque<byte[]> replies = new ArrayDeque<>();
        private int address, size, method, romBank = 1, upperBank, saveBank, pending, mode, writeArgument;
        private boolean power, closed, shortReply, legacy, dirtyThirdHeader;
        private boolean flashIdMode, videoContinuation, multicart;
        private int rejectEepromWrite;
        private int switchState, highVoltageCommands, gbHeaders;
        private int tamaRegister, tamaAddress, tamaMode, tamaData;

        Fake(byte[] image, int ramSize, int mapper, int saveType, boolean gba) {
            rom = image;
            save = pattern(ramSize);
            this.mapper = mapper;
            this.saveType = saveType;
            this.gba = gba;
            switchState = gba ? 1 : 3;
        }

        @Override public void close() { closed = true; }

        @Override public byte[] read(int length) {
            byte[] reply = replies.removeFirst();
            check(reply.length == length, "firmware reply size " + reply.length + " vs " + length);
            if (shortReply && length > 8) return Arrays.copyOf(reply, reply.length - 1);
            return reply;
        }

        private void reply(int value) { replies.add(new byte[]{(byte) value}); }

        @Override public void write(byte[] bytes) {
            if (pending != 0) {
                if (pending == 0xc6 && rejectEepromWrite > 0 && --rejectEepromWrite == 0) {
                    pending = 0;
                    reply(0);
                    return;
                }
                if (mapper == 0xfd && pending == 0xb3 && bytes.length == 1) {
                    if (address == 0xa001) tamaRegister = bytes[0] & 15;
                    else writeTamaNibble(bytes[0] & 15);
                } else {
                    System.arraycopy(bytes, 0, save, saveOffset(pending), bytes.length);
                }
                advance(pending);
                pending = 0;
                reply(1);
                return;
            }
            int cmd = bytes[0] & 255;
            ByteBuffer data = ByteBuffer.wrap(bytes);
            switch (cmd) {
                case 0xa1:
                    reply(8);
                    replies.add(new byte[]{'L', 0, (byte) (legacy ? 13 : 16), 13, 0, 0, 0, 0});
                    reply(7);
                    replies.add("GBFlash".getBytes(StandardCharsets.UTF_8));
                    reply(7);
                    reply(0);
                    return;
                case 0xf6: reply(switchState); return;
                case 0xf4: reply(power ? 1 : 0); return;
                case 0xf2: power = true; break;
                case 0xf3: power = false; break;
                case 0xa2: mode = 2; break;
                case 0xa3: mode = 1; break;
                case 0xa4: break;
                case 0xa5:
                    highVoltageCommands++;
                    check(mode == 1 && !gba, "GB voltage");
                    break;
                case 0xb4: romBank = 1; upperBank = 0; method = 1; break;
                case 0xa6:
                    int width = data.get(1) & 255;
                    int variable = data.getInt(2), value = data.getInt(6);
                    if (width == 4 && variable == 0) address = value;
                    if (width == 2 && variable == 0) size = value;
                    if (width == 1 && variable == 1) method = value;
                    break;
                case 0xb2:
                    int reg = data.getInt(1);
                    int value8 = data.get(5) & 255;
                    if (reg >= 0x2000 && reg < 0x3000) romBank = (romBank & 256) | value8;
                    if (reg == 0x3000) romBank = (romBank & 255) | (value8 << 8);
                    if (reg == 0x4000) {
                        if (mapper == 0x10 || mapper == 0x1e)
                            check(value8 < 8, "RAM bank selection leaves the RTC and rumble registers alone");
                        upperBank = value8;
                        saveBank = value8;
                    }
                    break;
                case 0xb1:
                    if (method == 3 && mapper == 0xfd) {
                        if (tamaRegister == 13) reply((save[tamaAddress] & 255) >>> 4);
                        else if (tamaRegister == 12) reply(save[tamaAddress] & 15);
                        else reply(1);
                    } else if (method == 3) readSave(cmd);
                    else {
                        int upperRomBank = mapper == 3 ? upperBank << (multicart ? 4 : 5) : 0;
                        int position = address < 0x4000 ? upperRomBank * 0x4000 + address
                            : ((upperRomBank | romBank) * 0x4000 + (address - 0x4000));
                        if (mapper == 0 || mapper == 8 || mapper == 9) position = address;
                        byte[] response = Arrays.copyOfRange(rom, position, position + size);
                        if (size == 0x150 && position == 0 && ++gbHeaders == 3 && dirtyThirdHeader)
                            response[0x147] ^= 1;
                        replies.add(response);
                        advance(cmd);
                    }
                    return;
                case 0:
                    check(videoContinuation, "GBA Video continuation");
                    videoContinuation = false;
                    return;
                case 0xc8:
                    check(!videoContinuation, "previous GBA Video block was acknowledged");
                    videoContinuation = true;
                case 0xc1:
                    replies.add(Arrays.copyOfRange(rom, address * 2, address * 2 + size));
                    address += size / 2;
                    return;
                case 0xc5:
                    check(bytes.length == 2 && bytes[1] == saveType, "EEPROM read mode");
                    readSave(cmd);
                    return;
                case 0xc3:
                    if (flashIdMode && address == 0 && size == 2) {
                        replies.add(saveType == 5 ? hex("C209") : hex("BFD4"));
                        return;
                    }
                    readSave(cmd);
                    return;
                case 0xb5: readSave(cmd); return;
                case 0xc6: check(bytes.length == 2 && bytes[1] == saveType, "EEPROM write mode");
                case 0xb3:
                case 0xb6:
                case 0xc4:
                case 0xc7:
                    pending = cmd;
                    writeArgument = bytes.length == 2 ? bytes[1] : 0;
                    return;
                case 0xd4:
                    int lastValue = data.getShort(bytes.length - 2);
                    int lastAddress = data.getInt(bytes.length - 6);
                    if (lastAddress == 0x5555 && lastValue == 0x90) flashIdMode = true;
                    else if (lastAddress == 0x5555 && lastValue == 0xf0) flashIdMode = false;
                    else if (lastValue == 0x30 && bytes[2] == 6)
                        Arrays.fill(save, saveBank * 65536 + lastAddress, saveBank * 65536 + lastAddress + 4096, (byte) 0xff);
                    else if (lastAddress == 0 && bytes[2] == 4) saveBank = lastValue;
                    break;
                default: throw new AssertionError("unexpected command " + cmd);
            }
            reply(1);
        }

        private int saveOffset(int command) {
            if (!gba) return command == 0xb5 || command == 0xb6 ? address : saveBank * 8192 + address - 0xa000;
            if (command == 0xc5 || command == 0xc6) return address * 8;
            if (command == 0xc7 && writeArgument == 2) return saveBank * 65536 + address * 128;
            return saveBank * 65536 + address;
        }

        private void writeTamaNibble(int nibble) {
            switch (tamaRegister) {
                case 0: romBank = (romBank & 0xf0) | nibble; break;
                case 1: romBank = (romBank & 15) | nibble << 4; break;
                case 4: tamaData = (tamaData & 0xf0) | nibble; break;
                case 5: tamaData = (tamaData & 15) | nibble << 4; break;
                case 6:
                    tamaAddress = (tamaAddress & 15) | (nibble & 1) << 4;
                    tamaMode = nibble & 2;
                    break;
                case 7:
                    tamaAddress = (tamaAddress & 0x10) | nibble;
                    if (tamaMode == 0) save[tamaAddress] = (byte) tamaData;
                    break;
                default: throw new AssertionError("Unexpected TAMA5 register " + tamaRegister);
            }
        }

        private void readSave(int command) {
            int start = saveOffset(command);
            replies.add(Arrays.copyOfRange(save, start, start + size));
            advance(command);
        }

        private void advance(int command) {
            address += command == 0xc5 || command == 0xc6 ? size / 8 : size;
        }
    }
}
