package com.kouzex.thorsms4;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.FileNotFoundException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Exposes the ROM and its working save as siblings without moving either backing file. */
public final class EmulatorLibrary extends DocumentsProvider {
    static final String AUTHORITY="com.kouzex.thorsms4.library";
    static final String MELONDS_PACKAGE="me.magnum.melonds";
    static final String ROOT="ds";
    private static final String PREFIX="file/";
    private static final String PLAY_ROOT="play/";
    private static final String PLAY_FILE="play-file/";
    private static final String[] DOC={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
    private static final String[] ROOT_COLS={Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID,Root.COLUMN_TITLE,
        Root.COLUMN_FLAGS,Root.COLUMN_ICON,Root.COLUMN_MIME_TYPES};

    public boolean onCreate(){return true;}
    static Uri gameUri(String filename){
        return DocumentsContract.buildDocumentUriUsingTree(DocumentsContract.buildTreeDocumentUri(AUTHORITY,ROOT),PREFIX+filename);
    }
    static Uri playTree(String filename) {
        return DocumentsContract.buildTreeDocumentUri(AUTHORITY, PLAY_ROOT + filename);
    }
    static Uri playGame(Uri tree, String filename) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, PLAY_FILE + filename);
    }
    static boolean melonDsOpenedSave(Context context, Uri game) {
        if (!AUTHORITY.equals(game.getAuthority())) return false;
        try {
            String label = name(DocumentsContract.getDocumentId(game));
            if (!label.endsWith(".nds")) return false;
            android.content.SharedPreferences prefs = context.getSharedPreferences("Main", Context.MODE_PRIVATE);
            String folder = prefs.getString("savesFolder", null);
            return folder != null && folder.equals(prefs.getString("melonDSSaveAccess/" + label, null));
        } catch (FileNotFoundException | IllegalArgumentException e) {
            return false;
        }
    }
    private Uri folder(boolean games)throws FileNotFoundException{
        String stored=getContext().getSharedPreferences("Main",Context.MODE_PRIVATE)
            .getString(games?"gamesFolder":"savesFolder",null);
        if(stored==null)throw new FileNotFoundException("Set up the CARTHOR library first");
        return Uri.parse(stored);
    }
    private Map<String,Uri> list(boolean games)throws FileNotFoundException{
        Uri parent=folder(games);
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(parent,DocumentsContract.getDocumentId(parent));
        String[] fields={Document.COLUMN_DISPLAY_NAME,Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE};
        Map<String,Uri> entries=new LinkedHashMap<>();
        try(Cursor c=getContext().getContentResolver().query(children,fields,null,null,null)){
            if(c==null)throw new FileNotFoundException("Cannot list CARTHOR files");
            while(c.moveToNext()){
                String name=c.getString(0);
                if(name!=null && (games?name.endsWith(".nds"):workingFile(name)) && !Document.MIME_TYPE_DIR.equals(c.getString(2)))
                    entries.put(name,DocumentsContract.buildDocumentUriUsingTree(parent,c.getString(1)));
            }
        }
        return entries;
    }
    private Map<String,Uri> entries()throws FileNotFoundException{
        Map<String,Uri> games=list(true),saves=list(false),all=new LinkedHashMap<>(games);
        for(Map.Entry<String,Uri> save:saves.entrySet())
            if(games.containsKey(gameForSave(save.getKey())))all.put(save.getKey(),save.getValue());
        return all;
    }
    private static boolean stateFile(String name){
        int n=name.length();
        return n>4 && name.startsWith(".ml",n-4) && name.charAt(n-1)>='0' && name.charAt(n-1)<='8';
    }
    private static boolean workingFile(String name){return name.endsWith(".sav") || stateFile(name);}
    private static String gameForSave(String name){return name.substring(0,name.length()-4)+".nds";}
    static String name(String id)throws FileNotFoundException{
        if (id != null && id.startsWith(PREFIX)) return id.substring(PREFIX.length());
        if (id != null && id.startsWith(PLAY_FILE)) return id.substring(PLAY_FILE.length());
        throw new FileNotFoundException("Unknown CARTHOR document");
    }
    private static boolean visibleIn(String parent, String filename) {
        return ROOT.equals(parent) || (parent.startsWith(PLAY_ROOT) &&
            (parent.equals(PLAY_ROOT + filename) || (workingFile(filename) && parent.equals(PLAY_ROOT + gameForSave(filename)))));
    }
    private void row(MatrixCursor result,String id,Uri backing)throws FileNotFoundException{
        if(ROOT.equals(id) || id.startsWith(PLAY_ROOT)){
            result.newRow().add(DOC[0],id).add(DOC[1],"CARTHOR DS Library").add(DOC[2],Document.MIME_TYPE_DIR)
                .add(DOC[3],Document.FLAG_DIR_SUPPORTS_CREATE);
            return;
        }
        if(backing==null)throw new FileNotFoundException(id);
        String label=name(id);
        try(Cursor c=getContext().getContentResolver().query(backing,new String[]{DOC[4],DOC[5]},null,null,null)){
            if(c==null || !c.moveToFirst())throw new FileNotFoundException(id);
            result.newRow().add(DOC[0],id).add(DOC[1],label).add(DOC[2],"application/octet-stream")
                .add(DOC[3],stateFile(label)?Document.FLAG_SUPPORTS_WRITE|Document.FLAG_SUPPORTS_DELETE:
                    label.endsWith(".sav")?Document.FLAG_SUPPORTS_WRITE:0).add(DOC[4],c.getLong(0)).add(DOC[5],c.getLong(1));
        }
    }
    public Cursor queryRoots(String[] projection){
        MatrixCursor result=new MatrixCursor(projection==null?ROOT_COLS:projection);
        if(getContext().getSharedPreferences("Main",0).contains("savesFolder"))
            result.newRow().add(ROOT_COLS[0],ROOT).add(ROOT_COLS[1],ROOT).add(ROOT_COLS[2],"CARTHOR DS Library")
                .add(ROOT_COLS[3],Root.FLAG_LOCAL_ONLY|Root.FLAG_SUPPORTS_IS_CHILD|Root.FLAG_SUPPORTS_CREATE)
                .add(ROOT_COLS[4],android.R.drawable.ic_menu_save).add(ROOT_COLS[5],"*/*");
        return result;
    }
    public Cursor queryDocument(String id,String[] projection)throws FileNotFoundException{
        long token=Binder.clearCallingIdentity();
        try{
            MatrixCursor c=new MatrixCursor(projection==null?DOC:projection);
            row(c,id,ROOT.equals(id) || id.startsWith(PLAY_ROOT) ? null : entries().get(name(id)));
            return c;
        }finally{Binder.restoreCallingIdentity(token);}
    }
    public Cursor queryChildDocuments(String parent,String[] projection,String sort)throws FileNotFoundException{
        if(!ROOT.equals(parent) && !parent.startsWith(PLAY_ROOT))throw new FileNotFoundException(parent);
        long token=Binder.clearCallingIdentity();
        try{
            MatrixCursor c=new MatrixCursor(projection==null?DOC:projection);
            String prefix = ROOT.equals(parent) ? PREFIX : PLAY_FILE;
            for(Map.Entry<String,Uri> e:entries().entrySet())
                if (visibleIn(parent, e.getKey())) row(c,prefix+e.getKey(),e.getValue());
            return c;
        }finally{Binder.restoreCallingIdentity(token);}
    }
    public boolean isChildDocument(String parent,String id){
        long token=Binder.clearCallingIdentity();
        try{
            if (ROOT.equals(parent) != id.startsWith(PREFIX)) return false;
            String filename = name(id);
            return visibleIn(parent, filename) && entries().containsKey(filename);
        }
        catch(FileNotFoundException e){return false;}
        finally{Binder.restoreCallingIdentity(token);}
    }
    public ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal signal)throws FileNotFoundException{
        String label=name(id);
        if(!"r".equals(mode) && !workingFile(label))throw new FileNotFoundException("Read-only game");
        boolean melonDsSave = label.endsWith(".sav") && MELONDS_PACKAGE.equals(getCallingPackage());
        long token=Binder.clearCallingIdentity();
        try{
            Uri target=entries().get(label);
            if(target==null)throw new FileNotFoundException(id);
            Uri saveFolder = melonDsSave ? folder(false) : null;
            if(label.endsWith(".sav") && !"r".equals(mode)){
                try(java.io.InputStream current=getContext().getContentResolver().openInputStream(target)){
                    if(current==null)throw new java.io.IOException("Cannot read current save");
                    SaveRecovery.checkpoint(CarthorLibrary.recoveryFile(getContext(),target),current);
                }catch(java.io.IOException e){throw new FileNotFoundException("Cannot preserve current save: "+e.getMessage());}
            }
            ParcelFileDescriptor handle = getContext().getContentResolver().openFileDescriptor(target,mode,signal);
            if (handle != null && saveFolder != null) {
                getContext().getSharedPreferences("Main", Context.MODE_PRIVATE).edit()
                    .putString((id.startsWith(PLAY_FILE) ? "melonDSDirectSaveAccess/" : "melonDSSaveAccess/")
                        + gameForSave(label), saveFolder.toString()).apply();
            }
            return handle;
        }finally{Binder.restoreCallingIdentity(token);}
    }
    public synchronized String createDocument(String parent,String mime,String label)throws FileNotFoundException{
        if(!workingFile(label)||!visibleIn(parent,label))throw new FileNotFoundException("Expected a working save");
        long token=Binder.clearCallingIdentity();
        try{
            String game=gameForSave(label);
            if(!list(true).containsKey(game))throw new FileNotFoundException("No matching game");
            if(!list(false).containsKey(label)){
                Uri created=DocumentsContract.createDocument(getContext().getContentResolver(),folder(false),"application/octet-stream",label);
                if(created==null)throw new FileNotFoundException("Cannot create save");
            }
            return (ROOT.equals(parent) ? PREFIX : PLAY_FILE) + label;
        }finally{Binder.restoreCallingIdentity(token);}
    }
    @Override public void deleteDocument(String id)throws FileNotFoundException{
        String label=name(id);
        if(!stateFile(label))throw new FileNotFoundException("Only emulator save states can be deleted");
        long token=Binder.clearCallingIdentity();
        try{
            Uri target=entries().get(label);
            if(target==null || !DocumentsContract.deleteDocument(getContext().getContentResolver(),target))
                throw new FileNotFoundException(id);
        }finally{Binder.restoreCallingIdentity(token);}
    }
}
