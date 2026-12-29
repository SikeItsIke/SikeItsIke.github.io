package com.ike.waymark;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Runs in the new version right after an update: comes back by itself where Android allows it, else leaves a tap-to-open notice. */
public class UpdatedReceiver extends BroadcastReceiver {
    static final int NOTE = 2;

    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) return;
        long t = c.getSharedPreferences("s", 0).getLong("reopen", 0);
        if (System.currentTimeMillis() - t > 180000L) return;
        c.getSharedPreferences("s", 0).edit().remove("reopen").apply();
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        NotificationManager m = c.getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("updated", "Updates", NotificationManager.IMPORTANCE_HIGH));
        m.notify(NOTE, new Notification.Builder(c, "updated")
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Waymark is updated")
                .setContentText("Tap to open it again")
                .setContentIntent(PendingIntent.getActivity(c, 3, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build());
        try { c.startActivity(open); } catch (RuntimeException ignored) { }
    }
}
