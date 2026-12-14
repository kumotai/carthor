package com.kouzex.thortest;

import com.kouzex.ds.*;
import com.kouzex.ds.CartridgeStartup;

import android.app.Instrumentation;
import android.content.Context;
import android.hardware.usb.*;
import android.os.Bundle;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;

public final class RomReadProbe extends Instrumentation {
    private UsbDeviceConnection link;
    private UsbEndpoint in,out;
    private final Bundle report=new Bundle();
    private boolean readFull;
    private boolean benchmark;
    private boolean identifyOnly;
    private boolean repeatSecureId;
    private boolean verifyDevPages;
    private boolean read3dsHeader;
    private boolean extendedCtrHeader;
    private boolean read3dsSave;
    private int yoshiPageSize;
    public void onCreate(Bundle args){
        super.onCreate(args);
        readFull=args!=null && "yes".equals(args.getString("readFull"));
        benchmark=args!=null && "yes".equals(args.getString("benchmark"));
        identifyOnly=args!=null && "yes".equals(args.getString("identifyOnly"));
        repeatSecureId=args!=null && "yes".equals(args.getString("repeatSecureId"));
        verifyDevPages=args!=null && "yes".equals(args.getString("verifyDevPages"));
        read3dsHeader=args!=null && "yes".equals(args.getString("read3dsHeader"));
        extendedCtrHeader=args!=null && "yes".equals(args.getString("extendedCtrHeader"));
        read3dsSave=args!=null && "yes".equals(args.getString("read3dsSave"));
        yoshiPageSize=args!=null && "512".equals(args.getString("pageSize"))?512:4096;
        start();
    }
    private String digest(byte[] b) throws Exception{
        StringBuilder hex=new StringBuilder();
        for(byte x:MessageDigest.getInstance("SHA-256").digest(b)) hex.append(String.format("%02x",x&255));
        return hex.toString();
    }
    private byte[] transfer(int command,int address,int length,boolean reset)throws Exception{
        byte[] cmd=new byte[8];
        cmd[0]=(byte)command;
        for(int i=0;i<4;i++) cmd[1+i]=(byte)(address>>>(24-i*8));
        return transfer(cmd,length,reset);
    }
    private byte[] transfer(byte[] cmd,int length,boolean reset)throws Exception{
        byte[] packet=new byte[32];
        packet[0]=0x60; packet[1]=(byte)0xa5;
        packet[6]=(byte)length;packet[7]=(byte)(length>>>8);
        System.arraycopy(cmd,0,packet,11,8);
        if(reset)packet[19]=(byte)0xf0;
        String label=reset?"reset":String.format("opcode %02x",cmd[0]&255);
        byte[] data=exchange(packet,length,label);
        if(reset)Thread.sleep(150);
        return data;
    }
    private byte[] exchange(byte[] packet,int length,String label)throws IOException{
        int sent=link.bulkTransfer(out,packet,32,3000);
        if(sent!=32)throw new IOException("SMS4 "+label+" command sent "+sent+" of 32 bytes");
        if(link.bulkTransfer(out,new byte[0],0,3000)!=0)
            throw new IOException("SMS4 "+label+" command terminator failed");
        byte[] data=new byte[length];
        if(length>0 && link.bulkTransfer(in,data,length,3000)!=length)throw new IOException("Incomplete response");
        return data;
    }
    private byte[] command(long word){
        return java.nio.ByteBuffer.allocate(8).putLong(word).array();
    }
    private void checkExtendedCtrHeader(byte[] id)throws Exception{
        // Same documented reset, ID, mode-switch and read-only opcodes as the short probe.
        // Clock extra response bytes to detect data that starts after the 8-byte NTR phase.
        int[] lengths={512,520,576,4096,512};
        for(int trial=0;trial<lengths.length;trial++){
            int length=lengths[trial];
            boolean settled=trial==lengths.length-1;
            transfer(0,0,0,true);
            // The reference SMS4 driver allows one second after resetting the slot.
            if(settled)Thread.sleep(1000);
            if(!Arrays.equals(id,transfer(0x90,0,4,false)))throw new IOException("Cartridge ID changed");
            transfer(0xa0,0,4,false);
            transfer(0x3e,0,0,false);
            if(settled)Thread.sleep(1000);
            byte[] data=transfer(0x82,0,length,false);
            int nonPadding=0;
            int first=-1;
            int last=-1;
            int chipHeader=-1;
            boolean[] seen=new boolean[256];
            int distinct=0;
            for(int i=0;i<data.length;i++){
                int value=data[i]&255;
                if(!seen[value]){seen[value]=true;distinct++;}
                if(value!=0 && value!=255){
                    nonPadding++;
                    if(first<0)first=i;
                    last=i;
                }
                if(i+3<data.length && data[i]=='N' && data[i+1]=='C' &&
                        ((data[i+2]=='C' && data[i+3]=='H') || (data[i+2]=='S' && data[i+3]=='D')))
                    chipHeader=i;
            }
            report.putString("ctr_extended_"+length+(settled?"_settled":""),"distinct="+distinct+" nonpadding="+nonPadding+
                " first="+first+" last="+last+" magic="+chipHeader+" sha256="+digest(data));
        }
        transfer(0,0,0,true);
        report.putBoolean("card_id_after_probe_matches",Arrays.equals(id,transfer(0x90,0,4,false)));
    }
    private byte[] spiRead(int address,int size)throws IOException{
        byte[] packet=new byte[32];
        java.nio.ByteBuffer fields=java.nio.ByteBuffer.wrap(packet).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        packet[0]=0x60; packet[1]=(byte)0xa2;
        fields.putInt(2,address);
        fields.putInt(6,size);
        byte[] params={7,3,(byte)255,0,(byte)255,(byte)255,0,6,3,5,6,1,2,(byte)0xd8};
        System.arraycopy(params,0,packet,10,params.length);
        return exchange(packet,size,"SPI read");
    }
    private void check3dsSpi(byte[] id,byte[] jedec)throws Exception{
        if(id[3]!=(byte)0x90 || jedec[5]!=(byte)0xc2 || jedec[6]!=0x22 || jedec[7]!=0x14 || jedec[8]!=3)
            throw new IOException("Expected the observed Card1 SPI profile");
        int length=1024*1024;
        byte[] first=new byte[length], second=new byte[length];
        for(int i=0;i<length;i+=16384)System.arraycopy(spiRead(i,16384),0,first,i,16384);
        for(int i=0;i<length;i+=16384)System.arraycopy(spiRead(i,16384),0,second,i,16384);
        if(!Arrays.equals(first,second))throw new IOException("SPI reads differ");
        byte[] start=Arrays.copyOf(first,16384);
        if(Arrays.equals(start,Arrays.copyOfRange(first,length/2,length/2+16384)) ||
                !Arrays.equals(start,spiRead(length,16384)))
            throw new IOException("The SPI read did not confirm the expected 1 MiB address wrap");
        transfer(0,0,0,true);
        if(!Arrays.equals(id,transfer(0x90,0,4,false)))throw new IOException("Cartridge changed during SPI read");
        java.io.File dir=getTargetContext().getExternalFilesDir(null);
        String hash=digest(first);
        try(java.io.FileOutputStream file=new java.io.FileOutputStream(new java.io.File(dir,"CTR-SPI-"+hash.substring(0,12)+".sav"))){
            file.write(first);
            file.getFD().sync();
        }
        report.putInt("spi_verified_bytes",length);
        report.putString("spi_sha256",hash);
    }
    private void repeatSecureId() throws Exception {
        byte[] firstId = null;
        byte[] firstHeader = null;
        int matched = 0;
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (attempt > 1) transfer(0, 0, 0, true);
            byte[] chipId = transfer(0x90, 0, 4, false);
            byte[] base = transfer(0, 0, 512, false);
            byte[] header = transfer(0, 0, 4096, false);
            if (!Arrays.equals(base, Arrays.copyOf(header, base.length)) ||
                    !Arrays.equals(chipId, transfer(0x90, 0, 4, false))) {
                throw new IOException("Cartridge header or ID changed during the initial reads");
            }
            int chip = java.nio.ByteBuffer.wrap(chipId).getInt();
            if (chip == 0 || chip == -1 || (chipId[3] & 0x10) != 0) {
                throw new IOException("Expected a readable DS cartridge for the secure ID probe");
            }
            if (attempt == 1) {
                firstId = chipId;
                firstHeader = header;
                report.putString("initial_chip_id", String.format("%08x", chip));
                report.putString("header_sha256", digest(header));
                report.putString("game_code_hex", String.format("%08x", java.nio.ByteBuffer.wrap(header).getInt(12)));
                report.putInt("unit_code", header[18] & 255);
                report.putInt("revision", header[30] & 255);
            } else if (!Arrays.equals(firstId, chipId) || !Arrays.equals(firstHeader, header)) {
                throw new IOException("Cartridge header or ID changed between slot resets");
            }
            String label = "attempt_" + attempt + "_";
            try {
                checkSecureId(header, chipId, label, true);
                report.putBoolean(label + "matched", true);
                matched++;
            } catch (IOException e) {
                report.putString(label + "error", e.getMessage());
            }
        }
        report.putInt("secure_id_matches", matched);
        if (matched == 0) {
            probeAddressedReads(firstId, firstHeader);
            probeSecureFraming(firstId, firstHeader);
        }
    }

    private void probeSecureFraming(byte[] chipId, byte[] header) throws Exception {
        byte[] table = new byte[0x1048];
        try (java.io.DataInputStream in = new java.io.DataInputStream(getContext().getAssets().open("nds-reference-table.bin"))) {
            in.readFully(table);
        }
        java.nio.ByteBuffer fields = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        CartridgeKey1 key = new CartridgeKey1(table, fields.getInt(12));
        int[] seeds = {0xe8, 0x4d, 0x5a, 0xb1, 0x17, 0x8f, 0x99, 0xd5};
        int ctrl = fields.getInt(0x64);
        int gap = Math.max(0x8f8, ctrl & 0x1fff) + ((ctrl >>> 16) & 0x3f);
        for (boolean repeated : new boolean[]{false, true}) {
            transfer(0, 0, 0, true);
            if (!Arrays.equals(chipId, transfer(0x90, 0, 4, false)) ||
                    !Arrays.equals(header, transfer(0, 0, 4096, false)))
                throw new IOException("Cartridge changed before secure framing probe");
            transfer(command(0x3c00000000000000L), 0, false);
            byte[] enable = command(key.encrypt(0x4000000000000000L));
            byte[] readId = command(key.encrypt(0x1000000000000001L));
            if (repeated) { transfer(enable, 0, false); Thread.sleep(200); }
            transfer(enable, repeated ? 0 : gap, false);
            if (repeated) { transfer(readId, 0, false); Thread.sleep(200); }
            byte[] raw = transfer(readId, gap + 128, false);
            byte[] decoded = raw.clone();
            new GameReadStream(0x6000 | seeds[header[0x13] & 7], 0x5c879b9b05L).transform(decoded);
            String label = repeated ? "repeated_" : "single_";
            report.putString(label + "wire_start", hexSample(raw, 0, 16));
            report.putString(label + "wire_at_gap", hexSample(raw, gap - 16, 64));
            report.putString(label + "decoded_at_gap", hexSample(decoded, gap - 16, 64));
            report.putString(label + "wire_first_changes", firstChanges(raw));
        }
        for (int trial = 0; trial < 5; trial++) {
            transfer(0, 0, 0, true);
            if (trial >= 3) transfer(0x9f, 0, trial == 3 ? 8192 : 0, false);
            byte[] before = transfer(0x90, 0, 4, false);
            byte[] challengeHeader = transfer(0, 0, 4096, false);
            byte[] after = transfer(0x90, 0, 4, false);
            report.putString("challenge_" + trial + "_ids", hexSample(before, 0, 4) + "/" + hexSample(after, 0, 4)
                + " header_matches=" + Arrays.equals(header, challengeHeader));
            if (!Arrays.equals(header, challengeHeader) || !Arrays.equals(chipId, after)) continue;
            int challenge = 0x7bcd24;
            int sequence = 0x17c81;
            int nonce = 0xcfa123;
            long tag = 0x4312L << 44;
            long challengeWord = (long) challenge << 20;
            int activationGap = trial >= 2 ? (fields.getInt(0x60) >>> 16) & 0x3f : 0;
            transfer(command(0x3c00000000000000L | ((long) challenge << 32) | ((long) sequence << 8)), activationGap, false);
            byte[] init = command(key.encrypt(0x4000000000000000L | tag | ((long) nonce << 20) | sequence));
            transfer(init, trial == 1 ? gap + 4 : gap, false);
            Thread.sleep(40);
            byte[] readId = command(key.encrypt(0x1000000000000000L | tag | challengeWord | (sequence + 1)));
            byte[] wire = transfer(readId, gap + 32, false);
            byte[] decoded = wire.clone();
            new GameReadStream(((long) nonce << 15) | 0x6000 | seeds[header[0x13] & 7], 0x5c879b9b05L)
                .transform(decoded);
            report.putString("challenge_" + trial + "_wire_start", hexSample(wire, 0, 16));
            report.putString("challenge_" + trial + "_decoded", hexSample(decoded, gap, 16));
        }
    }

    private static String firstChanges(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (int i = 1, changes = 0; i < bytes.length && changes < 12; i++) {
            if (bytes[i] == bytes[i - 1]) continue;
            result.append(i).append(' ');
            changes++;
        }
        return result.toString().trim();
    }

    private static String hexSample(byte[] bytes, int start, int count) {
        StringBuilder result = new StringBuilder();
        for (int i = start; i < start + count; i++) result.append(String.format("%02x", bytes[i] & 255));
        return result.toString();
    }

    private void probeAddressedReads(byte[] chipId, byte[] header) throws Exception {
        transfer(0, 0, 0, true);
        if (!Arrays.equals(chipId, transfer(0x90, 0, 4, false)) ||
                !Arrays.equals(header, transfer(0, 0, 4096, false)))
            throw new IOException("Cartridge changed before addressed read probe");
        java.nio.ByteBuffer fields = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        report.putString("header_title", new String(header, 0, 12, java.nio.charset.StandardCharsets.US_ASCII).trim());
        report.putInt("capacity_exponent", header[0x14] & 255);
        report.putInt("used_rom_bytes", fields.getInt(0x80));
        report.putString("secure_disable", String.format("%016x", fields.getLong(0x78)));
        java.util.Set<Integer> addresses = new java.util.LinkedHashSet<>();
        for (int address : new int[]{0x200, 0x4000, 0x4800, 0x8000, fields.getInt(0x20), fields.getInt(0x30)}) {
            if (address >= 0x200 && address < 0x20000000) addresses.add(address & ~0x1ff);
        }
        byte[] basePage = Arrays.copyOf(header, 512);
        for (int address : addresses) {
            byte[] page = transfer(0, address, 512, false);
            boolean stable = Arrays.equals(page, transfer(0, address, 512, false));
            int nonPadding = 0;
            for (byte value : page) if (value != 0 && value != (byte) 0xff) nonPadding++;
            report.putString("plain_" + Integer.toHexString(address), "stable=" + stable
                + " same_as_header=" + Arrays.equals(page, basePage) + " nonpadding=" + nonPadding
                + " sha256=" + digest(page));
        }
    }

    private void checkSecureId(byte[] header,byte[] chipId,String label,boolean idOnly)throws Exception{
        byte[] table=new byte[0x1048];
        try(java.io.DataInputStream in=new java.io.DataInputStream(getContext().getAssets().open("nds-reference-table.bin"))){
            in.readFully(table);
        }
        int gameCode=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(12);
        CartridgeKey1 keys=new CartridgeKey1(table,gameCode);
        transfer(command(0x3c00000000000000L),0,false);
        int[] seeds={0xe8,0x4d,0x5a,0xb1,0x17,0x8f,0x99,0xd5};
        GameReadStream stream=new GameReadStream(0x6000|seeds[header[0x13]&7],0x5c879b9b05L);
        int secureControl=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0x64);
        int interPageGap=(secureControl>>>16)&0x3f;
        int secureGap=chipId[3]<0?0:Math.max(0x8f8,secureControl&0x1fff)+interPageGap;
        report.putString(label+"secure_control", String.format("%08x", secureControl));
        report.putInt(label+"secure_reply_offset", secureGap);
        CartridgeStartup startup=new CartridgeStartup(new CartridgeStartup.Reader(){
            private int counter;
            private boolean decode;
            public byte[] nextCommand(int opcode,int block){
                long plain=((long)opcode<<60)|((long)block<<44)|counter++;
                return command(keys.encrypt(plain));
            }
            public byte[] transfer(byte[] cmd,int size)throws IOException{
                try{
                    byte[] reply=RomReadProbe.this.transfer(cmd,secureGap+size,false);
                    if(size==4)report.putString(label+"raw_secure_id",String.format("%08x",java.nio.ByteBuffer.wrap(reply).getInt(secureGap)));
                    if(decode)stream.transform(reply);
                    if(size==4)report.putString(label+"decoded_secure_id",String.format("%08x",java.nio.ByteBuffer.wrap(reply).getInt(secureGap)));
                    return Arrays.copyOfRange(reply,secureGap,reply.length);
                }catch(Exception e){throw new IOException("Cartridge transfer failed",e);}
            }
            public void waitForCard()throws IOException{
                try{Thread.sleep(200);}catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted during cartridge startup",e);
                }
            }
            public void enableReplyStream(){decode=true;}
        },interPageGap);
        if (idOnly) {
            startup.verifySecureSession(chipId);
            return;
        }
        byte[] secure=startup.enterDataMode(chipId);
        report.putString("secure_chip_id_verified","true");
        report.putString("secure_area_sha256",digest(secure));
        if(new String(header,12,4,"US-ASCII").equals("AYWE")){
            java.io.File dir=getTargetContext().getExternalFilesDir(null);
            try(java.io.FileOutputStream file=new java.io.FileOutputStream(new java.io.File(dir,"AYWE-secure.bin"))){
                file.write(secure);
            }
        }
        byte[] check=command(0xb800000000000000L);
        stream.transform(check);
        byte[] dataId=transfer(check,4,false);
        stream.transform(dataId);
        report.putString("data_mode_id",String.format("%08x",java.nio.ByteBuffer.wrap(dataId).getInt()));
        if(!Arrays.equals(chipId,dataId))throw new IOException("Game-data mode chip ID mismatch");
        byte[] first=readPage(stream,0x8000);
        java.nio.ByteBuffer fields=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for(int addr:new int[]{0x8200,fields.getInt(0x30),fields.getInt(0x68),0x8000}){
            byte[] page=readPage(stream,addr);
            report.putString("data_"+Integer.toHexString(addr),digest(page));
            if(addr==0x8000 && !Arrays.equals(first,page))throw new IOException("Repeated page mismatch");
        }
        if (verifyDevPages) {
            if (!"A3TE".equals(new String(header, 12, 4, java.nio.charset.StandardCharsets.US_ASCII)) ||
                    !Arrays.equals(chipId, new byte[]{(byte) 0xc2, 0, 0, 0}))
                throw new IOException("Expected the A3TE development cartridge for the two-area check");
            byte[] firstBlock = readBlock(stream, 0xa000, 4096);
            byte[] shortRead = readPage(stream, 0xa800);
            byte[] repeatedShort = readPage(stream, 0xa800);
            if (!Arrays.equals(shortRead, repeatedShort) || !Arrays.equals(shortRead,
                    Arrays.copyOfRange(firstBlock, 0x800, 0xa00)) || Arrays.equals(shortRead, new byte[512]))
                throw new IOException("The independent reads at 0xa800 did not agree");
            byte[] laterBlock = new byte[4096];
            for (int offset = 0; offset < laterBlock.length; offset += 512)
                System.arraycopy(readPage(stream, 0x38000 + offset), 0, laterBlock, offset, 512);
            if (!Arrays.equals(laterBlock, readBlock(stream, 0x38000, 4096)) || Arrays.equals(laterBlock, new byte[4096]))
                throw new IOException("The independent reads at 0x38000 did not agree");
            java.io.File folder = getTargetContext().getExternalFilesDir(null);
            java.nio.file.Files.write(new java.io.File(folder, "A3TE-verified-a800.bin").toPath(), shortRead);
            java.nio.file.Files.write(new java.io.File(folder, "A3TE-verified-38000.bin").toPath(), laterBlock);
            report.putString("verified_a800", digest(shortRead));
            report.putString("verified_38000", digest(laterBlock));
        }
        if(benchmark){
            byte[] reference=null;
            for(int length:new int[]{512,1024,2048,4096}){
                java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
                long start=System.nanoTime();
                for(int offset=0;offset<131072;offset+=length){
                    data.write(readBlock(stream,0x8000+offset,length));
                }
                long elapsed=System.nanoTime()-start;
                byte[] result=data.toByteArray();
                if(reference==null)reference=result;
                if(!Arrays.equals(reference,result))throw new IOException("Data mismatch at transfer size "+length);
                report.putLong("matched_"+length+"_microseconds",elapsed/1000);
            }
        }
        if(readFull){
            if(chipId[3]>=0 && new String(header,12,4,"US-ASCII").equals("AYWE")){
                java.io.File dir=getTargetContext().getExternalFilesDir(null);
                try(java.io.FileOutputStream file=new java.io.FileOutputStream(new java.io.File(dir,"AYWE-"+yoshiPageSize+"-diagnostic.bin"))){
                    file.write(header);
                    file.write(new byte[0x3000]);
                    file.write(secure);
                    for(int addr=0x8000;addr<32*1024*1024;addr+=yoshiPageSize)
                        file.write(readBlock(stream,addr,yoshiPageSize));
                    file.getFD().sync();
                }
                report.putLong("raw_read_bytes",32*1024*1024);
                return;
            }
            java.io.File part=new java.io.File(getTargetContext().getFilesDir(),"IPGJ-bus-read.partial");
            try(java.io.RandomAccessFile file=new java.io.RandomAccessFile(part,"rw")){
                file.setLength(0);
                file.write(header);
                file.seek(0x4000);
                file.write(secure);
                for(int addr=0x8000;addr<128*1024*1024;addr+=512){
                    file.write(readPage(stream,addr));
                }
                file.getFD().sync();
                report.putLong("raw_read_bytes",file.length());
            }
        }
    }
    private byte[] readPage(GameReadStream stream,int addr)throws Exception{
        return readBlock(stream,addr,512);
    }
    private byte[] readBlock(GameReadStream stream,int addr,int length)throws Exception{
        byte[] read=command(0xb700000000000000L|((long)addr<<24));
        stream.transform(read);
        byte[] page=transfer(read,length,false);
        stream.transform(page);
        return page;
    }
    public void onStart(){
        int code=0;
        try{
            UsbManager mgr=(UsbManager)getTargetContext().getSystemService(Context.USB_SERVICE);
            UsbDevice reader=null;
            for(UsbDevice d:mgr.getDeviceList().values()) if(d.getVendorId()==0xffab && d.getProductId()==0xdd03)reader=d;
            if(reader==null)throw new IOException("SMS4 is not connected to the Thor");
            if(!mgr.hasPermission(reader)){
                Context context=getTargetContext();
                android.content.Intent intent=new android.content.Intent(context.getPackageName()+".USB")
                    .setPackage(context.getPackageName());
                mgr.requestPermission(reader,android.app.PendingIntent.getBroadcast(context,0,intent,
                    android.app.PendingIntent.FLAG_IMMUTABLE));
                throw new IOException("Android USB access requested for the connected SMS4");
            }
            UsbInterface iface=reader.getInterface(0);
            for(int i=0;i<iface.getEndpointCount();i++){
                UsbEndpoint ep=iface.getEndpoint(i);
                if(ep.getAddress()==0x81)in=ep;
                if(ep.getAddress()==2)out=ep;
            }
            link=mgr.openDevice(reader);
            if(identifyOnly && link!=null && reader.getConfigurationCount()==1)
                report.putBoolean("usb_configuration_set",link.setConfiguration(reader.getConfiguration(0)));
            if(link==null||in==null||out==null||!link.claimInterface(iface,true))throw new IOException("Cannot open SMS4");
            if(identifyOnly){
                link.controlTransfer(2,1,0,in.getAddress(),null,0,3000);
                link.controlTransfer(2,1,0,out.getAddress(),null,0,3000);
            }
            if(link.controlTransfer(0xc0,0xa3,1,0,null,0,3000)<0 || link.controlTransfer(0xc0,0xa2,1,0,new byte[8],8,3000)!=8)throw new IOException("Session handshake failed");
            transfer(0,0,0,true);
            if (repeatSecureId) {
                repeatSecureId();
                code = -1;
                return;
            }
            if(identifyOnly){
                byte[] id=transfer(0x90,0,4,false);
                if(!Arrays.equals(id,transfer(0x90,0,4,false)))
                    throw new IOException("The cartridge chip ID changed between reads");
                int raw=java.nio.ByteBuffer.wrap(id).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
                if(raw==0 || raw==-1)throw new IOException("No cartridge chip ID returned");
                report.putString("initial_chip_id_le",String.format("%08x",raw));
                report.putBoolean("has_3ds_chip_flag",(id[3]&0x10)!=0);
                if(extendedCtrHeader && (id[3]&0x10)!=0)checkExtendedCtrHeader(id);
                if(read3dsHeader && (id[3]&0x10)!=0){
                    byte[] kind=transfer(0xa0,0,4,false);
                    report.putString("ctr_card_type",String.format("%08x",java.nio.ByteBuffer.wrap(kind).getInt()));
                    transfer(0x3e,0,0,false);
                    byte[] response=transfer(0x82,0,512,false);
                    int nonPadding=0;
                    StringBuilder samples=new StringBuilder();
                    for(int i=0;i<response.length;i++){
                        byte value=response[i];
                        if(value==0 || value==(byte)255)continue;
                        if(nonPadding<12)samples.append(String.format("%d:%02x ",i,value&255));
                        nonPadding++;
                    }
                    report.putInt("ctr_header_non_padding_bytes",nonPadding);
                    report.putString("ctr_header_non_padding_sample",samples.toString().trim());
                    report.putString("ctr_header_sha256",digest(response));
                    transfer(0,0,0,true);
                    byte[] withoutMode=transfer(0x82,0,512,false);
                    report.putBoolean("matches_without_ctr_mode",Arrays.equals(response,withoutMode));
                    transfer(0,0,0,true);
                    byte[] probe=new byte[32];
                    probe[0]=0x60; probe[1]=(byte)0xa0;
                    byte[] jedec=exchange(probe,9,"save JEDEC probe");
                    report.putString("spi_jedec",String.format("%02x %02x %02x",jedec[5]&255,jedec[6]&255,jedec[7]&255));
                    report.putString("spi_family",String.format("%02x",jedec[8]&255));
                    if(read3dsSave)check3dsSpi(id,jedec);
                }
                code=-1;
                return;
            }
            byte[] header=transfer(0,0,512,false);
            String id=new String(header,12,4,"US-ASCII");
            report.putString("cartridge",id);
            if(readFull && (header[30]!=0 || !("IPGJ".equals(id) && header[20]==10 || "AYWE".equals(id) && header[20]==8)))
                throw new IOException("Expected the verified revision of SoulSilver or Yoshi's Island DS");
            report.putString("header_sha256",digest(header));
            if(id.matches("[A-Z0-9]{4}")){
                byte[] extended=transfer(0,0,4096,false);
                if(!Arrays.equals(header,Arrays.copyOf(extended,512)))throw new IOException("Extended header mismatch");
                header=extended;
                report.putString("unit_code",Integer.toString(header[18]&255));
                if(header[18]!=0){
                    java.nio.ByteBuffer twl=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    report.putString("arm9i_rom_offset",Integer.toHexString(twl.getInt(0x1c0)));
                    report.putString("arm7i_rom_offset",Integer.toHexString(twl.getInt(0x1d0)));
                }
                try(java.io.FileOutputStream f=new java.io.FileOutputStream(new java.io.File(
                        getTargetContext().getExternalFilesDir(null),id+"-header.bin"))){f.write(extended);}
            }
            report.putString("capacity_mib",Long.toString((128L<<(header[20]&255))/1024));
            report.putString("revision",Integer.toString(header[30]&255));
            java.nio.ByteBuffer fields=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            byte[] chipId=transfer(0x90,0,4,false);
            int chip=java.nio.ByteBuffer.wrap(chipId).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
            report.putString("initial_chip_id_le",String.format("%08x",chip));
            if(chip==0 || chip==-1 || Arrays.equals(chipId,Arrays.copyOf(header,4))
                    || !Arrays.equals(chipId,transfer(0x90,0,4,false))) {
                throw new IOException("Initial chip ID inconclusive");
            }
            report.putString("legacy_reference_accepts_chip_type",Boolean.toString(chip>=0));
            checkSecureId(header,chipId,"",false);
            code=-1;
        }catch(Exception e){report.putString("error",e.toString());}
        finally{
            if(link!=null){
                try{transfer(0,0,0,true);}catch(Exception ignored){}
                link.close();
            }
            finish(code,report);
        }
    }
}

