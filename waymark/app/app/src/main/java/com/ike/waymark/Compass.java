package com.ike.waymark;

import android.app.Activity;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.view.Surface;

/** Which way the person is looking, in degrees from true north, however the phone is tilted. */
final class Compass implements SensorEventListener {
    interface Sink { void heading(float degrees); }

    private final Activity app;
    private final Sink sink;
    private final SensorManager sensors;
    private final float[] r = new float[9];
    private long sent;
    private float shown = -999;

    Compass(Activity app, Sink sink) {
        this.app = app;
        this.sink = sink;
        sensors = app.getSystemService(SensorManager.class);
    }

    void start() {
        Sensor s = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (s == null) s = sensors.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR);
        if (s != null) sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_UI);
    }

    void stop() { sensors.unregisterListener(this); }

    @SuppressWarnings("deprecation")
    @Override public void onSensorChanged(SensorEvent e) {
        SensorManager.getRotationMatrixFromVector(r, e.values);
        // The top of the screen counts when the phone lies flat, the back of the phone when it is held up.
        int col = 1, sign = 1;
        switch (app.getWindowManager().getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_90: col = 0; break;
            case Surface.ROTATION_180: sign = -1; break;
            case Surface.ROTATION_270: col = 0; sign = -1; break;
            default: break;
        }
        double east = sign * r[col] - r[2], north = sign * r[3 + col] - r[5];
        if (Math.hypot(east, north) < 0.15) return;
        float h = (float) Math.toDegrees(Math.atan2(east, north));
        Location l = Loc.last;
        if (l != null) h += new GeomagneticField((float) l.getLatitude(), (float) l.getLongitude(), (float) l.getAltitude(), System.currentTimeMillis()).getDeclination();
        h = (h % 360 + 360) % 360;
        long now = System.currentTimeMillis();
        float d = Math.abs((h - shown + 540) % 360 - 180);
        if (now - sent < 80 || shown > -900 && d < 1.5f) return;
        sent = now;
        shown = h;
        sink.heading(h);
    }

    @Override public void onAccuracyChanged(Sensor s, int a) { }
}
