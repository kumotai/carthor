package com.kouzex.thorsms4;

import android.app.*;
import android.content.*;
import android.hardware.usb.*;
import android.util.Base64;

public final class ReaderUsb {
    static final Object SESSION_LOCK = new Object();
    private final UsbManager manager;
    private final Context context;
    private UsbDeviceConnection connection;
    private UsbEndpoint input, output;

    ReaderUsb(Context context) {
        this.context = context.getApplicationContext();
        manager = (UsbManager)this.context.getSystemService(Context.USB_SERVICE);
    }

    UsbDevice attachedReader() {
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (device.getVendorId() == 0xffab && device.getProductId() == 0xdd03) return device;
        }
        return null;
    }

    boolean hasPermission(UsbDevice device) {
        return manager.hasPermission(device);
    }

    String readInsertedCartridge(boolean recover) throws java.io.IOException {
        synchronized (SESSION_LOCK) {
            String state = open(recover);
            if (!"ready".equals(state)) throw new java.io.IOException(state);
            try {
                clear(0x81);
                clear(2);
                if (!"".equals(control(0xa3, 0)) || Base64.decode(control(0xa2, 8), 0).length != 8)
                    throw new java.io.IOException("Could not initialize the SMS4.");
                romTransfer(new byte[8], 0, true);
                android.os.SystemClock.sleep(recover ? 1000 : 150);
                byte[] idCommand = {(byte) 0x90, 0, 0, 0, 0, 0, 0, 0};
                byte[] id = romTransfer(idCommand, 4, false);
                if (java.util.Arrays.equals(id, new byte[4])
                        || java.util.Arrays.equals(id, new byte[]{-1, -1, -1, -1})) return null;
                byte[] header = (id[3] & 0x10) == 0 ? romTransfer(new byte[8], 512, false) : null;
                if (!java.util.Arrays.equals(id, romTransfer(idCommand, 4, false)))
                    throw new java.io.IOException("The cartridge changed during detection.");
                if (header == null) return "3DS cartridge";
                DsSaveReader.checkDsHeader(header);
                String code = new String(header, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
                if (!code.matches("[A-Z0-9]{4}")) throw new java.io.IOException("Invalid DS game code.");
                return CarthorLibrary.title(code, new String(header, 0, 12, java.nio.charset.StandardCharsets.US_ASCII));
            } finally {
                close();
            }
        }
    }

    void requestPermission(UsbDevice device, String action) {
        Intent result = new Intent(action).setPackage(context.getPackageName());
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, result,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
    }

    synchronized String open(boolean resetConfiguration) {
        close();
        UsbDevice device = attachedReader();
        if (device == null) return "Connect the SMS4 to the Thor and try again.";
        if (!hasPermission(device)) return "The SMS4 needs USB access. Tap the action again to allow access.";
        for (int i=0; i<device.getInterfaceCount(); i++) {
                UsbInterface iface = device.getInterface(i);
                if (iface.getId()!=0) continue;
                for (int j=0; j<iface.getEndpointCount(); j++) {
                    UsbEndpoint ep=iface.getEndpoint(j);
                    if (ep.getType()!=UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                    if (ep.getAddress()==0x81) input=ep;
                    if (ep.getAddress()==2) output=ep;
                }
                connection=manager.openDevice(device);
                if(resetConfiguration && connection!=null && device.getConfigurationCount()==1)
                    connection.setConfiguration(device.getConfiguration(0));
                if (input!=null && output!=null && connection!=null && connection.claimInterface(iface,true)) return "ready";
                close();
                return "Could not claim the SMS4 USB interface.";
        }
        return "Could not find the SMS4 USB interface.";
    }

    public synchronized void close() {
        if (connection!=null) connection.close();
        connection=null;
        input=null;
        output=null;
    }
    synchronized int clear(int endpoint) {
        return connection.controlTransfer(2,1,0,endpoint,null,0,5000);
    }
    synchronized String control(int request,int length) {
        if (!((request==0xa3 && length==0)||(request==0xa2 && length==8))) return "!";
        byte[] b=new byte[length];
        return encode(b,connection.controlTransfer(0xc0,request,1,0,b,length,5000));
    }
    private String encode(byte[] bytes,int count) {
        return count<0 ? "!" : Base64.encodeToString(bytes,0,count,Base64.NO_WRAP);
    }
    void writeSavePacket(byte[] packet,byte[] data)throws java.io.IOException {
        exchange(packet,0);
        if(connection.bulkTransfer(output,data,data.length,5000)!=data.length)
            throw new java.io.IOException("Incomplete save write. The pre-restore backup was kept.");
    }
    byte[] romTransfer(byte[] command,int length,boolean reset)throws java.io.IOException{
        byte[] packet=new byte[32];
        packet[0]=0x60;
        packet[1]=(byte)0xa5;
        packet[6]=(byte)length;
        packet[7]=(byte)(length>>>8);
        System.arraycopy(command,0,packet,11,8);
        if(reset)packet[19]=(byte)0xf0;
        return exchange(packet,length);
    }
    byte[] exchange(byte[] packet,int length)throws java.io.IOException{
        if(connection.bulkTransfer(output,packet,32,5000)!=32 ||
                connection.bulkTransfer(output,new byte[0],0,5000)!=0)throw new java.io.IOException("SMS4 command failed");
        byte[] reply=new byte[length];
        if(length>0){
            int count=connection.bulkTransfer(input,reply,length,5000);
            if(count!=length)throw new java.io.IOException(String.format(java.util.Locale.ROOT,
                "Incomplete SMS4 %02X reply (%d of %d bytes).",packet[1]&255,count,length));
        }
        return reply;
    }
}
