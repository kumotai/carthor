package com.kouzex.thorsms4;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Android transport for the GBFlash's two serial USB modes. */
final class GbFlashUsb implements GbFlashProtocol.Transport {
    private static final int TIMEOUT = 2000;
    private static final int BAUD = 2_000_000;
    private final UsbDeviceConnection connection;
    private final List<UsbInterface> claimed = new ArrayList<>();
    private final UsbEndpoint input;
    private final UsbEndpoint output;
    private byte[] pending = new byte[0];
    private int pendingOffset;
    private boolean closed;

    static boolean supports(UsbDevice device) {
        int vendor = device.getVendorId();
        int product = device.getProductId();
        return (vendor == 0x1a86 && product == 0x7523)
            || (vendor == 0x16c0 && product == 0x27dd);
    }

    GbFlashUsb(UsbManager manager, UsbDevice device) throws IOException {
        if (!supports(device)) throw new IOException("Select a GeekSimon GBFlash reader.");
        connection = manager.openDevice(device);
        if (connection == null) throw new IOException("Allow USB access to the GBFlash reader.");
        UsbEndpoint in = null;
        UsbEndpoint out = null;
        try {
            boolean ch340 = device.getVendorId() == 0x1a86;
            UsbInterface control = null;
            UsbInterface data = null;
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                UsbInterface candidate = device.getInterface(i);
                if (candidate.getInterfaceClass() == UsbConstants.USB_CLASS_COMM && control == null)
                    control = candidate;
                if (data != null || (!ch340 && candidate.getInterfaceClass() != UsbConstants.USB_CLASS_CDC_DATA))
                    continue;
                UsbEndpoint candidateIn = null;
                UsbEndpoint candidateOut = null;
                for (int j = 0; j < candidate.getEndpointCount(); j++) {
                    UsbEndpoint endpoint = candidate.getEndpoint(j);
                    if (endpoint.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                    if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) candidateIn = endpoint;
                    else candidateOut = endpoint;
                }
                if (candidateIn != null && candidateOut != null) {
                    data = candidate;
                    in = candidateIn;
                    out = candidateOut;
                }
            }
            if (data == null) throw new IOException("GBFlash bulk endpoints are unavailable.");
            if (ch340) {
                claim(data);
                initializeCh340();
            } else {
                if (control == null) throw new IOException("GBFlash CDC control interface is unavailable.");
                claim(control);
                claim(data);
                int id = control.getId();
                byte[] line = {(byte) BAUD, (byte) (BAUD >>> 8), (byte) (BAUD >>> 16), 0, 0, 0, 8};
                control(0x21, 0x20, 0, id, line);
                control(0x21, 0x22, 3, id, null);
            }
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
        input = in;
        output = out;
    }

    private void claim(UsbInterface candidate) throws IOException {
        if (!connection.claimInterface(candidate, true)) throw new IOException("Could not claim the GBFlash USB interface.");
        claimed.add(candidate);
    }

    // CH340 register sequence documented by usb-serial-for-android (MIT).
    private void initializeCh340() throws IOException {
        control(0xc0, 0x5f, 0, 0, new byte[2]);
        control(0x40, 0xa1, 0, 0, null);
        setCh340Baud();
        control(0xc0, 0x95, 0x2518, 0, new byte[2]);
        control(0x40, 0x9a, 0x2518, 0xc3, null);
        control(0xc0, 0x95, 0x0706, 0, new byte[2]);
        control(0x40, 0xa1, 0x501f, 0xd90a, null);
        setCh340Baud();
        control(0x40, 0xa4, 0xff9f, 0, null);
        control(0xc0, 0x95, 0x0706, 0, new byte[2]);
    }

    private void setCh340Baud() throws IOException {
        int divisor = 0x10000 - 1532620800 / BAUD;
        control(0x40, 0x9a, 0x1312, (divisor & 0xff00) | 0x83, null);
        control(0x40, 0x9a, 0x0f2c, divisor & 0xff, null);
    }

    private void control(int type, int request, int value, int index, byte[] data) throws IOException {
        int length = data == null ? 0 : data.length;
        if (connection.controlTransfer(type, request, value, index, data, length, TIMEOUT) != length)
            throw new IOException(String.format("GBFlash serial control request %02X failed.", request));
    }

    @Override public void write(byte[] data) throws IOException {
        for (int offset = 0; offset < data.length;) {
            int count = connection.bulkTransfer(output, data, offset, data.length - offset, TIMEOUT);
            if (count <= 0) throw new IOException("GBFlash USB write timed out.");
            offset += count;
        }
    }

    @Override public byte[] read(int length) throws IOException {
        byte[] data = new byte[length];
        for (int offset = 0; offset < length;) {
            if (pendingOffset == pending.length) {
                int packet = input.getMaxPacketSize();
                int size = ((length - offset + packet - 1) / packet) * packet;
                byte[] received = new byte[size];
                int count = connection.bulkTransfer(input, received, size, TIMEOUT);
                if (count <= 0) throw new IOException("GBFlash USB read stopped at " + offset + " of " + length + " bytes.");
                pending = java.util.Arrays.copyOf(received, count);
                pendingOffset = 0;
            }
            int count = Math.min(length - offset, pending.length - pendingOffset);
            System.arraycopy(pending, pendingOffset, data, offset, count);
            pendingOffset += count;
            offset += count;
        }
        return data;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        for (UsbInterface candidate : claimed) connection.releaseInterface(candidate);
        connection.close();
    }
}
