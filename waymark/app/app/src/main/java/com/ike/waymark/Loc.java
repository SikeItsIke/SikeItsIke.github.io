package com.ike.waymark;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;

import java.util.List;
import java.util.Locale;

/** The one source of location fixes, only while the app is open. */
final class Loc {
    interface Sink { void fix(String json); }

    private static Sink sink;
    private static LocationManager on;
    static Location last;

    private static final LocationListener LISTENER = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            // A rough fix from cell towers must not pull the dot away from a fresh GPS one.
            if (last != null && l.getTime() - last.getTime() < 8000 && l.getAccuracy() > last.getAccuracy() * 2 + 25) return;
            last = l;
            if (sink != null) sink.fix(String.format(Locale.US, "[%.6f,%.6f,%.1f,%d,%.1f,%.1f]", l.getLongitude(), l.getLatitude(),
                    l.hasAccuracy() ? l.getAccuracy() : 9999f, l.getTime(), l.hasBearing() ? l.getBearing() : -1f, l.hasSpeed() ? l.getSpeed() : 0f));
        }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
    };

    private Loc() { }

    static boolean allowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean switchedOn(Context c) {
        LocationManager m = c.getSystemService(LocationManager.class);
        if (Build.VERSION.SDK_INT >= 28) return m.isLocationEnabled();
        return m.isProviderEnabled(LocationManager.GPS_PROVIDER) || m.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }

    static void start(Context c, Sink s) {
        sink = s;
        if (on != null || !allowed(c)) return;
        LocationManager m = c.getApplicationContext().getSystemService(LocationManager.class);
        List<String> all = m.getAllProviders();
        String second = Build.VERSION.SDK_INT >= 31 && all.contains(LocationManager.FUSED_PROVIDER) ? LocationManager.FUSED_PROVIDER : LocationManager.NETWORK_PROVIDER;
        for (String p : new String[]{LocationManager.GPS_PROVIDER, second}) {
            if (!all.contains(p)) continue;
            try {
                if (last == null) { Location l = m.getLastKnownLocation(p); if (l != null) LISTENER.onLocationChanged(l); }
                m.requestLocationUpdates(p, 1000L, 0f, LISTENER, Looper.getMainLooper());
                on = m;
            } catch (SecurityException | IllegalArgumentException ignored) {
                // With only approximate location allowed, some phones refuse one of the two.
            }
        }
    }

    static void stop() {
        sink = null;
        if (on != null) on.removeUpdates(LISTENER);
        on = null;
    }
}
