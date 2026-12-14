package com.kouzex.thorsms4;

import java.io.*;
import java.nio.file.*;

final class SaveRecovery {
    // Preserve the last complete pre-write image if a client retries after truncation.
    static synchronized void checkpoint(File previous, InputStream current) throws IOException {
        File staged=File.createTempFile("checkpoint-", ".part", previous.getParentFile());
        try {
            try(FileOutputStream out=new FileOutputStream(staged)){
                byte[] buffer=new byte[16384];
                int count;
                while((count=current.read(buffer))!=-1)out.write(buffer,0,count);
                if(staged.length()==0 || (previous.exists() && previous.length()!=staged.length()))return;
                out.getFD().sync();
            }
            Files.move(staged.toPath(),previous.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {Files.deleteIfExists(staged.toPath());}
    }
}
