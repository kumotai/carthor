package com.kouzex.thorsms4;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Checks a complete image against the entries for its four-byte cartridge serial. */
final class DsCatalog {
    final String code, headerTitle, sha1;
    final long size;
    final int revision;
    final boolean catalogMatch;
    private DsCatalog(String code, String title, long size, String sha1, int revision, boolean catalogMatch) {
        this.code=code;this.headerTitle=title;this.size=size;this.sha1=sha1;this.revision=revision;
        this.catalogMatch = catalogMatch;
    }

    static String revisionTitle(String title, int revision) {
        return title + " (Rev " + revision + ")";
    }

    static String cachedStem(String title, int revision, Boolean legacyMatches) {
        if (Boolean.TRUE.equals(legacyMatches) || (legacyMatches == null && revision == 0)) return title;
        return revisionTitle(title, revision);
    }

    static boolean hasRevision(InputStream image, String code, int revision) throws IOException {
        if (image == null) return false;
        byte[] header = new byte[32];
        try { new DataInputStream(image).readFully(header); }
        catch (EOFException e) { return false; }
        return code.equals(new String(header, 12, 4, StandardCharsets.US_ASCII)) && (header[30] & 255) == revision;
    }
    interface CatalogSource { InputStream open() throws IOException; }

    interface ReadAttempt {
        void read(int pageSize, DsCartridgeDump.ImageSink sink) throws IOException;
    }

    static DsCatalog readForBackup(File staged, CatalogSource catalog, ReadAttempt reader,
            Runnable onRetry, Runnable onRecovery) throws IOException {
        ImageMismatch[] mismatch = new ImageMismatch[1];
        DsCatalog first = stageRead(staged, catalog, reader, 4096, null, mismatch);
        if (first.catalogMatch) return first;
        onRetry.run();
        DsCatalog second = stageRead(staged, catalog, reader, 512, first, mismatch);
        if (!second.catalogMatch && !mismatch[0].syndromes.isEmpty()) {
            onRecovery.run();
            DsCatalog repaired = recoverSingleBit(staged, catalog, mismatch[0]);
            if (repaired != null) return repaired;
        }
        return second;
    }

    private static DsCatalog stageRead(File staged, CatalogSource catalog, ReadAttempt reader,
            int pageSize, DsCatalog first, ImageMismatch[] mismatch) throws IOException {
        DsCatalog[] result = new DsCatalog[1];
        reader.read(pageSize, (code, image) -> {
            if (first != null && !first.code.equals(code))
                throw new IOException("The cartridge changed between reads.");
            try (InputStream entries = catalog.open();
                    OutputStream copy = new BufferedOutputStream(new FileOutputStream(staged), 64 * 1024)) {
                try {
                    result[0] = verify(entries, image, copy, true);
                } catch (ImageMismatch e) {
                    result[0] = e.image;
                    mismatch[0] = e;
                }
            }
            if (!code.equals(result[0].code) || (first != null && first.revision != result[0].revision))
                throw new IOException("The cartridge code or revision changed between reads.");
        });
        if (result[0] == null) throw new IOException("No cartridge image was read.");
        return result[0];
    }

    private static final class ImageMismatch extends IOException {
        final long size;
        final String code;
        final int revision;
        final Set<Integer> syndromes;
        final DsCatalog image;

        ImageMismatch(String code, int revision, long size, Set<Integer> syndromes, DsCatalog image) {
            super("Image length or checksum differs from the catalog for " + code);
            this.size = size;
            this.code = code;
            this.revision = revision;
            this.syndromes = syndromes;
            this.image = image;
        }
    }

    private static DsCatalog recoverSingleBit(File staged, CatalogSource catalog, ImageMismatch mismatch)
            throws IOException {
        // Reflected CRC-32. The effect of flipping the last bit is the polynomial.
        // Advancing it by one step gives the effect of flipping the preceding bit.
        final int polynomial = 0xedb88320;
        try (RandomAccessFile file = new RandomAccessFile(staged, "rw")) {
            if (file.length() != mismatch.size) return null;
            for (int syndrome : mismatch.syndromes) {
                int influence = polynomial;
                for (long bit = 8 * mismatch.size - 1; bit >= 0; bit--) {
                    if (influence == syndrome) {
                        long offset = bit >>> 3;
                        file.seek(offset);
                        int original = file.readUnsignedByte();
                        file.seek(offset);
                        file.write(original ^ (1 << (bit & 7)));
                        boolean verified = false;
                        try (InputStream entries = catalog.open();
                                InputStream image = new BufferedInputStream(new FileInputStream(staged))) {
                            DsCatalog match = verify(entries, image, null);
                            verified = mismatch.code.equals(match.code) && mismatch.revision == match.revision;
                            if (verified) return match;
                        } catch (ImageMismatch rejected) {
                            // A CRC candidate is usable only when the full SHA-1 agrees.
                        } finally {
                            if (!verified) {
                                file.seek(offset);
                                file.write(original);
                            }
                        }
                    }
                    influence = (influence >>> 1) ^ ((influence & 1) == 0 ? 0 : polynomial);
                }
            }
        }
        return null;
    }

    static DsCatalog verify(InputStream compressedCatalog,InputStream image,OutputStream copy)throws IOException{
        return verify(compressedCatalog, image, copy, false);
    }

    private static DsCatalog verify(InputStream compressedCatalog, InputStream image, OutputStream copy,
            boolean stageFullImage) throws IOException {
        DataInputStream in=new DataInputStream(image);
        byte[] header=new byte[32];
        in.readFully(header);
        String code=new String(header,12,4,StandardCharsets.US_ASCII);
        long limit=0;
        Map<String,Long> candidates=new HashMap<>();
        Map<String,Integer> expectedCrcs = new HashMap<>();
        try(BufferedReader catalog=new BufferedReader(new InputStreamReader(new GZIPInputStream(compressedCatalog),StandardCharsets.US_ASCII))){
            String row;
            while((row=catalog.readLine())!=null){
                if(!row.startsWith(code+"\t"))continue;
                String[] columns=row.split("\t");
                long size=Long.parseLong(columns[1]);
                candidates.put(columns[2],size);
                if (columns.length >= 4 && !"-".equals(columns[3]))
                    expectedCrcs.put(columns[2], Integer.parseUnsignedInt(columns[3], 16));
                limit=Math.max(size,limit);
            }
        }
        if(candidates.isEmpty() && !stageFullImage)throw new IOException("Unrecognized DS game code");
        long capacity = 0;
        if (stageFullImage) {
            int exponent = header[20] & 255;
            if (exponent > 12) throw new IOException("Unsupported DS cartridge capacity.");
            capacity = 131072L << exponent;
            limit = capacity;
        }
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-1");}catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(header);
        digest.update(header);
        if(copy!=null)copy.write(header);
        long total=header.length;
        byte[] block=new byte[65536];int count;
        while((count=in.read(block))!=-1){
            total+=count;
            if (total > limit) {
                if (stageFullImage) throw new IOException("Backup size differs from the cartridge capacity.");
                throw new ImageMismatch(code, header[30] & 255, total, Collections.emptySet(), null);
            }
            crc.update(block,0,count);
            digest.update(block,0,count);
            if(copy!=null)copy.write(block,0,count);
        }
        StringBuilder hex=new StringBuilder();
        for(byte b:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        String hash=hex.toString();
        if (stageFullImage && total != capacity)
            throw new IOException("Backup size differs from the cartridge capacity.");
        String title=new String(header,0,12,StandardCharsets.US_ASCII).replace('\0',' ').trim();
        int revision = header[30] & 255;
        if (!Long.valueOf(total).equals(candidates.get(hash))) {
            Set<Integer> syndromes = new HashSet<>();
            for (Map.Entry<String,Integer> entry : expectedCrcs.entrySet()) {
                int syndrome = entry.getValue() ^ (int) crc.getValue();
                if (syndrome != 0 && candidates.get(entry.getKey()) == total) syndromes.add(syndrome);
            }
            DsCatalog dump = new DsCatalog(code, title, total, hash, revision, false);
            throw new ImageMismatch(code, revision, total, syndromes, dump);
        }
        return new DsCatalog(code, title, total, hash, revision, true);
    }
}
