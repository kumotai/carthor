package com.kouzex.thorsms4;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.*;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.*;
import java.nio.file.*;
import java.util.HashSet;

public final class CartridgeSaves extends DocumentsProvider {
    private static final String DIRECTORY="saves";
    private static final String MIME="application/octet-stream";
    private static final String[] DOC_COLUMNS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
    private final HashSet<String> writing=new HashSet<>();
    private File saves, staging;
    private Handler completion;
    @Override public boolean onCreate(){
        saves=new File(getContext().getFilesDir(),"session-saves");
        staging=new File(getContext().getFilesDir(),"save-staging");
        if(!(saves.isDirectory()||saves.mkdir()) || !(staging.isDirectory()||staging.mkdir())) return false;
        HandlerThread worker=new HandlerThread("save-close");
        worker.start();
        completion=new Handler(worker.getLooper());
        return true;
    }
    private boolean valid(String name){
        return name!=null && name.length()<=180 && !name.startsWith(".") && name.endsWith(".sav")
            && name.indexOf('/')<0 && name.indexOf('\\')<0 && !name.matches(".*[\\p{Cntrl}].*");
    }
    private File file(String id) throws FileNotFoundException{
        if(GameCache.NAME.equals(id) && GameCache.game(getContext().getFilesDir()).isFile()) return GameCache.game(getContext().getFilesDir());
        if(!valid(id)) throw new FileNotFoundException("Invalid save name");
        File f=new File(saves,id);
        if(!f.isFile()) throw new FileNotFoundException(id);
        return f;
    }
    @Override public Cursor queryRoots(String[] projection){
        String[] columns={Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID,Root.COLUMN_TITLE,Root.COLUMN_FLAGS,Root.COLUMN_MIME_TYPES,Root.COLUMN_ICON};
        MatrixCursor c=new MatrixCursor(projection==null?columns:projection);
        c.newRow().add(Root.COLUMN_ROOT_ID,DIRECTORY).add(Root.COLUMN_DOCUMENT_ID,DIRECTORY)
          .add(Root.COLUMN_TITLE,"Thor Cartridge Saves").add(Root.COLUMN_FLAGS,Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD)
          .add(Root.COLUMN_MIME_TYPES,"*/*").add(Root.COLUMN_ICON,android.R.drawable.ic_menu_save);
        return c;
    }
    private void row(MatrixCursor c,String id) throws FileNotFoundException{
        boolean dir=DIRECTORY.equals(id);
        File f=dir?saves:file(id);
        c.newRow().add(Document.COLUMN_DOCUMENT_ID,id).add(Document.COLUMN_DISPLAY_NAME,dir?"Thor Cartridge Saves":id)
          .add(Document.COLUMN_MIME_TYPE,dir?Document.MIME_TYPE_DIR:MIME).add(Document.COLUMN_SIZE,dir?null:f.length())
          .add(Document.COLUMN_FLAGS,dir?Document.FLAG_DIR_SUPPORTS_CREATE:(GameCache.NAME.equals(id)?0:Document.FLAG_SUPPORTS_WRITE))
          .add(Document.COLUMN_LAST_MODIFIED,f.lastModified());
    }
    @Override public Cursor queryDocument(String id,String[] projection) throws FileNotFoundException{
        MatrixCursor c=new MatrixCursor(projection==null?DOC_COLUMNS:projection);row(c,id);return c;
    }
    @Override public Cursor queryChildDocuments(String parent,String[] projection,String sort) throws FileNotFoundException{
        if(!DIRECTORY.equals(parent)) throw new FileNotFoundException(parent);
        MatrixCursor c=new MatrixCursor(projection==null?DOC_COLUMNS:projection);
        if(GameCache.game(getContext().getFilesDir()).isFile()) row(c,GameCache.NAME);
        String[] names=saves.list();
        if(names!=null) for(String name:names) if(valid(name)) row(c,name);
        return c;
    }
    @Override public boolean isChildDocument(String parent,String id){
        if(!DIRECTORY.equals(parent)) return false;
        try{file(id);return true;}catch(FileNotFoundException missing){return false;}
    }
    @Override public synchronized String createDocument(String parent,String mime,String name) throws FileNotFoundException{
        if(!DIRECTORY.equals(parent)||!valid(name)) throw new FileNotFoundException("Choose a .sav file");
        try{
            if(!new File(saves,name).createNewFile()) throw new IOException("Save already exists");
            return name;
        }catch(IOException e){throw failed(e);}
    }
    private FileNotFoundException failed(IOException e){
        FileNotFoundException failure=new FileNotFoundException(e.toString());failure.initCause(e);return failure;
    }
    @Override public synchronized ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal signal) throws FileNotFoundException{
        File target=file(id);
        if("r".equals(mode)) return ParcelFileDescriptor.open(target,ParcelFileDescriptor.MODE_READ_ONLY);
        if(GameCache.NAME.equals(id)) throw new FileNotFoundException("Cached game is read-only.");
        int access=ParcelFileDescriptor.parseMode(mode);
        if(!writing.add(id)) throw new FileNotFoundException("A save write is already open");
        File temp=null;
        try{
            temp=File.createTempFile("incoming-",".part",staging);
            if(!mode.contains("t") && !mode.equals("w"))
                Files.copy(target.toPath(),temp.toPath(),StandardCopyOption.REPLACE_EXISTING);
            final File work=temp;
            return ParcelFileDescriptor.open(work,access,completion,error->{
                synchronized(CartridgeSaves.this){
                    try{
                        if(error==null && work.length()>0){
                            try(RandomAccessFile handle=new RandomAccessFile(work,"rw")){handle.getFD().sync();}
                            Files.move(work.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                        }
                    }catch(IOException e){android.util.Log.e("ThorSaves","Save commit failed; staging copy retained",e);return;}
                    finally{writing.remove(id);}
                    work.delete();
                }
            });
        }catch(IOException e){writing.remove(id);if(temp!=null)temp.delete();throw failed(e);}
    }
}

