package com.kouzex.thortest;
import android.app.Instrumentation;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;
public class Probe extends Instrumentation {
    public void onCreate(Bundle args){super.onCreate(args);start();}
    public void onStart(){
        Bundle result=new Bundle();
        String authority="com.kouzex.thorsms4.saves";
        String name="ThorProbe-"+UUID.randomUUID()+".sav";
        try {
            ContentResolver c=getTargetContext().getContentResolver();
            try(Cursor root=c.query(DocumentsContract.buildRootsUri(authority),null,null,null,null)){
                if(!root.moveToFirst())throw new IOException("Root missing");
            }
            Uri f=DocumentsContract.createDocument(c,DocumentsContract.buildDocumentUri(authority,"saves"),"application/octet-stream",name);
            byte[] expected=new byte[524288]; new Random(123).nextBytes(expected);
            try(OutputStream out=c.openOutputStream(f,"wt")){
                out.write(expected,0,512);
                try(InputStream in=c.openInputStream(f)){if(in.read()!=-1)throw new IOException("Partial save visible");}
                out.write(expected,512,expected.length-512);
            }
            boolean verified=false;
            for(int retry=0;retry<50 && !verified;retry++){
                try(InputStream in=c.openInputStream(f)){
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    byte[] chunk=new byte[8192];int n;
                    while((n=in.read(chunk))!=-1)bytes.write(chunk,0,n);
                    verified=Arrays.equals(expected,bytes.toByteArray());
                }
                if(!verified) Thread.sleep(30);
            }
            if(!verified) throw new IOException("Committed save mismatch");
            result.putString("verification","Root listed, partial write hidden, all 524288 bytes matched after close.");
            finish(-1,result);
        } catch(Exception e){result.putString("error",e.toString());finish(0,result);}
        finally{new File(new File(getTargetContext().getFilesDir(),"session-saves"),name).delete();}
    }
}
