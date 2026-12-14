package com.kouzex.thortest;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import java.io.*;

/** Export a completed diagnostic bus read for comparison with catalog data. */
public final class ExportBusRead extends Instrumentation {
    public void onCreate(Bundle args) { super.onCreate(args); start(); }
    public void onStart() {
        Bundle result = new Bundle();
        int code = 0;
        try {
            Context context = getTargetContext();
            File source = new File(context.getFilesDir(), "IPGJ-bus-read.partial");
            if (source.length() != 134217728L) throw new IOException("Incomplete read: " + source.length());
            File directory = context.getExternalFilesDir(null);
            if (directory == null) throw new IOException("External files directory unavailable");
            File output = new File(directory, "IPGJ-bus-read.bin");
            try (InputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(output)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                out.getFD().sync();
            }
            result.putString("path", output.getAbsolutePath());
            code = -1;
        } catch (IOException e) {
            result.putString("error", e.toString());
        }
        finish(code, result);
    }
}
