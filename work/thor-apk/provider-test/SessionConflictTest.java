package com.kouzex.thorsms4;
import java.nio.file.*;
import java.util.Arrays;
import java.security.MessageDigest;
public final class SessionConflictTest {
    private static void rejectBackup(Path root, String name, String reason) throws Exception {
        try {
            SessionSave.readBackup(root.toFile(), name);
            throw new AssertionError("Accepted " + reason);
        } catch (java.io.IOException e) {
            if (!e.getMessage().contains(reason)) throw e;
        }
    }

    public static void main(String[] args) throws Exception {
        byte[] art = args.length == 0 ? new byte[ArtAcademySave.SIZE] : Files.readAllBytes(Paths.get(args[0]));
        java.io.ByteArrayOutputStream wrappedArt = new java.io.ByteArrayOutputStream();
        ArtAcademySave.writeDesmume(wrappedArt, art);
        byte[] artDsv = wrappedArt.toByteArray();
        if (args.length == 2 && !Arrays.equals(artDsv, Files.readAllBytes(Paths.get(args[1]))))
            throw new AssertionError("Output differs from the DeSmuME-verified Art Academy file");
        for (byte[] file : new byte[][]{art, artDsv}) {
            if (!Arrays.equals(art, ArtAcademySave.readReplacement(
                    new java.io.DataInputStream(new java.io.ByteArrayInputStream(file)))))
                throw new AssertionError("Art Academy conversion changed the 8 MiB payload");
        }
        artDsv[artDsv.length - 1] ^= 1;
        try {
            ArtAcademySave.readReplacement(new java.io.DataInputStream(new java.io.ByteArrayInputStream(artDsv)));
            throw new AssertionError("Accepted a damaged DeSmuME footer");
        } catch (java.io.IOException expected) {
            if (!expected.getMessage().contains("invalid")) throw expected;
        }
        System.out.println("Art Academy raw and DeSmuME formats round-trip the original 8 MiB save.");
        Path root=Files.createTempDirectory("thor-save-conflict-");
        byte[] original={1,2,3}, later={4,5,6};
        if(SessionSave.compareWorking(original,512,original,512,null)!=SessionSave.State.MATCHED ||
           SessionSave.compareWorking(later,512,original,512,original)!=SessionSave.State.LOCAL_PENDING ||
           SessionSave.compareWorking(original,512,later,512,original)!=SessionSave.State.CONFLICT ||
           SessionSave.compareWorking(later,512,original,512,null)!=SessionSave.State.CONFLICT ||
           SessionSave.compareWorking(later,511,original,512,original)!=SessionSave.State.CONFLICT)
            throw new AssertionError("Shared working-save comparison failed");
        StringBuilder hex=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(original))hex.append(String.format("%02x",b&255));
        String hash=hex.toString();
        Path local=root.resolve("session-saves/TEST.sav"),backup=root.resolve("cartridge-backups/TEST-"+hash+".sav");
        java.util.List<Path> cardArchives = new java.util.ArrayList<>();
        try{
            SessionSave.prepare(root.toFile(),"TEST",hash,original);
            if (!SessionSave.checkRestoreSource(root.toFile(), "TEST", hash, original))
                throw new AssertionError("A matching archive was not recognized");
            try {
                SessionSave.checkRestoreSource(root.toFile(), "TSTA", hash, original);
                throw new AssertionError("Previously archived save from another title was accepted");
            } catch (java.io.IOException e) {
                if (!e.getMessage().contains("another DS game")) throw e;
            }
            if (SessionSave.checkRestoreSource(root.toFile(), "TEST", "0".repeat(64), later))
                throw new AssertionError("An external save was marked as a matching archive");
            Files.write(local,later);
            SessionSave.Result pending=SessionSave.prepare(root.toFile(),"TEST",hash,original);
            if(pending.state!=SessionSave.State.LOCAL_PENDING || !pending.playable()||!Arrays.equals(later,Files.readAllBytes(local))||!Arrays.equals(original,Files.readAllBytes(backup)))throw new AssertionError(pending.message);
            Path marker=root.resolve("session-baselines/TEST.sha256");
            Files.delete(marker);
            if(SessionSave.prepare(root.toFile(),"TEST",hash,original).playable())throw new AssertionError("Unknown baseline allowed");
            Files.write(local,original);
            if(SessionSave.prepare(root.toFile(),"TEST",hash,original).state!=SessionSave.State.MATCHED || !Files.exists(marker))throw new AssertionError("Existing install did not migrate");
            Files.write(local,new byte[]{7});
            if(SessionSave.prepare(root.toFile(),"TEST",hash,original).playable())throw new AssertionError("Truncated local save allowed");
            String backupReference = backup.getFileName().toString();
            if (!Arrays.equals(SessionSave.readBackup(root.toFile(), backupReference), original))
                throw new AssertionError("Export reopened the wrong backup");
            rejectBackup(root, "../" + backupReference, "invalid");
            rejectBackup(root, "MISS-" + hash + ".sav", "unavailable");
            Files.write(backup, later);
            rejectBackup(root, backupReference, "failed verification");
            Files.write(backup, new byte[0]);
            rejectBackup(root, backupReference, "invalid length");
            for (int size : new int[]{131072, 524288, 1048576}) {
                byte[] raw = new byte[size];
                new java.util.Random(size).nextBytes(raw);
                StringBuilder cardHash = new StringBuilder();
                for (byte b : MessageDigest.getInstance("SHA-256").digest(raw))
                    cardHash.append(String.format("%02x", b & 255));
                Path archive = SessionSave.keepCard1Backup(root.toFile(), "C2FA0090", cardHash.toString(), raw).toPath();
                cardArchives.add(archive);
                try {
                    SessionSave.checkRestoreSource(root.toFile(), "TEST", cardHash.toString(), raw);
                    throw new AssertionError("Card1 file was accepted for DS restore");
                } catch (java.io.IOException e) {
                    if (!e.getMessage().contains("3DS save backup")) throw e;
                }
                if (!Arrays.equals(raw, SessionSave.readBackup(root.toFile(), archive.getFileName().toString())))
                    throw new AssertionError("Could not export verified Card1 backup");
                if (!archive.equals(SessionSave.keepCard1Backup(root.toFile(), "C2FA0090", cardHash.toString(), raw).toPath()))
                    throw new AssertionError("Repeated Card1 backup was not deduplicated");
                Files.write(archive, new byte[]{1});
                rejectBackup(root, archive.getFileName().toString(), "failed verification");
            }
            try {
                SessionSave.keepCard1Backup(root.toFile(), "C2FA0090", hash, original);
                throw new AssertionError("Accepted unsupported Card1 capacity");
            } catch (java.io.IOException e) {
                if (!e.getMessage().contains("Invalid Card1")) throw e;
            }
            System.out.println("Pending local progress retained; missing baseline and truncated save blocked; matching legacy save migrated.");
            System.out.println("Export reopens the exact archived backup and rejects missing, empty, damaged and invalid references.");
            System.out.println("All three Card1 sizes reopen byte-for-byte, deduplicate repeated backups, and reject damage.");
            System.out.println("Restore accepts matching DS and external backups and rejects archived saves from other titles or Card1.");
        }finally{
            Files.deleteIfExists(root.resolve("session-baselines/TEST.sha256")); Files.deleteIfExists(root.resolve("session-baselines"));
            Files.deleteIfExists(local);Files.deleteIfExists(backup);
            for (Path archive : cardArchives) Files.deleteIfExists(archive);
            Files.deleteIfExists(root.resolve("card1-backups"));
            Files.deleteIfExists(local.getParent());Files.deleteIfExists(backup.getParent());Files.delete(root);
        }
    }
}

