package com.ike.waymark;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Everything saved on the phone: whole states, squares of a state, and the search and directions files they share. */
final class Packs {
    private static final String BASE = "https://github.com/SikeItsIke/SikeItsIke.github.io/releases/download/waymark-maps/";
    private static final String VOICE = "https://github.com/SikeItsIke/SikeItsIke.github.io/releases/download/waymark-voice/";
    private static Packs one;
    static synchronized Packs get(Context c) { return one == null ? one = new Packs(c.getApplicationContext()) : one; }

    interface Listener { void changed(); }
    volatile Listener listener;

    private final Context app;
    private final File dir;
    private final ArrayList<JSONObject> items = new ArrayList<>();
    private JSONObject index;
    private long indexAt;
    private final Map<String, PmTiles> remote = new HashMap<>(), whole = new HashMap<>();
    private final Map<String, RandomAccessFile> wholeFile = new HashMap<>();
    private final Map<String, Box> boxes = new HashMap<>();
    private final Map<String, Router> routers = new HashMap<>();
    private final Map<String, SQLiteDatabase> dbs = new HashMap<>();
    private Thread worker;
    private volatile String stopping;
    private long told;

    private Packs(Context c) {
        app = c;
        dir = new File(c.getFilesDir(), "maps");
        dir.mkdirs();
        try { index = new JSONObject(read(new File(dir, "index.json"))); } catch (JSONException | IOException ignored) { }
        try {
            JSONArray a = new JSONArray(read(new File(dir, "items.json")));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (!"ready".equals(o.optString("status"))) o.put("status", "paused");
                items.add(o);
            }
        } catch (JSONException | IOException ignored) { }
        sweep();
    }

    // ---------- small helpers
    private static String read(File f) throws IOException {
        try (InputStream i = new FileInputStream(f)) { return new String(all(i, 1 << 26), StandardCharsets.UTF_8); }
    }
    private static byte[] all(InputStream i, long max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        for (int n; (n = i.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > max) throw new IOException("too big"); }
        return o.toByteArray();
    }
    private static void put(JSONObject o, String k, Object v) { try { o.put(k, v); } catch (JSONException ignored) { } }

    private static HttpURLConnection open(String url, long from, long to) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setUseCaches(false);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (from > 0 || to >= 0) c.setRequestProperty("Range", "bytes=" + from + "-" + (to < 0 ? "" : String.valueOf(to)));
        int r = c.getResponseCode();
        if (r != (from > 0 || to >= 0 ? 206 : 200)) { c.disconnect(); throw new IOException("answer " + r); }
        return c;
    }

    private static byte[] range(String url, long at, int n) throws IOException {
        IOException last = null;
        for (int t = 0; t < 3; t++) {
            try (InputStream i = open(url, at, at + n - 1).getInputStream()) {
                byte[] b = all(i, n);
                if (b.length == n) return b;
                last = new IOException("cut off");
            } catch (IOException e) { last = e; }
        }
        throw last;
    }

    private void save() {
        JSONArray a = new JSONArray();
        synchronized (items) { for (JSONObject o : items) a.put(o); }
        File t = new File(dir, "items.tmp");
        try (OutputStream o = new FileOutputStream(t)) { o.write(a.toString().getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { return; }
        t.renameTo(new File(dir, "items.json"));
    }

    private void tell(boolean now) {
        long t = System.currentTimeMillis();
        if (!now && t - told < 400) return;
        told = t;
        Listener l = listener;
        if (l != null) l.changed();
    }

    // ---------- what there is
    /** The list of states that can be downloaded. Asks the internet at most every ten minutes. */
    synchronized JSONObject index(boolean fresh) {
        if (index == null || fresh && System.currentTimeMillis() - indexAt > 600000) {
            try (InputStream i = open(BASE + "index.json", 0, -1).getInputStream()) {
                byte[] b = all(i, 1 << 20);
                JSONObject j = new JSONObject(new String(b, StandardCharsets.UTF_8));
                index = j;
                indexAt = System.currentTimeMillis();
                try (OutputStream o = new FileOutputStream(new File(dir, "index.json"))) { o.write(b); }
            } catch (IOException | JSONException ignored) { }
        }
        return index;
    }

    private JSONObject state(String id) {
        JSONObject x = index;
        JSONArray a = x == null ? null : x.optJSONArray("states");
        if (a != null) for (int i = 0; i < a.length(); i++) if (id.equals(a.optJSONObject(i).optString("id"))) return a.optJSONObject(i);
        return null;
    }

    private File searchFile(String s) { return new File(dir, s + ".search.db"); }
    private File roadsFile(String s) { return new File(dir, s + ".roads.bin"); }
    private File tilesFile(JSONObject o) { return new File(dir, o.optString("id") + ".tiles"); }

    /** The list the Downloads page shows. */
    String list() {
        JSONArray a = new JSONArray(), smart = new JSONArray();
        synchronized (items) {
            for (JSONObject o : items) {
                a.put(o);
                String s = o.optString("state");
                if (searchFile(s).exists() && roadsFile(s).exists() && smart.toString().indexOf('"' + s + '"') < 0) smart.put(s);
            }
        }
        long used = 0;
        File[] l = dir.listFiles();
        if (l != null) for (File f : l) used += weight(f);
        JSONObject r = new JSONObject();
        put(r, "items", a); put(r, "smart", smart); put(r, "used", used); put(r, "free", dir.getUsableSpace());
        return r.toString();
    }

    private PmTiles source(String s) throws IOException {
        synchronized (remote) {
            PmTiles p = remote.get(s);
            if (p == null) {
                JSONObject o = state(s);
                if (o == null) throw new IOException("no such state");
                String url = o.optJSONObject("tiles").optString("url");
                remote.put(s, p = new PmTiles((at, n) -> range(url, at, n)));
            }
            return p;
        }
    }

    /** Bytes a square needs, or -1 when that can't be found out right now. */
    long weigh(String s, double w, double so, double e, double n) {
        index(false);
        try { PmTiles p = source(s); long[][] t = p.inside(w, so, e, n); return p.weigh(t) + t.length * 20L; }
        catch (IOException | RuntimeException x) { return -1; }
    }

    // ---------- downloading
    void add(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String id = o.getString("kind").equals("voice") ? "voice" : o.getString("kind").equals("state") ? "all-" + o.getString("state") : "part-" + o.getString("state") + "-" + System.currentTimeMillis();
            synchronized (items) {
                for (JSONObject x : items) if (id.equals(x.optString("id"))) { resume(id); return; }
                o.put("id", id).put("status", "waiting").put("got", 0);
                items.add(o);
            }
            save();
            go();
        } catch (JSONException ignored) { }
    }

    void resume(String id) {
        synchronized (items) { for (JSONObject o : items) if ((id == null || id.equals(o.optString("id"))) && !"ready".equals(o.optString("status")) && !"loading".equals(o.optString("status"))) put(o, "status", "waiting"); }
        save();
        go();
    }

    /** Takes a download off the phone, and the search and directions files too once nothing else needs them. */
    void remove(String id) {
        JSONObject gone = null;
        synchronized (items) {
            for (JSONObject o : items) if (id.equals(o.optString("id"))) gone = o;
            if (gone == null) return;
            items.remove(gone);
        }
        stopping = id;
        save();
        drop(gone);
        sweep();
        tell(true);
    }

    private void drop(JSONObject o) {
        String id = o.optString("id"), s = o.optString("state");
        synchronized (boxes) { Box b = boxes.remove(id); if (b != null) b.close(); }
        if (id.startsWith("all-")) synchronized (whole) {
            whole.remove(s);
            RandomAccessFile f = wholeFile.remove(s);
            if (f != null) try { f.close(); } catch (IOException ignored) { }
        }
        tilesFile(o).delete();
    }

    /** Deletes files no download uses any more. */
    private void sweep() {
        java.util.HashSet<String> keep = new java.util.HashSet<>();
        keep.add("index.json"); keep.add("items.json");
        synchronized (items) {
            for (JSONObject o : items) {
                if ("voice".equals(o.optString("kind"))) { keep.add("voice"); keep.add("voice.tmp"); keep.add("voice.zip"); keep.add("voice.zip.part"); continue; }
                String s = o.optString("state");
                keep.add(o.optString("id") + ".tiles"); keep.add(o.optString("id") + ".tiles.part");
                if (o.optBoolean("smart")) for (String n : new String[]{".search.db", ".roads.bin", ".search.db.part", ".roads.bin.part", ".search.db.tmp", ".roads.bin.tmp"}) keep.add(s + n);
            }
        }
        File[] l = dir.listFiles();
        if (l != null) for (File f : l) if (!keep.contains(f.getName())) {
            String n = f.getName();
            if (n.endsWith(".search.db")) synchronized (dbs) { SQLiteDatabase d = dbs.remove(n.substring(0, 2)); if (d != null) d.close(); }
            if (n.endsWith(".roads.bin")) synchronized (routers) { routers.clear(); }
            wipe(f);
        }
    }

    private synchronized void go() {
        tell(true);
        if (worker != null) return;
        boolean any = false;
        synchronized (items) { for (JSONObject o : items) any |= "waiting".equals(o.optString("status")); }
        if (!any) return;
        worker = new Thread(this::work, "maps");
        worker.start();
        try { app.startForegroundService(new Intent(app, DownloadService.class)); } catch (RuntimeException ignored) { }
    }

    boolean busy() { return worker != null; }

    /** Name and percent of what is loading now, for the notification. */
    String[] now() {
        synchronized (items) {
            for (JSONObject o : items) if ("loading".equals(o.optString("status"))) return new String[]{o.optString("name"), String.valueOf(Math.min(100, o.optLong("got") * 100 / Math.max(1, o.optLong("size"))))};
        }
        return null;
    }

    private void work() {
        while (true) {
            JSONObject next = null;
            synchronized (this) {
                synchronized (items) { for (JSONObject o : items) if ("waiting".equals(o.optString("status"))) { next = o; break; } }
                if (next == null) { worker = null; break; }
            }
            put(next, "status", "loading");
            stopping = null;
            tell(true);
            try {
                load(next);
                put(next, "status", "ready");
                put(next, "date", System.currentTimeMillis());
                if ("state".equals(next.optString("kind"))) absorb(next.optString("state"));
            } catch (Exception e) {
                put(next, "status", "paused");
                String m = String.valueOf(e.getMessage());
                put(next, "why", m.startsWith("!") ? m.substring(1) : "The connection dropped.");
            }
            save();
            boolean still;
            synchronized (items) { still = items.contains(next); }
            if (!still) { drop(next); sweep(); }
            tell(true);
        }
        // The service sees that nothing is left and stops itself. Stopping it from here can come too early for Android.
        tell(true);
    }

    /** Squares of a state are part of the whole state, so they go once it is here. */
    private void absorb(String s) {
        ArrayList<JSONObject> old = new ArrayList<>();
        synchronized (items) {
            for (JSONObject o : items) if (s.equals(o.optString("state")) && "area".equals(o.optString("kind"))) old.add(o);
            items.removeAll(old);
        }
        for (JSONObject o : old) drop(o);
    }

    private void step(JSONObject o, long got) throws IOException {
        if (o.optString("id").equals(stopping)) throw new IOException("stopped");
        put(o, "got", got);
        tell(false);
    }

    private void load(JSONObject o) throws IOException, JSONException {
        if ("voice".equals(o.getString("kind"))) { voice(o); return; }
        index(true);
        String s = o.getString("state");
        JSONObject st = state(s);
        if (st == null) throw new IOException("!This state isn't available yet.");
        put(o, "why", "");
        boolean smart = o.optBoolean("smart");
        Box.Plan plan = null;
        long tiles;
        if ("state".equals(o.getString("kind"))) tiles = st.getJSONObject("tiles").getLong("size");
        else {
            JSONArray b = o.getJSONArray("box");
            PmTiles p = source(s);
            plan = Box.plan(p, p.inside(b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3)));
            tiles = plan.total;
        }
        JSONObject se = st.getJSONObject("search"), ro = st.getJSONObject("roads");
        boolean needS = smart && !searchFile(s).exists(), needR = smart && !roadsFile(s).exists();
        long size = tiles + (needS ? se.getLong("size") : 0) + (needR ? ro.getLong("size") : 0);
        long room = tiles + (needS ? se.getLong("size") + se.getLong("full") : 0) + (needR ? ro.getLong("size") + ro.getLong("full") : 0);
        if (dir.getUsableSpace() < room + 100_000_000L) throw new IOException("!Not enough free space. This needs about " + (room / 1_000_000 + 100) + " MB.");
        put(o, "size", size);
        long done = 0;
        if (needS) { fetch(o, done, se, searchFile(s)); done += se.getLong("size"); }
        if (needR) { fetch(o, done, ro, roadsFile(s)); done += ro.getLong("size"); }
        File out = tilesFile(o);
        if (!out.exists()) {
            if (plan == null) fetch(o, done, st.getJSONObject("tiles"), out);
            else pieces(o, done, st.getJSONObject("tiles").getString("url"), plan, out);
        }
        put(o, "got", size);
        long mine = out.length();
        put(o, "bytes", mine);
    }

    /** The natural voice: one zip, opened into its own folder. */
    private void voice(JSONObject o) throws IOException, JSONException {
        JSONObject v;
        try (InputStream i = open(VOICE + "voice.json", 0, -1).getInputStream()) { v = new JSONObject(new String(all(i, 1 << 16), StandardCharsets.UTF_8)); }
        if (dir.getUsableSpace() < v.getLong("size") + v.getLong("full") + 100_000_000L) throw new IOException("!Not enough free space for the voice.");
        put(o, "size", v.getLong("size"));
        put(o, "why", "");
        File zip = new File(dir, "voice.zip"), tmp = new File(dir, "voice.tmp"), out = new File(dir, "voice");
        if (!zip.exists()) fetch(o, 0, v, zip);
        wipe(tmp);
        String root = tmp.getCanonicalPath() + File.separator;
        try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new FileInputStream(zip))) {
            byte[] b = new byte[131072];
            for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
                File f = new File(tmp, e.getName());
                if (!f.getCanonicalPath().startsWith(root)) throw new IOException("!The voice file is damaged.");
                if (e.isDirectory()) { f.mkdirs(); continue; }
                f.getParentFile().mkdirs();
                try (OutputStream w = new FileOutputStream(f)) { for (int n; (n = z.read(b)) > 0; ) w.write(b, 0, n); }
            }
        }
        wipe(out);
        if (!tmp.renameTo(out)) throw new IOException("!Could not save the voice.");
        zip.delete();
        put(o, "got", v.getLong("size"));
        put(o, "bytes", v.getLong("full"));
    }
    private static void wipe(File f) { File[] l = f.listFiles(); if (l != null) for (File x : l) wipe(x); f.delete(); }
    private static long weight(File f) { File[] l = f.listFiles(); if (l == null) return f.length(); long t = 0; for (File x : l) t += weight(x); return t; }

    /** One whole file, carrying on where it stopped, checked, and unpacked if it is packed. */
    private void fetch(JSONObject o, long before, JSONObject f, File out) throws IOException, JSONException {
        String url = f.getString("url"), sha = f.getString("sha256");
        long size = f.getLong("size");
        File part = new File(out.getPath() + ".part");
        // A half file from an older edition of the map must not be finished with a newer one.
        if (part.exists() && !sha.equals(o.optString("sha-" + out.getName()))) part.delete();
        put(o, "sha-" + out.getName(), sha);
        save();
        byte[] b = new byte[131072];
        int fails = 0;
        while (part.length() < size) {
            long at = part.length();
            try (InputStream i = open(url, at, -1).getInputStream(); OutputStream w = new FileOutputStream(part, true)) {
                for (int n; (n = i.read(b)) > 0; ) { w.write(b, 0, n); at += n; if (at > size) throw new IOException("too long"); step(o, before + at); fails = 0; }
            } catch (IOException e) {
                if (o.optString("id").equals(stopping) || ++fails > 6) throw e;
                nap(fails);
            }
        }
        MessageDigest d;
        try { d = MessageDigest.getInstance("SHA-256"); } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
        try (InputStream i = new FileInputStream(part)) { for (int n; (n = i.read(b)) > 0; ) d.update(b, 0, n); }
        StringBuilder h = new StringBuilder();
        for (byte x : d.digest()) h.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        if (part.length() != size || !h.toString().equals(sha)) { part.delete(); throw new IOException("!The download was damaged. Try again."); }
        if (url.endsWith(".gz")) {
            File t = new File(out.getPath() + ".tmp");
            try (InputStream i = new GZIPInputStream(new FileInputStream(part), 131072); OutputStream w = new FileOutputStream(t)) { for (int n; (n = i.read(b)) > 0; ) w.write(b, 0, n); }
            if (!t.renameTo(out)) throw new IOException("!Could not save the map.");
            part.delete();
        } else if (!part.renameTo(out)) throw new IOException("!Could not save the map.");
    }

    private void nap(int fails) { try { Thread.sleep(Math.min(20000, 1000L << fails)); } catch (InterruptedException ignored) { } }

    /** The pictures of a square, in runs so that thousands of small ones take few requests. */
    private void pieces(JSONObject o, long before, String url, Box.Plan p, File out) throws IOException {
        File part = new File(out.getPath() + ".part");
        try (RandomAccessFile w = new RandomAccessFile(part, "rw")) {
            long pos = p.head.length, have = w.length();
            // Anything already here is kept, up to the last whole piece.
            byte[] old = new byte[p.head.length];
            boolean same = have >= pos;
            if (same) { w.seek(0); w.readFully(old); same = java.util.Arrays.equals(old, p.head); }
            int i = 0;
            if (same) while (i < p.from.length && pos + p.size[i] <= have) pos += p.size[i++];
            else { w.setLength(0); w.write(p.head); }
            w.setLength(pos);
            w.seek(pos);
            int fails = 0;
            byte[] b = new byte[65536];
            while (i < p.from.length) {
                int j = i;
                long end = p.from[i] + p.size[i];
                while (j + 1 < p.from.length && p.from[j + 1] - end < 60000 && end - p.from[i] < 12_000_000) { j++; end = p.from[j] + p.size[j]; }
                try (InputStream in = open(url, p.from[i], end - 1).getInputStream()) {
                    long at = p.from[i];
                    while (i <= j) {
                        while (at < p.from[i]) { int n = in.read(b, 0, (int) Math.min(b.length, p.from[i] - at)); if (n < 0) throw new IOException("cut off"); at += n; }
                        byte[] t = new byte[p.size[i]];
                        for (int q = 0; q < t.length; ) { int n = in.read(t, q, t.length - q); if (n < 0) throw new IOException("cut off"); q += n; }
                        w.write(t);
                        at += t.length; pos += t.length; i++; fails = 0;
                        step(o, before + pos);
                    }
                } catch (IOException e) {
                    if (o.optString("id").equals(stopping) || ++fails > 6) throw e;
                    nap(fails);
                }
            }
        }
        if (!part.renameTo(out)) throw new IOException("!Could not save the map.");
    }

    // ---------- reading
    /** A saved map picture, already unpacked, or null. */
    byte[] tile(int z, int x, int y) {
        ArrayList<JSONObject> l = new ArrayList<>();
        synchronized (items) { for (JSONObject o : items) if ("ready".equals(o.optString("status")) && !"voice".equals(o.optString("kind"))) l.add(o); }
        byte[] best = null;
        for (JSONObject o : l) {
            try {
                byte[] b;
                if ("state".equals(o.optString("kind"))) {
                    PmTiles p;
                    String s = o.optString("state");
                    synchronized (whole) {
                        p = whole.get(s);
                        if (p == null) {
                            RandomAccessFile f = new RandomAccessFile(tilesFile(o), "r");
                            wholeFile.put(s, f);
                            whole.put(s, p = new PmTiles((at, n) -> { byte[] c = new byte[n]; synchronized (f) { f.seek(at); f.readFully(c); } return c; }));
                        }
                    }
                    b = p.tile(z, x, y);
                } else {
                    Box p;
                    synchronized (boxes) { p = boxes.get(o.optString("id")); if (p == null) boxes.put(o.optString("id"), p = new Box(tilesFile(o))); }
                    b = p.tile(z, x, y);
                }
                // Along a border two states can both have the picture. The fuller one wins.
                if (b != null && (best == null || b.length > best.length)) best = b;
            } catch (IOException | RuntimeException ignored) { }
        }
        try { return best == null ? null : PmTiles.unzip(best); } catch (IOException e) { return null; }
    }

    String query(String s, String sql, String args) {
        JSONArray rows = new JSONArray();
        try {
            SQLiteDatabase d;
            synchronized (dbs) {
                d = dbs.get(s);
                if (d == null) {
                    if (!s.matches("[a-z]{2}") || !searchFile(s).exists()) return "[]";
                    dbs.put(s, d = SQLiteDatabase.openDatabase(searchFile(s).getPath(), null, SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS));
                }
            }
            JSONArray a = new JSONArray(args);
            String[] v = new String[a.length()];
            for (int i = 0; i < v.length; i++) v[i] = a.getString(i);
            try (Cursor c = d.rawQuery(sql, v)) {
                while (c.moveToNext()) {
                    JSONArray r = new JSONArray();
                    for (int i = 0; i < c.getColumnCount(); i++) {
                        if (c.getType(i) == Cursor.FIELD_TYPE_INTEGER) r.put(c.getLong(i)); else r.put(c.isNull(i) ? "" : c.getString(i));
                    }
                    rows.put(r);
                }
            }
        } catch (JSONException | RuntimeException ignored) { }
        return rows.toString();
    }

    /** states: "pa" or "fl,ga,sc". Files that aren't here are left out. */
    Router router(String states) throws IOException {
        synchronized (routers) {
            Router r = routers.get(states);
            if (r != null) return r;
            ArrayList<File> f = new ArrayList<>();
            for (String s : states.split(",")) if (s.matches("[a-z]{2}") && roadsFile(s).exists()) f.add(roadsFile(s));
            if (f.isEmpty()) return null;
            routers.clear();
            routers.put(states, r = new Router(f.toArray(new File[0])));
            return r;
        }
    }
}
