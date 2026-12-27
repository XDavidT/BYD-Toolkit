package com.davidt.bydtoolkit.daemon;

import android.content.Context;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Parking wake test: while the setting is on (flag file written by the app), logs one line a minute
 * to parking.log, including after ignition off, so we can see how long the head unit keeps running
 * by itself. It holds no wake lock and does nothing to keep the unit awake.
 *
 * Each line has the gap since the previous line twice: by the wall clock and by uptime. Uptime stops
 * while the CPU is suspended, so a wall gap much larger than the uptime gap means the unit slept.
 */
final class ParkingTest {
    static final String FLAG = "/sdcard/BydToolkit/.parking_test";
    static final String ACC = "/sdcard/BydToolkit/.acc";
    static final String LOG = "/sdcard/BydToolkit/parking.log";

    interface Reader { String read(); }

    private ParkingTest() {}

    static void start(final Context ctx, final Reader vehicle) {
        Thread t = new Thread(new Runnable() {
            public void run() { loop(ctx, vehicle); }
        }, "parking-test");
        t.setDaemon(true);
        t.start();
    }

    private static void loop(Context ctx, Reader vehicle) {
        long lastWall = 0, lastUp = 0;
        boolean wasOn = false;
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        while (true) {
            boolean on = new File(FLAG).isFile();
            if (on) {
                long wall = System.currentTimeMillis(), up = SystemClock.uptimeMillis();
                StringBuilder s = new StringBuilder(fmt.format(new Date(wall)));
                if (!wasOn) s.append(" | test started");
                s.append(" | acc=").append(acc(fmt));
                s.append(" screen=").append(screen(ctx));
                s.append(" ").append(vehicle.read());
                s.append(" app=").append(running("com.davidt.bydtoolkit") ? "yes" : "no");
                s.append(" rec=").append(running("bydtk_rec") ? "yes" : "no");
                if (lastWall > 0) {
                    s.append(" gapWall=").append((wall - lastWall) / 1000).append("s");
                    s.append(" gapUp=").append((up - lastUp) / 1000).append("s");
                }
                write(s.toString());
                lastWall = wall;
                lastUp = up;
            } else if (wasOn) {
                write(fmt.format(new Date()) + " | test stopped");
                lastWall = 0;
            }
            wasOn = on;
            try { Thread.sleep(60_000); } catch (InterruptedException e) { return; }
        }
    }

    /** "on" / "off(since HH:mm:ss)" from the file the app writes on each ignition change. */
    private static String acc(SimpleDateFormat fmt) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(ACC));
            String[] p = r.readLine().trim().split(" ");
            r.close();
            long t = Long.parseLong(p[1]);
            return p[0] + "(since " + fmt.format(new Date(t)).substring(11) + ")";
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String screen(Context ctx) {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm.isInteractive() ? "on" : "off";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static boolean running(String name) {
        File[] procs = new File("/proc").listFiles();
        if (procs == null) return false;
        for (File p : procs) {
            if (!p.getName().matches("\\d+")) continue;
            try {
                BufferedReader r = new BufferedReader(new FileReader(new File(p, "cmdline")));
                String c = r.readLine();
                r.close();
                if (c != null && c.startsWith(name)) return true;
            } catch (Exception ignored) {}
        }
        return false;
    }

    private static void write(String line) {
        try {
            File f = new File(LOG);
            if (f.length() > 2_000_000) {
                File old = new File(LOG + ".1");
                old.delete();
                f.renameTo(old);
            }
            FileWriter w = new FileWriter(f, true);
            w.write(line + "\n");
            w.close();
            new File(LOG).setReadable(true, false);
        } catch (Exception ignored) {}
    }
}
