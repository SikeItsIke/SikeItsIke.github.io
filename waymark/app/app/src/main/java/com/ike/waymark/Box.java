package com.ike.waymark;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** The map pictures of one square, cut out of a state's file. Layout: "WMA1", count, ids, places, lengths, then the data. */
final class Box {
    private final RandomAccessFile f;
    private final long[] ids, at;
    private final int[] len;

    Box(File file) throws IOException {
        f = new RandomAccessFile(file, "r");
        if (f.readInt() != 0x574D4131) { f.close(); throw new IOException("Not a map square"); }
        int n = f.readInt();
        byte[] b = new byte[n * 20];
        f.readFully(b);
        ByteBuffer d = ByteBuffer.wrap(b);
        ids = new long[n]; at = new long[n]; len = new int[n];
        d.asLongBuffer().get(ids); d.position(n * 8);
        d.asLongBuffer().get(at); d.position(n * 16);
        d.asIntBuffer().get(len);
    }

    synchronized byte[] tile(int z, int x, int y) throws IOException {
        int i = Arrays.binarySearch(ids, PmTiles.id(z, x, y));
        if (i < 0) return null;
        byte[] b = new byte[len[i]];
        f.seek(at[i]);
        f.readFully(b);
        return b;
    }

    void close() { try { f.close(); } catch (IOException ignored) { } }

    /** What to fetch and where each piece goes. */
    static final class Plan {
        byte[] head;
        /** In file order: where it is in the state's file, and how long it is. */
        long[] from; int[] size;
        long total;
    }

    static Plan plan(PmTiles src, long[][] tiles) {
        int n = tiles.length;
        Integer[] k = new Integer[n];
        for (int i = 0; i < n; i++) k[i] = i;
        Arrays.sort(k, (p, q) -> Long.compare(src.offset((int) tiles[p][1]), src.offset((int) tiles[q][1])));
        Plan p = new Plan();
        p.from = new long[n]; p.size = new int[n];
        long[] at = new long[n];
        long pos = 8 + n * 20L, last = -1;
        int c = 0;
        for (int i : k) {
            int e = (int) tiles[i][1];
            if (src.offset(e) != last) { last = src.offset(e); p.from[c] = src.dataAt + last; p.size[c++] = src.length(e); pos += src.length(e); }
            at[i] = pos - src.length(e);
        }
        p.from = Arrays.copyOf(p.from, c); p.size = Arrays.copyOf(p.size, c); p.total = pos;
        ByteBuffer d = ByteBuffer.allocate(8 + n * 20);
        d.putInt(0x574D4131).putInt(n);
        for (long[] t : tiles) d.putLong(t[0]);
        for (long a : at) d.putLong(a);
        for (long[] t : tiles) d.putInt(src.length((int) t[1]));
        p.head = d.array();
        return p;
    }
}
