package com.ike.waymark;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final int ASK_LOCATION = 1, ASK_NOTIFY = 2;
    private WebView web;
    private SharedPreferences prefs;
    private boolean ready, visible, asking;
    private Compass compass;
    private Updater updater;
    private Packs packs;
    private Speaker voice;
    private long checked;
    private Uri link;
    private final ExecutorService routes = Executors.newSingleThreadExecutor();

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("s", 0);
        packs = Packs.get(this);
        packs.listener = () -> { if (ready) runOnUiThread(() -> { if (!isDestroyed()) js("window.packs(" + packs.list() + ")"); }); };
        web = new WebView(this);
        web.setBackgroundColor(0xFFF5F3EC);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "App");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return HOST.equals(r.getUrl().getHost()) ? serve(r.getUrl()) : null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (HOST.equals(r.getUrl().getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); } catch (ActivityNotFoundException ignored) { }
                return true;
            }
        });
        compass = new Compass(this, h -> { if (ready) js("window.compass(" + Math.round(h * 10) / 10f + ")"); });
        updater = new Updater(this, web);
        voice = new Speaker(this);
        setContentView(web);
        web.loadUrl("https://" + HOST + "/index.html");
        if (!Loc.allowed(this)) askLocation();
        if (b == null) keepLink(getIntent());
    }

    private static WebResourceResponse none(int code) {
        return new WebResourceResponse("application/octet-stream", null, code, code == 204 ? "No content" : "Not found", Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0]));
    }

    /** The page, its lettering, and map pictures saved on the phone. */
    private WebResourceResponse serve(Uri u) {
        List<String> p = u.getPathSegments();
        try {
            if (p.size() == 1 && p.get(0).equals("index.html")) return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
            if (p.size() == 3 && p.get(0).equals("fonts") && !p.get(1).contains("..") && !p.get(2).contains("..")) {
                try { return new WebResourceResponse("application/x-protobuf", null, getAssets().open("fonts/" + p.get(1) + "/" + p.get(2))); }
                catch (IOException e) { return new WebResourceResponse("application/x-protobuf", null, new ByteArrayInputStream(new byte[0])); }
            }
            if (p.size() == 4 && p.get(0).equals("tiles")) {
                byte[] t = packs.tile(Integer.parseInt(p.get(1)), Integer.parseInt(p.get(2)), Integer.parseInt(p.get(3)));
                if (t == null) return none(404);
                return new WebResourceResponse("application/x-protobuf", null, 200, "OK", Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(t));
            }
        } catch (IOException | NumberFormatException ignored) { }
        return none(404);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        keepLink(i);
        openLink();
    }

    private void keepLink(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u != null && "geo".equals(u.getScheme())) link = u;
    }

    /** geo:lat,lng?q=address from another app: shown on the map, nothing else happens by itself. */
    private void openLink() {
        if (!ready || link == null) return;
        String s = link.getSchemeSpecificPart();
        link = null;
        if (s != null && s.length() < 400) js("window.geoLink(" + JSONObject.quote(Uri.decode(s)) + ")");
    }

    private void askLocation() {
        asking = true;
        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, ASK_LOCATION);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] g) {
        if (code == ASK_LOCATION) { asking = false; prefs.edit().putBoolean("asked", true).apply(); begin(); }
    }

    private void begin() {
        if (!visible) return;
        if (Loc.allowed(this)) Loc.start(this, ready ? this::live : null);
        if (ready && !asking) js("window.fromApp('" + (!Loc.allowed(this) ? "denied" : !Loc.switchedOn(this) ? "off" : "ok") + "')");
    }

    private void js(String code) { web.evaluateJavascript(code, null); }
    private void live(String fix) { js("window.liveFix(" + fix + ")"); }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        web.onResume();
        compass.start();
        begin();
        getSystemService(NotificationManager.class).cancel(UpdatedReceiver.NOTE);
        if (ready) woken();
    }

    /** Each time the app is opened: carry on with stopped downloads, and look for an update now and then. */
    private void woken() {
        // The natural voice is a big file, so it comes by itself only over Wi-Fi, and never again once deleted.
        android.net.ConnectivityManager net = getSystemService(android.net.ConnectivityManager.class);
        if (Speaker.possible() && !prefs.getBoolean("voiceAsked", false) && net.getActiveNetwork() != null && !net.isActiveNetworkMetered()) {
            prefs.edit().putBoolean("voiceAsked", true).apply();
            packs.add("{\"kind\":\"voice\",\"state\":\"\",\"name\":\"the natural voice\"}");
        }
        packs.resume(null);
        long now = android.os.SystemClock.elapsedRealtime();
        if (checked != 0 && now - checked < 600000) return;
        checked = now;
        updater.check(true);
    }

    @Override protected void onPause() {
        visible = false;
        compass.stop();
        Loc.stop();
        web.onPause();
        super.onPause();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        web.evaluateJavascript("!!(window.goBack&&goBack())", r -> { if (!"true".equals(r)) moveTaskToBack(true); });
    }

    @Override protected void onDestroy() {
        packs.listener = null;
        voice.close();
        routes.shutdownNow();
        web.destroy();
        super.onDestroy();
    }

    private void reply(String fn, int id, String json) {
        runOnUiThread(() -> { if (!isDestroyed()) js("window." + fn + "(" + id + "," + json + ")"); });
    }

    private class Bridge {
        @JavascriptInterface public void ready() {
            runOnUiThread(() -> {
                ready = true;
                begin();
                Location l = Loc.last;
                if (l != null) live(String.format(Locale.US, "[%.6f,%.6f,%.1f,%d,-1,0]", l.getLongitude(), l.getLatitude(), l.getAccuracy(), l.getTime()));
                openLink();
                woken();
            });
        }

        /** A few saved places that came with this copy of the app, if any. */
        @JavascriptInterface public String mine() {
            try (InputStream i = getAssets().open("me.json")) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
                return o.toString("UTF-8");
            } catch (IOException e) { return "[]"; }
        }

        @JavascriptInterface public String packs() { return packs.list(); }
        @JavascriptInterface public void index(int id) { new Thread(() -> { JSONObject x = packs.index(true); reply("packAnswer", id, x == null ? "null" : x.toString()); }).start(); }
        @JavascriptInterface public void weigh(int id, String state, double w, double s, double e, double n) { new Thread(() -> reply("packAnswer", id, String.valueOf(packs.weigh(state, w, s, e, n)))).start(); }
        @JavascriptInterface public void getPack(String json) {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ASK_NOTIFY);
                packs.add(json);
            });
        }
        @JavascriptInterface public void resumePack(String id) { runOnUiThread(() -> packs.resume(id)); }
        @JavascriptInterface public void removePack(String id) { new Thread(() -> packs.remove(id)).start(); }

        @JavascriptInterface public String sql(String state, String q, String args) { return packs.query(state, q, args); }

        @JavascriptInterface public void route(int id, String states, double y1, double x1, double y2, double x2, int mode, boolean noTolls, boolean noHighways, boolean shortest, double face) {
            routes.execute(() -> {
                String r = null;
                try { Router t = packs.router(states); if (t != null) r = t.route(y1, x1, y2, x2, mode, noTolls, noHighways, shortest, face); }
                catch (IOException | RuntimeException | OutOfMemoryError ignored) { }
                reply("packAnswer", id, r == null ? "null" : r);
            });
        }

        @JavascriptInterface public void say(String text, boolean patient) { voice.say(text, patient); }
        @JavascriptInterface public void prepare(String json) {
            List<String> l = new ArrayList<>();
            try { JSONArray a = new JSONArray(json); for (int i = 0; i < a.length(); i++) l.add(a.getString(i)); } catch (JSONException ignored) { }
            voice.prepare(l);
        }
        @JavascriptInterface public void voice(int v) { voice.choose(v); }
        @JavascriptInterface public boolean naturalPossible() { return Speaker.possible(); }
        @JavascriptInterface public void hush() { voice.hush(); }
        @JavascriptInterface public void keepAwake(boolean on) { runOnUiThread(() -> web.setKeepScreenOn(on)); }

        /** Addresses for some typed text, close by first. The phone's own lookup knows house numbers. */
        @SuppressWarnings("deprecation")
        @JavascriptInterface public void geocode(int id, String text, boolean near) {
            new Thread(() -> {
                List<Address> found = new ArrayList<>();
                try {
                    if (Geocoder.isPresent()) {
                        Geocoder g = new Geocoder(MainActivity.this, Locale.US);
                        Location l = Loc.last;
                        if (l != null && near) {
                            double y = l.getLatitude(), x = l.getLongitude();
                            List<Address> a = g.getFromLocationName(text, 5, Math.max(-90, y - .5), Math.max(-180, x - .5), Math.min(90, y + .5), Math.min(180, x + .5));
                            if (a != null) found.addAll(a);
                        }
                        if (found.isEmpty()) { List<Address> a = g.getFromLocationName(text, 8); if (a != null) found.addAll(a); }
                    }
                } catch (IOException | RuntimeException e) { android.util.Log.w("waymark", "address lookup: " + e); }
                android.util.Log.i("waymark", "address lookup found " + found.size());
                answer(id, found);
            }).start();
        }

        @SuppressWarnings("deprecation")
        @JavascriptInterface public void reverse(int id, double lat, double lng) {
            new Thread(() -> {
                List<Address> found = null;
                try { if (Geocoder.isPresent()) found = new Geocoder(MainActivity.this, Locale.US).getFromLocation(lat, lng, 1); }
                catch (IOException | RuntimeException ignored) { }
                answer(id, found);
            }).start();
        }

        private void answer(int id, List<Address> found) {
            JSONArray out = new JSONArray();
            if (found != null) for (Address a : found) {
                if (!a.hasLatitude() || !a.hasLongitude()) continue;
                // The app covers the United States only.
                String land = a.getCountryCode();
                if (land != null && !land.equals("US") && !land.equals("PR") && !land.equals("VI")) continue;
                String line = a.getMaxAddressLineIndex() >= 0 ? a.getAddressLine(0) : a.getFeatureName();
                if (line == null) continue;
                int c = line.indexOf(',');
                try {
                    out.put(new JSONObject().put("n", c < 0 ? line : line.substring(0, c).trim()).put("a", c < 0 ? "" : line.substring(c + 1).trim())
                            .put("p", new JSONArray().put(a.getLongitude()).put(a.getLatitude())).put("x", a.getSubThoroughfare() != null));
                } catch (JSONException ignored) { }
            }
            reply("packAnswer", id, out.toString());
        }

        @JavascriptInterface public void share(String text) {
            runOnUiThread(() -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share")));
        }

        @JavascriptInterface public void checkUpdate() { updater.check(false); }
        @JavascriptInterface public void install() { updater.install(); }
        @JavascriptInterface public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (android.content.pm.PackageManager.NameNotFoundException e) { return ""; }
        }

        @JavascriptInterface public void fixLocation() {
            runOnUiThread(() -> {
                if (Loc.allowed(MainActivity.this)) { startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); return; }
                if (!prefs.getBoolean("asked", false) || shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) askLocation();
                else startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
            });
        }
    }
}
