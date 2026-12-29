package com.ike.waymark;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** Looks on GitHub for a newer version, downloads it and hands it to Android's own installer. */
class Updater {
    private static final String REPO = "https://raw.githubusercontent.com/SikeItsIke/SikeItsIke.github.io/main/";
    private static final long MAX = 40L * 1024 * 1024;
    private final Activity app;
    private final WebView web;
    private volatile JSONObject found;
    private volatile boolean busy;

    Updater(Activity app, WebView web) {
        this.app = app;
        this.web = web;
        Updater.live = this;
    }

    static volatile Updater live;

    /** Tells the settings screen what is going on. */
    void say(String state, String text, String notes) {
        final String js = "window.updState&&updState(" + JSONObject.quote(state) + "," + JSONObject.quote(text)
                + "," + JSONObject.quote(notes) + ")";
        app.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!app.isDestroyed()) web.evaluateJavascript(js, null);
            }
        });
    }

    private void download(JSONObject v, File f, boolean tell) throws Exception {
        String url = v.getString("url");
        if (!url.startsWith(REPO)) throw new IOException("unexpected address");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        HttpURLConnection c = open(url);
        OutputStream o = new FileOutputStream(f);
        try {
            copy(c.getInputStream(), o, sha, v.optLong("size", MAX), tell);
        } finally {
            o.close();
        }
        StringBuilder h = new StringBuilder();
        for (byte x : sha.digest()) h.append(String.format("%02x", x));
        if (!h.toString().equalsIgnoreCase(v.getString("sha256"))) {
            f.delete();
            throw new IOException("damaged download");
        }
    }

    /** quiet: when the app opens. Otherwise the button in Settings asked. */
    void check(final boolean quiet) {
        if (busy) {
            if (!quiet) say("error", "Still busy. Try again in a moment.", "");
            return;
        }
        busy = true;
        new Thread() {
            @Override
            public void run() {
                try {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    HttpURLConnection c = open(REPO + "waymark/version.json?t=" + System.currentTimeMillis());
                    copy(c.getInputStream(), b, null, 65536, false);
                    JSONObject v = new JSONObject(b.toString("UTF-8"));
                    PackageInfo me = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                    boolean newer = v.getInt("code") > me.versionCode;
                    if (newer) found = v;
                    if (newer) say(quiet ? "waiting" : "found", v.getString("name"), v.optString("notes"));
                    else if (!quiet) say("newest", me.versionName, "");
                } catch (Exception e) {
                    if (!quiet) say("error", "Could not check. Are you online?", "");
                } finally {
                    busy = false;
                }
            }
        }.start();
    }

    void install() {
        final JSONObject v = found;
        if (v == null || busy) return;
        busy = true;
        new Thread() {
            @Override
            public void run() {
                File f = new File(app.getCacheDir(), "update.apk");
                try {
                    download(v, f, true);
                    say("installing", "", "");
                    hand(f);
                } catch (Exception e) {
                    say("error", "The update did not download. Try again.", "");
                } finally {
                    f.delete();
                    busy = false;
                }
            }
        }.start();
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setUseCaches(false);
        if (c.getResponseCode() != 200) throw new IOException("answer " + c.getResponseCode());
        return c;
    }

    private void copy(InputStream in, OutputStream out, MessageDigest sha, long size, boolean tell) throws IOException {
        byte[] b = new byte[65536];
        long n = 0;
        int r, last = -1;
        try {
            while ((r = in.read(b)) > 0) {
                n += r;
                if (n > MAX || n > size) throw new IOException("too big");
                out.write(b, 0, r);
                if (sha != null) sha.update(b, 0, r);
                int pc = (int) (n * 100 / size);
                if (tell && pc != last) say("loading", String.valueOf(last = pc), "");
            }
        } finally {
            in.close();
        }
    }

    /** Android only accepts an update signed with the same key, and asks first when it has to. */
    private void hand(File f) throws IOException {
        PackageInstaller pi = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(app.getPackageName());
        // An app may update itself without the "install this update?" question once Android trusts it as an installer.
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        app.getSharedPreferences("s", 0).edit().putLong("reopen", System.currentTimeMillis()).commit();
        int id = pi.createSession(p);
        PackageInstaller.Session s = pi.openSession(id);
        try {
            OutputStream o = s.openWrite("waymark", 0, f.length());
            InputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[65536];
                int r;
                while ((r = in.read(b)) > 0) o.write(b, 0, r);
                s.fsync(o);
            } finally {
                in.close();
                o.close();
            }
            int mutable = Build.VERSION.SDK_INT >= 31 ? 1 << 25 : 0; // the installer fills in its answer
            Intent i = new Intent(app, InstallReceiver.class);
            s.commit(PendingIntent.getBroadcast(app, id, i, PendingIntent.FLAG_UPDATE_CURRENT | mutable).getIntentSender());
        } catch (IOException e) {
            s.abandon();
            throw e;
        } finally {
            s.close();
        }
    }
}
