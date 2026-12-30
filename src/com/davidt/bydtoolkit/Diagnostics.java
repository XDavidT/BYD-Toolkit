package com.davidt.bydtoolkit;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * "Send diagnostics": gathers logs, status, the vehicle data report and system info into one zip
 * (no videos, no keys), uploads it to the user's R2 bucket under diagnostics/ and shows a link + QR
 * with a short id. Without R2 settings the zip stays on the car and its path is shown.
 */
final class Diagnostics {
    private Diagnostics() {}

    private static final long LOG_TAIL = 1_000_000;

    @SuppressWarnings("deprecation")
    static void run(final Activity a) {
        final ProgressDialog pd = new ProgressDialog(a);
        pd.setMessage(a.getString(R.string.diag_collecting));
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override public void run() {
                File zip = null;
                String id = null, url = null, error = null;
                try {
                    byte[] r = new byte[3];
                    new SecureRandom().nextBytes(r);
                    id = String.format("%02X%02X%02X", r[0], r[1], r[2]);
                    if (Share.configured(a)) {
                        // With a bucket, the report goes straight there and no copy stays in the car,
                        // unless the upload fails: then it is kept in BydToolkit/diagnostics.
                        zip = collect(a, id, a.getCacheDir());
                        a.runOnUiThread(new Runnable() { @Override public void run() { pd.setMessage(a.getString(R.string.diag_uploading)); } });
                        SharedPreferences p = Daemon.prefs(a);
                        R2Client r2 = new R2Client(p.getString("r2_account", ""), p.getString("r2_bucket", ""),
                                p.getString("r2_key_id", ""), p.getString("r2_secret", ""));
                        String key = "diagnostics/" + zip.getName();
                        try {
                            r2.upload(zip, key, "application/zip", null);
                            url = r2.presignGet(key, 604800);
                            zip.delete();
                            zip = null;
                            File[] old = localDir().listFiles();
                            if (old != null) for (File f : old) if (f.getName().startsWith("diag-")) f.delete();
                        } catch (Exception up) {
                            File kept = new File(localDir(), zip.getName());
                            if (!zip.renameTo(kept)) { copy(zip, kept); zip.delete(); }
                            zip = kept;
                            throw up;
                        }
                    } else {
                        zip = collect(a, id, localDir());
                    }
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final File z = zip;
                final String fid = id, link = url, err = error;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { pd.dismiss(); } catch (Exception ignored) {}
                        show(a, z, fid, link, err);
                    }
                });
            }
        }).start();
    }

    private static void show(Activity a, File zip, String id, String url, String err) {
        if (url != null) {
            Share.showLink(a, url, 604800, a.getString(R.string.diag_ready), a.getString(R.string.diag_id, id));
            return;
        }
        String msg;
        if (zip != null && zip.isFile()) {
            msg = a.getString(R.string.diag_id, id) + "\n\n" + a.getString(R.string.diag_saved_local, zip.getAbsolutePath());
            if (err != null) msg += "\n\n" + a.getString(R.string.diag_upload_failed, err);
            else msg += "\n\n" + a.getString(R.string.diag_no_r2);
        } else {
            msg = a.getString(R.string.diag_failed, String.valueOf(err));
        }
        new AlertDialog.Builder(a).setTitle(R.string.diagnostics).setMessage(msg)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private static File localDir() {
        File d = new File(Daemon.OUT_DIR, "diagnostics");
        d.mkdirs();
        return d;
    }

    private static void copy(File from, File to) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(from);
            FileOutputStream out = new FileOutputStream(to);
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            in.close();
            out.close();
        } catch (Exception ignored) {}
    }

    static File collect(Activity a, String id, File dir) throws Exception {
        dir.mkdirs();
        // keep only the last 3 reports in this folder
        File[] old = dir.listFiles(new java.io.FilenameFilter() {
            @Override public boolean accept(File d, String n) { return n.startsWith("diag-"); }
        });
        if (old != null && old.length >= 3) {
            java.util.Arrays.sort(old);
            for (int i = 0; i <= old.length - 3; i++) old[i].delete();
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File out = new File(dir, "diag-" + stamp + "-" + id + ".zip");
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(out));
        try {
            put(z, "summary.txt", summary(a, id));
            put(z, "settings.json", settings(a));
            tail(z, "recorder-daemon.log", new File(Daemon.OUT_DIR, "daemon.log"));
            tail(z, "vehicle-daemon.log", new File(Daemon.OUT_DIR, "vehicle.log"));
            tail(z, "recorder-status.json", new File(Daemon.OUT_DIR, ".status.json"));
            String reportPath = Daemon.OUT_DIR + "/vehicle-report.txt";
            JSONObject rep = Daemon.vehicleReport(reportPath);
            if (rep != null && rep.optBoolean("ok")) tail(z, "vehicle-report.txt", new File(reportPath));
            else put(z, "vehicle-report.txt", "vehicle report not available: " + rep);
            put(z, "recordings.txt", recordings(a));
            put(z, "app-logcat.txt", exec(new String[]{"logcat", "-d", "-t", "3000", "--pid=" + android.os.Process.myPid()}));
            File pl = new File(ParkingFiles.LOG);
            if (pl.isFile() || new File(ParkingFiles.LOG + ".1").isFile()) {
                put(z, "parking-summary.txt", parkingSummary());
                tail(z, "parking.log.1", new File(ParkingFiles.LOG + ".1"));
                tail(z, "parking.log", pl);
            }
            File pm = new File(Daemon.OUT_DIR, "parking-mode.log");
            if (new File(Daemon.OUT_DIR, "parking-mode.log.1").isFile()) tail(z, "parking-mode.log.1", new File(Daemon.OUT_DIR, "parking-mode.log.1"));
            if (pm.isFile()) tail(z, "parking-mode.log", pm);
            File il = new File(Daemon.OUT_DIR, "update/install.log");
            if (il.isFile()) tail(z, "update-install.log", il);
            for (String n : new String[]{Autostart.DIFF, Autostart.SNAP_A, Autostart.SNAP_B}) {
                File f = new File(Autostart.dir(), n);
                if (f.isFile()) tail(z, "autostart/" + n, f);
            }
            File rl = new File(Autostart.RESTORE_LOG);
            if (rl.isFile()) tail(z, "autostart/restore.log", rl);
            put(z, "autostart/now.txt", Autostart.summary(a) + "\n\n" + safeSnapshot(a));
            File adb = Daemon.adbLogFile(a);
            if (adb.isFile()) tail(z, "adb.log", adb);
            File[] crashes = CrashLog.dir(a).listFiles();
            if (crashes != null) for (File c : crashes) tail(z, "crashes/" + c.getName(), c);
            put(z, "system-shell.txt", shellInfo(a));
        } finally {
            z.close();
        }
        out.setReadable(true, false);
        return out;
    }

    private static String summary(Activity a, String id) {
        StringBuilder s = new StringBuilder();
        s.append("BYD Toolkit diagnostics ").append(id).append('\n');
        s.append("time: ").append(new Date()).append('\n');
        try {
            s.append("app: ").append(a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName).append('\n');
        } catch (Exception ignored) {}
        s.append("android: ").append(Build.VERSION.RELEASE).append(" sdk ").append(Build.VERSION.SDK_INT).append('\n');
        s.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" / ")
                .append(Build.PRODUCT).append(" / ").append(Build.DEVICE).append(" / ").append(Build.HARDWARE).append('\n');
        s.append("build: ").append(Build.DISPLAY).append('\n');
        s.append("fingerprint: ").append(Build.FINGERPRINT).append('\n');
        long[] st = Daemon.storage(a);
        s.append("storage: total ").append(Ui.gb(st[0])).append(", free ").append(Ui.gb(st[1]))
                .append(", recordings ").append(Ui.gb(Daemon.recordingsBytes(a))).append('\n');
        android.content.SharedPreferences sp = Daemon.prefs(a);
        s.append("clip volume chosen: ").append(Storage.selected(a)).append(", clips in: ").append(Storage.mediaDir(a))
                .append(", warn: ").append(sp.getString(Storage.PREF_WARN, "")).append(", probe: ")
                .append(sp.getString(Storage.PREF_PROBE, "")).append('\n');
        for (Storage.Vol v : Storage.volumes(a)) {
            s.append("volume: ").append(v.id).append(" '").append(v.label).append("' ").append(v.root)
                    .append(" total ").append(Ui.gb(v.total)).append(" free ").append(Ui.gb(v.free)).append('\n');
        }
        s.append("recorder state: ").append(RecorderService.lastState).append('\n');
        s.append("recorder error: ").append(RecorderService.lastError).append('\n');
        s.append("recorder status: ").append(RecorderService.lastStatus).append('\n');
        s.append("recorder status now: ").append(Daemon.status()).append('\n');
        s.append("vehicle now: ").append(Daemon.vehicle()).append('\n');
        s.append("accelerometer: ").append(RecorderService.hasAccelerometer).append(", gps active: ")
                .append(RecorderService.gpsActive).append(", last fix ms ago: ")
                .append(RecorderService.lastFixMs == 0 ? "never" : String.valueOf(System.currentTimeMillis() - RecorderService.lastFixMs)).append('\n');
        s.append("overlay allowed: ").append(android.provider.Settings.canDrawOverlays(a)).append('\n');
        s.append("daemon protocol: ").append(com.davidt.bydtoolkit.daemon.Proto.VERSION)
                .append(", storage low: ").append(Daemon.storageLow(a)).append('\n');
        s.append("bmmcamera.jar: ").append(new File("/system/framework/bmmcamera.jar").isFile()).append('\n');
        return s.toString();
    }

    /** How long the unit kept running after each ignition off, and where it slept. */
    static String parkingSummary() {
        java.util.List<String> lines = new java.util.ArrayList<String>();
        for (String name : new String[]{ParkingFiles.LOG + ".1", ParkingFiles.LOG}) {
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(name));
                String l;
                while ((l = r.readLine()) != null) lines.add(l);
                r.close();
            } catch (Exception ignored) {}
        }
        StringBuilder out = new StringBuilder("Parking wake test summary\n");
        String offStart = null, lastOff = null;
        int offLines = 0, sleeps = 0;
        long maxGap = 0;
        for (String l : lines) {
            if (l.length() < 19) continue;
            String t = l.substring(0, 19);
            boolean off = l.contains("acc=off");
            long gw = field(l, "gapWall="), gu = field(l, "gapUp=");
            if (off) {
                if (offStart == null) { offStart = t; offLines = 0; sleeps = 0; maxGap = 0; }
                lastOff = t;
                offLines++;
                if (gw > maxGap) maxGap = gw;
                if (gw >= 0 && gu >= 0 && gw - gu > 30) sleeps++;
            } else if (offStart != null) {
                out.append(String.format(Locale.US, "ignition off %s: last line while off %s (%d lines, longest gap %ds, %d sleep gaps)%n",
                        offStart, lastOff, offLines, maxGap, sleeps));
                offStart = null;
            }
        }
        if (offStart != null) {
            out.append(String.format(Locale.US, "ignition off %s: last line while off %s (%d lines, longest gap %ds, %d sleep gaps), then the log ends%n",
                    offStart, lastOff, offLines, maxGap, sleeps));
        }
        if (lines.isEmpty()) out.append("no log yet\n");
        out.append("(a sleep gap = wall-clock gap more than 30 s longer than the uptime gap: the CPU was suspended)\n");
        return out.toString();
    }

    private static long field(String line, String key) {
        int i = line.indexOf(key);
        if (i < 0) return -1;
        int j = i + key.length(), k = j;
        while (k < line.length() && Character.isDigit(line.charAt(k))) k++;
        try { return Long.parseLong(line.substring(j, k)); } catch (Exception e) { return -1; }
    }

    /** All settings, with keys and tokens replaced. */
    private static String settings(Activity a) throws Exception {
        Map<String, ?> all = new TreeMap<String, Object>(Daemon.prefs(a).getAll());
        JSONObject j = new JSONObject();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k.equals("r2_secret") || k.equals("r2_key_id") || k.equals("_token")) {
                v = v == null || String.valueOf(v).isEmpty() ? "(empty)" : "(set, hidden)";
            } else if (k.equals("r2_account") && v != null && String.valueOf(v).length() > 4) {
                v = String.valueOf(v).substring(0, 4) + "…";
            }
            j.put(k, String.valueOf(v));
        }
        return j.toString(2);
    }

    /** File names and sizes only, no video content. */
    private static String recordings(Activity a) {
        StringBuilder s = new StringBuilder();
        for (String root : Storage.roots(a))
        for (String folder : new String[]{"Recordings", "Events", "Saved"}) {
            java.util.List<File> files = new java.util.ArrayList<File>();
            list(new File(root, folder), files);
            s.append(root).append('/');
            java.util.Collections.sort(files);
            s.append(folder).append(": ").append(files.size()).append(" files\n");
            int from = Math.max(0, files.size() - 40);
            for (int i = from; i < files.size(); i++) {
                File f = files.get(i);
                s.append("  ").append(f.getName()).append("  ").append(f.length() / 1024).append(" KB\n");
            }
        }
        return s.toString();
    }

    private static void list(File d, java.util.List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) list(f, out);
            else if (f.getName().endsWith(".mp4")) out.add(f);
        }
    }

    private static String safeSnapshot(Activity a) {
        try { return Autostart.snapshot(a); } catch (Exception e) { return "snapshot failed: " + e; }
    }

    /** Extra facts only the shell user can see: our processes, camera/BYD log lines, properties. */
    private static String shellInfo(Activity a) {
        String cmd = "echo '== processes'; ps -A -o PID,USER,NAME,ARGS | grep -i -E 'bydtk|magic|omycar|cameraserver|bmm' | grep -v grep; "
                + "echo '== props'; getprop | grep -i -E 'ro.product|ro.build.version|vehicle|byd|dilink|persist.sys.timezone' | head -80; "
                + "echo '== storage'; df -h /sdcard /data /storage/* 2>/dev/null; ls -la /storage /mnt/media_rw 2>&1; id; "
                + "echo '== biggest folders'; du -sk /sdcard/* /sdcard/Android/data/* /sdcard/Android/media/* 2>/dev/null | sort -n | tail -25; "
                + "echo '== log'; logcat -d -t 6000 2>/dev/null | grep -i -E 'bydtk|bydtoolkit|AVMCamera|bmmcamera|BmmCamera|bydauto|BYDAuto|MediaCodec|MPEG4Writer' | tail -1500";
        try {
            return new AdbClient(a).shell("127.0.0.1", Daemon.adbPort(a), cmd, 10_000);
        } catch (Exception e) {
            return "shell info unavailable: " + e;
        }
    }

    private static String exec(String[] cmd) {
        try {
            Process p = Runtime.getRuntime().exec(cmd);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            java.io.InputStream in = p.getInputStream();
            while ((n = in.read(buf)) > 0 && o.size() < 2_000_000) o.write(buf, 0, n);
            p.destroy();
            return o.toString("UTF-8");
        } catch (Exception e) {
            return "unavailable: " + e;
        }
    }

    private static void put(ZipOutputStream z, String name, String text) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        z.write((text == null ? "" : text).getBytes("UTF-8"));
        z.closeEntry();
    }

    /** Adds the last ~1 MB of a file, or a note when it's missing. */
    private static void tail(ZipOutputStream z, String name, File f) throws Exception {
        if (!f.isFile()) {
            put(z, name, "(missing: " + f.getAbsolutePath() + ")");
            return;
        }
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            long start = Math.max(0, r.length() - LOG_TAIL);
            r.seek(start);
            byte[] buf = new byte[(int) (r.length() - start)];
            r.readFully(buf);
            z.putNextEntry(new ZipEntry(name));
            z.write(buf);
            z.closeEntry();
        } finally {
            r.close();
        }
    }
}
