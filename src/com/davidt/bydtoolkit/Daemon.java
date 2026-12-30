package com.davidt.bydtoolkit;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import com.davidt.bydtoolkit.daemon.RecorderDaemon;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;

/** Starts, queries and stops the shell-user recorder daemon. */
public final class Daemon {

    public static final String OUT_DIR = "/sdcard/BydToolkit";
    public static final String PROCESS_NAME = "bydtk_rec";
    private static final String BMM_JAR = "/system/framework/bmmcamera.jar";

    private Daemon() {}

    public static SharedPreferences prefs(Context c) {
        return PreferenceManager.getDefaultSharedPreferences(c);
    }

    static String token(Context c) {
        SharedPreferences p = prefs(c);
        String t = p.getString("_token", null);
        if (t == null) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            t = sb.toString();
            p.edit().putString("_token", t).apply();
        }
        return t;
    }

    static int adbPort(Context c) {
        try {
            return Integer.parseInt(prefs(c).getString("adb_port", "5555").trim());
        } catch (Exception e) {
            return 5555;
        }
    }

    /** One line request on the localhost control port; returns null when the daemon isn't running. */
    public static String request(String line) {
        return request(RecorderDaemon.CONTROL_PORT, line, 2500);
    }

    static String request(int port, String line, int readTimeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", port), 800);
            s.setSoTimeout(readTimeoutMs);
            OutputStream os = s.getOutputStream();
            os.write((line + "\n").getBytes("UTF-8"));
            os.flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            return in.readLine();
        } catch (Exception e) {
            return null;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** Latest vehicle snapshot from the vehicle-data process, or null when it isn't running. */
    public static JSONObject vehicle() {
        String r = request(com.davidt.bydtoolkit.daemon.VehicleDaemon.PORT, "STATUS", 2500);
        if (r == null) return null;
        try { return new JSONObject(r); } catch (Exception e) { return null; }
    }

    /** Asks the vehicle process to write its full getter report; returns the reply JSON or null. */
    public static JSONObject vehicleReport(String path) {
        String r = request(com.davidt.bydtoolkit.daemon.VehicleDaemon.PORT, "DUMP " + path, 120_000);
        if (r == null) return null;
        try { return new JSONObject(r); } catch (Exception e) { return null; }
    }

    /** Starts only the vehicle-data process through ADB. Blocking. */
    public static String launchVehicle(Context c, int authWaitMs) throws Exception {
        String out = new AdbClient(c).shell("127.0.0.1", adbPort(c), "mkdir -p " + OUT_DIR + "; " + vehicleCmd(c) + " echo launched", authWaitMs);
        adbLog(c, "launch vehicle: " + out);
        return out;
    }

    private static String vehicleCmd(Context c) {
        return "CLASSPATH=" + c.getApplicationInfo().sourceDir + " nohup app_process /system/bin --nice-name=bydtk_car "
                + com.davidt.bydtoolkit.daemon.VehicleDaemon.class.getName()
                + " > " + OUT_DIR + "/vehicle.log 2>&1 < /dev/null &";
    }

    public static JSONObject status() {
        String r = request("STATUS");
        if (r == null) return null;
        try { return new JSONObject(r); } catch (Exception e) { return null; }
    }

    /** {total, free} bytes of the volume where new recordings go. */
    public static long[] storage(Context c) {
        String dir = Storage.mediaDir(c);
        try {
            android.os.StatFs fs = new android.os.StatFs(dir.equals(OUT_DIR) ? "/sdcard" : dir);
            return new long[]{fs.getTotalBytes(), fs.getAvailableBytes()};
        } catch (Exception e) {
            return new long[]{0, 0};
        }
    }

    /** True when the clip volume is so full that only the newest clip or two can be kept. */
    public static boolean storageLow(Context c) {
        long[] st = storage(c);
        long floor = RecorderDaemon.minFreeFor(Storage.mediaDir(c), st[0]);
        long margin = Storage.mediaDir(c).equals(OUT_DIR) ? 1024L * 1048576L : 256L * 1048576L;
        return st[0] > 0 && st[1] < floor + margin;
    }

    /** Bytes used by recordings in all clip folders (current one and older ones on internal). */
    public static long recordingsBytes(Context c) {
        long t = 0;
        for (String r : Storage.roots(c)) t += dirSize(new File(r));
        return t;
    }

    private static long dirSize(File d) {
        File[] fs = d.listFiles();
        if (fs == null) return 0;
        long t = 0;
        for (File f : fs) t += f.isDirectory() ? dirSize(f) : (f.getName().endsWith(".mp4") ? f.length() : 0);
        return t;
    }

    public static void sendLocation(Context c, double lat, double lon, float kmh) {
        request(String.format(java.util.Locale.US, "LOC %s %.6f %.6f %.1f", token(c), lat, lon, kmh));
    }

    public static void sendEvent(Context c, String kind) {
        request("EVENT " + token(c) + " " + kind);
    }

    public static boolean pause(Context c) { return request("PAUSE " + token(c)) != null; }
    public static boolean resume(Context c) { return request("RESUME " + token(c)) != null; }

    public static void stop(Context c) {
        request("STOP " + token(c));
        for (int i = 0; i < 20 && status() != null; i++) {
            try { Thread.sleep(250); } catch (InterruptedException ignored) {}
        }
    }

    static String buildArgs(Context c, boolean paused) {
        SharedPreferences p = prefs(c);
        int seg = Integer.parseInt(p.getString("segment_minutes", "3")) * 60;
        long[] st = storage(c);
        int pct = Integer.parseInt(p.getString("storage_pct", "50"));
        long capMb = st[0] * pct / 100 / 1048576L;
        long minFreeMb = RecorderDaemon.minFreeFor(OUT_DIR, st[0]) / 1048576L;
        String quality = p.getString("quality", "standard");
        int w = 1920, h = 1440, br = 6_000_000;
        if ("high".equals(quality)) { w = 2560; h = 1920; br = 10_000_000; }
        else if ("low".equals(quality)) { w = 1280; h = 960; br = 3_000_000; }
        int fps = Integer.parseInt(p.getString("fps", "20"));
        int cam = Integer.parseInt(p.getString("camera_id", "0"));
        String order = p.getString("strip_order", "3,0,1,2").replace(" ", "");
        if (!order.matches("[0-3],[0-3],[0-3],[0-3]")) order = "3,0,1,2";
        // pct= lets the recorder size the limit from the folder it really ends up using.
        return "out=" + OUT_DIR + " pct=" + pct + " token=" + token(c) + " seg=" + seg + " capmb=" + capMb
                + " w=" + w + " h=" + h + " fps=" + fps + " br=" + br + " cam=" + cam
                + " order=" + order + " paused=" + (paused ? "1" : "0")
                + " minfreemb=" + minFreeMb + " wm=" + (p.getBoolean("watermark", true) ? "1" : "0")
                + sentryArgs(p);
    }

    /** Parking mode settings for the recorder. Camera choices are by mosaic position: front, rear, left, right. */
    static String sentryArgs(SharedPreferences p) {
        java.util.Set<String> cams = p.getStringSet("sentry_cams", null);
        StringBuilder m = new StringBuilder();
        for (String k : new String[]{"front", "rear", "left", "right"}) m.append(cams == null || cams.contains(k) ? '1' : '0');
        String sens = p.getString("sentry_sensitivity", "medium");
        return " sentry=" + (p.getBoolean("sentry_enabled", true) ? "1" : "0")
                + " sens=" + ("low".equals(sens) ? 0 : "high".equals(sens) ? 2 : 1)
                + " scams=" + m
                + " minsoc=" + p.getString("sentry_min_soc", "20").replaceAll("[^0-9]", "")
                + " minv12=" + p.getString("sentry_min_v12", "11.8").replaceAll("[^0-9.]", "")
                + " maxh=" + p.getString("sentry_max_hours", "24").replaceAll("[^0-9]", "")
                + " parkmin=" + p.getString("park_after_min", "5").replaceAll("[^0-9]", "");
    }

    /** Starts the daemon through the car's ADB. Blocking; run off the main thread. */
    public static String launch(Context c, boolean paused, int authWaitMs) throws Exception {
        String apk = c.getApplicationInfo().sourceDir;
        String cp = new File(BMM_JAR).isFile() ? BMM_JAR + ":" + apk : apk;
        // The vehicle process is started too, unless one from this app version already answers.
        String cmd = "mkdir -p " + OUT_DIR + "; " + Autostart.restoreScript(c) + Storage.probeScript(c)
                + "CLASSPATH=" + cp + " nohup app_process /system/bin --nice-name=" + PROCESS_NAME
                + " " + RecorderDaemon.class.getName() + " " + buildArgs(c, paused) + " \"media=$M\""
                + " > " + OUT_DIR + "/daemon.log 2>&1 < /dev/null & "
                + (isCurrent(vehicle()) ? "" : vehicleCmd(c)) + " echo launched";
        String out = new AdbClient(c).shell("127.0.0.1", adbPort(c), cmd, authWaitMs);
        adbLog(c, "launch recorder: " + out);
        Storage.afterLaunch(c, out);
        return out;
    }

    /** True when a STATUS reply comes from a process started from this app version. */
    public static boolean isCurrent(JSONObject st) {
        return st != null && st.optInt("ver", 0) == com.davidt.bydtoolkit.daemon.Proto.VERSION;
    }

    /** Kills both background processes through ADB and checks that they are gone. */
    public static String kill(Context c) throws Exception {
        String cmd = "for n in bydtk_rec bydtk_car; do p=$(pidof $n); [ -n \"$p\" ] && kill $p; done; sleep 1; "
                + "for n in bydtk_rec bydtk_car; do p=$(pidof $n); [ -n \"$p\" ] && kill -9 $p; done; "
                + "echo left: $(pidof bydtk_rec) $(pidof bydtk_car)";
        String out = new AdbClient(c).shell("127.0.0.1", adbPort(c), cmd, 8000);
        adbLog(c, "kill: " + out);
        return out;
    }

    /** Short log of what the car's ADB answered, kept for the diagnostics report. */
    static void adbLog(Context c, String line) {
        try {
            File f = new File(c.getFilesDir(), "adb.log");
            if (f.length() > 200_000) f.delete();
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())
                    + " " + String.valueOf(line).trim() + "\n");
            w.close();
        } catch (Exception ignored) {}
    }

    static File adbLogFile(Context c) { return new File(c.getFilesDir(), "adb.log"); }
}
