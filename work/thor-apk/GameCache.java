package com.kouzex.thorsms4;

import java.io.*;
import java.nio.file.*;
import java.security.*;

final class GameCache {
    static final String NAME="IPGJ.nds";
    static final long SIZE=134217728L;
    static final String SHA1="facb67d1b6eece6e2b9d5c614427ac6f99b653d3";
    static File game(File root){return new File(new File(root,"game-cache"),NAME);}

    static void importGame(File root,InputStream source) throws IOException {
        File dest=game(root), dir=dest.getParentFile();
        if(!dir.isDirectory() && !dir.mkdir() && !dir.isDirectory()) throw new IOException("Cannot open game cache.");
        File tmp=File.createTempFile("import-",".part",dir);
        try {
            try(FileOutputStream out=new FileOutputStream(tmp)){
                verifyStream(source,out);
                out.getFD().sync();
            }
            Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {Files.deleteIfExists(tmp.toPath());}
    }
    static void verifyStream(InputStream source,OutputStream copy) throws IOException {
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-1");}catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        DataInputStream in=new DataInputStream(source);
        byte[] header=new byte[16];
        in.readFully(header);
        if(!"IPGJ".equals(new String(header,12,4,"US-ASCII")))throw new IOException("Choose a full Japanese SoulSilver .nds dump (IPGJ).");
        digest.update(header);
        if(copy!=null)copy.write(header);
        long total=header.length;
        byte[] buf=new byte[65536];int n;
        while((n=in.read(buf))!=-1){
            total+=n;
            if(total>SIZE)throw new IOException("Image exceeds the 128 MiB cartridge capacity.");
            digest.update(buf,0,n);
            if(copy!=null)copy.write(buf,0,n);
        }
        if(total!=SIZE)throw new IOException("Image is incomplete ("+total+" bytes).");
        StringBuilder hex=new StringBuilder();
        for(byte b:digest.digest())hex.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        if(!SHA1.contentEquals(hex))throw new IOException("Image checksum differs from the Japanese retail dump.");
    }
}
