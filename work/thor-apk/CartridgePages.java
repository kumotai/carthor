package com.kouzex.thorsms4;

import java.io.IOException;
import java.io.InputStream;

/** Reads whole cartridge pages while allowing the caller to consume any number of bytes. */
final class CartridgePages extends InputStream {
    interface Reader { byte[] fetch(int address) throws IOException; }
    static final int PAGE_SIZE = 512;
    private final Reader reader;
    private final int end;
    private final int pageSize;
    private int address;
    private byte[] page;
    private int position;
    private IOException failure;

    CartridgePages(int start, int end, Reader reader) {
        this(start,end,PAGE_SIZE,reader);
    }

    CartridgePages(int start, int end, int pageSize, Reader reader) {
        if (pageSize < PAGE_SIZE || pageSize % PAGE_SIZE != 0 ||
                start < 0 || end < start || start % pageSize != 0 || end % pageSize != 0)
            throw new IllegalArgumentException("Invalid cartridge page range");
        this.address = start;
        this.end = end;
        this.reader = reader;
        this.pageSize = pageSize;
    }

    private boolean availablePage() throws IOException {
        if (failure != null) throw failure;
        if (page != null && position < pageSize) return true;
        if (address == end) return false;
        try {
            page = reader.fetch(address);
            if (page == null || page.length != pageSize)
                throw new IOException("Incomplete cartridge page at byte " + address);
        } catch (IOException e) {
            failure = e;
            throw e;
        }
        address += pageSize;
        position = 0;
        return true;
    }

    @Override public int read() throws IOException {
        return availablePage() ? page[position++] & 255 : -1;
    }

    @Override public int read(byte[] out, int offset, int length) throws IOException {
        if (offset < 0 || length < 0 || offset > out.length - length)
            throw new IndexOutOfBoundsException();
        if (length == 0) return 0;
        if (!availablePage()) return -1;
        int count = Math.min(length, pageSize - position);
        System.arraycopy(page, position, out, offset, count);
        position += count;
        return count;
    }
}
