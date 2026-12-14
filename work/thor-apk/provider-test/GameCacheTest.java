package com.kouzex.thorsms4;
import java.io.*;
import java.nio.file.*;
import java.util.Arrays;
public final class GameCacheTest{
    static void reject(File root,byte[] prior,File input,String reason)throws Exception{
        try(InputStream in=new FileInputStream(input)){
            try{GameCache.importGame(root,in);throw new AssertionError("Accepted "+reason);}
            catch(IOException e){if(!e.getMessage().contains(reason))throw e;}
        }
        if(!Arrays.equals(prior,Files.readAllBytes(GameCache.game(root).toPath())))throw new AssertionError("Previous cache replaced");
        if(GameCache.game(root).getParentFile().list().length!=1)throw new AssertionError("Unpublished file remains");
    }
    public static void main(String[] argv)throws Exception{
        File root=Files.createTempDirectory("thor-game-cache-").toFile();
        File dest=GameCache.game(root),input=new File(root,"input.nds");
        byte[] prior={9,8,7};
        try{
            Files.createDirectories(dest.getParentFile().toPath());
            Files.write(dest.toPath(),prior);
            try(RandomAccessFile f=new RandomAccessFile(input,"rw")){
                f.setLength(512);
                reject(root,prior,input,"IPGJ");
                f.seek(12);f.writeBytes("IPGJ");
                reject(root,prior,input,"incomplete");
                f.setLength(GameCache.SIZE);
                reject(root,prior,input,"checksum");
            }
            System.out.println("Wrong title, truncated and 128 MiB corrupt imports rejected. Prior cache preserved.");
        }finally{
            Files.deleteIfExists(input.toPath());Files.deleteIfExists(dest.toPath());
            Files.deleteIfExists(dest.getParentFile().toPath());Files.deleteIfExists(root.toPath());
        }
    }
}
