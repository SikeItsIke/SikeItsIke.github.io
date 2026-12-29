package com.ike.waymark;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/** Keeps a map download going when the person leaves the app, and shows how far it is. */
public class DownloadService extends Service {
    private final Handler h = new Handler(Looper.getMainLooper());
    private NotificationManager nm;

    @Override public int onStartCommand(Intent i, int f, int id) {
        nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("maps", "Map downloads", NotificationManager.IMPORTANCE_LOW));
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(7, note());
        h.removeCallbacksAndMessages(null);
        h.post(this::tick);
        return START_NOT_STICKY;
    }

    private void tick() {
        if (!Packs.get(this).busy()) { stopSelf(); return; }
        nm.notify(7, note());
        h.postDelayed(this::tick, 1500);
    }

    private Notification note() {
        String[] n = Packs.get(this).now();
        PendingIntent p = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "maps").setSmallIcon(R.drawable.ic_note).setContentTitle(n == null ? "Getting your map" : "Downloading " + n[0])
                .setProgress(100, n == null ? 0 : Integer.parseInt(n[1]), n == null).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(p).build();
    }

    @Override public void onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy(); }
    @Override public IBinder onBind(Intent i) { return null; }
}
