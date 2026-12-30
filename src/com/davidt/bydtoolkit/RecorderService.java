package com.davidt.bydtoolkit;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONObject;

/**
 * Foreground service: keeps the recorder daemon alive, pauses it when the car's ACC goes off,
 * and shows the small floating recording dot.
 */
public class RecorderService extends Service {

    public static final String ACTION_START = "com.davidt.bydtoolkit.START";
    public static final String ACTION_STOP = "com.davidt.bydtoolkit.STOP";
    public static final String ACTION_RESTART = "com.davidt.bydtoolkit.RESTART";
    public static final String EXTRA_INTERACTIVE = "interactive";

    /** Last known state for the UI. */
    public static volatile String lastState = "stopped";
    public static volatile String lastError = "";
    /** "adb" when ADB failed, "" otherwise. Raw details stay in the logs. */
    public static volatile String lastErrorKind = "";
    public static volatile JSONObject lastStatus;
    /** null = not set up yet; true/false = sensor or GPS present. */
    public static volatile Boolean hasAccelerometer;
    public static volatile Boolean gpsActive;
    public static volatile long lastFixMs;
    public static volatile float lastSpeedKmh = -1;

    private static final int NOTIF_ID = 7;

    private HandlerThread worker;
    private Handler bg;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean accOff = false;
    private volatile long lastLaunchMs = 0;
    private volatile boolean interactiveLaunch = false;
    private volatile boolean restartRequested = false;
    private DotView dot;
    private WindowManager.LayoutParams dotParams;

    private final BroadcastReceiver accReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if ("com.byd.action.ACC_OFF".equals(a)) {
                accOff = true;
                ParkingFiles.writeAcc(false);
            } else if ("com.byd.action.ACC_ON".equals(a)) {
                accOff = false;
                ParkingFiles.writeAcc(true);
                checkForUpdate();
            }
            kick();
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
        worker = new HandlerThread("recorder-service");
        worker.start();
        bg = new Handler(worker.getLooper());
        IntentFilter f = new IntentFilter();
        f.addAction("com.byd.action.ACC_ON");
        f.addAction("com.byd.action.ACC_OFF");
        registerReceiver(accReceiver, f);
        if (!new java.io.File(ParkingFiles.ACC).isFile()) ParkingFiles.writeAcc(true);
        ParkingFiles.syncFlag(this);
        startForeground(NOTIF_ID, buildNotification(getString(R.string.state_starting)));
        bg.post(tick);
        setupSensors();
        checkForUpdate();
    }

    /** Looks for a newer release on GitHub in the background (at most every 6 hours). */
    private void checkForUpdate() {
        final Context c = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(20_000); } catch (InterruptedException ignored) {}
                Updater.autoCheck(c);
            }
        }, "update-check").start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        SharedPreferences p = Daemon.prefs(this);
        if (ACTION_STOP.equals(action)) {
            p.edit().putBoolean("recording_enabled", false).apply();
        } else if (ACTION_START.equals(action)) {
            p.edit().putBoolean("recording_enabled", true).apply();
            interactiveLaunch = intent.getBooleanExtra(EXTRA_INTERACTIVE, false);
            lastLaunchMs = 0;
        } else if (ACTION_RESTART.equals(action)) {
            restartRequested = true;
            lastLaunchMs = 0;
            if (intent.getBooleanExtra("kill_all", false)) {
                // After an app update the old background processes still run the old code: stop both.
                bg.post(new Runnable() {
                    @Override public void run() {
                        try { Daemon.kill(RecorderService.this); } catch (Exception ignored) {}
                        lastVehicleLaunchMs = 0;
                    }
                });
            }
        }
        updateOverlayVisibility();
        setupSensors();
        kick();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        try { unregisterReceiver(accReceiver); } catch (Exception ignored) {}
        stopSensors();
        bg.removeCallbacksAndMessages(null);
        worker.quitSafely();
        removeDot();
        super.onDestroy();
    }

    private void kick() {
        bg.removeCallbacks(tick);
        bg.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                step();
            } catch (Throwable t) {
                lastError = String.valueOf(t);
            }
            bg.postDelayed(this, 2000);
        }
    };

    public static volatile JSONObject lastVehicle;
    private volatile long lastVehicleLaunchMs = 0;

    /** Keeps the vehicle-data process running for the dashboard, recording on or off. */
    private void ensureVehicle() {
        JSONObject v = Daemon.vehicle();
        lastVehicle = v;
        // A process from an older app version keeps running after an update: replace it.
        if (v != null && Daemon.isCurrent(v)) return;
        long now = System.currentTimeMillis();
        if (now - lastVehicleLaunchMs < 60_000) return;
        lastVehicleLaunchMs = now;
        try { Daemon.launchVehicle(this, 30_000); } catch (Exception ignored) {}
    }

    private void step() {
        ensureVehicle();
        SharedPreferences p = Daemon.prefs(this);
        boolean enabled = p.getBoolean("recording_enabled", true);
        JSONObject st = Daemon.status();

        if (st != null && !Daemon.isCurrent(st)) {
            // Started by an older app version: stop it cleanly (closes the clip) and start the new one.
            Daemon.adbLog(this, "recorder from older version (ver " + st.optInt("ver", 0) + "), replacing");
            Daemon.stop(this);
            st = Daemon.status();
            if (st != null) { try { Daemon.kill(this); } catch (Exception ignored) {} }
            // Launch the new one either way: it replaces any old process still holding the port.
            st = null;
            lastLaunchMs = 0;
        }

        if (restartRequested && st != null) {
            Daemon.stop(this);
            st = Daemon.status();
        }
        restartRequested = false;

        if (!enabled) {
            if (st != null) Daemon.stop(this);
            publish("stopped", null);
            return;
        }

        if (st == null) {
            long now = System.currentTimeMillis();
            if (now - lastLaunchMs > 30_000) {
                lastLaunchMs = now;
                publish("connecting", null);
                try {
                    Daemon.launch(this, false, interactiveLaunch ? 90_000 : 30_000);
                    lastError = "";
                    lastErrorKind = "";
                } catch (Exception e) {
                    lastError = getString(R.string.err_adb) + " (" + e.getMessage() + ")";
                    lastErrorKind = "adb";
                    try { Daemon.kill(this); } catch (Exception ignored) {}
                }
                interactiveLaunch = false;
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                st = Daemon.status();
            }
            if (st == null) {
                publish(lastError.isEmpty() ? "connecting" : "error", null);
                return;
            }
        }

        // Parking is handled by the recorder itself (car data + the ignition file written above):
        // continuous while driving, parking mode or cameras off while parked.
        String state = st.optString("state", "unknown");
        String err = st.optString("error", "");
        if (!err.isEmpty()) lastError = err;
        else if ("recording".equals(state)) { lastError = ""; lastErrorKind = ""; }
        publish(state, st);
    }

    private void publish(final String state, JSONObject st) {
        lastState = state;
        lastStatus = st;
        if (st != null) Storage.fromStatus(this, st);
        main.post(new Runnable() {
            @Override public void run() {
                if (dot != null) dot.setState(state);
                android.app.NotificationManager nm =
                        (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                nm.notify(NOTIF_ID, buildNotification(labelFor(RecorderService.this, state)));
            }
        });
    }

    public static String labelFor(Context c, String state) {
        if ("recording".equals(state)) return c.getString(R.string.state_recording);
        if ("waiting_camera".equals(state)) return c.getString(R.string.state_waiting_camera);
        if ("paused".equals(state)) return c.getString(R.string.state_paused);
        if ("sentry".equals(state)) return c.getString(R.string.state_sentry);
        if ("sentry_rec".equals(state)) return c.getString(R.string.state_sentry_rec);
        if ("parked".equals(state)) return c.getString(R.string.state_parked);
        if ("connecting".equals(state) || "starting".equals(state)) return c.getString(R.string.state_starting);
        if ("error".equals(state)) return c.getString(R.string.state_error);
        return c.getString(R.string.state_stopped);
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String text) {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    // ------------------------------------------------------------ impact + GPS

    private android.hardware.SensorManager sensors;
    private android.location.LocationManager locations;
    private long sensorStartMs;
    private final float[] gravity = new float[3];

    private final android.hardware.SensorEventListener accelListener = new android.hardware.SensorEventListener() {
        @Override public void onSensorChanged(android.hardware.SensorEvent e) {
            final float a = 0.9f;
            float lx = 0, ly = 0, lz = 0;
            for (int i = 0; i < 3; i++) gravity[i] = a * gravity[i] + (1 - a) * e.values[i];
            lx = e.values[0] - gravity[0];
            ly = e.values[1] - gravity[1];
            lz = e.values[2] - gravity[2];
            if (System.currentTimeMillis() - sensorStartMs < 3000) return; // let gravity settle
            double mag = Math.sqrt(lx * lx + ly * ly + lz * lz);
            if (mag >= impactThreshold() && "recording".equals(lastState) && !accOff) {
                final String kind = mag >= 14 ? "impact" : "hard_brake";
                bg.post(new Runnable() {
                    @Override public void run() { Daemon.sendEvent(RecorderService.this, kind); }
                });
            }
        }
        @Override public void onAccuracyChanged(android.hardware.Sensor s, int acc) {}
    };

    private final android.location.LocationListener locListener = new android.location.LocationListener() {
        @Override public void onLocationChanged(android.location.Location l) {
            float kmh = l.hasSpeed() ? l.getSpeed() * 3.6f : -1f;
            lastFixMs = System.currentTimeMillis();
            lastSpeedKmh = kmh;
            Daemon.sendLocation(RecorderService.this, l.getLatitude(), l.getLongitude(), kmh);
        }
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };

    /** Meters/s^2 of sudden acceleration that counts as a hard brake or impact. */
    private float impactThreshold() {
        String s = Daemon.prefs(this).getString("impact_sensitivity", "medium");
        if ("high".equals(s)) return 4.9f;   // 0.5 g
        if ("low".equals(s)) return 11.8f;   // 1.2 g
        return 7.8f;                         // 0.8 g
    }

    private void setupSensors() {
        stopSensors();
        SharedPreferences p = Daemon.prefs(this);
        if (!"off".equals(p.getString("impact_sensitivity", "medium"))) {
            sensors = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
            android.hardware.Sensor acc = sensors == null ? null
                    : sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER);
            hasAccelerometer = acc != null;
            if (acc != null) {
                sensorStartMs = System.currentTimeMillis();
                sensors.registerListener(accelListener, acc, android.hardware.SensorManager.SENSOR_DELAY_GAME, bg);
            }
        }
        if (p.getBoolean("gps_overlay", true)
                && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            locations = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            try {
                locations.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000, 0f,
                        locListener, worker.getLooper());
                gpsActive = true;
            } catch (Exception e) {
                gpsActive = false;
            }
        } else {
            gpsActive = false;
        }
    }

    private void stopSensors() {
        try { if (sensors != null) sensors.unregisterListener(accelListener); } catch (Exception ignored) {}
        try { if (locations != null) locations.removeUpdates(locListener); } catch (Exception ignored) {}
        sensors = null;
        locations = null;
    }

    // ------------------------------------------------------------ floating dot

    private void updateOverlayVisibility() {
        main.post(new Runnable() {
            @Override public void run() {
                boolean want = Daemon.prefs(RecorderService.this).getBoolean("show_overlay", true)
                        && Daemon.prefs(RecorderService.this).getBoolean("recording_enabled", true)
                        && Settings.canDrawOverlays(RecorderService.this);
                if (want && dot == null) addDot();
                if (!want && dot != null) removeDot();
            }
        });
    }

    private void addDot() {
        final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        final SharedPreferences p = Daemon.prefs(this);
        int size = (int) (34 * getResources().getDisplayMetrics().density);
        dotParams = new WindowManager.LayoutParams(size, size,
                Build.VERSION.SDK_INT >= 26 ? 2038 /* TYPE_APPLICATION_OVERLAY */ : 2002 /* TYPE_PHONE */,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        dotParams.gravity = Gravity.TOP | Gravity.START;
        dotParams.x = p.getInt("_dot_x", 20);
        dotParams.y = p.getInt("_dot_y", 200);
        dot = new DotView(this);
        dot.setState(lastState);
        dot.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = dotParams.x; startY = dotParams.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - downX), dy = (int) (e.getRawY() - downY);
                        if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true;
                        dotParams.x = startX + dx;
                        dotParams.y = startY + dy;
                        wm.updateViewLayout(dot, dotParams);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved) {
                            p.edit().putInt("_dot_x", dotParams.x).putInt("_dot_y", dotParams.y).apply();
                        } else {
                            Intent i = new Intent(RecorderService.this, MainActivity.class);
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                        }
                        return true;
                }
                return false;
            }
        });
        try {
            wm.addView(dot, dotParams);
        } catch (Exception e) {
            dot = null;
            lastError = String.valueOf(e);
        }
    }

    private void removeDot() {
        if (dot == null) return;
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(dot); } catch (Exception ignored) {}
        dot = null;
    }

    static final class DotView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String state = "stopped";
        private boolean blink;
        private final Runnable blinker = new Runnable() {
            @Override public void run() {
                blink = !blink;
                invalidate();
                postDelayed(this, 800);
            }
        };

        DotView(Context c) { super(c); }

        void setState(String s) {
            state = s;
            invalidate();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            post(blinker);
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(blinker);
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas c) {
            float r = getWidth() / 2f;
            paint.setColor(Color.argb(150, 0, 0, 0));
            c.drawCircle(r, r, r, paint);
            int color;
            if ("recording".equals(state) || "sentry_rec".equals(state)) color = blink ? Color.rgb(255, 59, 48) : Color.rgb(200, 30, 30);
            else if ("sentry".equals(state)) color = Color.rgb(10, 132, 255);
            else if ("error".equals(state)) color = Color.rgb(255, 149, 0);
            else if ("paused".equals(state) || "stopped".equals(state)) color = Color.rgb(140, 140, 140);
            else color = Color.rgb(255, 204, 0);
            paint.setColor(color);
            c.drawCircle(r, r, r * 0.55f, paint);
        }
    }
}
