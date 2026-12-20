package com.kouzex.thorsms4;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Random;

public final class DsSaveReaderTest {
    private static byte[] fixture;
    private static int count;

    private static final class Cart implements DsSaveReader.Bus {
        final byte[] memory;
        final byte[] header = Arrays.copyOf(fixture, 512);
        final byte[] id = {(byte) 0xc2, 0x0f, 0, 0};
        final byte[] probe;
        boolean shortReply, swap, corruptSecondRead, refuseWrite, infraredTiming, archived, badWrap;
        int noisyProbes;
        int infraredReadFlag = 15;
        byte infraredIdle;
        int offsetZeroReads, idReads, writes;
        int requiredReadFlag = -1;
        int disconnectAfterWrite = -1;
        int badWrapAddress = -1;

        Cart(int size, int manufacturer, int type, int capacity, int family) {
            memory = new byte[size];
            new Random(4100 + size).nextBytes(memory);
            probe = new byte[]{(byte) manufacturer, (byte) type, (byte) capacity, 0, 0,
                (byte) manufacturer, (byte) type, (byte) capacity, (byte) family};
        }

        void code(String code, int mode, int revision) throws Exception {
            System.arraycopy(code.getBytes("US-ASCII"), 0, header, 12, 4);
            header[18] = (byte) mode;
            header[30] = (byte) revision;
            ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putShort(0x15e,
                (short) DsSaveReader.crc(header, 0, 0x15e, 0xa001, false));
        }

        @Override public byte[] rom(int opcode, int count) {
            if (opcode == 0 && count == 512) return header.clone();
            if (opcode == 0x90 && count == 4) {
                byte[] reply = id.clone();
                if (++idReads > 1 && swap) reply[1] ^= 1;
                return reply;
            }
            throw new AssertionError("Unexpected ROM probe");
        }

        @Override public byte[] read(byte[] packet, int count) {
            if (packet[0] != 0x60 || packet.length != 32) throw new AssertionError("Invalid SMS4 command length");
            int opcode = packet[1] & 255;
            if (opcode == 0xa0 && count == 9) {
                if (noisyProbes > 0) {
                    noisyProbes--;
                    return new byte[]{0x0f, (byte) 0x80, 0, 0, 2, 0x0f, (byte) 0x80, 0, 0};
                }
                return probe.clone();
            }
            if (opcode != 0xa2 || memory.length == 0) throw new AssertionError("Unexpected SPI command");
            if (requiredReadFlag >= 0 && packet[10] != requiredReadFlag)
                throw new AssertionError("Unexpected SMS4 read timing");
            ByteBuffer fields = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
            if (fields.getInt(6) != count) throw new AssertionError("Length field was wrong");
            int address = fields.getInt(2);
            byte[] reply = new byte[shortReply ? count - 1 : count];
            if (probe[5] == (byte) 0xc2 && probe[6] == 0x22 &&
                    (packet[10] != 7 || packet[11] != 3 || packet[18] != 3))
                throw new AssertionError("Wrong Macronix flash read framing");
            if (probe[5] == 0x20 && (probe[6] == 0x40 || probe[6] == (byte) 0x80) && probe[7] == 0x11 &&
                    (packet[10] != 7 || packet[11] != 3 || packet[18] != 3))
                throw new AssertionError("Wrong Micron 128 KiB flash read framing");
            if (infraredTiming && packet[10] != infraredReadFlag) {
                Arrays.fill(reply, infraredIdle);
                return reply;
            }
            int domain = Math.min(memory.length, packet[11] == 2 ? 65536 : memory.length);
            for (int i = 0; i < reply.length; i++) reply[i] = memory[(address + i) % domain];
            if (badWrap && (address == memory.length || address == memory.length - 256)) reply[0] ^= 1;
            if (address == badWrapAddress) reply[reply.length - 1] ^= 1;
            if (address == 0 && ++offsetZeroReads == 2 && corruptSecondRead) reply[0] ^= 1;
            return reply;
        }

        @Override public void write(byte[] packet, byte[] data) throws IOException {
            if (!archived) throw new AssertionError("Restore tried to write before backing up");
            ByteBuffer fields = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
            int address = fields.getInt(2);
            if (packet[1] != (byte) 0xa1 || fields.getInt(6) != data.length || address % data.length != 0)
                throw new AssertionError("Incorrect sector write framing");
            if (probe[8] == 1 && (packet[10] != 1 || packet[11] != 1 || packet[12] != 15 ||
                    packet[18] != 0x0b || packet[22] != 2 || data.length != 512))
                throw new AssertionError("Wrong 512-byte EEPROM write framing");
            if (probe[8] == 2 && memory.length < 131072 && (packet[10] != 1 || packet[11] != 2 ||
                    (packet[12] & 255) != (memory.length == 8192 ? 31 : 127) ||
                    packet[22] != 2))
                throw new AssertionError("Wrong EEPROM address width or programming page");
            if (memory.length == 131072 && probe[5] == (byte) 0xff &&
                    (packet[10] != 1 || packet[11] != 3 || (packet[12] & 255) != 255 ||
                    packet[19] != 5 || packet[20] != 6 || packet[22] != 2 || data.length != 16384))
                throw new AssertionError("Wrong 128 KiB EEPROM address width or programming page");
            if (probe[5] == 0x62 && (packet[10] != (probe[6] == 0x26 ? 15 : 7) || packet[11] != 3 ||
                    (packet[12] & 255) != 255 || packet[22] != 0x0a ||
                    (packet[23] & 255) != 0xd8 || data.length != 65536))
                throw new AssertionError("Wrong Sanyo erase or write framing");
            if (probe[5] == 0x20 && probe[6] == 0x40 && probe[7] == 0x14 &&
                    (packet[10] != 1 || packet[11] != 3 || (packet[12] & 255) != 255 ||
                    packet[22] != 0x0a || (packet[23] & 255) != 0xd8 || data.length != 65536))
                throw new AssertionError("Wrong M45PE80 erase or write framing");
            if (probe[5] == 0x20 && probe[6] == 0x20 && probe[7] == 0x14 &&
                    (packet[10] != 1 || packet[11] != 3 || (packet[12] & 255) != 255 ||
                    packet[22] != 0x02 || (packet[23] & 255) != 0xd8 || data.length != 65536))
                throw new AssertionError("Wrong M25P80 erase or write framing");
            if (probe[5] == 0x20 && probe[6] == (byte) 0x80 && probe[7] == 0x14 &&
                    (packet[10] != 1 || packet[11] != 3 || (packet[12] & 255) != 255 ||
                    packet[22] != 0x0a || (packet[23] & 255) != 0xd8 || data.length != 65536))
                throw new AssertionError("Wrong M25PE80 erase or write framing");
            if (probe[5] == (byte) 0xc2 && ((probe[6] == 0x20 && probe[7] == 0x17) ||
                    (probe[6] == 0x22 && probe[7] == 0x11)) &&
                    (packet[10] != 7 || packet[11] != 3 || packet[12] != 31 ||
                    packet[22] != 2 || packet[23] != 0x20 || data.length != 4096))
                throw new AssertionError("Wrong Macronix sector erase or write framing");
            writes++;
            if (probe[5] == 0x20 && probe[6] == 0x20 && probe[7] == 0x17) {
                int flag = packet[10] & 255;
                if (packet[11] != 3 || (packet[12] & 255) != 255 || packet[22] != 2 ||
                    (packet[23] & 255) != 0xd8 || data.length != 65536 || (flag != 1 && flag != 7))
                    throw new AssertionError("Wrong M25P64 sector framing");
                if (!refuseWrite) {
                    for (int i = 0; i < data.length; i++) {
                        if (flag == 7 && data[i] != (byte) 0xff)
                            throw new AssertionError("Erase request included program data");
                        memory[address + i] = flag == 7 ? (byte) 0xff : (byte) (memory[address + i] & data[i]);
                    }
                }
                return;
            }
            if (!refuseWrite) System.arraycopy(data, 0, memory, address, data.length);
        }

        @Override public void waitForWrite() throws IOException {
            if (writes == disconnectAfterWrite) throw new IOException("Reader disconnected during write.");
        }
    }

    private static void require(boolean expected) {
        if (!expected) throw new AssertionError("Case " + count + " failed");
        count++;
    }

    private static void rejects(Cart cart, String message) throws Exception {
        try {
            DsSaveReader.backup(cart, code -> 0, progress -> {});
            throw new AssertionError("Expected " + message);
        } catch (IOException expected) { require(expected.getMessage().contains(message)); }
    }

    public static void main(String[] args) throws Exception {
        fixture = Files.readAllBytes(Paths.get(args[0]));
        for (String path : args) {
            byte[] captured = Files.readAllBytes(Paths.get(path));
            DsSaveReader.checkDsHeader(captured);
            require(true);
        }
        for (Cart noisy : new Cart[]{new Cart(8192, 255, 255, 255, 2),
                new Cart(524288, 0x20, 0x40, 0x13, 3), new Cart(131072, 0xc2, 0x22, 0x11, 3)}) {
            noisy.noisyProbes = 2;
            require(Arrays.equals(noisy.memory, DsSaveReader.backup(noisy, code -> 8192, ignored -> {}).data));
            require(noisy.writes == 0);
        }
        Cart idleFlash = new Cart(524288, 0x20, 0x40, 0x13, 3);
        Arrays.fill(idleFlash.memory, (byte) 0);
        rejects(idleFlash, "only zeroes");
        require(idleFlash.writes == 0);
        Cart infrared = new Cart(524288, 0x20, 0x40, 0x13, 3);
        infrared.code("IPGJ", 0, 0);
        infrared.noisyProbes = 10;
        byte[] fixtureSave = Files.readAllBytes(Paths.get("outputs/thor-sms4/Pokemon SoulSilver (JP) 261208-215001.sav"));
        System.arraycopy(fixtureSave, 0, infrared.memory, 0, fixtureSave.length);
        DsSaveReader.Save recovered = DsSaveReader.backup(infrared, code -> 0, ignored -> {});
        require(Arrays.equals(fixtureSave, recovered.data) && recovered.restoreSize == 0 && infrared.writes == 0);
        infrared.noisyProbes = 10;
        Arrays.fill(infrared.memory, (byte) 0xff);
        rejects(infrared, "could not verify");
        infrared.noisyProbes = 0;
        Arrays.fill(infrared.memory, (byte) 0);
        rejects(infrared, "could not verify");
        require(infrared.writes == 0);
        System.arraycopy(fixtureSave, 0, infrared.memory, 0, fixtureSave.length);
        require(Arrays.equals(fixtureSave, DsSaveReader.backup(infrared, code -> 0, ignored -> {}).data));
        for (String code : new String[]{"YJ9E", "AD3E"}) {
            Cart sanyo = new Cart(256 * 1024, 0x62, 0x16, 0, 3);
            sanyo.code(code, 0, 0);
            sanyo.requiredReadFlag = 7;
            DsSaveReader.Save original = DsSaveReader.backup(sanyo, id -> 0, ignored -> {});
            require(Arrays.equals(sanyo.memory, original.data));
            byte[] changed = original.data.clone();
            changed[0] ^= 1;
            changed[changed.length - 1] ^= 1;
            require(DsSaveReader.restore(sanyo, id -> 0, original, changed, backup -> {
                require(Arrays.equals(original.data, backup));
                sanyo.archived = true;
            }, ignored -> {}));
            require(sanyo.writes == 2 && Arrays.equals(changed, sanyo.memory));
            DsSaveReader.Save current = DsSaveReader.backup(sanyo, id -> 0, ignored -> {});
            require(DsSaveReader.restore(sanyo, id -> 0, current, original.data, backup -> {
                require(Arrays.equals(changed, backup));
            }, ignored -> {}));
            require(sanyo.writes == 4 && Arrays.equals(original.data, sanyo.memory));
        }
        Cart otherSanyo = new Cart(256 * 1024, 0x62, 0x16, 0, 3);
        otherSanyo.requiredReadFlag = 15;
        DsSaveReader.Save other = DsSaveReader.backup(otherSanyo, code -> 0, ignored -> {});
        require(Arrays.equals(otherSanyo.memory, other.data) && other.restoreSize == 0);
        for (int size = 512; size <= 131072; size *= 2) {
            Cart cart = new Cart(size, 255, 255, 255, size == 512 ? 1 : 2);
            final int expected = size;
            DsSaveReader.Save save = DsSaveReader.backup(cart, code -> expected, ignored -> {});
            require(Arrays.equals(cart.memory, save.data));
            Arrays.fill(cart.memory, (byte) 255);
            require(Arrays.equals(cart.memory, DsSaveReader.backup(cart, code -> expected, ignored -> {}).data));
            rejects(cart, "capacity");
        }
        Cart mismatched = new Cart(8192, 255, 255, 255, 2);
        try {
            DsSaveReader.backup(mismatched, code -> 65536, ignored -> {});
            throw new AssertionError("A smaller save was repeated up to the catalog size");
        } catch (IOException e) { require(e.getMessage().contains("expects 65536")); }
        Cart repeatedHeader = new Cart(65536, 255, 255, 255, 2);
        System.arraycopy(repeatedHeader.memory, 0, repeatedHeader.memory, 8192, 512);
        require(Arrays.equals(repeatedHeader.memory, DsSaveReader.backup(repeatedHeader, code -> 0, ignored -> {}).data));
        for (int type : new int[]{0x20, 0x40, 0x50, 0x80}) {
            for (int exponent = 0x11; exponent <= 0x18; exponent++) {
                Cart cart = new Cart(1 << exponent, 0x20, type, exponent, 3);
                require(Arrays.equals(cart.memory, DsSaveReader.backup(cart, code -> 0, ignored -> {}).data));
            }
        }
        for (int[] chip : new int[][]{{0x16, 262144}, {0x42, 262144}, {0x11, 524288}, {0x26, 1048576}}) {
            Cart cart = new Cart(chip[1], 0x62, chip[0], 0, 3);
            require(Arrays.equals(cart.memory, DsSaveReader.backup(cart, code -> 0, ignored -> {}).data));
        }
        Cart nor = new Cart(8388608, 0xc2, 0x20, 0x17, 3);
        nor.code("VAAV", 2, 0);
        DsSaveReader.Save norOriginal = DsSaveReader.backup(nor, code -> 0, ignored -> {});
        require(Arrays.equals(nor.memory, norOriginal.data) && norOriginal.restoreSize == 4096);
        byte[] norReplacement = norOriginal.data.clone();
        norReplacement[0x7f0000] ^= 1;
        require(DsSaveReader.restore(nor, code -> 0, norOriginal, norReplacement, original -> {
            require(Arrays.equals(norOriginal.data, original));
            nor.archived = true;
        }, ignored -> {}));
        DsSaveReader.Save norChanged = DsSaveReader.backup(nor, code -> 0, ignored -> {});
        require(DsSaveReader.restore(nor, code -> 0, norChanged, norOriginal.data, changed -> {
            require(Arrays.equals(norReplacement, changed));
        }, ignored -> {}));
        require(nor.writes == 2 && Arrays.equals(nor.memory, norOriginal.data));
        nor.code("VAAE", 2, 0);
        require(DsSaveReader.backup(nor, code -> 0, ignored -> {}).restoreSize == 0);
        Cart band = new Cart(8 * 1024 * 1024, 0x20, 0x20, 0x17, 3);
        band.code("AXBJ", 0, 1);
        int sectorStart = 0x7d0000;
        Arrays.fill(band.memory, sectorStart, sectorStart + 65536, (byte) 0xff);
        DsSaveReader.Save bandOriginal = DsSaveReader.backup(band, code -> 0, ignored -> {});
        require(bandOriginal.restoreSize == 65536);
        byte[] bandFirstEdit = bandOriginal.data.clone();
        bandFirstEdit[sectorStart] = (byte) 0xfe;
        require(DsSaveReader.restore(band, code -> 0, bandOriginal, bandFirstEdit, original -> {
            require(Arrays.equals(bandOriginal.data, original));
            band.archived = true;
        }, ignored -> {}));
        require(band.writes == 1 && Arrays.equals(band.memory, bandFirstEdit));
        DsSaveReader.Save bandChanged = DsSaveReader.backup(band, code -> 0, ignored -> {});
        byte[] bandSecondEdit = bandOriginal.data.clone();
        bandSecondEdit[sectorStart] = (byte) 0xfd;
        band.refuseWrite = true;
        try {
            DsSaveReader.restore(band, code -> 0, bandChanged, bandSecondEdit, original -> {}, ignored -> {});
            throw new AssertionError("M25P64 programmed after a failed erase");
        } catch (IOException e) {
            require(e.getMessage().contains("erase did not verify") && band.writes == 2);
            require(Arrays.equals(band.memory, bandFirstEdit));
        }
        band.refuseWrite = false;
        require(DsSaveReader.restore(band, code -> 0, bandChanged, bandSecondEdit, original -> {
            require(Arrays.equals(bandFirstEdit, original));
        }, ignored -> {}));
        require(band.writes == 4 && Arrays.equals(band.memory, bandSecondEdit));
        DsSaveReader.Save bandUpdated = DsSaveReader.backup(band, code -> 0, ignored -> {});
        require(DsSaveReader.restore(band, code -> 0, bandUpdated, bandOriginal.data, original -> {}, ignored -> {}));
        require(band.writes == 5 && Arrays.equals(band.memory, bandOriginal.data));
        band.code("VAAE", 2, 0);
        require(DsSaveReader.backup(band, code -> 0, ignored -> {}).restoreSize == 0);
        band.code("AXBJ", 0, 1);
        band.probe[8] = 2;
        require(DsSaveReader.backup(band, code -> 0, ignored -> {}).restoreSize == 0);
        Cart books = new Cart(1048576, 0x20, 0x40, 0x14, 3);
        books.code("YBNP", 0, 0);
        DsSaveReader.Save booksOriginal = DsSaveReader.backup(books, code -> 0, ignored -> {});
        require(booksOriginal.restoreSize == 65536);
        byte[] modified = booksOriginal.data.clone();
        modified[0xf0000] ^= 1;
        require(DsSaveReader.restore(books, code -> 0, booksOriginal, modified, original -> {
            require(Arrays.equals(booksOriginal.data, original));
            books.archived = true;
        }, ignored -> {}));
        DsSaveReader.Save booksChanged = DsSaveReader.backup(books, code -> 0, ignored -> {});
        require(DsSaveReader.restore(books, code -> 0, booksChanged, booksOriginal.data, saved -> {
            require(Arrays.equals(modified, saved));
        }, ignored -> {}));
        require(books.writes == 2 && Arrays.equals(books.memory, booksOriginal.data));
        books.probe[0] = 0x10;
        require(DsSaveReader.backup(books, code -> 0, ignored -> {}).restoreSize == 0);
        for (int[] chip : new int[][]{{0x20, 0x20, 0x14}, {0x20, 0x80, 0x14}, {0x62, 0x26, 0}}) {
            Cart flash = new Cart(1048576, chip[0], chip[1], chip[2], 3);
            DsSaveReader.Save baseline = DsSaveReader.backup(flash, code -> 0, ignored -> {});
            require(baseline.restoreSize == 0 && Arrays.equals(baseline.data, flash.memory));
            byte[] nextImage = baseline.data.clone();
            for (int address : new int[]{255, 256, 65535, 65536, 1048575}) nextImage[address] ^= 1;
            try {
                DsSaveReader.restore(flash, code -> 0, baseline, nextImage, data -> {}, ignored -> {});
                throw new AssertionError("alternate 1 MiB flash write escaped its verification gate");
            } catch (IOException e) {
                require(flash.writes == 0 && e.getMessage().contains("incompatible"));
            }
            require(DsSaveReader.restoreAlternate1MiBFlashCandidate(flash, code -> 0, baseline, nextImage, data -> {
                if (!Arrays.equals(data, baseline.data)) throw new AssertionError("Wrong alternate 1 MiB flash pre-write backup");
                flash.archived = true;
            }, ignored -> {}));
            require(Arrays.equals(nextImage, flash.memory) && flash.writes == 3);
            DsSaveReader.Save editedFlash = DsSaveReader.backup(flash, code -> 0, ignored -> {});
            require(DsSaveReader.restoreAlternate1MiBFlashCandidate(flash, code -> 0, editedFlash, baseline.data,
                data -> {}, ignored -> {}));
            require(Arrays.equals(baseline.data, flash.memory) && flash.writes == 6);
            flash.badWrapAddress = flash.memory.length - 256;
            rejects(flash, "capacity");
            flash.badWrapAddress = -1;
            System.arraycopy(flash.memory, 0, flash.memory, flash.memory.length / 2, flash.memory.length / 2);
            rejects(flash, "mirrored");
            Arrays.fill(flash.memory, (byte) 0xff);
            require(Arrays.equals(flash.memory, DsSaveReader.backup(flash, code -> 0, ignored -> {}).data));
        }
        try {
            DsSaveReader.restoreAlternate1MiBFlashCandidate(books, code -> 0, booksOriginal, booksOriginal.data, data -> {}, ignored -> {});
            throw new AssertionError("M45PE80 entered the alternate flash path");
        } catch (IOException e) {
            require(e.getMessage().contains("profile") && books.writes == 2);
        }
        for (String code : new String[]{"C2SE", "C2SJ", "C2SP"}) {
            for (int family : new int[]{2, 3}) {
                Cart sky = new Cart(131072, 255, 255, 255, family);
                sky.code(code, 0, 0);
                DsSaveReader.Save skySave = DsSaveReader.backup(sky, gameCode -> 0, ignored -> {});
                require(Arrays.equals(sky.memory, skySave.data) && skySave.restoreSize == 0);
                byte[] update = skySave.data.clone();
                update[0xff] ^= 1;
                update[0x100] ^= 1;
                update[0xffff] ^= 1;
                update[0x10000] ^= 1;
                update[0x1ffff] ^= 1;
                try {
                    DsSaveReader.restore(sky, gameCode -> 0, skySave, update, bytes -> {}, ignored -> {});
                    throw new AssertionError("An unverified EEPROM write profile was exposed");
                } catch (IOException e) {
                    require(sky.writes == 0 && e.getMessage().contains("incompatible"));
                }
                require(DsSaveReader.restoreExplorersOfSkyCandidate(sky, gameCode -> 0, skySave, update, bytes -> {
                    if (!Arrays.equals(bytes, skySave.data)) throw new AssertionError("Incorrect Explorers of Sky archive");
                    sky.archived = true;
                }, ignored -> {}));
                require(Arrays.equals(update, sky.memory) && sky.writes == 4);
                DsSaveReader.Save edited = DsSaveReader.backup(sky, gameCode -> 0, ignored -> {});
                require(DsSaveReader.restoreExplorersOfSkyCandidate(sky, gameCode -> 0, edited, skySave.data, bytes -> {
                    if (!Arrays.equals(bytes, update)) throw new AssertionError("Wrong pre-restore archive");
                }, ignored -> {}));
                require(Arrays.equals(skySave.data, sky.memory));
                Arrays.fill(sky.memory, (byte) 0xff);
                if (family == 2) rejects(sky, "Could not verify");
                else {
                    DsSaveReader.Save erased = DsSaveReader.backup(sky, gameCode -> 0, ignored -> {});
                    require(Arrays.equals(sky.memory, erased.data) && erased.chip.contains("title-based capacity"));
                    int writes = sky.writes;
                    try {
                        DsSaveReader.restoreExplorersOfSkyCandidate(sky, gameCode -> 0, erased, update,
                            bytes -> { throw new AssertionError("Unmeasured EEPROM reached the write archive"); }, ignored -> {});
                        throw new AssertionError("Unmeasured EEPROM entered write qualification");
                    } catch (IOException e) {
                        require(e.getMessage().contains("profile") && sky.writes == writes);
                    }
                    Arrays.fill(sky.memory, (byte) 0);
                    rejects(sky, "Could not verify");
                }
            }
        }
        Cart smallerSky = new Cart(65536, 255, 255, 255, 3);
        smallerSky.code("C2SP", 0, 0);
        rejects(smallerSky, "Could not verify");
        smallerSky.code("C2SA", 0, 0);
        rejects(smallerSky, "Unsupported");
        Cart macronix = new Cart(131072, 0xc2, 0x22, 0x11, 3);
        DsSaveReader.Save macronixSave = DsSaveReader.backup(macronix, code -> 0, ignored -> {});
        require(Arrays.equals(macronix.memory, macronixSave.data) && macronixSave.restoreSize == 0);
        byte[] macronixEdit = macronixSave.data.clone();
        for (int address : new int[]{31, 32, 4095, 4096, 65535, 65536, 131071}) macronixEdit[address] ^= 1;
        try {
            DsSaveReader.restore(macronix, code -> 0, macronixSave, macronixEdit, data -> {}, ignored -> {});
            throw new AssertionError("An unverified flash write profile was exposed");
        } catch (IOException e) {
            require(macronix.writes == 0 && e.getMessage().contains("incompatible"));
        }
        require(DsSaveReader.restoreMacronix128Candidate(macronix, code -> 0, macronixSave, macronixEdit, data -> {
            if (!Arrays.equals(data, macronixSave.data)) throw new AssertionError("Wrong Macronix pre-write image");
            macronix.archived = true;
        }, ignored -> {}));
        require(Arrays.equals(macronixEdit, macronix.memory) && macronix.writes == 5);
        DsSaveReader.Save macronixEdited = DsSaveReader.backup(macronix, code -> 0, ignored -> {});
        require(DsSaveReader.restoreMacronix128Candidate(macronix, code -> 0, macronixEdited, macronixSave.data,
            data -> {}, ignored -> {}));
        require(Arrays.equals(macronixSave.data, macronix.memory) && macronix.writes == 10);
        macronix.badWrap = true;
        rejects(macronix, "capacity");
        macronix.badWrap = false;
        System.arraycopy(macronix.memory, 0, macronix.memory, 65536, 65536);
        rejects(macronix, "mirrored");
        Arrays.fill(macronix.memory, (byte) 0xff);
        require(Arrays.equals(macronix.memory, DsSaveReader.backup(macronix, code -> 0, ignored -> {}).data));
        macronix.probe[8] = 2;
        rejects(macronix, "Unsupported");
        macronix.probe[8] = 3;
        macronix.probe[0] = 0;
        rejects(macronix, "Unsupported");
        for (int flashType : new int[]{0x40, 0x80}) {
            Cart flash = new Cart(131072, 0x20, flashType, 0x11, 3);
            DsSaveReader.Save backup = DsSaveReader.backup(flash, code -> 0, ignored -> {});
            require(Arrays.equals(flash.memory, backup.data) && backup.restoreSize == 0);
            flash.badWrap = true;
            rejects(flash, "capacity");
            flash.badWrap = false;
            System.arraycopy(flash.memory, 0, flash.memory, 65536, 65536);
            rejects(flash, "mirrored");
            Arrays.fill(flash.memory, (byte) 0xff);
            require(Arrays.equals(flash.memory, DsSaveReader.backup(flash, code -> 0, ignored -> {}).data));
        }
        Cart ir = new Cart(524288, 0x20, 0x40, 0x13, 3);
        ir.probe[0] = 0x10;
        ir.infraredTiming = true;
        ir.code("IREO", 2, 0);
        require(Arrays.equals(ir.memory, DsSaveReader.backup(ir, code -> 0, ignored -> {}).data));
        ir.infraredIdle = (byte) 0xff;
        require(Arrays.equals(ir.memory, DsSaveReader.backup(ir, code -> 0, ignored -> {}).data));
        ir.infraredReadFlag = 7;
        require(Arrays.equals(ir.memory, DsSaveReader.backup(ir, code -> 0, ignored -> {}).data));
        Arrays.fill(ir.memory, (byte) 0xff);
        require(Arrays.equals(ir.memory, DsSaveReader.backup(ir, code -> 0, ignored -> {}).data));
        ir.infraredIdle = 0;
        rejects(ir, "unreadable");

        Cart noSave = new Cart(0, 255, 255, 255, 0);
        for (String code : new String[]{"AAQE", "TF2E", "TQNJ", "Y44E", "Y58E", "Y6OE", "Y6XE",
                "Y82E", "Y83E", "Y85P", "Y86P", "Y8IE", "Y8QP", "Y8SE", "Y9OE", "Y9OP", "Y9OZ"}) {
            noSave.code(code, 0, 0);
            DsSaveReader.Save withoutSave = DsSaveReader.backup(noSave, lookup -> 0, ignored -> {});
            require(withoutSave.data == null && withoutSave.restoreSize == 0);
        }
        noSave.probe[0] = 0;
        rejects(noSave, "Unsupported");
        noSave.probe[0] = (byte) 255;
        try {
            DsSaveReader.backup(noSave, lookup -> 8192, ignored -> {});
            throw new AssertionError("A catalog capacity was ignored");
        } catch (IOException expected) {
            require(expected.getMessage().contains("Unsupported"));
        }
        Cart withSave = new Cart(8192, 255, 255, 255, 2);
        withSave.code("Y9OZ", 0, 0);
        require(Arrays.equals(withSave.memory, DsSaveReader.backup(withSave, lookup -> 0, ignored -> {}).data));
        noSave.code("ATIJ", 0, 0);
        require(DsSaveReader.backup(noSave, code -> 0, ignored -> {}).data == null);
        noSave.code("ATIJ", 0, 1);
        rejects(noSave, "Unsupported");
        noSave.code("UXBP", 2, 0);
        rejects(noSave, "Unsupported");
        noSave.id[3] = (byte) 0x88;
        rejects(noSave, "DS NAND save");
        noSave.id[3] = (byte) 0x98;
        rejects(noSave, "3DS cartridge");
        Arrays.fill(noSave.id, (byte) 0);
        rejects(noSave, "No cartridge");
        Arrays.fill(noSave.id, (byte) 255);
        rejects(noSave, "No cartridge");
        Cart bad = new Cart(262144, 0x20, 0x40, 0x12, 3);
        bad.header[22] ^= 2;
        rejects(bad, "checksums");
        bad.header[22] ^= 2;
        bad.idReads = 0;
        bad.swap = true;
        rejects(bad, "changed");
        bad.swap = false;
        bad.shortReply = true;
        rejects(bad, "Incomplete");
        bad.shortReply = false;
        bad.offsetZeroReads = 0;
        bad.corruptSecondRead = true;
        rejects(bad, "differed");

        for (Cart cart : new Cart[]{new Cart(512,255,255,255,1), new Cart(8192,255,255,255,2),
                new Cart(262144,0x20,0x40,0x12,3),
                new Cart(524288,0x20,0x40,0x13,3)}) {
            DsSaveReader.Save original = DsSaveReader.backup(cart, code -> 0, ignored -> {});
            byte[] changed = original.data.clone();
            changed[changed.length - 1] ^= 1;
            require(!DsSaveReader.restore(cart, code -> 0, original, original.data, data -> {
                throw new AssertionError("An identical save should not trigger a write");
            }, ignored -> {}));
            try {
                DsSaveReader.restore(cart, code -> 0, original, changed, data -> {
                    throw new IOException("Archive is unavailable");
                }, ignored -> {});
                throw new AssertionError("Restore without an archive succeeded");
            } catch (IOException expected) {
                require(cart.writes == 0 && expected.getMessage().contains("Archive"));
            }
            cart.refuseWrite = true;
            try {
                DsSaveReader.restore(cart, code -> 0, original, changed, data -> cart.archived = true, ignored -> {});
                throw new AssertionError("Restore with failed read-back succeeded");
            } catch (IOException expected) {
                require(expected.getMessage().contains("read-back") && Arrays.equals(cart.memory, original.data));
            }
            cart.refuseWrite = false;
            require(DsSaveReader.restore(cart, code -> 0, original, changed, data -> {
                if (!Arrays.equals(data, original.data)) throw new AssertionError("Incorrect archived save");
                cart.archived = true;
            }, ignored -> {}));
            require(Arrays.equals(cart.memory, changed));
        }
        Cart changingCart = new Cart(8192, 255, 255, 255, 2);
        DsSaveReader.Save beforeChange = DsSaveReader.backup(changingCart, code -> 0, ignored -> {});
        byte[] replacement = beforeChange.data.clone();
        replacement[0] ^= 1;
        changingCart.memory[0] ^= 2;
        try {
            DsSaveReader.restore(changingCart, code -> 0, beforeChange, replacement, data -> {
                throw new AssertionError("Accepted a save that changed before confirmation");
            }, ignored -> {});
            throw new AssertionError("Completed a stale write");
        } catch (IOException expected) {
            require(changingCart.writes == 0 && expected.getMessage().contains("save changed"));
        }
        changingCart.memory[0] ^= 2;
        try {
            DsSaveReader.restore(changingCart, code -> 0, beforeChange, replacement, data -> {
                changingCart.archived = true;
                changingCart.memory[0] ^= 2;
            }, ignored -> {});
            throw new AssertionError("Wrote to a save that changed while archiving");
        } catch (IOException expected) {
            require(changingCart.writes == 0 && expected.getMessage().contains("after archiving"));
        }
        changingCart.memory[0] ^= 2;
        try {
            DsSaveReader.restore(changingCart, code -> 0, beforeChange, replacement, data -> {
                changingCart.archived = true;
            }, percent -> {
                if (percent == 100) changingCart.probe[0] = changingCart.probe[5] = 0;
            });
            throw new AssertionError("Accepted a different save-chip identity on the final read");
        } catch (IOException expected) {
            require(changingCart.writes == 1 && expected.getMessage().contains("Final restore verification"));
        }
        Cart largeEeprom = new Cart(65536, 255, 255, 255, 2);
        require(DsSaveReader.backup(largeEeprom, code -> 0, ignored -> {}).restoreSize == 0);
        DsSaveReader.Save original = DsSaveReader.backup(largeEeprom, code -> 65536, ignored -> {});
        byte[] changed = original.data.clone();
        changed[0x3fff] ^= 1;
        changed[0x4000] ^= 1;
        changed[0xffff] ^= 1;
        require(DsSaveReader.restore(largeEeprom, code -> 65536, original, changed, data -> {
            if (!Arrays.equals(data, original.data)) throw new AssertionError("Incorrect 64 KiB archive");
            largeEeprom.archived = true;
        }, ignored -> {}));
        require(Arrays.equals(largeEeprom.memory, changed) && largeEeprom.writes == 3);
        Arrays.fill(largeEeprom.memory, (byte) 0xff);
        require(DsSaveReader.backup(largeEeprom, code -> 65536, ignored -> {}).restoreSize == 0);

        Cart interrupted = new Cart(1048576, 0x20, 0x40, 0x14, 3);
        DsSaveReader.Save before = DsSaveReader.backup(interrupted, code -> 0, ignored -> {});
        byte[] edit = before.data.clone();
        edit[0] ^= 1;
        edit[65536] ^= 1;
        byte[][] archived = new byte[1][];
        interrupted.disconnectAfterWrite = 1;
        try {
            DsSaveReader.restore(interrupted, code -> 0, before, edit, data -> {
                archived[0] = data;
                interrupted.archived = true;
            }, ignored -> {});
            throw new AssertionError("Interrupted restore reported success");
        } catch (IOException e) {
            require(e.getMessage().contains("disconnected") && interrupted.writes == 1 &&
                Arrays.equals(archived[0], before.data) && interrupted.memory[0] == edit[0] &&
                interrupted.memory[65536] == before.data[65536]);
        }
        interrupted.disconnectAfterWrite = -1;
        DsSaveReader.Save partial = DsSaveReader.backup(interrupted, code -> 0, ignored -> {});
        require(DsSaveReader.restore(interrupted, code -> 0, partial, archived[0], data -> {
            if (!Arrays.equals(data, partial.data)) throw new AssertionError("Recovery failed to archive partial save");
        }, ignored -> {}));
        require(interrupted.writes == 2 && Arrays.equals(before.data, interrupted.memory));
        System.out.println(count + " native DS save simulation checks passed.");
    }
}
