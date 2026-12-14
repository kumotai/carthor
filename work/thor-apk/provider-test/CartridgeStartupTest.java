package com.kouzex.thortest;

import com.kouzex.ds.*;
import com.kouzex.ds.CartridgeStartup;

import java.io.IOException;
import java.util.Arrays;

final class CartridgeStartupTest implements CartridgeStartup.Reader {
    private static final int GAP=24;
    private final byte[] chipId;
    private int sector;
    private int page;
    private int waits;
    private int transfers;
    private boolean decode;

    CartridgeStartupTest(boolean normalChip) {
        chipId=new byte[]{(byte)0xc2,0x7f,0,normalChip?(byte)0x80:0};
    }

    public byte[] nextCommand(int opcode,int block) {
        sector=block;
        page=0;
        return new byte[]{(byte)opcode};
    }
    public void waitForCard(){waits++;}
    public void enableReplyStream(){decode=true;}
    public byte[] transfer(byte[] command,int count)throws IOException{
        transfers++;
        if(count==0)return new byte[0];
        if(!decode)throw new IOException("Reply stream was not enabled");
        if(command[0]==1 && count==4)return chipId.clone();
        boolean normal=chipId[3]<0;
        int expected=normal?512:4096+7*GAP;
        if(command[0]!=2 || count!=expected)throw new IOException("Unexpected secure read");
        byte[] data=new byte[count];
        if(normal)Arrays.fill(data,(byte)((sector-4)*8+page));
        else for(int i=0;i<8;i++)Arrays.fill(data,i*(512+GAP),i*(512+GAP)+512,(byte)((sector-4)*8+i));
        page++;
        return data;
    }
    public static void main(String[] args)throws IOException{
        for(boolean normal:new boolean[]{true,false}){
            CartridgeStartupTest bus=new CartridgeStartupTest(normal);
            byte[] area=new CartridgeStartup(bus,GAP).enterDataMode(bus.chipId);
            if(bus.waits!=(normal?7:0) || bus.transfers!=(normal?42:7))throw new AssertionError();
            for(int i=0;i<area.length;i++){
                int expected=i/512;
                if(area[i]!=(byte)expected)throw new AssertionError("Incorrect page order");
            }
        }
        CartridgeStartupTest dev = new CartridgeStartupTest(true);
        byte[] reported = dev.chipId.clone();
        reported[0] = (byte) 0x80;
        try {
            new CartridgeStartup(dev, GAP).enterDataMode(reported);
            throw new AssertionError("A mismatched cartridge ID entered data mode.");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("expected 807F0080, received C27F0080")
                    || dev.page != 0) throw expected;
        }
        System.out.println("Both chip-ID paths returned four ordered 4 KiB secure sectors.");
        System.out.println("Mismatched secure ID stopped before a page read and reported both IDs.");
    }
}
