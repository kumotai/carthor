package com.kouzex.thorsms4;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.Arrays;

final class SessionSave {
    private static File directory(File parent,String name) throws IOException {
        File dir=new File(parent,name);
        if(!dir.isDirectory() && !dir.mkdir() && !dir.isDirectory()) throw new IOException("Cannot open "+name);
        return dir;
    }
    private static boolean publishNew(File dest,byte[] data) throws IOException {
        File staged=File.createTempFile(".seed-",".part",dest.getParentFile());
        try {
            try(FileOutputStream out=new FileOutputStream(staged)){out.write(data);out.getFD().sync();}
            try {
                Files.createLink(dest.toPath(),staged.toPath());
                return true;
            } catch(FileAlreadyExistsException existing){return false;}
        } finally {Files.deleteIfExists(staged.toPath());}
    }
    enum State { PREPARED, MATCHED, LOCAL_PENDING, CONFLICT }
    static final class Result {
        final State state;
        final String message;
        final String conflictingWorkingHash;
        Result(State state,String message){this(state,message,null);}
        Result(State state,String message,String conflictingWorkingHash){
            this.state=state;
            this.message=message;
            this.conflictingWorkingHash=conflictingWorkingHash;
        }
        boolean playable(){return state!=State.CONFLICT;}
    }
    private static void rememberBaseline(File marker,byte[] hash) throws IOException {
        if(same(marker,hash)) return;
        File tmp=File.createTempFile(".baseline-",".part",marker.getParentFile());
        try{
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(hash);out.getFD().sync();}
            Files.move(tmp.toPath(),marker.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp.toPath());}
    }
    static synchronized File keepBackup(File root,String code,String hash,byte[] data) throws IOException,NoSuchAlgorithmException {
        if(!code.matches("[A-Z0-9]{4}") || !hash.matches("[0-9a-f]{64}") || data.length==0 || data.length>16777216)
            throw new IOException("Invalid save identity or length");
        return keepVerifiedBackup(root, code, hash, data);
    }

    static synchronized File keepCard1Backup(File root, String chipId, String hash, byte[] data)
            throws IOException, NoSuchAlgorithmException {
        if (!chipId.matches("[A-F0-9]{8}") || !hash.matches("[0-9a-f]{64}") ||
                (data.length != 131072 && data.length != 524288 && data.length != 1048576))
            throw new IOException("Invalid Card1 save identity or length.");
        return keepVerifiedBackup(root, "CARD1-" + chipId, hash, data);
    }

    static synchronized File keepNandBackup(File root, String code, File staged) throws IOException {
        if (!code.matches("[A-Z0-9]{4}") || staged.length() != DsNandBackup.saveSize(code))
            throw new IOException("Invalid DS NAND backup identity or length.");
        String hash = fileChecksum(staged);
        File archive = new File(directory(root, "nand-backups"), "NAND-" + code + "-" + hash + ".sav");
        try {
            Files.createLink(archive.toPath(), staged.toPath());
        } catch (FileAlreadyExistsException existing) {
            verifiedNandBackup(root, archive.getName());
        }
        return archive;
    }

    static File verifiedNandBackup(File root, String name) throws IOException {
        if (!name.matches("NAND-[A-Z0-9]{4}-[0-9a-f]{64}\\.sav"))
            throw new IOException("The NAND backup reference is invalid.");
        File archive = new File(new File(root, "nand-backups"), name);
        if (archive.length() != DsNandBackup.saveSize(name.substring(5, 9)) ||
                !name.substring(10, 74).equals(fileChecksum(archive)))
            throw new IOException("The stored NAND backup failed verification. Read the cartridge again.");
        return archive;
    }

    private static String fileChecksum(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder hash = new StringBuilder(64);
        for (byte value : digest.digest()) {
            hash.append(Character.forDigit((value >>> 4) & 15, 16));
            hash.append(Character.forDigit(value & 15, 16));
        }
        return hash.toString();
    }

    private static File keepVerifiedBackup(File root, String identity, String hash, byte[] data)
            throws IOException, NoSuchAlgorithmException {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);
        for(int i=0;i<digest.length;i++){
            if((digest[i]&255)!=Integer.parseInt(hash.substring(i*2,i*2+2),16)) throw new IOException("Save checksum mismatch");
        }
        String folder = identity.startsWith("CARD1-") ? "card1-backups" : "cartridge-backups";
        File backup=new File(directory(root,folder),identity+"-"+hash+".sav");
        if(!publishNew(backup,data) && !same(backup,data)) throw new IOException("Stored backup failed verification");
        return backup;
    }

    static byte[] readBackup(File root, String name) throws IOException, NoSuchAlgorithmException {
        boolean card1 = name.matches("CARD1-[A-F0-9]{8}-[0-9a-f]{64}\\.sav");
        if (!card1 && !name.matches("[A-Z0-9]{4}-[0-9a-f]{64}\\.sav"))
            throw new IOException("The backup reference is invalid.");
        File backup = new File(new File(root, card1 ? "card1-backups" : "cartridge-backups"), name);
        try (DataInputStream input = new DataInputStream(new FileInputStream(backup))) {
            long size = backup.length();
            if (size <= 0 || size > 16777216) throw new IOException("The stored backup has an invalid length.");
            byte[] data = new byte[(int) size];
            input.readFully(data);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            int start = name.lastIndexOf('-') + 1;
            for (int i = 0; i < digest.length; i++) {
                if ((digest[i] & 255) != Integer.parseInt(name.substring(start + i * 2, start + i * 2 + 2), 16))
                    throw new IOException("The stored backup failed verification. Read the cartridge again.");
            }
            if (input.read() != -1) throw new IOException("The stored backup changed. Read the cartridge again.");
            return data;
        } catch (FileNotFoundException | EOFException e) {
            throw new IOException("The stored backup is unavailable. Read the cartridge again.", e);
        }
    }

    static synchronized boolean checkRestoreSource(File root, String code, String hash, byte[] data) throws IOException {
        if (!code.matches("[A-Z0-9]{4}") || !hash.matches("[0-9a-f]{64}"))
            throw new IOException("The save identity is invalid.");
        File ds = new File(root, "cartridge-backups");
        if (new File(ds, code + "-" + hash + ".sav").isFile()) return true;
        if (hasArchive(root, "card1-backups", "CARD1-????????-" + hash + ".sav"))
            throw new IOException("That file is a known 3DS save backup. Choose a DS save.");
        boolean blank = true;
        for (byte value : data) {
            if (value != (byte) 0xff) { blank = false; break; }
        }
        if (!blank && hasArchive(root, "cartridge-backups", "????-" + hash + ".sav"))
            throw new IOException("That file matches a backup of another DS game. Choose a save for " + code + ".");
        return false;
    }

    private static boolean hasArchive(File root, String folder, String pattern) throws IOException {
        Path path = new File(root, folder).toPath();
        if (!Files.isDirectory(path)) return false;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(path, pattern)) {
            for (Path entry : entries) if (Files.isRegularFile(entry)) return true;
            return false;
        }
    }
    static State compareWorking(byte[] workingHash,long workingSize,byte[] cartridgeHash,long cartridgeSize,byte[] baseline){
        if(workingSize!=cartridgeSize)return State.CONFLICT;
        if(Arrays.equals(workingHash,cartridgeHash))return State.MATCHED;
        return Arrays.equals(baseline,cartridgeHash)?State.LOCAL_PENDING:State.CONFLICT;
    }
    static synchronized Result prepare(File root,String code,String hash,byte[] data) throws IOException,NoSuchAlgorithmException {
        keepBackup(root,code,hash,data);
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);
        File save=new File(directory(root,"session-saves"),code+".sav");
        File marker=new File(directory(root,"session-baselines"),code+".sha256");
        boolean created=publishNew(save,data);
        if(created || same(save,data)){
            rememberBaseline(marker,digest);
            return created ? new Result(State.PREPARED,"Prepared "+code+".sav in Thor Cartridge Saves.")
                : new Result(State.MATCHED,code+".sav already matches the cartridge.");
        }
        if(same(marker,digest) && save.length()==data.length){
            return new Result(State.LOCAL_PENDING,"Resuming the local "+code+".sav. The cartridge still holds the previous save.");
        }
        return new Result(State.CONFLICT,"The local and cartridge saves differ. Both copies were kept. Check which one to use before continuing.");
    }
    private static boolean same(File file,byte[] data) throws IOException {
        return file.length()==data.length && Arrays.equals(Files.readAllBytes(file.toPath()),data);
    }
}

