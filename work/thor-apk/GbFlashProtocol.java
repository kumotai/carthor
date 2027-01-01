package com.kouzex.thorsms4;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** GBFlash cartridge-bus commands, based on the FlashGBX protocol. */
final class GbFlashProtocol implements Closeable {
    interface Transport extends Closeable {
        void write(byte[] data) throws IOException;
        byte[] read(int length) throws IOException;
    }

    enum Bus { GB, GBA }

    static final int READ_GB = 0xb1, READ_GBA = 0xc1, READ_GBA_SRAM = 0xc3, READ_GBA_EEPROM = 0xc5;
    static final int WRITE_GB_SRAM = 0xb3, WRITE_GBA_SRAM = 0xc4, WRITE_GBA_EEPROM = 0xc6;
    private static final int CHUNK = 4096, SAVE_CHUNK = 256;
    private final Transport transport;
    final int firmware;
    final int board;
    private final int switches;
    private Bus bus;
    private boolean powered;
    private boolean synchronizedLink = true;

    GbFlashProtocol(Transport transport) throws IOException {
        this.transport = transport;
        send(0xa1);
        int size = replyByte();
        if (size != 8) throw new IOException("This USB serial device did not identify as a GBFlash.");
        ByteBuffer info = ByteBuffer.wrap(receive(size));
        int family = info.get() & 255;
        firmware = info.getShort() & 65535;
        board = info.get() & 255;
        if (family != 'L' || firmware < 12 || (board != 5 && board != 12 && board != 13))
            throw new IOException("Unsupported GBFlash firmware or hardware revision.");
        int nameSize = replyByte();
        String name = new String(receive(nameSize), StandardCharsets.UTF_8).replace("\u0000", "").trim();
        if (!name.equals("GBFlash")) throw new IOException("The USB serial device is not a GeekSimon GBFlash.");
        switches = replyByte();
        replyByte(); // Bootloader and registration capabilities.
    }

    boolean hasModeSwitch() { return firmware >= 15 && (switches & 4) != 0; }

    void configure(Bus selected) throws IOException {
        configureForCartridge(selected, true);
    }

    Bus configureForCartridge(Bus requested, boolean allowFiveVolts) throws IOException {
        if (firmware >= 15 && (switches & 6) != 0) {
            send(0xf6);
            int state = replyByte();
            if ((switches & 2) != 0 && (state & 1) == 0) throw new IOException("Insert a cartridge in the GBFlash.");
            Bus detected = (state & 2) != 0 ? Bus.GB : Bus.GBA;
            if (hasModeSwitch()) {
                if (requested != null && detected != requested)
                    throw new IOException("The selected cartridge family doesn't match the GBFlash slot switch.");
                requested = detected;
            }
        }
        if (requested != Bus.GB) {
            configureVoltage(Bus.GBA, false);
            if (GbFlashCartridge.validHeader(Bus.GBA, header())) return Bus.GBA;
            if (requested == Bus.GBA) throw new IOException("GBA header validation failed. Reseat the cartridge and retry.");
        }
        if ((switches & 1) == 0)
            throw new IOException("This GBFlash firmware cannot safely switch cartridge modes while probing. GBA was not detected.");
        // Only a valid GB/GBC header at 3.3 V may authorize 5 V. A missing, dirty
        // or unreadable GBA cartridge must never be treated as a 5 V cartridge.
        configureVoltage(Bus.GB, false);
        byte[] first = header();
        if (!GbFlashCartridge.validHeader(Bus.GB, first))
            throw new IOException("No verified GB, GBC or GBA header. Reseat the cartridge and retry.");
        if (allowFiveVolts) {
            if (!java.util.Arrays.equals(first, header()) || !java.util.Arrays.equals(first, header()))
                throw new IOException("The GB/GBC header changed during voltage confirmation.");
            configureVoltage(Bus.GB, true);
            if (!java.util.Arrays.equals(first, header()))
                throw new IOException("The cartridge header changed after switching to GB/GBC mode.");
        }
        return Bus.GB;
    }

    private void configureVoltage(Bus selected, boolean fiveVolts) throws IOException {
        if (fiveVolts && selected != Bus.GB) throw new IOException("5 V is only available for a verified GB or GBC cartridge.");
        if ((switches & 1) != 0) ackCommand(0xf3);
        ackCommand(selected == Bus.GBA ? 0xa2 : 0xa3);
        ackCommand(fiveVolts ? 0xa5 : 0xa4);
        variable(1, selected == Bus.GBA ? 12 : 11, 0);
        variable(1, 0, selected == Bus.GBA ? 2 : 1);
        if (selected == Bus.GBA) variable(1, 16, 0);
        variable(4, 0, 0);
        bus = selected;
        if ((switches & 1) != 0) {
            if (fiveVolts) {
                variable(4, 1, 5000);
                variable(1, 15, 1);
            }
            send(0xf4);
            if (replyByte() == 0) {
                ackCommand(selected == Bus.GBA ? 0xa2 : 0xa3);
                ackCommand(0xf2);
            }
            powered = true;
        }
        try { Thread.sleep(100); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("GBFlash operation interrupted.", e);
        }
    }

    byte[] header() throws IOException {
        if (bus == Bus.GB) ackCommand(0xb4);
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        readRom(0, bus == Bus.GB ? 0x150 : 0x180, data);
        return data.toByteArray();
    }

    void requireSameHeader(byte[] expected) throws IOException {
        if (!java.util.Arrays.equals(expected, header()))
            throw new IOException("The cartridge header changed. Reseat the cartridge before trying again.");
    }

    void readRom(int address, int length, OutputStream target) throws IOException {
        requireBus();
        if (bus == Bus.GB) variable(1, 1, 1);
        readRange(bus == Bus.GBA ? address >>> 1 : address, length,
            bus == Bus.GBA ? READ_GBA : READ_GB, 0, target);
    }

    void readGba3dRom(int length, OutputStream target) throws IOException {
        if (bus != Bus.GBA || length <= 0 || length % CHUNK != 0)
            throw new IOException("Invalid GBA Video ROM length.");
        variable(2, 0, CHUNK);
        variable(2, 1, CHUNK);
        variable(4, 0, 0);
        for (int remaining = length; remaining > 0; remaining -= CHUNK) {
            send(0xc8);
            target.write(receive(CHUNK));
            send(0);
        }
    }

    void gbRegister(int address, int value) throws IOException {
        if (bus != Bus.GB || address < 0 || address >= 0x8000) throw new IOException("Invalid GB/GBC mapper register.");
        write(ByteBuffer.allocate(6).put((byte) 0xb2).putInt(address).put((byte) value).array());
        acknowledge(0xb2);
    }

    void gbPeripheralRegister(int offset, int value) throws IOException {
        if (bus != Bus.GB || (offset != 0 && offset != 1))
            throw new IOException("Invalid GB/GBC peripheral register.");
        writeSave(offset, new byte[]{(byte) value}, WRITE_GB_SRAM);
    }

    int readGbPeripheralRegister() throws IOException {
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream(1);
        readSave(0, 1, READ_GB, data);
        return data.toByteArray()[0] & 255;
    }

    void readSave(int address, int length, int command, OutputStream target) throws IOException {
        readSave(address, length, command, 0, target);
    }

    void readSave(int address, int length, int command, int argument, OutputStream target) throws IOException {
        requireBus();
        if (bus == Bus.GB) {
            variable(1, 1, 3);
            variable(1, 8, 1);
        }
        try {
            readRange(bus == Bus.GB ? 0xa000 + address : address, length, command, argument, target);
        } finally {
            if (bus == Bus.GB && synchronizedLink) variable(1, 8, 0);
        }
    }

    void writeSave(int address, byte[] contents, int command) throws IOException {
        writeSave(address, contents, command, 0);
    }

    void writeSave(int address, byte[] contents, int command, int argument) throws IOException {
        requireBus();
        if (bus == Bus.GB) {
            variable(1, 1, 4);
            variable(1, 9, 1);
        }
        try {
            variable(4, 0, bus == Bus.GB ? 0xa000 + address : address);
            int previous = 0;
            for (int offset = 0; offset < contents.length;) {
                int count = Math.min(SAVE_CHUNK, contents.length - offset);
                if (previous != count) variable(2, 0, count);
                send(command, argument);
                write(java.util.Arrays.copyOfRange(contents, offset, offset + count));
                acknowledge(command);
                previous = count;
                offset += count;
            }
        } finally {
            if (bus == Bus.GB && synchronizedLink) variable(1, 9, 0);
        }
    }

    private void readRange(int address, int length, int command, int argument, OutputStream target) throws IOException {
        variable(4, 0, address);
        int previous = 0;
        for (int remaining = length; remaining > 0;) {
            int count = Math.min(CHUNK, remaining);
            if (count != previous) variable(2, 0, count);
            send(command, argument);
            target.write(receive(count));
            previous = count;
            remaining -= count;
        }
    }

    private void requireBus() throws IOException {
        if (bus == null) throw new IOException("Configure the GBFlash cartridge family first.");
    }

    void variable(int width, int index, int value) throws IOException {
        write(ByteBuffer.allocate(10).put((byte) 0xa6).put((byte) width).putInt(index).putInt(value).array());
        acknowledge(0xa6);
    }

    private void send(int command) throws IOException { write(new byte[]{(byte) command}); }

    private void send(int command, int argument) throws IOException {
        if (argument == 0) send(command);
        else write(new byte[]{(byte) command, (byte) argument});
    }

    void gbaFlashCommands(int... addressValuePairs) throws IOException {
        if (bus != Bus.GBA || addressValuePairs.length % 2 != 0) throw new IOException("Invalid GBA save command.");
        ByteBuffer packet = ByteBuffer.allocate(3 + addressValuePairs.length * 3);
        packet.put((byte) 0xd4).put((byte) 0).put((byte) (addressValuePairs.length / 2));
        for (int i = 0; i < addressValuePairs.length; i += 2)
            packet.putInt(addressValuePairs[i]).putShort((short) addressValuePairs[i + 1]);
        write(packet.array());
        acknowledge(0xd4);
    }

    void readMbc7Save(int length, OutputStream target) throws IOException {
        if (bus != Bus.GB || (length != 256 && length != 512)) throw new IOException("Invalid MBC7 EEPROM size.");
        variable(4, 0, 0);
        variable(2, 0, 32);
        for (int bytes = 0; bytes < length; bytes += 32) {
            send(0xb5);
            target.write(receive(32));
        }
    }

    void writeMbc7Save(byte[] bytes) throws IOException {
        if (bus != Bus.GB || (bytes.length != 256 && bytes.length != 512))
            throw new IOException("Invalid MBC7 EEPROM size.");
        variable(4, 0, 0);
        variable(2, 0, 32);
        for (int offset = 0; offset < bytes.length; offset += 32) {
            send(0xb6);
            write(java.util.Arrays.copyOfRange(bytes, offset, offset + 32));
            acknowledge(0xb6);
        }
    }

    private void ackCommand(int command) throws IOException {
        send(command);
        acknowledge(command);
    }

    private void acknowledge(int command) throws IOException {
        int response = replyByte();
        if (response == 1 || response == 3) return;
        synchronizedLink = false;
        throw new IOException(String.format("GBFlash command %02X was rejected (%02X).", command, response));
    }

    private int replyByte() throws IOException { return receive(1)[0] & 255; }

    private byte[] receive(int count) throws IOException {
        if (count == 0) return new byte[0];
        try {
            byte[] data = transport.read(count);
            if (data.length != count) throw new IOException("Incomplete GBFlash response.");
            return data;
        } catch (IOException e) {
            synchronizedLink = false;
            throw e;
        }
    }

    private void write(byte[] data) throws IOException {
        if (!synchronizedLink) throw new IOException("Reconnect the GBFlash to recover the serial session.");
        try { transport.write(data); }
        catch (IOException e) {
            synchronizedLink = false;
            throw e;
        }
    }

    void powerDown() throws IOException {
        if (powered && synchronizedLink) {
            ackCommand(0xf3);
            powered = false;
        }
    }

    @Override public void close() throws IOException {
        try {
            powerDown();
        } finally {
            transport.close();
        }
    }
}
