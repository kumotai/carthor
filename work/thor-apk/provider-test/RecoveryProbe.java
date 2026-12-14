package com.kouzex.thorsms4;

import android.app.Instrumentation;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

public final class RecoveryProbe extends Instrumentation {
    public void onCreate(Bundle b){super.onCreate(b);start();}
    public void onStart(){
        Bundle result=new Bundle();
        Context ctx=getTargetContext();
        String name="CarthorProbe"+UUID.randomUUID().toString();
        List<Uri> created=new ArrayList<>();
        File checkpoint=null, seed=null;
        try{
            android.content.SharedPreferences prefs=ctx.getSharedPreferences("Main",0);
            Uri games=Uri.parse(prefs.getString("gamesFolder",null)), saves=Uri.parse(prefs.getString("savesFolder",null));
            for(Uri parent:new Uri[]{games,saves}){
                created.add(DocumentsContract.createDocument(ctx.getContentResolver(),parent,"application/octet-stream",name+(parent.equals(games)?".nds":".sav")));
            }
            byte[] original=new byte[524288];new Random(19).nextBytes(original);
            try(OutputStream out=ctx.getContentResolver().openOutputStream(created.get(1),"wt")){out.write(original);}
            Uri virtual=EmulatorLibrary.gameUri(name+".sav");
            for(int n:new int[]{512,16}){
                try(OutputStream out=ctx.getContentResolver().openOutputStream(virtual,"wt")){out.write(original,0,n);}
            }
            checkpoint=CarthorLibrary.recoveryFile(ctx,created.get(1));
            if(!Arrays.equals(original,Files.readAllBytes(checkpoint.toPath())))throw new IOException("Recovery bytes differ");
            seed=File.createTempFile("probe-",".sav",ctx.getCacheDir());
            Files.write(seed.toPath(),original);
            CarthorLibrary library=new CarthorLibrary(ctx,DocumentsContract.buildTreeDocumentUri(saves.getAuthority(),DocumentsContract.getTreeDocumentId(saves)));
            SessionSave.Result recovery=library.prepareWorking(prefs,seed,name,"TEST",CarthorLibrary.fileHash(seed),true);
            if(recovery.playable() || !recovery.message.contains("DS/Saves/"))throw new IOException(recovery.message);
            String recovered=recovery.message.substring(recovery.message.indexOf("DS/Saves/")+9);
            Uri exported=DocumentsContract.buildDocumentUriUsingTree(saves,DocumentsContract.getDocumentId(saves)+"/"+recovered);
            created.add(exported);
            try(InputStream in=ctx.getContentResolver().openInputStream(exported)){
                DataInputStream data=new DataInputStream(in);byte[] actual=new byte[original.length];data.readFully(actual);
                if(!Arrays.equals(original,actual)||data.read()!=-1)throw new IOException("Export bytes differ");
            }
            result.putString("verification","Two truncated writes; original 524288 bytes recovered in DS/Saves. Launch blocked.");
        }catch(Throwable e){result.putString("error",e.toString());}
        finally{
            for(Uri file:created)try{DocumentsContract.deleteDocument(ctx.getContentResolver(),file);}catch(Exception ignored){}
            if(checkpoint!=null)checkpoint.delete();
            if(seed!=null)seed.delete();
        }
        finish(result.containsKey("error")?0:-1,result);
    }
}
