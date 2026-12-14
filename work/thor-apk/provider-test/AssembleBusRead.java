package com.kouzex.thortest;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Arrays;

public final class AssembleBusRead extends Instrumentation {
    public void onCreate(Bundle args){super.onCreate(args);start();}
    public void onStart(){
        Bundle result=new Bundle();
        int code=0;
        try{
            Context app=getTargetContext();
            byte[] header=Files.readAllBytes(new File(app.getExternalFilesDir(null),"IPGJ-header.bin").toPath());
            byte[] table=new byte[0x1048];
            try(DataInputStream in=new DataInputStream(app.getAssets().open("nds-reference-table.bin"))){in.readFully(table);}
            File source=new File(app.getFilesDir(),"IPGJ-bus-read.partial");
            try(FileInputStream raw=new FileInputStream(source)){
                byte[] first=new byte[512], area=new byte[16384];
                DataInputStream input=new DataInputStream(raw);
                input.readFully(first);
                if(!Arrays.equals(first,Arrays.copyOf(header,512)))throw new IOException("Header mismatch");
                raw.getChannel().position(16384);
                input.readFully(area);
                ClassLoader loader=app.getClassLoader();
                Method assemble=loader.loadClass("com.kouzex.thorsms4.DsImage").getDeclaredMethod("prefix",byte[].class,byte[].class,byte[].class);
                assemble.setAccessible(true);
                byte[] prefix=(byte[])assemble.invoke(null,header,area,table);
                Method cache=loader.loadClass("com.kouzex.thorsms4.GameCache").getDeclaredMethod("importGame",File.class,InputStream.class);
                cache.setAccessible(true);
                cache.invoke(null,app.getFilesDir(),new SequenceInputStream(new ByteArrayInputStream(prefix),input));
            }
            result.putString("verification","Assembled from the physical cartridge read and published to catalog-checked cache on the Thor");
            code=-1;
        }catch(Exception e){result.putString("error",String.valueOf(e.getCause()==null?e:e.getCause()));}
        finish(code,result);
    }
}
