package com.ike.waymark;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/** Reads a PMTiles v3 archive from a file or straight off a server, a few byte ranges at a time. */
final class PmTiles {
    interface Source { byte[] read(long at, int n) throws IOException; }

    private final Source src;
    final long dataAt;
    private long[] ids, at;
    private int[] run, len;

    PmTiles(Source src) throws IOException {
        this.src = src;
        ByteBuffer h = ByteBuffer.wrap(src.read(0, 127)).order(ByteOrder.LITTLE_ENDIAN);
        if (h.getInt(0) != 0x69544D50 || h.get(7) != 3) throw new IOException("Not a map file");
        long rootAt = h.getLong(8), leafAt = h.getLong(40);
        int rootLen = (int) h.getLong(16), leafLen = (int) h.getLong(48);
        dataAt = h.getLong(56);
        boolean gz = h.get(97) == 2;
        long[][] root = dir(src.read(rootAt, rootLen), gz);
        int n = 0;
        byte[] leaves = leafLen > 0 ? src.read(leafAt, leafLen) : null;
        long[][][] parts = new long[root[0].length][][];
        for (int i = 0; i < root[0].length; i++) {
            if (root[1][i] == 0 && leaves != null) { int s = (int) root[3][i]; parts[i] = dir(Arrays.copyOfRange(leaves, s, s + (int) root[2][i]), gz); }
            else parts[i] = new long[][]{{root[0][i]}, {root[1][i]}, {root[2][i]}, {root[3][i]}};
            n += parts[i][0].length;
        }
        ids = new long[n]; at = new long[n]; run = new int[n]; len = new int[n];
        int k = 0;
        for (long[][] p : parts) for (int i = 0; i < p[0].length; i++, k++) { ids[k] = p[0][i]; run[k] = (int) p[1][i]; len[k] = (int) p[2][i]; at[k] = p[3][i]; }
    }

    private static int pos;
    private static synchronized long[][] dir(byte[] b, boolean gz) throws IOException {
        if (gz) b = unzip(b);
        pos = 0;
        int n = (int) var(b);
        long[][] r = new long[4][n];
        long last = 0;
        for (int i = 0; i < n; i++) r[0][i] = last += var(b);
        for (int i = 0; i < n; i++) r[1][i] = var(b);
        for (int i = 0; i < n; i++) r[2][i] = var(b);
        for (int i = 0; i < n; i++) { long v = var(b); r[3][i] = v == 0 && i > 0 ? r[3][i - 1] + r[2][i - 1] : v - 1; }
        return r;
    }
    private static long var(byte[] b) { long v = 0; int s = 0; byte c; do { c = b[pos++]; v |= (long) (c & 127) << s; s += 7; } while (c < 0); return v; }

    static byte[] unzip(byte[] b) throws IOException {
        if (b.length < 2 || (b[0] & 255) != 31 || (b[1] & 255) != 139) return b;
        try (GZIPInputStream i = new GZIPInputStream(new ByteArrayInputStream(b), 16384)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(b.length * 3);
            byte[] c = new byte[16384];
            for (int n; (n = i.read(c)) > 0; ) o.write(c, 0, n);
            return o.toByteArray();
        }
    }

    /** Where a tile sits on the curve that orders the archive. */
    static long id(int z, int x, int y) {
        long acc = ((1L << (2 * z)) - 1) / 3, d = 0;
        for (long s = (1L << z) / 2; s > 0; s /= 2) {
            long rx = (x & s) > 0 ? 1 : 0, ry = (y & s) > 0 ? 1 : 0;
            d += s * s * ((3 * rx) ^ ry);
            if (ry == 0) { if (rx == 1) { x = (int) (s - 1 - x); y = (int) (s - 1 - y); } int t = x; x = y; y = t; }
        }
        return acc + d;
    }

    /** Index of the entry holding this tile, or -1. */
    int find(long id) {
        int i = Arrays.binarySearch(ids, id);
        if (i < 0) i = -i - 2;
        return i >= 0 && id < ids[i] + Math.max(1, run[i]) ? i : -1;
    }
    long offset(int i) { return at[i]; }
    int length(int i) { return len[i]; }

    byte[] tile(int z, int x, int y) throws IOException {
        int i = find(id(z, x, y));
        return i < 0 ? null : src.read(dataAt + at[i], len[i]);
    }

    static int tileX(double lon, int z) { int n = 1 << z; return Math.max(0, Math.min(n - 1, (int) Math.floor((lon + 180) / 360 * n))); }
    static int tileY(double lat, int z) { int n = 1 << z; double r = Math.toRadians(lat); return Math.max(0, Math.min(n - 1, (int) Math.floor((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n))); }

    /** Every tile that touches a box, as sorted {tile id, entry} pairs. */
    long[][] inside(double w, double s, double e, double n) {
        long[][] out = new long[1024][];
        int c = 0;
        for (int z = 0; z <= 14; z++) for (int x = tileX(w, z), x2 = tileX(e, z); x <= x2; x++) for (int y = tileY(n, z), y2 = tileY(s, z); y <= y2; y++) {
            long id = id(z, x, y);
            int i = find(id);
            if (i < 0) continue;
            if (c == out.length) out = Arrays.copyOf(out, c * 2);
            out[c++] = new long[]{id, i};
        }
        out = Arrays.copyOf(out, c);
        Arrays.sort(out, (p, q) -> Long.compare(p[0], q[0]));
        return out;
    }

    /** Bytes needed for a box. The same picture (like open water) is only counted once. */
    long weigh(long[][] tiles) {
        long[] o = new long[tiles.length];
        for (int i = 0; i < o.length; i++) o[i] = at[(int) tiles[i][1]];
        Integer[] k = new Integer[o.length];
        for (int i = 0; i < k.length; i++) k[i] = i;
        Arrays.sort(k, (p, q) -> Long.compare(o[p], o[q]));
        long t = 0, last = -1;
        for (int i : k) if (o[i] != last) { last = o[i]; t += len[(int) tiles[i][1]]; }
        return t;
    }
}
