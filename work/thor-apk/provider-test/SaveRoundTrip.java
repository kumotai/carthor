package com.kouzex.thortest;
import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.webkit.*;
import java.io.*;
import java.lang.reflect.Field;
import java.util.concurrent.*;

public final class SaveRoundTrip extends Instrumentation {
    private String mode,result;
    private final CountDownLatch done=new CountDownLatch(1);
    public void onCreate(Bundle args){super.onCreate(args);mode=args.getString("mode","read-only");start();}
    public final class Reporter {
        @JavascriptInterface public String editedSave() throws Exception {
            Context ctx=getTargetContext();
            android.net.Uri parent=android.net.Uri.parse(ctx.getSharedPreferences("Main",0).getString("savesFolder",null));
            String id=android.provider.DocumentsContract.getDocumentId(parent)+"/Pokemon SoulSilver (JP) Kuso.sav";
            android.net.Uri file=android.provider.DocumentsContract.buildDocumentUriUsingTree(parent,id);
            try(DataInputStream in=new DataInputStream(ctx.getContentResolver().openInputStream(file))){
                byte[] bytes=new byte[524288];in.readFully(bytes);
                if(in.read()!=-1)throw new IOException("Save too long");
                return android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP);
            }
        }
        @JavascriptInterface public String mode(){return mode;}
        @JavascriptInterface public void finishTest(String text){result=text;done.countDown();}
    }
    public void onStart(){
        Bundle status=new Bundle();
        try{
            Activity main=startActivitySync(new Intent().setClassName(getTargetContext(),"com.kouzex.thorsms4.Main").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Field f=main.getClass().getDeclaredField("usb");f.setAccessible(true);Object usb=f.get(main);
            StringBuilder js=new StringBuilder();
            try(BufferedReader r=new BufferedReader(new InputStreamReader(getContext().getAssets().open("roundtrip.js"),"UTF-8"))){
                String line;while((line=r.readLine())!=null)js.append(line).append('\n');
            }
            runOnMainSync(()->{
                WebView view=new WebView(main);main.setContentView(view);
                view.getSettings().setJavaScriptEnabled(true);view.getSettings().setBlockNetworkLoads(true);
                view.addJavascriptInterface(usb,"ThorUSB");view.addJavascriptInterface(new Reporter(),"Probe");
                view.loadDataWithBaseURL("https://thor.invalid/","<script>"+js+"</script>","text/html","UTF-8",null);
            });
            if(!done.await(180,TimeUnit.SECONDS))throw new IOException("Test timed out");
            status.putString("verification",result);
        }catch(Throwable e){status.putString("error",e.toString());}
        finish(result!=null&&result.startsWith("PASS")?-1:0,status);
    }
}
