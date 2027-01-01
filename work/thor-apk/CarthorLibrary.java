package com.kouzex.thorsms4;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.security.*;
import java.util.Arrays;
import java.util.UUID;

final class CarthorLibrary {
    final ContentResolver resolver;
    final Context context;
    final Uri tree;
    final Uri games, saves, ctrSaves;
    private final Uri root;

    CarthorLibrary(Context context, Uri tree) throws IOException {
        this(context, tree, DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)));
    }

    CarthorLibrary(Context context, Uri tree, Uri parent) throws IOException {
        if(EmulatorLibrary.AUTHORITY.equals(tree.getAuthority()) || "com.kouzex.thorsms4.saves".equals(tree.getAuthority()))
            throw new IOException("Choose a storage folder such as Documents/CARTHOR.");
        this.context=context;
        this.resolver=context.getContentResolver();
        this.tree=tree;
        String selectedName;
        try(Cursor c=resolver.query(parent,new String[]{Document.COLUMN_DISPLAY_NAME},null,null,null)){
            if(c==null || !c.moveToFirst())throw new IOException("Library location unavailable");
            selectedName=c.getString(0);
        }
        root="CARTHOR".equals(selectedName)?parent:folder(parent,"CARTHOR");
        Uri ds=folder(root,"DS");
        games=folder(ds,"Games");
        saves=folder(ds,"Saves");
        Uri three=folder(root,"3DS");
        folder(three,"Games");
        ctrSaves=folder(three,"Saves");
    }
    Uri gameBoyFolder(String family, boolean gameFiles) throws IOException {
        if (!"GB".equals(family) && !"GBC".equals(family) && !"GBA".equals(family))
            throw new IOException("Unsupported cartridge family.");
        return folder(folder(root, family), gameFiles ? "Games" : "Saves");
    }

    Uri gameBoyFile(Uri folder, String name) throws IOException {
        return child(folder, name, false);
    }
    private Uri child(Uri parent,String name,boolean directory)throws IOException{
        Uri list=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent));
        String[] cols={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE};
        try(Cursor c=resolver.query(list,cols,null,null,null)){
            if(c==null)throw new IOException("Cannot list library folder");
            while(c.moveToNext())if(name.equals(c.getString(1))){
                if(directory!=Document.MIME_TYPE_DIR.equals(c.getString(2)))throw new IOException("Name already in use: "+name);
                return DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0));
            }
        }
        return null;
    }
    private Uri folder(Uri parent,String name)throws IOException{
        Uri existing=child(parent,name,true);
        if(existing!=null)return existing;
        Uri created=DocumentsContract.createDocument(resolver,parent,Document.MIME_TYPE_DIR,name);
        if(created==null)throw new IOException("Cannot create "+name);
        return created;
    }
    private static byte[] digest(InputStream in,OutputStream out)throws IOException{
        return digest(in,out,"SHA-256");
    }
    private static byte[] digest(InputStream in,OutputStream out,String algorithm)throws IOException{
        if(in==null)throw new IOException("Cannot open library file");
        MessageDigest hash;
        try{hash=MessageDigest.getInstance(algorithm);}catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        byte[] buf=new byte[65536];
        int n;
        while((n=in.read(buf))!=-1){hash.update(buf,0,n);if(out!=null)out.write(buf,0,n);}
        return hash.digest();
    }

    static String fileHash(File source) throws IOException {
        try (InputStream in = new FileInputStream(source)) { return streamHash(in); }
    }
    static String streamHash(InputStream source) throws IOException { return hex(digest(source, null)); }
    static File recoveryFile(Context context,Uri target){
        String identity=target.getAuthority()+"/"+DocumentsContract.getDocumentId(target);
        String key=UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return new File(context.getDir("save-recovery",Context.MODE_PRIVATE),key+".sav");
    }
    static String title(String code,String header){
        if("IPGJ".equals(code))return "Pokemon SoulSilver (JP)";
        String clean=header.replaceAll("[^a-zA-Z0-9 -]"," ").trim().replaceAll(" +"," ");
        return clean.isEmpty()?code:clean.substring(0,Math.min(24,clean.length()))+" ("+code+")";
    }
    String snapshot(File source,String title)throws IOException{
        return snapshot(saves,source,title);
    }
    String snapshot(Uri directory,File source,String title)throws IOException{
        String base=title+" "+new java.text.SimpleDateFormat("yyMMdd-HHmmss",java.util.Locale.ROOT).format(new java.util.Date());
        String name=base+".sav";
        int suffix=2;
        while(child(directory,name,false)!=null)name=base+"-"+suffix++ +".sav";
        publish(directory,source,name,false);
        return name;
    }
    SessionSave.Result prepareWorking(SharedPreferences prefs,File backup,String title,String code,String hash,boolean preparingForPlay)throws IOException{
        return prepareWorking(prefs,backup,title,code,hash,preparingForPlay,null);
    }

    SessionSave.Result prepareWorking(SharedPreferences prefs,File backup,String title,String code,String hash,
            boolean preparingForPlay,String confirmedWorkingHash)throws IOException{
        String name=title+".sav";
        String key="saveBaseline/"+saves+"/"+code;
        byte[] cartHash;
        try(InputStream in=new FileInputStream(backup)){cartHash=digest(in,null);}
        if (!hash.equals(hex(cartHash))) throw new IOException("The cartridge backup failed verification.");
        Uri working = confirmedWorkingHash == null ? publish(saves,backup,name,false) : child(saves,name,false);
        if (working == null) throw new IOException("The melonDS save is no longer there. Open Play DS cartridge again.");
        MessageDigest hashWorking;
        try{hashWorking=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        long size=0;
        try(InputStream in=resolver.openInputStream(working)){
            if(in==null)throw new IOException("Cannot read working save");
            byte[] block=new byte[8192];int n;
            while((n=in.read(block))!=-1){hashWorking.update(block,0,n);size+=n;}
        }
        if(size!=backup.length()){
            File previous=recoveryFile(context,working);
            if(previous.isFile() && previous.length()==backup.length()){
                String recoveryName=title+" recovered "+new java.text.SimpleDateFormat("yyMMdd-HHmmss",java.util.Locale.ROOT)
                    .format(new java.util.Date(previous.lastModified()))+".sav";
                publish(saves,previous,recoveryName,false);
                return new SessionSave.Result(SessionSave.State.CONFLICT,"The working save has the wrong size. Its previous copy is available in DS/Saves/"+recoveryName);
            }
        }
        byte[] workingHash=hashWorking.digest();
        String baselineHex=prefs.getString(key,"");
        String workingHex=hex(workingHash);
        if(confirmedWorkingHash!=null && (size!=backup.length() || !confirmedWorkingHash.equals(workingHex)))
            throw new IOException("The melonDS save changed after confirmation. Open Play DS cartridge again.");
        boolean replaceOlderSave=!hash.equals(baselineHex) && workingHex.equals(baselineHex);
        if(preparingForPlay && size==backup.length() && (replaceOlderSave || confirmedWorkingHash!=null)){
            String stamp=new java.text.SimpleDateFormat("yyMMdd-HHmmss",java.util.Locale.ROOT).format(new java.util.Date());
            String archivedName=title+" local "+stamp+".sav";
            int suffix=2;
            while(child(saves,archivedName,false)!=null)archivedName=title+" local "+stamp+"-"+suffix++ +".sav";
            Uri archived=DocumentsContract.renameDocument(resolver,working,archivedName);
            if(archived==null)throw new IOException("Could not preserve the previous working save.");
            Uri prepared;
            try{
                try(InputStream in=resolver.openInputStream(archived)){
                    if(!Arrays.equals(digest(in,null),workingHash))throw new IOException("Working save changed during preparation.");
                }
                prepared=publish(saves,backup,name,false);
                try(InputStream in=resolver.openInputStream(prepared)){
                    if(!Arrays.equals(digest(in,null),cartHash))throw new IOException("Another working save appeared during preparation.");
                }
            }catch(IOException | RuntimeException e){
                if(child(saves,name,false)==null)DocumentsContract.renameDocument(resolver,archived,name);
                throw e;
            }
            rememberWorkingSave(prefs, key, hash, prepared, code);
            return new SessionSave.Result(SessionSave.State.PREPARED,"Updated the melonDS save from the cartridge. Prior copy: "+archivedName);
        }
        byte[] baseline=hash.equals(baselineHex)?cartHash:null;
        SessionSave.State state=SessionSave.compareWorking(workingHash,size,cartHash,backup.length(),baseline);
        if(state==SessionSave.State.MATCHED){
            rememberWorkingSave(prefs, key, hash, working, code);
            return new SessionSave.Result(state,name+" in DS/Saves matches the cartridge.");
        }
        if(state==SessionSave.State.LOCAL_PENDING) {
            rememberWorkingSave(prefs, key, hash, working, code);
            return new SessionSave.Result(state,"Resuming "+name+" with the progress saved in melonDS.");
        }
        return new SessionSave.Result(state,"The working save and cartridge differ. Both copies were kept.",
            size==backup.length() ? workingHex : null);
    }

    String workingSaveOwner(SharedPreferences prefs, Uri file) throws IOException {
        try {
            if (EmulatorLibrary.AUTHORITY.equals(file.getAuthority())) {
                String name = EmulatorLibrary.name(DocumentsContract.getDocumentId(file));
                if (!name.endsWith(".sav")) return null;
                file = child(saves, name, false);
                if (file == null) return null;
            }
            return prefs.getString(workingSaveKey(file), null);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void rememberWorkingSave(SharedPreferences prefs, String baselineKey, String hash,
            Uri file, String code) {
        prefs.edit().putString(baselineKey, hash).putString(workingSaveKey(file), code.substring(0, 4)).apply();
    }

    private static String workingSaveKey(Uri file) {
        return "workingSaveOwner/" + file.getAuthority() + "/" + DocumentsContract.getDocumentId(file);
    }
    static String hex(byte[] digest){
        StringBuilder result=new StringBuilder(digest.length*2);
        for(byte b:digest)result.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
        return result.toString();
    }
    Uri publish(Uri dir,File source,String name,boolean game)throws IOException{
        return publish(dir,source,name,game,null);
    }

    Uri publishVerifiedGameBoyImage(Uri dir, File source, String name, String sha256) throws IOException {
        return publish(dir, source, name, false, sha256, "SHA-256");
    }

    void publishAzaharSave(File source, String name) throws IOException {
        if (child(ctrSaves, name, true) != null)
            throw new IOException("An Azahar export already uses this folder name. Try again.");
        Uri staged = DocumentsContract.createDocument(resolver, ctrSaves, Document.MIME_TYPE_DIR,
            "carthor-" + UUID.randomUUID() + ".part");
        if (staged == null) throw new IOException("Could not create the Azahar export folder.");
        try {
            publishAzaharFiles(staged, source);
            if (DocumentsContract.renameDocument(resolver, staged, name) == null)
                throw new IOException("Could not finish the Azahar export.");
            staged = null;
        } finally {
            if (staged != null) DocumentsContract.deleteDocument(resolver, staged);
        }
    }

    private void publishAzaharFiles(Uri target, File source) throws IOException {
        File[] entries = source.listFiles();
        if (entries == null) throw new IOException("Could not list staged Azahar files.");
        for (File entry : entries) {
            if (entry.isDirectory()) publishAzaharFiles(folder(target, entry.getName()), entry);
            else publish(target, entry, entry.getName(), false);
        }
    }
    private Uri publish(Uri dir,File source,String name,boolean game,String catalogHash)throws IOException{
        return publish(dir,source,name,game,catalogHash,catalogHash==null?"SHA-256":"SHA-1");
    }
    private Uri publish(Uri dir,File source,String name,boolean game,String expectedHash,String algorithm)throws IOException{
        Uri existing=child(dir,name,false);
        if(existing!=null){
            if(expectedHash!=null){
                try(InputStream in=resolver.openInputStream(existing)){
                    if(!expectedHash.equals(hex(digest(in,null,algorithm))))
                        throw new IOException("A different image already uses "+name+". Choose a different library location or move the existing file.");
                }
            }else if(game){try(InputStream in=resolver.openInputStream(existing)){GameCache.verifyStream(in,null);}}
            return existing;
        }
        Uri temp=DocumentsContract.createDocument(resolver,dir,"application/octet-stream","carthor-"+UUID.randomUUID()+".part");
        if(temp==null)throw new IOException("Cannot create library file");
        try{
            byte[] expected;
            try(InputStream in=new FileInputStream(source);OutputStream out=resolver.openOutputStream(temp,"w")){
                if(out==null)throw new IOException("Cannot write library file");
                expected=digest(in,out,algorithm);
                if(expectedHash!=null && !expectedHash.equals(hex(expected)))
                    throw new IOException("The staged game no longer matches its expected checksum.");
            }
            try(InputStream in=resolver.openInputStream(temp)){
                if(!Arrays.equals(expected,digest(in,null,algorithm)))throw new IOException("Library copy failed verification");
            }
            Uri result=DocumentsContract.renameDocument(resolver,temp,name);
            if(result==null)throw new IOException("Cannot finish library copy");
            temp=null;
            return result;
        }finally{if(temp!=null)DocumentsContract.deleteDocument(resolver,temp);}
    }

    private static String uncataloguedStem(byte[] header) {
        String code = new String(header, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        if (!code.matches("[A-Z0-9]{4}")) code = hex(Arrays.copyOfRange(header, 12, 16));
        String headerTitle = new String(header, 0, 12, java.nio.charset.StandardCharsets.US_ASCII);
        return DsCatalog.revisionTitle(title(code, headerTitle), header[30] & 255) + " [Uncatalogued ";
    }

    boolean hasUncataloguedHeader(byte[] header) throws IOException {
        // This verified development build shares its serial with the retail release.
        // Identify the full header before probing any save hardware on a fresh install.
        String fingerprint = hex(digest(new ByteArrayInputStream(header, 0, 512), null));
        if (fingerprint.equals("843fd33ef920ce87a50f9bf6a0479274c958f6c1c7710646013b624130cf9361")
                || context.getSharedPreferences("devHeaders", 0).getBoolean(fingerprint, false)) return true;
        Uri dir = child(games, "Uncatalogued", true);
        if (dir == null) return false;
        String stem = uncataloguedStem(header);
        Uri list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir));
        try (Cursor files = resolver.query(list, new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME},
                null, null, null)) {
            if (files == null) throw new IOException("Cannot list dev cart backups.");
            while (files.moveToNext()) {
                String name = files.getString(1);
                if (name == null || !name.startsWith(stem) || !name.endsWith("].nds")) continue;
                Uri game = DocumentsContract.buildDocumentUriUsingTree(tree, files.getString(0));
                try (InputStream in = resolver.openInputStream(game)) {
                    if (in != null && Arrays.equals(Arrays.copyOf(header, 512), readHeader(in))) return true;
                } catch (EOFException ignored) {
                    // An incomplete local copy cannot identify a cartridge.
                }
            }
        }
        return false;
    }

    private static byte[] readHeader(InputStream in) throws IOException {
        byte[] header = new byte[512];
        new DataInputStream(in).readFully(header);
        return header;
    }

    Uri findUncataloguedGame(String name) throws IOException {
        Uri dir = child(games, "Uncatalogued", true);
        return dir == null ? null : child(dir, name, false);
    }

    String displayName(Uri file) throws IOException {
        try (Cursor row = resolver.query(file, new String[]{Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (row == null || !row.moveToFirst() || row.isNull(0)) throw new IOException("Could not name the backup.");
            return row.getString(0);
        }
    }

    Uri publishUncataloguedDsImage(File source, byte[] header, String hash, boolean reuseOnly) throws IOException {
        String name = uncataloguedStem(header) + hash.substring(0, 12) + "].nds";
        if (reuseOnly) {
            Uri existing = findUncataloguedGame(name);
            if (existing == null) return null;
            try (InputStream in = resolver.openInputStream(existing)) {
                if (!hash.equals(hex(digest(in, null))))
                    throw new IOException("The dev cart backup no longer matches its checksum: " + name);
            }
            return existing;
        }
        Uri result = publish(folder(games, "Uncatalogued"), source, name, false, hash, "SHA-256");
        String fingerprint = hex(digest(new ByteArrayInputStream(header, 0, 512), null));
        context.getSharedPreferences("devHeaders", 0).edit().putBoolean(fingerprint, true).apply();
        return result;
    }
    DsCatalog publishDsImage(InputStream image, String expectedCode, int expectedRevision) throws IOException {
        return publishDsImage(image, expectedCode, expectedRevision, null);
    }

    DsCatalog publishDsImage(InputStream image, String expectedCode, int expectedRevision, String expectedStem)
            throws IOException {
        File staged = File.createTempFile("verified-game-", ".part", context.getCacheDir());
        try {
            DsCatalog match;
            try (InputStream catalog = context.getAssets().open("nds-checksums.bin");
                    OutputStream output = new BufferedOutputStream(new FileOutputStream(staged), 64 * 1024)) {
                match = DsCatalog.verify(catalog, image, output);
            }
            publishVerifiedDsImage(staged, match, expectedCode, expectedRevision, expectedStem);
            return match;
        } finally { staged.delete(); }
    }

    void publishVerifiedDsImage(File staged, DsCatalog match, String expectedCode, int expectedRevision,
            String expectedStem) throws IOException {
        if (!match.catalogMatch) throw new IOException("The image does not match the DS catalog.");
        if (expectedCode != null && !expectedCode.equals(match.code))
            throw new IOException("Image belongs to another cartridge.");
        if (expectedRevision >= 0 && expectedRevision != match.revision)
            throw new IOException("The cartridge revision changed. Reinsert the game and try again.");
        String stem = workingTitle(match.code, match.headerTitle, match.revision);
        if (expectedStem != null && !expectedStem.equals(stem))
            throw new IOException("The library filename changed while reading the game. Try again.");
        publish(games, staged, stem + ".nds", false, match.sha1);
        if (GameCache.SHA1.equals(match.sha1)) {
            try (InputStream in = new FileInputStream(staged)) { GameCache.importGame(context.getFilesDir(), in); }
        }
    }

    static String catalogMismatchStem(String code, String header, int revision, String checksum) {
        return DsCatalog.revisionTitle(title(code, header), revision)
            + " [Catalog mismatch " + checksum.substring(0, 12) + "]";
    }

    String publishDsCatalogMismatch(File staged, DsCatalog image) throws IOException {
        String stem = catalogMismatchStem(image.code, image.headerTitle, image.revision, image.sha1);
        publish(games, staged, stem + ".nds", false, image.sha1);
        return stem;
    }

    void verifyAcceptedDsDump(Uri game, String checksum) throws IOException {
        try (InputStream in = resolver.openInputStream(game)) {
            if (!checksum.equals(hex(digest(in, null, "SHA-1"))))
                throw new IOException("The saved DS dump changed after you accepted it. Move it out of the library and read the cartridge again.");
        }
    }

    String workingTitle(String code, String header, int revision) throws IOException {
        String base = title(code, header);
        String named = DsCatalog.revisionTitle(base, revision);
        if (child(games, named + ".nds", false) != null) return named;
        Uri legacy = child(games, base + ".nds", false);
        return DsCatalog.cachedStem(base, revision, legacy == null ? null : hasRevision(legacy, code, revision));
    }
    Uri findGame(String stem)throws IOException{
        return child(games,stem+".nds",false);
    }
    private boolean hasRevision(Uri game, String code, int revision) throws IOException {
        try (InputStream in = resolver.openInputStream(game)) {
            return DsCatalog.hasRevision(in, code, revision);
        }
    }

}
