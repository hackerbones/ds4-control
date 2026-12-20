package com.hackerbones.ds4;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.content.ClipboardManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.graphics.Color;
import android.hardware.BatteryState;
import android.hardware.input.InputManager;
import android.hardware.lights.Light;
import android.hardware.lights.LightState;
import android.hardware.lights.LightsManager;
import android.hardware.lights.LightsRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.CombinedVibration;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * DS4 Control Center for Android.
 * Shows the shared web interface in a WebView and gives it what browsers can't:
 * the controller's lightbar, both rumble motors and its battery level
 * (Android 12+ controller APIs), plus button and stick input.
 */
public class MainActivity extends Activity implements InputManager.InputDeviceListener {
    private static final int SONY = 0x054C;

    private WebView web;
    private InputManager im;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private volatile int devId = -1;
    private volatile Object session;   // LightsManager.LightsSession (API 31+)
    // "Keep my colour": a foreground service owns the lightbar so it survives closing the app.
    private volatile boolean keepColour = false, serviceMode = false;
    private boolean askedNotify = false;
    private volatile Object rgbLight;  // Light (API 31+)

    private final float[] ax = new float[4];
    private float l2, r2;
    private final boolean[] btn = new boolean[18];
    private boolean dirty, posted;

    // Motion sensors (Android 12+), only while the Health check screen is open.
    private final float[] gyro = new float[3];
    private final float[] acc = new float[3];
    private boolean motionWanted, motionOn;
    private Object motionSm;   // SensorManager
    private boolean hasMotion;
    private String version = "";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0F1115);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "DS4Native");
        // Web links (like the APK download) open in the phone's browser, not inside the app.
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String sc = u.getScheme();
                if ("https".equals(sc) || "http".equals(sc)) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                    return true;
                }
                return false;
            }
        });
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        // A keep-colour service from an earlier session may still hold the lightbar.
        serviceMode = KeepColourService.inst != null;

        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        im = (InputManager) getSystemService(INPUT_SERVICE);
        im.registerInputDeviceListener(this, ui);
        findController();
    }

    @Override
    protected void onPause() {
        stopMotion();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (motionWanted) startMotion();
    }

    @Override
    protected void onDestroy() {
        stopMotion();
        if (im != null) im.unregisterInputDeviceListener(this);
        closeLights();
        if (web != null) web.destroy();
        super.onDestroy();
    }

    /* ---------------- controller discovery ---------------- */

    private static boolean isPad(InputDevice d) {
        if (d == null || d.isVirtual()) return false;
        int s = d.getSources();
        return (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    private static int score(InputDevice d) {
        if (!isPad(d)) return -1;
        int score = 0;
        if (d.getVendorId() == SONY) score += 2;
        if ((d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) score += 1;
        if (Build.VERSION.SDK_INT >= 31 && Api31.hasRgb(d)) score += 4;
        return score;
    }

    /** Picks the controller, but keeps the current one unless a better one appears. */
    private void findController() {
        int best = -1, bestScore = -1;
        for (int id : InputDevice.getDeviceIds()) {
            int sc = score(InputDevice.getDevice(id));
            if (sc > bestScore) { bestScore = sc; best = id; }
        }
        if (devId >= 0) {
            int cur = score(InputDevice.getDevice(devId));
            if (cur >= 0 && cur >= bestScore) best = devId;
        }
        if (best != devId) {
            closeLights();
            devId = best;
            openLights();
            if (motionOn) { stopMotion(); startMotion(); }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            try { hasMotion = Api31.findMotion() != null; } catch (Throwable t) { hasMotion = false; }
        }
        updateServiceMode();
        notifyJs();
    }

    private boolean controllerHasRgb() {
        if (Build.VERSION.SDK_INT < 31 || devId < 0) return false;
        try { return Api31.hasRgb(InputDevice.getDevice(devId)); } catch (Throwable t) { return false; }
    }

    /** Hands the lightbar to the keep-colour service while a controller with lights is connected. */
    private void updateServiceMode() {
        boolean want = keepColour && controllerHasRgb();
        Intent svc = new Intent(this, KeepColourService.class);
        if (want && !serviceMode) {
            closeLights();
            try { startForegroundService(svc); serviceMode = true; }
            catch (Throwable t) { serviceMode = false; openLights(); }
        } else if (!want && serviceMode && (!keepColour || devId < 0)) {
            stopService(svc);
            serviceMode = false;
            openLights();
        } else if (want) {
            KeepColourService.reopen();
        }
    }

    private void askNotificationPermission() {
        if (askedNotify || Build.VERSION.SDK_INT < 33) return;
        askedNotify = true;
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
        }
    }

    private void openLights() {
        if (Build.VERSION.SDK_INT < 31 || devId < 0 || serviceMode) return;
        try {
            InputDevice d = InputDevice.getDevice(devId);
            if (d == null) return;
            Object light = Api31.findRgb(d);
            if (light != null) {
                rgbLight = light;
                session = Api31.openSession(d);
            }
        } catch (Throwable t) {
            rgbLight = null;
            session = null;
        }
    }

    private void closeLights() {
        Object s = session;
        session = null;
        rgbLight = null;
        if (s != null && Build.VERSION.SDK_INT >= 31) {
            try { Api31.close(s); } catch (Throwable ignored) { }
        }
    }

    @Override public void onInputDeviceAdded(int id) { findController(); }
    @Override public void onInputDeviceRemoved(int id) { if (id == devId || devId < 0) findController(); }
    // Fires for battery updates too: never re-open the lights for it.
    @Override public void onInputDeviceChanged(int id) {
        if (devId < 0) findController();
        else if (id == devId) notifyJs();
    }

    /* ---------------- input → web page ---------------- */

    private static int keyIndex(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: return 0;      // Cross
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BACK: return 1;          // Circle
            case KeyEvent.KEYCODE_BUTTON_X: return 2;      // Square
            case KeyEvent.KEYCODE_BUTTON_Y: return 3;      // Triangle
            case KeyEvent.KEYCODE_BUTTON_L1: return 4;
            case KeyEvent.KEYCODE_BUTTON_R1: return 5;
            case KeyEvent.KEYCODE_BUTTON_L2: return 6;
            case KeyEvent.KEYCODE_BUTTON_R2: return 7;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return 8; // Share
            case KeyEvent.KEYCODE_BUTTON_START: return 9;  // Options
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return 10;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return 11;
            case KeyEvent.KEYCODE_DPAD_UP: return 12;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 13;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 14;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 15;
            case KeyEvent.KEYCODE_BUTTON_MODE: return 16;  // PS
            case KeyEvent.KEYCODE_BUTTON_1: return 17;     // Touchpad click (some phones)
            default: return -1;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        InputDevice d = e.getDevice();
        if (isPad(d)) {
            int i = keyIndex(e.getKeyCode());
            if (i >= 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) btn[i] = true;
                else if (e.getAction() == KeyEvent.ACTION_UP) btn[i] = false;
                if (devId < 0) findController();
                mark();
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        InputDevice d = e.getDevice();
        if (isPad(d) && e.getAction() == MotionEvent.ACTION_MOVE) {
            ax[0] = e.getAxisValue(MotionEvent.AXIS_X);
            ax[1] = e.getAxisValue(MotionEvent.AXIS_Y);
            ax[2] = e.getAxisValue(MotionEvent.AXIS_Z);
            ax[3] = e.getAxisValue(MotionEvent.AXIS_RZ);
            l2 = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE));
            r2 = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
            if (d.getMotionRange(MotionEvent.AXIS_HAT_X) != null) {
                float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
                btn[14] = hx < -0.5f; btn[15] = hx > 0.5f;
                btn[12] = hy < -0.5f; btn[13] = hy > 0.5f;
            }
            if (d.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null || d.getMotionRange(MotionEvent.AXIS_BRAKE) != null) btn[6] = l2 > 0.2f;
            if (d.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null || d.getMotionRange(MotionEvent.AXIS_GAS) != null) btn[7] = r2 > 0.2f;
            if (devId < 0) findController();
            mark();
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    /* ---------------- motion sensors ---------------- */

    private final SensorEventListener motionListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent e) {
            if (e.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
                for (int i = 0; i < 3; i++) gyro[i] = e.values[i] * 57.29578f;   // rad/s -> deg/s
            } else if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                for (int i = 0; i < 3; i++) acc[i] = e.values[i] / 9.80665f;     // m/s2 -> g
            }
            mark();
        }
        @Override public void onAccuracyChanged(Sensor s, int a) { }
    };

    private void startMotion() {
        if (motionOn || Build.VERSION.SDK_INT < 31) return;
        try {
            Object[] m = Api31.findMotion();
            if (m == null) return;
            SensorManager sm = (SensorManager) m[0];
            if (m[1] != null) sm.registerListener(motionListener, (Sensor) m[1], SensorManager.SENSOR_DELAY_GAME);
            if (m[2] != null) sm.registerListener(motionListener, (Sensor) m[2], SensorManager.SENSOR_DELAY_GAME);
            motionSm = sm;
            motionOn = true;
        } catch (Throwable ignored) { }
    }

    private void stopMotion() {
        Object sm = motionSm;
        motionSm = null;
        motionOn = false;
        if (sm != null) {
            try { ((SensorManager) sm).unregisterListener(motionListener); } catch (Throwable ignored) { }
        }
    }

    private void mark() {
        dirty = true;
        if (!posted) { posted = true; ui.postDelayed(flush, 16); }
    }

    private final Runnable flush = new Runnable() {
        @Override public void run() {
            posted = false;
            if (!dirty || web == null) return;
            dirty = false;
            StringBuilder sb = new StringBuilder(120);
            sb.append("window.ds4n&&ds4n({\"a\":[");
            for (int i = 0; i < 4; i++) { if (i > 0) sb.append(','); sb.append(round(ax[i])); }
            sb.append("],\"b\":\"");
            for (boolean v : btn) sb.append(v ? '1' : '0');
            sb.append("\",\"l\":").append(round(l2)).append(",\"r\":").append(round(r2));
            if (motionOn) {
                sb.append(",\"g\":[").append(round(gyro[0])).append(',').append(round(gyro[1])).append(',').append(round(gyro[2]))
                  .append("],\"c\":[").append(round(acc[0])).append(',').append(round(acc[1])).append(',').append(round(acc[2])).append(']');
            }
            sb.append("})");
            web.evaluateJavascript(sb.toString(), null);
        }
    };

    private static String round(float v) {
        if (Float.isNaN(v)) return "0";
        return String.valueOf(Math.round(v * 1000f) / 1000f);
    }

    private void notifyJs() {
        ui.post(new Runnable() {
            @Override public void run() {
                if (web != null) web.evaluateJavascript("window.ds4nInfo&&ds4nInfo()", null);
            }
        });
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder o = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') o.append('\\').append(c);
            else if (c >= 0x20) o.append(c);
        }
        return o.toString();
    }

    /* ---------------- bridge used by the web page ---------------- */

    private class Bridge {
        @JavascriptInterface
        public String info() {
            InputDevice d = devId >= 0 ? InputDevice.getDevice(devId) : null;
            StringBuilder sb = new StringBuilder("{\"api\":").append(Build.VERSION.SDK_INT)
                    .append(",\"ver\":\"").append(esc(version)).append('"');
            if (d == null) return sb.append(",\"connected\":false}").toString();
            float battery = -1f;
            boolean charging = false;
            int vib = 0;
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    float[] bs = Api31.battery(d);
                    battery = bs[0];
                    charging = bs[1] > 0;
                    vib = Api31.vibratorCount(d);
                } else {
                    Vibrator v = d.getVibrator();
                    vib = v != null && v.hasVibrator() ? 1 : 0;
                }
            } catch (Throwable ignored) { }
            sb.append(",\"connected\":true,\"name\":\"").append(esc(d.getName()))
              .append("\",\"lights\":").append((session != null && rgbLight != null) || KeepColourService.ready() || controllerHasRgb())
              .append(",\"vib\":").append(vib)
              .append(",\"battery\":").append(battery)
              .append(",\"charging\":").append(charging)
              .append(",\"motion\":").append(hasMotion)
              .append('}');
            return sb.toString();
        }

        @JavascriptInterface
        public void motion(final boolean on) {
            ui.post(new Runnable() {
                @Override public void run() {
                    motionWanted = on;
                    if (on) startMotion(); else stopMotion();
                }
            });
        }

        @JavascriptInterface
        public void copy(final String text) {
            ui.post(new Runnable() {
                @Override public void run() {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("DS4 report", text));
                }
            });
        }

        @JavascriptInterface
        public void keepColour(final boolean on) {
            ui.post(new Runnable() {
                @Override public void run() {
                    keepColour = on;
                    if (on) askNotificationPermission();
                    updateServiceMode();
                }
            });
        }

        @JavascriptInterface
        public void notice(final String title, final String body) {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                        nm.createNotificationChannel(new NotificationChannel("alerts", "Controller alerts", NotificationManager.IMPORTANCE_DEFAULT));
                        Notification n = new Notification.Builder(MainActivity.this, "alerts")
                                .setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(body).setAutoCancel(true).build();
                        nm.notify(2, n);
                    } catch (Throwable ignored) { }
                }
            });
        }

        @JavascriptInterface
        public void color(int r, int g, int b) {
            if (serviceMode) { KeepColourService.setColor(r, g, b); return; }
            Object s = session, l = rgbLight;
            if (s == null || l == null || Build.VERSION.SDK_INT < 31) return;
            try { Api31.color(s, l, r, g, b); } catch (Throwable ignored) { }
        }

        @JavascriptInterface
        public void rumble(int strong, int weak, int ms) {
            InputDevice d = devId >= 0 ? InputDevice.getDevice(devId) : null;
            if (d == null) return;
            try {
                if (Build.VERSION.SDK_INT >= 31) Api31.rumble(d, strong, weak, ms);
                else Api26.rumble(d, strong, weak, ms);
            } catch (Throwable ignored) { }
        }
    }

    private static int amp(int v) { return Math.max(1, Math.min(255, v)); }

    /* ---------------- Android 8–11 ---------------- */

    private static final class Api26 {
        static void rumble(InputDevice d, int s, int w, int ms) {
            Vibrator v = d.getVibrator();
            if (v == null || !v.hasVibrator()) return;
            int m = Math.max(s, w);
            if (m <= 0) { v.cancel(); return; }
            v.vibrate(VibrationEffect.createOneShot(Math.max(ms, 16), amp(m)));
        }
    }

    /* ---------------- Android 12+ ---------------- */

    @TargetApi(31)
    static final class Api31 {
        static boolean hasRgb(InputDevice d) {
            try { return findRgb(d) != null; } catch (Throwable t) { return false; }
        }

        static Object findRgb(InputDevice d) {
            for (Light l : d.getLightsManager().getLights()) {
                if (l.hasRgbControl()) return l;
            }
            return null;
        }

        static Object openSession(InputDevice d) {
            return d.getLightsManager().openSession();
        }

        static void close(Object s) {
            ((LightsManager.LightsSession) s).close();
        }

        static void color(Object s, Object l, int r, int g, int b) {
            LightState state = new LightState.Builder().setColor(Color.argb(255, r, g, b)).build();
            LightsRequest req = new LightsRequest.Builder().addLight((Light) l, state).build();
            ((LightsManager.LightsSession) s).requestLights(req);
        }

        static float[] battery(InputDevice d) {
            BatteryState bs = d.getBatteryState();
            if (bs == null || !bs.isPresent()) return new float[]{-1f, 0f};
            float c = bs.getCapacity();
            boolean ch = bs.getStatus() == BatteryState.STATUS_CHARGING;
            return new float[]{Float.isNaN(c) ? -1f : c, ch ? 1f : 0f};
        }

        /** Returns {SensorManager, gyroscope, accelerometer} for the controller, or null. */
        static Object[] findMotion() {
            for (int id : InputDevice.getDeviceIds()) {
                InputDevice d = InputDevice.getDevice(id);
                if (d == null || d.isVirtual()) continue;
                if (d.getVendorId() != SONY && !isPad(d)) continue;
                SensorManager sm = d.getSensorManager();
                Sensor g = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
                Sensor a = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if (g != null || a != null) return new Object[]{sm, g, a};
            }
            return null;
        }

        static int vibratorCount(InputDevice d) {
            return d.getVibratorManager().getVibratorIds().length;
        }

        static void rumble(InputDevice d, int s, int w, int ms) {
            VibratorManager vm = d.getVibratorManager();
            int[] ids = vm.getVibratorIds();
            if (ids.length == 0) return;
            if (s <= 0 && w <= 0) { vm.cancel(); return; }
            int dur = Math.max(ms, 16);
            CombinedVibration.ParallelCombination c = CombinedVibration.startParallel();
            if (ids.length >= 2) {
                if (s > 0) c.addVibrator(ids[0], VibrationEffect.createOneShot(dur, amp(s)));
                if (w > 0) c.addVibrator(ids[1], VibrationEffect.createOneShot(dur, amp(w)));
            } else {
                c.addVibrator(ids[0], VibrationEffect.createOneShot(dur, amp(Math.max(s, w))));
            }
            vm.vibrate(c.combine());
        }
    }
}
