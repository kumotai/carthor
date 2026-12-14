package com.kouzex.thorsms4;

import android.os.SystemClock;
import android.util.Base64;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.IntConsumer;

final class CtrSaveBackup {
    private static final int PAGE_SIZE = 16*1024;
    private static final int SECTOR_SIZE = 4096;
    static final int RESTORE_SIZE = 512 * 1024;
    static final int PILOTWINGS_SAVE_SIZE = 128 * 1024;
    static final int ULTRA_MOON_SAVE_SIZE = 1024 * 1024;
    private static final byte[] CARD_ID = {(byte)0x90,0,0,0,0,0,0,0};
    private static final byte[] CARD_ID2 = {(byte)0xa0,0,0,0,0,0,0,0};
    private static final byte[] MARIO_KART_JP = {(byte)0xc2,(byte)0xfa,0,(byte)0x90};
    private static final byte[] PILOTWINGS = {(byte)0xc2,0x7f,0,(byte)0x90};
    private static final byte[] ULTRA_MOON = {(byte)0xae,(byte)0xf0,(byte)0xc9,(byte)0x90};
    private static final byte[] SPI_PARAMS = {7,3,-1,0,-1,-1,0,6,3,5,6,1,2,(byte)0xd8};

    static byte[] restoreCardId(int size) throws IOException {
        if (size == RESTORE_SIZE) return MARIO_KART_JP.clone();
        if (size == PILOTWINGS_SAVE_SIZE) return PILOTWINGS.clone();
        if (size == ULTRA_MOON_SAVE_SIZE) return ULTRA_MOON.clone();
        throw new IOException("Choose a raw CARTHOR backup for Pilotwings Resort, Mario Kart 7 JP or Pokémon Ultra Moon.");
    }

    interface RestoreSource {
        void verifyAndArchive(Result current) throws Exception;
    }

    static final class Result {
        final byte[] data, chipId;
        final byte[] earlyIds;
        Result(byte[] data,byte[] chipId) {
            this(data, chipId, null);
        }
        Result(byte[] data, byte[] chipId, byte[] earlyIds) {
            this.data=data;
            this.chipId=chipId;
            this.earlyIds=earlyIds;
        }
    }

    static final class SaveBinding {
        final byte[] baseSave, ids;
        SaveBinding(byte[] baseSave, byte[] ids) {
            this.baseSave = baseSave.clone();
            this.ids = ids.clone();
        }
    }

    static byte[] readEarlyIds(ReaderUsb usb) throws IOException {
        synchronized (ReaderUsb.SESSION_LOCK) {
            String state = usb.open(true);
            if (!"ready".equals(state)) throw new IOException(state);
            try {
                byte[] first = initialize(usb);
                checkEarlyProfile(first);
                checkEarlyCapacity(saveSize(probe(usb)));
                return captureIds(usb, first);
            } finally {
                usb.close();
            }
        }
    }

    private static void checkEarlyProfile(byte[] id) throws IOException {
        if (Arrays.equals(id, new byte[4]) || Arrays.equals(id, new byte[]{-1, -1, -1, -1}))
            throw new IOException("No cartridge responded. Reseat it and try again.");
        if ((id[3] & 0x10) == 0) throw new IOException("DS cartridge detected. Insert a compatible 3DS cartridge.");
        if (!Arrays.equals(id, PILOTWINGS))
            throw new IOException("Azahar write-back currently supports the 128 KiB Pilotwings cartridge profile.");
    }

    private static void checkEarlyCapacity(int size) throws IOException {
        if (size != PILOTWINGS_SAVE_SIZE)
            throw new IOException("The detected save chip does not match the 128 KiB Azahar write-back profile.");
    }

    private static byte[] captureIds(ReaderUsb usb, byte[] first) throws IOException {
        byte[] second = usb.romTransfer(CARD_ID2, 4, false);
        if (Arrays.equals(second, new byte[]{-1, -1, -1, -1})
                || !Arrays.equals(second, usb.romTransfer(CARD_ID2, 4, false))
                || !Arrays.equals(first, usb.romTransfer(CARD_ID, 4, false)))
            throw new IOException("Could not verify the cartridge IDs.");
        byte[] identity = Arrays.copyOf(first, 8);
        System.arraycopy(second, 0, identity, 4, 4);
        return identity;
    }

    private static void checkBinding(ReaderUsb usb, byte[] cardId, SaveBinding binding) throws IOException {
        if (binding != null && !Arrays.equals(binding.ids, captureIds(usb, cardId)))
            throw new IOException("The cartridge IDs changed after Azahar save preparation.");
    }

    private static byte[] readPage(ReaderUsb usb,int address)throws IOException{
        ByteBuffer packet=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        packet.put((byte)0x60).put((byte)0xa2).putInt(address).putInt(PAGE_SIZE).put(SPI_PARAMS);
        return usb.exchange(packet.array(),PAGE_SIZE);
    }

    private static int saveSize(byte[] probe)throws IOException{
        if(probe[5]==(byte)0xff && probe[6]==(byte)0xff && probe[7]==(byte)0xff)
            throw new IOException("No separate 3DS save chip responded.");
        int exponent=probe[7]&255;
        if(probe[5]!=(byte)0xc2 || probe[6]!=0x22 || probe[8]!=3 ||
                (exponent!=0x11 && exponent!=0x13 && exponent!=0x14))
            throw new IOException("Unsupported Card1 save chip.");
        return 1<<exponent;
    }

    private static byte[] readSave(ReaderUsb usb,int size,IntConsumer progress,int base)throws IOException{
        byte[] save=new byte[size];
        for(int address=0;address<save.length;address+=PAGE_SIZE){
            byte[] page=readPage(usb,address);
            System.arraycopy(page,0,save,address,page.length);
            if(((address+PAGE_SIZE)%(128*1024))==0)
                progress.accept((base+address+PAGE_SIZE)*100/(2*size));
        }
        return save;
    }

    static Result run(ReaderUsb usb,IntConsumer progress)throws IOException{
        return run(usb, progress, null, false);
    }

    private static Result run(ReaderUsb usb, IntConsumer progress, SaveBinding binding) throws IOException {
        return run(usb, progress, binding, false);
    }

    static Result readEarlySave(ReaderUsb usb, IntConsumer progress) throws IOException {
        return run(usb, progress, null, true);
    }

    private static Result run(ReaderUsb usb, IntConsumer progress, SaveBinding binding, boolean early) throws IOException {
        synchronized(ReaderUsb.SESSION_LOCK){
            String opened=usb.open(true);
            if(!"ready".equals(opened))throw new IOException(opened);
            try{
                byte[] id=initialize(usb);
                if(Arrays.equals(id,new byte[4]) || Arrays.equals(id,new byte[]{-1,-1,-1,-1}))
                    throw new IOException("No cartridge responded. Reseat it and try again.");
                if((id[3]&0x10)==0)throw new IOException("DS cartridge detected. Use Back up DS save.");
                if((id[3]&8)!=0)throw new IOException("This Card2 cartridge saves to its game chip. CARTHOR supports 3DS backups from separate save chips.");
                byte[] earlyIds = null;
                if (early) {
                    checkEarlyProfile(id);
                    earlyIds = captureIds(usb, id);
                }
                checkBinding(usb, id, binding);
                byte[] probe=probe(usb);
                int size=saveSize(probe);
                if (early) checkEarlyCapacity(size);
                byte[] first=readSave(usb,size,progress,0);
                if(!Arrays.equals(first,readSave(usb,size,progress,size)))
                    throw new IOException("The two cartridge save reads differed.");
                byte[] start=Arrays.copyOf(first,PAGE_SIZE);
                int half=size/2;
                boolean erased=true;
                for(byte value:first)if(value!=(byte)0xff){erased=false;break;}
                if((!erased && Arrays.equals(Arrays.copyOf(first,half),Arrays.copyOfRange(first,half,size))) ||
                        !Arrays.equals(start,readPage(usb,size)))
                    throw new IOException("Could not verify the save chip's reported "+size/1024+" KiB capacity.");
                if(!Arrays.equals(probe,probe(usb)))
                    throw new IOException("The save chip probe changed during backup.");
                usb.romTransfer(new byte[8],0,true);
                SystemClock.sleep(150);
                if(!Arrays.equals(id,usb.romTransfer(CARD_ID,4,false)))
                    throw new IOException("Cartridge changed during the save read.");
                checkBinding(usb, id, binding);
                if (early && !Arrays.equals(earlyIds, captureIds(usb, id)))
                    throw new IOException("The cartridge IDs changed during the Azahar save read.");
                return new Result(first, id, earlyIds);
            }finally{usb.close();}
        }
    }

    private static byte[] initialize(ReaderUsb usb) throws IOException {
        usb.clear(0x81);
        usb.clear(2);
        if (!"".equals(usb.control(0xa3, 0)) || Base64.decode(usb.control(0xa2, 8), 0).length != 8)
            throw new IOException("Could not initialize the SMS4.");
        usb.romTransfer(new byte[8], 0, true);
        SystemClock.sleep(150);
        byte[] id = usb.romTransfer(CARD_ID, 4, false);
        if (!Arrays.equals(id, usb.romTransfer(CARD_ID, 4, false)))
            throw new IOException("Cartridge chip ID changed.");
        return id;
    }

    private static byte[] probe(ReaderUsb usb) throws IOException {
        byte[] command = new byte[32];
        command[0] = 0x60;
        command[1] = (byte) 0xa0;
        return usb.exchange(command, 9);
    }

    static boolean restore(ReaderUsb usb, byte[] replacement, RestoreSource source, IntConsumer progress)
            throws Exception {
        return restore(usb, replacement, null, source, progress);
    }

    static boolean restore(ReaderUsb usb, byte[] replacement, SaveBinding binding, RestoreSource source,
            IntConsumer progress) throws Exception {
        return restore(usb, restoreCardId(replacement.length), replacement.length, replacement, binding, source, progress);
    }

    // Only for qualification until the same SMS4 write flow has passed on both physical profiles.
    static boolean restoreCandidate(ReaderUsb usb, byte[] replacement, RestoreSource source, IntConsumer progress)
            throws Exception {
        return restore(usb, candidateCardId(replacement.length), replacement.length, replacement, null, source, progress);
    }

    static byte[] candidateCardId(int size) throws IOException {
        if (size == PILOTWINGS_SAVE_SIZE) return PILOTWINGS.clone();
        if (size == ULTRA_MOON_SAVE_SIZE) return ULTRA_MOON.clone();
        throw new IOException("Choose a 128 KiB Pilotwings or 1 MiB Ultra Moon backup for qualification.");
    }

    private static boolean restore(ReaderUsb usb, byte[] cardId, int size, byte[] replacement, SaveBinding binding,
            RestoreSource source, IntConsumer progress) throws Exception {
        synchronized (ReaderUsb.SESSION_LOCK) {
            Result original = run(usb, ignored -> {}, binding);
            if (!Arrays.equals(original.chipId, cardId) || original.data.length != size)
                throw new IOException("The cartridge does not match the selected save profile.");
            if (binding != null && !Arrays.equals(binding.baseSave, original.data))
                throw new IOException("The cartridge save changed. Prepare the Azahar save again.");
            if (Arrays.equals(original.data, replacement)) return false;
            source.verifyAndArchive(original);
            if (!Arrays.equals(original.data, readForRestore(usb, cardId, size, binding)))
                throw new IOException("The cartridge save changed after backup. No write started.");

            try {
                writeImage(usb, cardId, original.data, replacement, binding, progress);
                if (!Arrays.equals(replacement, readForRestore(usb, cardId, size, binding)))
                    throw new IOException("The restored save differed from the selected backup.");
            } catch (IOException restoreFailure) {
                try {
                    byte[] live = readForRestore(usb, cardId, size, binding);
                    if (!Arrays.equals(live, original.data)) {
                        checkRecoveryImage(live, original.data, replacement);
                        writeImage(usb, cardId, live, original.data, binding, ignored -> {});
                        if (!Arrays.equals(original.data, readForRestore(usb, cardId, size, binding)))
                            throw new IOException("The recovery read did not match.");
                    }
                } catch (IOException recoveryFailure) {
                    recoveryFailure.addSuppressed(restoreFailure);
                    throw new IOException("The write stopped and recovery could not be verified. The original backup was kept.\n" +
                        recoveryFailure.getMessage(),
                        recoveryFailure);
                }
                throw new IOException("The write stopped. The original save was verified on the cartridge.", restoreFailure);
            }
            return true;
        }
    }

    private static byte[] readForRestore(ReaderUsb usb, byte[] cardId, int size, SaveBinding binding) throws IOException {
        Result save = run(usb, ignored -> {}, binding);
        if (!Arrays.equals(save.chipId, cardId) || save.data.length != size)
            throw new IOException("The cartridge changed during restore.");
        return save.data;
    }

    private static void checkRecoveryImage(byte[] live, byte[] original, byte[] replacement) throws IOException {
        for (int start = 0; start < live.length; start += SECTOR_SIZE) {
            int end = start + SECTOR_SIZE;
            byte[] sector = Arrays.copyOfRange(live, start, end);
            if (!Arrays.equals(sector, Arrays.copyOfRange(original, start, end)) &&
                    !Arrays.equals(sector, Arrays.copyOfRange(replacement, start, end)))
                throw new IOException("The cartridge contains unexpected save data. Automatic recovery stopped.");
        }
    }

    private static void writeImage(ReaderUsb usb, byte[] cardId, byte[] original, byte[] replacement,
            SaveBinding binding, IntConsumer progress) throws IOException {
        int sectors = original.length / SECTOR_SIZE;
        for (int index = 0; index < sectors; index++) {
            // Finish with the Card1 allocation and journal sectors.
            int address = ((index + 2) % sectors) * SECTOR_SIZE;
            byte[] previous = Arrays.copyOfRange(original, address, address + SECTOR_SIZE);
            byte[] next = Arrays.copyOfRange(replacement, address, address + SECTOR_SIZE);
            if (!Arrays.equals(previous, next)) writeSector(usb, cardId, original.length, address, previous, next, binding);
            progress.accept((index + 1) * 100 / sectors);
        }
    }

    static void writeSector(ReaderUsb usb, int address, byte[] expected, byte[] replacement) throws IOException {
        writeSector(usb, MARIO_KART_JP, RESTORE_SIZE, address, expected, replacement, null);
    }

    private static void writeSector(ReaderUsb usb, byte[] cardId, int size, int address, byte[] expected,
            byte[] replacement, SaveBinding binding) throws IOException {
        if (address < 0 || address > size - SECTOR_SIZE || address % SECTOR_SIZE != 0 ||
                expected.length != SECTOR_SIZE || replacement.length != SECTOR_SIZE)
            throw new IOException("Invalid Card1 write sector.");
        String opened = usb.open(true);
        if (!"ready".equals(opened)) throw new IOException(opened);
        try {
            if (!Arrays.equals(cardId, initialize(usb)))
                throw new IOException("The live cartridge or save chip no longer matches the verified profile.");
            checkBinding(usb, cardId, binding);
            if (saveSize(probe(usb)) != size)
                throw new IOException("The live cartridge or save chip no longer matches the verified profile.");
            int pageAddress = address - address % PAGE_SIZE;
            byte[] page = readPage(usb, pageAddress);
            int offset = address - pageAddress;
            if (!Arrays.equals(expected, Arrays.copyOfRange(page, offset, offset + SECTOR_SIZE)))
                throw new IOException("The target sector changed before the write.");
            byte[] parameters = {7,3,31,0,-1,-1,0,6,3,5,6,1,2,0x20};
            byte[] packet = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 0x60).put((byte) 0xa1).putInt(address).putInt(SECTOR_SIZE).put(parameters).array();
            try {
                usb.writeSavePacket(packet, replacement);
            } finally {
                SystemClock.sleep(2000);
            }
        } finally {
            usb.close();
        }
    }

    private CtrSaveBackup(){}
}
