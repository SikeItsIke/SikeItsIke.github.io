package com.ike.waymark;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/** Finds the way across one downloaded state without internet. The file is made by waymark/data/build.py. */
final class Router {
    static final int DRIVE = 0, WALK = 1, BIKE = 2;
    private static final int CARF = 1, CARB = 2, FOOT = 4, TOLL = 8, ROUND = 16, DEST = 32, BIKEOK = 64;
    private static final double MPD = 0.11132; // metres in a millionth of a degree of latitude

    /** One state's roads. Its pieces and junctions are numbered after those of the states before it. */
    private static final class Graph {
        final MappedByteBuffer b;
        final int nodes, edges, cells, oNode, oFirst, oAdj, oEdge, oGrid, oCellStart, oCellList, oNameAt, oNames, oGeom;
        int nb, eb;
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};

        Graph(File f, int nodeBase, int edgeBase, HashMap<Integer, int[]> banned) throws IOException {
            nb = nodeBase; eb = edgeBase;
            try (RandomAccessFile r = new RandomAccessFile(f, "r")) { b = r.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, r.length()); }
            b.order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt(0) != 0x31524D57) throw new IOException("Not a road file");
            nodes = b.getInt(4); edges = b.getInt(8);
            int adj = b.getInt(12), bans = b.getInt(20), list = b.getInt(28), names = b.getInt(32), nameBytes = b.getInt(36);
            cells = b.getInt(24);
            oNode = 40; oFirst = oNode + nodes * 8; oAdj = oFirst + (nodes + 1) * 4; oEdge = oAdj + adj * 4;
            int oBan = oEdge + edges * 28;
            oGrid = oBan + bans * 8; oCellStart = oGrid + cells * 8; oCellList = oCellStart + (cells + 1) * 4;
            oNameAt = oCellList + list * 4; oNames = oNameAt + (names + 1) * 4; oGeom = oNames + nameBytes + (-nameBytes & 3);
            for (int i = 0; i < bans; ) {
                int d = b.getInt(oBan + i * 8), j = i;
                while (j < bans && b.getInt(oBan + j * 8) == d) j++;
                int[] t = new int[j - i];
                for (int k = i; k < j; k++) t[k - i] = b.getInt(oBan + k * 8 + 4) + eb * 2;
                banned.put(d + eb * 2, t);
                i = j;
            }
        }
    }

    private final Graph[] graphs;
    private Graph last;
    private final HashMap<Integer, int[]> banned = new HashMap<>();
    /** The same junction in another state's file, where a road crosses the border. */
    private final HashMap<Integer, int[]> twins = new HashMap<>();
    private Costs cost;

    // Options of the route being worked out
    private int mode;
    private boolean noTolls, noHighways, shortest;

    Router(File... files) throws IOException {
        graphs = new Graph[files.length];
        int n = 0, e = 0;
        for (int i = 0; i < files.length; i++) { graphs[i] = new Graph(files[i], n, e, banned); n += graphs[i].nodes; e += graphs[i].edges; }
        last = graphs[0];
        if (graphs.length > 1) join();
    }

    private void join() {
        for (Graph g : graphs) for (int i = 0; i < g.nodes; i++) {
            int x = g.b.getInt(g.oNode + i * 8), y = g.b.getInt(g.oNode + i * 8 + 4);
            if (x < g.box[0]) g.box[0] = x;
            if (y < g.box[1]) g.box[1] = y;
            if (x > g.box[2]) g.box[2] = x;
            if (y > g.box[3]) g.box[3] = y;
        }
        for (int p = 0; p < graphs.length; p++) for (int q = p + 1; q < graphs.length; q++) {
            Graph a = graphs[p], c = graphs[q];
            int x1 = Math.max(a.box[0], c.box[0]), y1 = Math.max(a.box[1], c.box[1]), x2 = Math.min(a.box[2], c.box[2]), y2 = Math.min(a.box[3], c.box[3]);
            if (x1 > x2 || y1 > y2) continue;
            int m = 0;
            for (int i = 0; i < a.nodes; i++) if (in(a, i, x1, y1, x2, y2)) m++;
            int size = Integer.highestOneBit(Math.max(16, m) * 2) * 2;
            int[] slot = new int[size];
            for (int i = 0; i < a.nodes; i++) if (in(a, i, x1, y1, x2, y2)) {
                int h = mix(a.b.getInt(a.oNode + i * 8), a.b.getInt(a.oNode + i * 8 + 4)) & (size - 1);
                while (slot[h] != 0) h = (h + 1) & (size - 1);
                slot[h] = i + 1;
            }
            for (int i = 0; i < c.nodes; i++) if (in(c, i, x1, y1, x2, y2)) {
                int x = c.b.getInt(c.oNode + i * 8), y = c.b.getInt(c.oNode + i * 8 + 4), h = mix(x, y) & (size - 1);
                while (slot[h] != 0) {
                    int k = slot[h] - 1;
                    if (a.b.getInt(a.oNode + k * 8) == x && a.b.getInt(a.oNode + k * 8 + 4) == y) { twin(a.nb + k, c.nb + i); twin(c.nb + i, a.nb + k); }
                    h = (h + 1) & (size - 1);
                }
            }
        }
    }
    private static boolean in(Graph g, int i, int x1, int y1, int x2, int y2) {
        int x = g.b.getInt(g.oNode + i * 8);
        if (x < x1 || x > x2) return false;
        int y = g.b.getInt(g.oNode + i * 8 + 4);
        return y >= y1 && y <= y2;
    }
    private static int mix(int x, int y) { int h = x * 0x9E3779B1 ^ y * 0x85EBCA77; return h ^ h >>> 15; }
    private void twin(int a, int c) {
        int[] o = twins.get(a);
        if (o == null) { twins.put(a, new int[]{c}); return; }
        for (int v : o) if (v == c) return;
        o = Arrays.copyOf(o, o.length + 1);
        o[o.length - 1] = c;
        twins.put(a, o);
    }

    private Graph ofNode(int n) {
        Graph g = last;
        if (n >= g.nb && n < g.nb + g.nodes) return g;
        for (Graph q : graphs) if (n >= q.nb && n < q.nb + q.nodes) return last = q;
        throw new IllegalStateException();
    }
    private Graph ofEdge(int e) {
        Graph g = last;
        if (e >= g.eb && e < g.eb + g.edges) return g;
        for (Graph q : graphs) if (e >= q.eb && e < q.eb + q.edges) return last = q;
        throw new IllegalStateException();
    }

    private int nx(int n) { Graph g = ofNode(n); return g.b.getInt(g.oNode + (n - g.nb) * 8); }
    private int ny(int n) { Graph g = ofNode(n); return g.b.getInt(g.oNode + (n - g.nb) * 8 + 4); }
    private int tail(int d) { Graph g = ofEdge(d >> 1); return g.nb + g.b.getInt(g.oEdge + ((d >> 1) - g.eb) * 28 + ((d & 1) == 0 ? 0 : 4)); }
    private int head(int d) { Graph g = ofEdge(d >> 1); return g.nb + g.b.getInt(g.oEdge + ((d >> 1) - g.eb) * 28 + ((d & 1) == 0 ? 4 : 0)); }
    private double len(int e) { Graph g = ofEdge(e); return g.b.getInt(g.oEdge + (e - g.eb) * 28 + 8) / 10.0; }
    private int kph2(int e) { Graph g = ofEdge(e); return g.b.get(g.oEdge + (e - g.eb) * 28 + 20) & 255; }
    private int cls(int e) { Graph g = ofEdge(e); return g.b.get(g.oEdge + (e - g.eb) * 28 + 21); }
    private int flags(int e) { Graph g = ofEdge(e); return g.b.getShort(g.oEdge + (e - g.eb) * 28 + 22) & 0xFFFF; }
    private int signals(int e) { Graph g = ofEdge(e); return g.b.get(g.oEdge + (e - g.eb) * 28 + 24) & 255; }

    /** Every way out of a junction, the ones in a neighbouring state's file too. */
    private int[] out = new int[64];
    private int outs(int n) {
        int c = outs(n, 0);
        int[] t = twins.isEmpty() ? null : twins.get(n);
        if (t != null) for (int v : t) c = outs(v, c);
        return c;
    }
    private int outs(int n, int c) {
        Graph g = ofNode(n);
        int i = g.b.getInt(g.oFirst + (n - g.nb) * 4), z = g.b.getInt(g.oFirst + (n - g.nb) * 4 + 4);
        if (c + z - i > out.length) out = Arrays.copyOf(out, (c + z - i) * 2);
        for (; i < z; i++) out[c++] = g.b.getInt(g.oAdj + i * 4) + g.eb * 2;
        return c;
    }
    /** The same piece of road, whichever file it came from. */
    private boolean same(int p, int q) {
        return p == q || !twins.isEmpty() && (int) (len(p >> 1) * 10) == (int) (len(q >> 1) * 10) && nx(head(p)) == nx(head(q)) && ny(head(p)) == ny(head(q));
    }

    /** What reaching each piece costs and where from. Only pieces looked at take memory. */
    private static final class Costs {
        int[] key = new int[1 << 16], from = new int[1 << 16];
        float[] cost = new float[1 << 16];
        int n;
        private int at(int d) {
            int m = key.length - 1, h = d * 0x9E3779B1;
            h = (h ^ h >>> 15) & m;
            while (key[h] != 0 && key[h] != d + 1) h = (h + 1) & m;
            return h;
        }
        float get(int d) { int h = at(d); return key[h] == 0 ? Float.MAX_VALUE : cost[h]; }
        int from(int d) { int h = at(d); return key[h] == 0 ? -1 : from[h]; }
        void put(int d, float c, int f) {
            int h = at(d);
            if (key[h] == 0) {
                if (++n > key.length * 0.6) { grow(); h = at(d); }
                key[h] = d + 1;
            }
            cost[h] = c; from[h] = f;
        }
        private void grow() {
            int[] k = key, f = from;
            float[] c = cost;
            key = new int[k.length * 2]; from = new int[k.length * 2]; cost = new float[k.length * 2];
            for (int i = 0; i < k.length; i++) if (k[i] != 0) { int h = at(k[i] - 1); key[h] = k[i]; from[h] = f[i]; cost[h] = c[i]; }
        }
    }

    private String name(int e) {
        Graph g = ofEdge(e);
        MappedByteBuffer b = g.b;
        int i = b.getInt(g.oEdge + (e - g.eb) * 28 + 12), s = b.getInt(g.oNameAt + i * 4), n = b.getInt(g.oNameAt + i * 4 + 4) - s;
        byte[] c = new byte[n];
        for (int k = 0; k < n; k++) c[k] = b.get(g.oNames + s + k);
        return new String(c, StandardCharsets.UTF_8);
    }

    private boolean link(int c) { return c == 2 || c == 4 || c == 6 || c == 8 || c == 10; }

    private boolean open(int d) {
        int f = flags(d >> 1);
        if (mode == DRIVE) return (f & ((d & 1) == 0 ? CARF : CARB)) != 0;
        if (mode == WALK) return (f & FOOT) != 0;
        if ((f & BIKEOK) == 0) return false;
        return cls(d >> 1) >= 20 || (f & (CARF | CARB)) == 0 || (f & ((d & 1) == 0 ? CARF : CARB)) != 0;
    }

    private double secs(int e) {
        if (mode == WALK) return len(e) / 1.32;
        if (mode == BIKE) return len(e) / 4.6 + signals(e) * .6;
        return len(e) / (kph2(e) / 7.2) + signals(e) * .75;
    }

    /** What the search tries to keep small: time, plus a price on roads the person would rather not use. */
    private double price(int e) {
        double s = shortest ? secs(e) * .45 + len(e) * .025 : secs(e);
        int c = cls(e), f = flags(e);
        if (mode == DRIVE) {
            if (noTolls && (f & TOLL) != 0) s *= 8;
            if (noHighways && (c == 1 || c == 2)) s *= 6;
            if (c == 14) s = s * 1.3 + 4;
            // Lanes for full cars only
            if (c == 2 && name(e).contains("HOV")) s = s * 20 + 300;
        } else if (c < 9) s *= mode == BIKE ? 1.5 : 1.25;
        return s;
    }

    private int[] shape(int d) {
        int e = d >> 1;
        Graph g = ofEdge(e);
        MappedByteBuffer b = g.b;
        int p = g.oGeom + b.getInt(g.oEdge + (e - g.eb) * 28 + 16), v = 0, s = 0, c;
        do { c = b.get(p++); v |= (c & 127) << s; s += 7; } while (c < 0);
        int[] o = new int[(v + 2) * 2];
        int a = tail(e * 2), z = head(e * 2), x = nx(a), y = ny(a);
        o[0] = x; o[1] = y;
        for (int i = 1; i <= v; i++) {
            for (int k = 0; k < 2; k++) {
                int q = 0; s = 0;
                do { c = b.get(p++); q |= (c & 127) << s; s += 7; } while (c < 0);
                q = (q >>> 1) ^ -(q & 1);
                if (k == 0) x += q; else y += q;
            }
            o[i * 2] = x; o[i * 2 + 1] = y;
        }
        o[v * 2 + 2] = nx(z); o[v * 2 + 3] = ny(z);
        if ((d & 1) == 1) for (int i = 0, j = o.length - 2; i < j; i += 2, j -= 2) {
            int tx = o[i], ty = o[i + 1]; o[i] = o[j]; o[i + 1] = o[j + 1]; o[j] = tx; o[j + 1] = ty;
        }
        return o;
    }

    static double metres(double x1, double y1, double x2, double y2) {
        return Math.hypot((x2 - x1) * Math.cos(Math.toRadians(y1 / 1e6)), y2 - y1) * MPD;
    }

    /** A place on a road: which piece, how far along it (0 to 1), and how far off the road the person is. */
    private static final class Snap { int e, x, y; double t, off; }

    private static int cellAt(Graph g, int cx, int cy) {
        MappedByteBuffer b = g.b;
        int oGrid = g.oGrid, lo = 0, hi = g.cells - 1;
        while (lo <= hi) {
            int m = (lo + hi) >>> 1, x = b.getInt(oGrid + m * 8), y = b.getInt(oGrid + m * 8 + 4);
            if (x == cx && y == cy) return m;
            if (x < cx || x == cx && y < cy) lo = m + 1; else hi = m - 1;
        }
        return -1;
    }

    private List<Snap> snap(int x, int y) {
        List<Snap> out = new ArrayList<>();
        int cx = Math.floorDiv(x, 10000), cy = Math.floorDiv(y, 10000);
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        double cos = Math.cos(Math.toRadians(y / 1e6));
        for (int r = 0; r <= 12; r++) {
            for (Graph w : graphs) for (int i = -r; i <= r; i++) for (int j = -r; j <= r; j++) {
                if (Math.max(Math.abs(i), Math.abs(j)) != r) continue;
                int c = cellAt(w, cx + i, cy + j);
                if (c < 0) continue;
                for (int k = w.b.getInt(w.oCellStart + c * 4), z = w.b.getInt(w.oCellStart + c * 4 + 4); k < z; k++) {
                    int e = w.eb + w.b.getInt(w.oCellList + k * 4);
                    if (!seen.add(e) || !open(e * 2) && !open(e * 2 + 1)) continue;
                    if (mode == DRIVE && (cls(e) == 1 || cls(e) == 2) && r > 0) continue;
                    int[] g = shape(e * 2);
                    Snap s = new Snap();
                    s.off = 1e18; s.e = e;
                    double run = 0, at = 0;
                    for (int q = 2; q < g.length; q += 2) {
                        double ax = (g[q - 2] - x) * cos, ay = g[q - 1] - y, bx = (g[q] - x) * cos, by = g[q + 1] - y, dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
                        double t = l2 == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / l2)), d = Math.hypot(ax + dx * t, ay + dy * t) * MPD, l = Math.sqrt(l2) * MPD;
                        if (d < s.off) { s.off = d; at = run + l * t; s.x = (int) Math.round(g[q - 2] + (g[q] - g[q - 2]) * t); s.y = (int) Math.round(g[q - 1] + (g[q + 1] - g[q - 1]) * t); }
                        run += l;
                    }
                    s.t = run == 0 ? 0 : at / run;
                    if (mode == DRIVE && cls(e) <= 2) s.off += 40;
                    out.add(s);
                }
            }
            if (!out.isEmpty() && r >= 1) {
                double best = 1e18;
                for (Snap s : out) best = Math.min(best, s.off);
                if (best < r * 750 || r >= 12) break;
            }
        }
        out.sort((p, q) -> Double.compare(p.off, q.off));
        return out;
    }

    // ---- a small heap of (estimate, road piece)
    private float[] hk = new float[1 << 14];
    private int[] hv = new int[1 << 14];
    private int hn;

    private void push(float k, int v) {
        if (hn == hk.length) { hk = Arrays.copyOf(hk, hn * 2); hv = Arrays.copyOf(hv, hn * 2); }
        int i = hn++;
        while (i > 0) { int p = (i - 1) >> 1; if (hk[p] <= k) break; hk[i] = hk[p]; hv[i] = hv[p]; i = p; }
        hk[i] = k; hv[i] = v;
    }

    private int pop() {
        int r = hv[0]; float k = hk[--hn]; int v = hv[hn], i = 0;
        while (true) {
            int c = i * 2 + 1;
            if (c >= hn) break;
            if (c + 1 < hn && hk[c + 1] < hk[c]) c++;
            if (hk[c] >= k) break;
            hk[i] = hk[c]; hv[i] = hv[c]; i = c;
        }
        hk[i] = k; hv[i] = v;
        return r;
    }

    private static double bearing(int x1, int y1, int x2, int y2) {
        return Math.toDegrees(Math.atan2((x2 - x1) * Math.cos(Math.toRadians(y1 / 1e6)), y2 - y1));
    }
    private static double angle(double a, double c) { double d = (c - a) % 360; return d > 180 ? d - 360 : d < -180 ? d + 360 : d; }

    /** Direction near the start (or end) of a piece, looking about 25 metres along it. */
    private static double facing(int[] g, boolean end) {
        int n = g.length / 2, i = end ? n - 1 : 0, s = end ? -1 : 1, j = i + s;
        double run = 0;
        while (j + s >= 0 && j + s < n) { run += metres(g[(j - s) * 2], g[(j - s) * 2 + 1], g[j * 2], g[j * 2 + 1]); if (run > 22) break; j += s; }
        return end ? bearing(g[j * 2], g[j * 2 + 1], g[i * 2], g[i * 2 + 1]) : bearing(g[i * 2], g[i * 2 + 1], g[j * 2], g[j * 2 + 1]);
    }

    /** Quick turn price from the junction points only. */
    private double turn(int d, int q) {
        int n = head(d), a = tail(d), z = head(q);
        double t = angle(bearing(nx(a), ny(a), nx(n), ny(n)), bearing(nx(n), ny(n), nx(z), ny(z))), m = Math.abs(t);
        if (mode != DRIVE) return m > 60 ? 1.5 : 0;
        int c = cls(q >> 1);
        if (c == 1 || c == 2 || cls(d >> 1) == 1) return 0;
        return m < 35 ? 0 : t < 0 ? m > 140 ? 14 : 8 : m > 140 ? 9 : 4;
    }

    private boolean isBanned(int d, int q) {
        int[] t = mode == DRIVE ? banned.get(d) : null;
        if (t != null) for (int x : t) if (x == q) return true;
        return false;
    }

    private int endPiece;
    private double endCost;

    private boolean search(List<Snap> S, List<Snap> T, double face, boolean prune) {
        cost = new Costs();
        hn = 0;
        Snap g = T.get(0), s0 = S.get(0);
        double top = mode == DRIVE ? 31 : mode == BIKE ? 4.6 : 1.32;
        if (shortest) top = 1 / (.45 / top + .025);
        double cosG = Math.cos(Math.toRadians(g.y / 1e6)), cosS = Math.cos(Math.toRadians(s0.y / 1e6));
        HashMap<Integer, Snap> goal = new HashMap<>();
        for (Snap t : T) goal.put(t.e, t);
        endPiece = -1; endCost = 1e18;
        for (Snap s : S) for (int k = 0; k < 2; k++) {
            int d = s.e * 2 + k;
            if (!open(d)) continue;
            double part = k == 0 ? 1 - s.t : s.t, c = price(s.e) * part + (s.off - s0.off) * 1.5;
            if (face >= 0 && mode == DRIVE) { int[] h = shape(d); if (Math.abs(angle(face, facing(h, false))) > 100) c += 45; }
            Snap t = goal.get(s.e);
            if (t != null && (k == 0 ? t.t >= s.t : t.t <= s.t)) { double e = c - price(s.e) * part + price(s.e) * Math.abs(t.t - s.t); if (e < endCost) { endCost = e; endPiece = d; cost.put(d, Float.MAX_VALUE, -2); } }
            if (c < cost.get(d)) { cost.put(d, (float) c, -1); push((float) c, d); }
        }
        int same = endPiece;
        while (hn > 0) {
            float k = hk[0];
            int d = pop();
            if (k >= endCost) break;
            int n = head(d);
            double h = Math.hypot((nx(n) - g.x) * cosG, ny(n) - g.y) * MPD / top;
            float here = cost.get(d);
            if (k > here + h * 1.001 + 1) continue;
            int z = outs(n);
            boolean dead = z == 1;
            for (int i = 0; i < z; i++) {
                int q = out[i];
                if ((q ^ d) == 1 && !dead || !open(q) || isBanned(d, q)) continue;
                int e = q >> 1, m = head(q);
                if (prune) {
                    int c = cls(e);
                    if (c >= 9 && c != 10) {
                        double far = Math.min(Math.hypot((nx(m) - g.x) * cosG, ny(m) - g.y), Math.hypot((nx(m) - s0.x) * cosS, ny(m) - s0.y)) * MPD;
                        if (far > (c == 9 ? 45000 : 14000)) continue;
                    } else if (c == 7) {
                        double far = Math.min(Math.hypot((nx(m) - g.x) * cosG, ny(m) - g.y), Math.hypot((nx(m) - s0.x) * cosS, ny(m) - s0.y)) * MPD;
                        if (far > 120000) continue;
                    }
                }
                double base = here + turn(d, q) + ((flags(e) & DEST) != 0 && (flags(d >> 1) & DEST) == 0 ? 60 : 0), c = base + price(e);
                Snap t = goal.get(e);
                if (t != null) { double w = base + price(e) * ((q & 1) == 0 ? t.t : 1 - t.t) + (t.off - g.off) * 1.5; if (w < endCost) { endCost = w; endPiece = q; cost.put(q, Math.min(cost.get(q), (float) c), d); continue; } }
                if (c < cost.get(q)) {
                    cost.put(q, (float) c, d);
                    push((float) (c + Math.hypot((nx(m) - g.x) * cosG, ny(m) - g.y) * MPD / top), q);
                }
            }
        }
        return endPiece >= 0 && (endPiece != same || same >= 0);
    }

    /** The whole answer as JSON, or null when there is no way through. face: compass direction of travel, or -1. */
    synchronized String route(double lat1, double lon1, double lat2, double lon2, int mode, boolean noTolls, boolean noHighways, boolean shortest, double face) {
        this.mode = mode; this.noTolls = noTolls; this.noHighways = noHighways; this.shortest = shortest;
        int x1 = (int) Math.round(lon1 * 1e6), y1 = (int) Math.round(lat1 * 1e6), x2 = (int) Math.round(lon2 * 1e6), y2 = (int) Math.round(lat2 * 1e6);
        List<Snap> S = snap(x1, y1), T = snap(x2, y2);
        if (S.isEmpty() || T.isEmpty() || S.get(0).off > 8000 || T.get(0).off > 8000) return null;
        boolean ok = search(S.subList(0, 1), T.subList(0, 1), face, true);
        // The closest road can be cut off from the rest, like a gated lane. Then try the next ones.
        if (!ok) ok = search(S.subList(0, Math.min(8, S.size())), T.subList(0, Math.min(8, T.size())), face, true);
        if (!ok) ok = search(S.subList(0, Math.min(30, S.size())), T.subList(0, Math.min(30, T.size())), face, false);
        if (!ok) return null;
        ArrayList<Integer> path = new ArrayList<>();
        for (int d = endPiece, n = 0; d >= 0 && n < 400000; n++) { path.add(d); int p = cost.from(d); if (p < 0) break; d = p; }
        java.util.Collections.reverse(path);
        Snap s = null, t = null;
        for (Snap q : S) if (q.e == path.get(0) >> 1) { s = q; break; }
        for (Snap q : T) if (q.e == path.get(path.size() - 1) >> 1) { t = q; break; }
        cost = null;
        return s == null || t == null ? null : tell(path, s, t, x2, y2);
    }

    // ---- turning a path into a line and spoken steps
    private static final class Step { String text, kind, road; int at; double m, s; }

    private static String show(String n) {
        if (n.startsWith(">")) return "";
        int t = n.indexOf('\t');
        if (t < 0) return n;
        String a = n.substring(0, t), r = n.substring(t + 1);
        return a.isEmpty() ? r : a.equals(r) ? a : a + " (" + r + ")";
    }
    private static String big(String n, int c) { int t = n.indexOf('\t'); return (c == 1 || c == 3) && t >= 0 ? n.substring(t + 1) : show(n); }
    private static boolean sameRoad(String a, String c) {
        if (a.startsWith(">") || c.startsWith(">")) return a.equals(c);
        if (a.isEmpty() && c.isEmpty()) return true;
        int i = a.indexOf('\t'), j = c.indexOf('\t');
        String an = i < 0 ? a : a.substring(0, i), cn = j < 0 ? c : c.substring(0, j), ar = i < 0 ? "" : a.substring(i + 1), cr = j < 0 ? "" : c.substring(j + 1);
        return !an.isEmpty() && an.equals(cn) || !ar.isEmpty() && ar.equals(cr);
    }
    private static final String[] WINDS = {"north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest"};
    private static final String[] NTH = {"", "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth"};

    private int choices(int d, int[] pick) {
        int n = head(d), c = 0;
        next: for (int i = 0, z = outs(n); i < z; i++) {
            int q = out[i];
            if (z > 1 && !twins.isEmpty()) { if (same(d ^ 1, q)) continue; for (int k = 0; k < i; k++) if (same(out[k], q)) continue next; }
            if ((q ^ d) == 1 || !open(q) || mode == DRIVE && cls(q >> 1) == 14 && name(q >> 1).isEmpty()) continue;
            if (c < pick.length) pick[c] = q;
            c++;
        }
        return c;
    }

    private static String where(String link) {
        int i = link.indexOf('|');
        String ex = i < 0 ? "" : link.substring(1, i), to = i < 0 ? "" : link.substring(i + 1);
        return (ex.isEmpty() ? "" : " " + ex) + (to.isEmpty() ? "" : " toward " + to);
    }

    private String tell(List<Integer> P, Snap s, Snap t, int gx, int gy) {
        ArrayList<int[]> pts = new ArrayList<>();
        ArrayList<Step> steps = new ArrayList<>();
        double total = 0, time = 0;
        boolean toll = false;
        int n = P.size(), skipTo = -1;
        int[][] G = new int[n][];
        double[] D = new double[n], M = new double[n];
        for (int i = 0; i < n; i++) {
            int d = P.get(i), e = d >> 1;
            double a = 0, z = 1;
            if (i == 0) a = (d & 1) == 0 ? s.t : 1 - s.t;
            if (i == n - 1) z = (d & 1) == 0 ? t.t : 1 - t.t;
            if (z < a) z = a;
            int[] g = shape(d);
            if (a > 0 || z < 1) g = part(g, a, z);
            G[i] = g; M[i] = len(e) * (z - a); D[i] = secs(e) * (z - a);
            if (i > 0) D[i] += turn(P.get(i - 1), d);
            toll |= (flags(e) & TOLL) != 0;
        }
        Step cur = new Step();
        String nm0 = big(name(P.get(0) >> 1), cls(P.get(0) >> 1));
        cur.kind = "start"; cur.road = nm0;
        cur.text = "Head " + WINDS[(int) (Math.round(facing(G[0], false) / 45) + 8) % 8] + (nm0.isEmpty() ? "" : " on " + nm0);
        steps.add(cur);
        int[] pick = new int[12];
        for (int i = 0; i < n; i++) {
            if (i > 0 && i > skipTo) {
                Step x = step(P, G, i, pick);
                if (x != null) {
                    x.at = pts.size() - 1;
                    steps.add(x); cur = x;
                    if (x.kind.startsWith("round")) { int j = i; while (j < n && (flags(P.get(j) >> 1) & ROUND) != 0) j++; skipTo = j; }
                }
            }
            int[] g = G[i];
            for (int k = i == 0 ? 0 : 2; k < g.length; k += 2) pts.add(new int[]{g[k], g[k + 1]});
            total += M[i]; time += D[i]; cur.m += M[i]; cur.s += D[i];
        }
        // Very short "continue" steps only add noise
        for (int i = steps.size() - 1; i > 0; i--) {
            Step x = steps.get(i);
            if (x.kind.equals("on") && (x.m < 120 || steps.get(i - 1).m < 60 && steps.get(i - 1).kind.equals("on"))) { Step p = steps.get(i - 1); p.m += x.m; p.s += x.s; steps.remove(i); }
        }
        Step end = new Step();
        int[] L = G[n - 1];
        double side = L.length < 4 || t.off < 8 ? 0 : angle(facing(L, true), bearing(t.x, t.y, gx, gy));
        end.kind = "end"; end.road = ""; end.at = pts.size() - 1;
        end.text = "You've arrived" + (Math.abs(side) > 30 && Math.abs(side) < 150 ? ". It's on your " + (side < 0 ? "left" : "right") : "");
        steps.add(end);
        StringBuilder o = new StringBuilder(pts.size() * 20);
        o.append(String.format(Locale.US, "{\"m\":%.0f,\"s\":%.0f,\"toll\":%b,\"line\":[", total, time, toll));
        for (int i = 0; i < pts.size(); i++) { if (i > 0) o.append(','); o.append(pts.get(i)[0]).append(',').append(pts.get(i)[1]); }
        o.append("],\"steps\":[");
        for (int i = 0; i < steps.size(); i++) {
            Step x = steps.get(i);
            if (i > 0) o.append(',');
            o.append("{\"t\":").append(quote(x.text)).append(",\"k\":\"").append(x.kind).append("\",\"r\":").append(quote(x.road)).append(String.format(Locale.US, ",\"i\":%d,\"m\":%.0f,\"s\":%.0f}", Math.max(0, x.at), x.m, x.s));
        }
        return o.append("]}").toString();
    }

    private Step step(List<Integer> P, int[][] G, int i, int[] pick) {
        int d = P.get(i - 1), q = P.get(i), pc = cls(d >> 1), qc = cls(q >> 1);
        String a = name(d >> 1), c = name(q >> 1), road = big(c, qc);
        double t = angle(facing(G[i - 1], true), facing(G[i], false)), m = Math.abs(t);
        int ways = choices(d, pick);
        Step x = new Step();
        x.road = road;
        String lr = t < 0 ? "left" : "right";
        if ((flags(q >> 1) & ROUND) != 0) {
            if ((flags(d >> 1) & ROUND) != 0) return null;
            int j = i, k = 0;
            while (j < P.size() && (flags(P.get(j) >> 1) & ROUND) != 0) {
                int h = head(P.get(j));
                for (int u = 0, z = outs(h); u < z; u++) { int w = out[u]; if (open(w) && (flags(w >> 1) & ROUND) == 0) { k++; break; } }
                j++;
            }
            String on = j < P.size() ? big(name(P.get(j) >> 1), cls(P.get(j) >> 1)) : "";
            x.road = on; x.kind = "round";
            x.text = "At the roundabout, take the " + (k < 1 || k > 8 ? "" : NTH[k] + " ") + "exit" + (on.isEmpty() ? "" : " onto " + on);
            return x;
        }
        boolean pl = link(pc), ql = link(qc);
        // Which side of the other choice this one is on
        String keep = lr;
        for (int k = 0; k < Math.min(ways, pick.length); k++) if (!same(pick[k], q)) { double o = angle(facing(G[i], false), facing(shape(pick[k]), false)); if (Math.abs(o) < 90) keep = o > 0 ? "left" : "right"; }
        if (ql && !pl) {
            String to = c.startsWith(">") ? where(c) : c.isEmpty() ? "" : " onto " + show(c);
            if (pc == 1 || pc == 3 && m < 50) { x.kind = "exit-" + keep; x.text = "Take " + (c.startsWith(">") && !c.startsWith(">|") ? "exit" : "the exit") + to; }
            else if (m < 35) { x.kind = "exit-" + keep; x.text = "Take the ramp on the " + keep + to; }
            else { x.kind = lr; x.text = "Turn " + lr + " onto the ramp" + to; }
            return x;
        }
        if (pl && ql) {
            if (ways < 2 || a.equals(c) && m < 40) return null;
            if (m >= 60) { x.kind = lr; x.text = "Turn " + lr + (c.startsWith(">") ? where(c) : ""); return x; }
            x.kind = "keep-" + keep; x.text = "Keep " + keep + (c.startsWith(">") ? where(c).replaceFirst("^ (\\d+\\w*)", " for exit $1") : c.isEmpty() ? "" : " onto " + show(c));
            return x;
        }
        if (pl && (qc == 1 || qc == 3) && m < 60) { x.kind = "merge"; x.text = "Merge onto " + (road.isEmpty() ? "the highway" : road); return x; }
        if (!pl && sameRoad(a, c)) {
            if (m < 50 || ways < 2) return null;
            if (road.isEmpty() && m < 60) return null;
            x.kind = lr; x.text = "Turn " + lr + (road.isEmpty() ? "" : " to stay on " + road);
            return x;
        }
        String on = road.isEmpty() ? "" : " onto " + road;
        if (m < 25) {
            if (ways > 1 && (pc <= 3 && qc <= 3)) { x.kind = "keep-" + keep; x.text = "Keep " + keep + on; return x; }
            if (road.isEmpty()) return null;
            x.kind = "on"; x.text = "Continue" + on;
            return x;
        }
        if (ways < 2) { if (road.isEmpty()) return null; x.kind = "on"; x.text = "Continue" + on; return x; }
        x.kind = m < 45 ? "slight-" + lr : m > 140 ? "sharp-" + lr : lr;
        x.text = (m < 45 ? "Turn slightly " + lr : m > 140 ? "Make a sharp " + lr : "Turn " + lr) + on;
        return x;
    }

    private static int[] part(int[] g, double a, double z) {
        double L = 0;
        for (int q = 2; q < g.length; q += 2) L += metres(g[q - 2], g[q - 1], g[q], g[q + 1]);
        double lo = L * a, hi = L * z, run = 0;
        ArrayList<Integer> o = new ArrayList<>();
        for (int q = 2; q < g.length; q += 2) {
            double l = metres(g[q - 2], g[q - 1], g[q], g[q + 1]);
            if (o.isEmpty() && run + l >= lo) { double f = l == 0 ? 0 : (lo - run) / l; o.add((int) (g[q - 2] + (g[q] - g[q - 2]) * f)); o.add((int) (g[q - 1] + (g[q + 1] - g[q - 1]) * f)); }
            if (!o.isEmpty()) {
                if (run + l >= hi) { double f = l == 0 ? 0 : (hi - run) / l; o.add((int) (g[q - 2] + (g[q] - g[q - 2]) * f)); o.add((int) (g[q - 1] + (g[q + 1] - g[q - 1]) * f)); break; }
                o.add(g[q]); o.add(g[q + 1]);
            }
            run += l;
        }
        if (o.size() < 2) { o.clear(); o.add(g[0]); o.add(g[1]); }
        if (o.size() < 4) { o.add(o.get(0)); o.add(o.get(1)); }
        int[] r = new int[o.size()];
        for (int i = 0; i < r.length; i++) r[i] = o.get(i);
        return r;
    }

    static String quote(String s) {
        StringBuilder o = new StringBuilder("\"");
        for (char c : s.toCharArray()) { if (c == '"' || c == '\\') o.append('\\').append(c); else if (c < 32 || c == '\u2028' || c == '\u2029' || c == '<') o.append(String.format("\\u%04x", (int) c)); else o.append(c); }
        return o.append('"').toString();
    }
}
