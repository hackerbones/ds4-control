package com.hackerbones.ds4;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.view.InputDevice;

/**
 * Holds the controller's lightbar colour while DS4 Control is closed.
 * Android resets controller lights when the app that set them goes away,
 * so this small foreground service keeps the lights session open.
 */
public class KeepColourService extends Service {
    static volatile KeepColourService inst;
    private static volatile int lr = 58, lg = 108, lb = 255;
    private Object session, light;

    static boolean ready() {
        KeepColourService s = inst;
        return s != null && s.session != null;
    }

    static void setColor(int r, int g, int b) {
        lr = r; lg = g; lb = b;
        KeepColourService s = inst;
        if (s != null) s.apply();
    }

    /** The controller changed: find it again. */
    static void reopen() {
        KeepColourService s = inst;
        if (s != null) { s.close(); s.open(); s.apply(); }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("keep", "Lightbar colour", NotificationManager.IMPORTANCE_MIN));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "keep")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Keeping your lightbar colour")
                .setContentText("Turn this off in DS4 Control → Lightbar.")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, n);
        if (session == null) open();
        apply();
        return START_STICKY;
    }

    private void open() {
        if (Build.VERSION.SDK_INT < 31) return;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            try {
                Object l = MainActivity.Api31.findRgb(d);
                if (l != null) {
                    light = l;
                    session = MainActivity.Api31.openSession(d);
                    return;
                }
            } catch (Throwable ignored) { }
        }
    }

    private void apply() {
        Object s = session, l = light;
        if (s == null || l == null || Build.VERSION.SDK_INT < 31) return;
        try { MainActivity.Api31.color(s, l, lr, lg, lb); } catch (Throwable ignored) { }
    }

    private void close() {
        Object s = session;
        session = null;
        light = null;
        if (s != null && Build.VERSION.SDK_INT >= 31) {
            try { MainActivity.Api31.close(s); } catch (Throwable ignored) { }
        }
    }

    @Override
    public void onDestroy() {
        close();
        inst = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
