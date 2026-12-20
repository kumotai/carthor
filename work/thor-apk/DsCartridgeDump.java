package com.kouzex.thorsms4;

import com.kouzex.ds.*;
import java.io.*;
import java.nio.*;
import java.util.Arrays;
import java.util.function.BiConsumer;

final class DsCartridgeDump {
    private static byte[] command(long value){return ByteBuffer.allocate(8).putLong(value).array();}
    private static void delay(int millis)throws IOException{
        try{Thread.sleep(millis);}catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new IOException("Cartridge read interrupted",e);
        }
    }
    interface ImageSink { void accept(String code, InputStream image)throws IOException; }
    interface HeaderMatch { boolean matches(byte[] header) throws IOException; }
    static void run(ReaderUsb usb,byte[] table, byte[] twlTable, BiConsumer<Integer,Integer> progress,ImageSink sink)throws IOException{
        run(usb, table, twlTable, 4096, progress, sink);
    }

    static void run(ReaderUsb usb, byte[] table, byte[] twlTable, int maxReadSize,
            BiConsumer<Integer,Integer> progress, ImageSink sink) throws IOException {
        run(usb, table, twlTable, maxReadSize, true, null, progress, sink);
    }

    static void readUncatalogued(ReaderUsb usb, byte[] table, byte[] twlTable, int maxReadSize,
            BiConsumer<Integer,Integer> progress, ImageSink sink) throws IOException {
        run(usb, table, twlTable, maxReadSize, false, null, progress, sink);
    }

    static boolean readDevForPlay(ReaderUsb usb, byte[] table, byte[] twlTable, HeaderMatch knownDev,
            BiConsumer<Integer,Integer> progress, ImageSink sink) throws IOException {
        return run(usb, table, twlTable, 4096, false, knownDev, progress, sink);
    }

    private static boolean run(ReaderUsb usb, byte[] table, byte[] twlTable, int maxReadSize,
            boolean retail, HeaderMatch knownDev, BiConsumer<Integer,Integer> progress, ImageSink sink) throws IOException {
        synchronized(ReaderUsb.SESSION_LOCK){
            String state=usb.open(!retail);
            if(!state.equals("ready"))throw new IOException(state);
            try(Closeable reset=()->{
                try{usb.romTransfer(command(0),0,true);}finally{usb.close();}
            }){
                if (!retail) {
                    usb.clear(0x81);
                    usb.clear(2);
                }
                if(!usb.control(0xa3,0).equals("") || android.util.Base64.decode(usb.control(0xa2,8),0).length!=8)
                    throw new IOException("Could not initialize the SMS4");
                usb.romTransfer(command(0),0,true);
                delay(150);
                if (!retail) clockStartupDummyRead(usb);
                byte[] idCommand = command(0x9000000000000000L);
                byte[] id = usb.romTransfer(idCommand, 4, false);
                DsSaveReader.checkDsId(id);
                byte[] base = usb.romTransfer(command(0), 512, false);
                DsSaveReader.checkDsHeader(base);
                String code = new String(base, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
                boolean validCode = code.matches("[A-Z0-9]{4}");
                if (retail && !validCode)
                    throw new IOException("Could not identify the inserted DS game.");
                boolean nand = (id[3] & 8) != 0;
                boolean dev = knownDev != null && (!validCode || knownDev.matches(base));
                // Retail NAND save preparation does not require the extended header.
                if (knownDev != null && !dev && (nand || !DsImage.canHavePlainSecureArea(base)))
                    return false;
                byte[] header = readHeader(usb, base, id);
                ByteBuffer fields=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
                int exponent=header[20]&255;
                boolean enhanced=header[18]==2 || header[18]==3;
                if((header[18]!=0 && !enhanced) || exponent>12)throw new IOException("Unsupported DS cartridge mode or capacity");
                int capacity=131072<<exponent;
                int twlOffset=fields.getInt(0x1c0);
                if(enhanced && (twlOffset<32768 || twlOffset>capacity-16384 || twlOffset%512!=0))
                    throw new IOException("Invalid DSi region offset");
                if(!Arrays.equals(id,usb.romTransfer(idCommand,4,false)))
                    throw new IOException("Cartridge chip ID changed");
                Session ntr=startDumpSession(usb,header,id,table,false,retail,idCommand);
                if (knownDev != null && !dev && !DsImage.hasPlainSecureArea(header, ntr.area)) return false;
                byte[] prefix=DsImage.prefix(header,ntr.area,table);
                Session active=ntr;
                if(enhanced){
                    usb.romTransfer(command(0),0,true);
                    delay(150);
                    if(!Arrays.equals(header,readHeader(usb, usb.romTransfer(command(0), 512, false), id)))
                        throw new IOException("Cartridge changed before DSi read");
                    active=startDumpSession(usb,header,id,twlTable,true,retail,idCommand);
                }
                final Session session=active;
                GameReadStream stream=session.stream;
                // A 4 KiB transfer must stay within one ROM block. Use it only for older Macronix mask ROM.
                int readSize = !enhanced && (id[0] & 255) == 0xc2 && id[3] == 0
                    ? Math.min(4096, maxReadSize) : CartridgePages.PAGE_SIZE;
                InputStream pages=new CartridgePages(prefix.length,capacity,readSize,address->{
                    if(enhanced && address>=twlOffset && address<twlOffset+session.area.length)
                        return Arrays.copyOfRange(session.area,address-twlOffset,address-twlOffset+CartridgePages.PAGE_SIZE);
                    byte[] cmd=command(0xb700000000000000L|((long)address<<24));
                    stream.transform(cmd);
                    byte[] page=usb.romTransfer(cmd,readSize,false);
                    stream.transform(page);
                    int next=address+readSize;
                    if(page.length==readSize && (next&0xfffff)==0)progress.accept(next>>>20,capacity>>>20);
                    return page;
                });
                try(InputStream image=new SequenceInputStream(new ByteArrayInputStream(prefix),pages)){
                    sink.accept(code,image);
                }
                return true;
            }
        }
    }
    private static byte[] readHeader(ReaderUsb usb, byte[] base, byte[] id)throws IOException {
        if ((id[3] & 0x88) == 0x88) {
            // These NAND carts return their header in 512-byte pages. A single 4 KiB
            // request can corrupt the response and interrupt the following command.
            byte[] header = Arrays.copyOf(base, 4096);
            if (base[0x12] != 0 || base[0x1bf] != 0) {
                for (int offset = 512; offset < header.length; offset += 512) {
                    byte[] page = usb.romTransfer(command((long) offset << 24), 512, false);
                    System.arraycopy(page, 0, header, offset, page.length);
                }
            }
            return header;
        }
        byte[] extended=usb.romTransfer(command(0),4096,false);
        if(!Arrays.equals(base,Arrays.copyOf(extended,base.length)))
            throw new IOException("Cartridge base and extended headers differ");
        return extended;
    }

    private static Session startDumpSession(ReaderUsb usb, byte[] header, byte[] id, byte[] table,
            boolean twl, boolean retail, byte[] idCommand) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                return startSession(usb, header, id, table, twl);
            } catch (CartridgeStartup.SecureIdMismatch mismatch) {
                if (retail || attempt == 3) throw mismatch;
                usb.romTransfer(command(0), 0, true);
                delay(200);
                clockStartupDummyRead(usb);
                if (!Arrays.equals(id, usb.romTransfer(idCommand, 4, false))
                        || !Arrays.equals(header, readHeader(usb, usb.romTransfer(command(0), 512, false), id))) {
                    throw new IOException("Cartridge changed while restarting the ROM read.");
                }
            }
        }
    }

    private static void clockStartupDummyRead(ReaderUsb usb) throws IOException {
        // DS boot clocks 8 KiB of dummy response before reading the cartridge ID.
        usb.romTransfer(command(0x9f00000000000000L), 8192, false);
    }

    static DsNandBackup.Identity backupNand(ReaderUsb usb, byte[] ntrTable, byte[] twlTable,
            OutputStream destination, java.util.function.IntConsumer progress) throws IOException {
        synchronized (ReaderUsb.SESSION_LOCK) {
            String state = usb.open(true);
            if (!"ready".equals(state)) throw new IOException(state);
            try (Closeable reset = () -> {
                try { usb.romTransfer(command(0), 0, true); }
                finally { usb.close(); }
            }) {
                usb.clear(0x81);
                usb.clear(2);
                if (!usb.control(0xa3, 0).equals("") || android.util.Base64.decode(usb.control(0xa2, 8), 0).length != 8)
                    throw new IOException("Could not initialize the SMS4.");
                usb.romTransfer(command(0), 0, true);
                delay(150);
                byte[] idCommand = command(0x9000000000000000L);
                byte[] id = usb.romTransfer(idCommand, 4, false);
                DsSaveReader.checkDsId(id);
                if ((id[3] & 8) == 0 || !Arrays.equals(id, usb.romTransfer(idCommand, 4, false)))
                    throw new IOException("The DS NAND cartridge changed. Reseat it and try again.");
                byte[] header = usb.romTransfer(command(0), 512, false);
                DsSaveReader.checkDsHeader(header);
                if (!Arrays.equals(header, usb.romTransfer(command(0), 512, false)))
                    throw new IOException("The DS NAND cartridge header could not be verified.");
                String code = new String(header, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
                if (!code.matches("[A-Z0-9]{4}") || (header[18] != 0 && header[18] != 2 && header[18] != 3))
                    throw new IOException("Unknown DS NAND cartridge mode.");
                int size = DsNandBackup.saveSize(code);
                int start = DsNandBackup.saveStart(code, header, size);
                boolean twl = header[18] != 0;
                Session session = startSession(usb, header, id, twl ? twlTable : ntrTable, twl);
                DsNandBackup.readVerified((opcode, address, length) -> {
                    byte[] cmd = command(((long) opcode << 56) | ((long) address << 24));
                    session.stream.transform(cmd);
                    byte[] reply = usb.romTransfer(cmd, length, false);
                    session.stream.transform(reply);
                    return reply;
                }, start, size, destination, progress);
                usb.romTransfer(command(0), 0, true);
                delay(150);
                if (!Arrays.equals(id, usb.romTransfer(idCommand, 4, false)) ||
                        !Arrays.equals(header, usb.romTransfer(command(0), 512, false)))
                    throw new IOException("The DS NAND cartridge changed during backup.");
                String title = new String(header, 0, 12, java.nio.charset.StandardCharsets.US_ASCII).trim();
                return new DsNandBackup.Identity(code, title, header[30] & 255);
            }
        }
    }
    private static final class Session {
        final GameReadStream stream;
        final byte[] area;
        Session(GameReadStream stream,byte[] area){this.stream=stream;this.area=area;}
    }
    private static Session startSession(ReaderUsb usb,byte[] header,byte[] id,byte[] table,boolean twl)throws IOException{
        CartridgeKey1 key=new CartridgeKey1(table,ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(12),twl?1:2);
        int[] seeds={0xe8,0x4d,0x5a,0xb1,0x17,0x8f,0x99,0xd5};
        GameReadStream stream=new GameReadStream(0x6000|seeds[header[19]&7],0x5c879b9b05L);
        int secureControl=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(0x64);
        // Older ROM chips need the gap bytes to be clocked by the reader.
        int interPageGap=(secureControl>>>16)&0x3f;
        int secureGap=id[3]<0?0:Math.max(0x8f8,secureControl&0x1fff)+interPageGap;
        usb.romTransfer(command(twl?0x3d00000000000000L:0x3c00000000000000L),0,false);
        CartridgeStartup startup=new CartridgeStartup(new CartridgeStartup.Reader(){
            int counter;
            boolean decode;
            public byte[] nextCommand(int opcode,int block){
                return command(key.encrypt(((long)opcode<<60)|((long)block<<44)|counter++));
            }
            public byte[] transfer(byte[] cmd,int size)throws IOException{
                byte[] reply=usb.romTransfer(cmd,secureGap+size,false);
                if(decode)stream.transform(reply);
                return secureGap==0?reply:Arrays.copyOfRange(reply,secureGap,reply.length);
            }
            public void waitForCard()throws IOException{delay(200);}
            public void enableReplyStream(){decode=true;}
        },interPageGap);
        byte[] area=startup.enterDataMode(id);
        byte[] check=command(0xb800000000000000L);
        stream.transform(check);
        byte[] chip=usb.romTransfer(check,4,false);
        stream.transform(chip);
        if(!Arrays.equals(id,chip))throw new IOException("Game-data mode chip ID mismatch");
        return new Session(stream,area);
    }
}
