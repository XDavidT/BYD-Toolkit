package com.davidt.bydtoolkit;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;

/**
 * Updates from the public GitHub repo: reads the latest release, downloads its APK, checks that it
 * is BYD Toolkit, newer, and signed with the same key as the installed app, then installs it
 * through the car's ADB shell. After the install the new version replaces the background
 * processes by itself (see Daemon.isCurrent).
 */
final class Updater {
    private Updater() {}

    static final String REPO = "XDavidT/BYD-Toolkit";
    private static final String LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final long AUTO_INTERVAL_MS = 6L * 3600 * 1000;
    private static volatile boolean running;

    /** Result for the settings screen. */
    static final class Result {
        final String message; final boolean installing;
        Result(String m, boolean i) { message = m; installing = i; }
    }

    /** Called on service start and on ignition: checks at most every 6 hours when enabled. */
    static void autoCheck(Context c) {
        SharedPreferences p = Daemon.prefs(c);
        if (!p.getBoolean("auto_update", true)) return;
        long last = p.getLong("_update_check_ms", 0);
        if (System.currentTimeMillis() - last < AUTO_INTERVAL_MS) return;
        p.edit().putLong("_update_check_ms", System.currentTimeMillis()).apply();
        try { check(c, true); } catch (Exception e) { log(c, "auto check failed: " + e); }
    }

    /** Blocking. With install=true, a newer verified APK is installed right away. */
    static Result check(Context c, boolean install) throws Exception {
        if (running) return new Result(c.getString(R.string.update_busy), false);
        running = true;
        try {
            JSONObject rel = new JSONObject(get(LATEST));
            String tag = rel.optString("tag_name", "");
            String mine = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            if (compare(tag, mine) <= 0) {
                log(c, "up to date (" + mine + ", latest " + tag + ")");
                return new Result(c.getString(R.string.update_none, mine), false);
            }
            String url = null;
            JSONArray assets = rel.optJSONArray("assets");
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); break; }
            }
            if (url == null || !url.startsWith("https://github.com/" + REPO + "/releases/download/")) {
                log(c, "release " + tag + " has no APK");
                return new Result(c.getString(R.string.update_no_apk, tag), false);
            }
            if (!install) return new Result(c.getString(R.string.update_available, tag), false);

            File dir = new File(Daemon.OUT_DIR, "update");
            dir.mkdirs();
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) if (f.getName().endsWith(".apk")) f.delete();
            File apk = new File(dir, "BydToolkit-" + tag.replaceAll("[^0-9A-Za-z.]", "") + ".apk");
            download(url, apk);
            String bad = verify(c, apk);
            if (bad != null) {
                apk.delete();
                log(c, "rejected " + tag + ": " + bad);
                return new Result(c.getString(R.string.update_rejected, bad), false);
            }
            apk.setReadable(true, false);
            // Install the way adb itself does: copy to the shell's own temp folder, then pm install,
            // and wait for the answer. On success Android stops this app and starts the new version,
            // so this call may never return; on failure we get pm's reason and show it.
            String tmp = "/data/local/tmp/bydtk-update.apk";
            String log = Daemon.OUT_DIR + "/update/install.log";
            // pm hands its output to the system's package service. Given a file on /sdcard the service
            // may not write to it and the whole call fails with "Failed transaction", so pm writes into
            // a pipe. If the install still fails that way, it is tried once more with the APK streamed.
            String tlog = "/data/local/tmp/bydtk-install.log";
            String cmd = Autostart.afterInstallScript(c) + "cp \"" + apk.getAbsolutePath() + "\" " + tmp + " && chmod 644 " + tmp
                    + " && { pm install -r " + tmp + " 2>&1 | cat > " + tlog + "; }; "
                    + "if grep -q -i 'failed transaction' " + tlog + "; then "
                    + "echo '-- retry: streamed' >> " + tlog + "; "
                    + "cat " + tmp + " | pm install -r -S $(stat -c %s " + tmp + ") 2>&1 | cat >> " + tlog + "; "
                    + "fi; "
                    + "cat " + tlog + "; cat " + tlog + " > " + log + "; rm -f " + tmp;
            log(c, "installing " + tag);
            String out;
            try {
                out = new AdbClient(c).shell("127.0.0.1", Daemon.adbPort(c), cmd, 30_000, 180_000);
            } catch (Exception e) {
                out = "adb: " + e.getMessage();
            }
            out = out == null ? "" : out.trim();
            log(c, "install " + tag + ": " + out);
            if (!out.contains("Success")) {
                String reason = out.isEmpty() ? "no answer from pm" : out.replace("\n", " ");
                if (reason.length() > 200) reason = reason.substring(0, 200);
                return new Result(c.getString(R.string.update_install_failed, tag, reason, apk.getAbsolutePath()), false);
            }
            return new Result(c.getString(R.string.update_installing, tag), true);
        } finally {
            running = false;
        }
    }

    /** Null when the APK is BYD Toolkit, newer than this one, and signed with this app's key. */
    private static String verify(Context c, File apk) throws Exception {
        PackageManager pm = c.getPackageManager();
        PackageInfo theirs = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
        if (theirs == null) return "not an app";
        if (!c.getPackageName().equals(theirs.packageName)) return "different app";
        PackageInfo mine = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
        if (theirs.versionCode <= mine.versionCode) return "not newer";
        if (!sameSigners(theirs.signatures, mine.signatures)) return "different signature";
        return null;
    }

    private static boolean sameSigners(Signature[] a, Signature[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) return false;
        String[] x = new String[a.length], y = new String[b.length];
        for (int i = 0; i < a.length; i++) { x[i] = a[i].toCharsString(); y[i] = b[i].toCharsString(); }
        Arrays.sort(x);
        Arrays.sort(y);
        return Arrays.equals(x, y);
    }

    /** Compares "v1.5.0"-style versions. */
    static int compare(String a, String b) {
        int[] x = parts(a), y = parts(b);
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
        return 0;
    }

    private static int[] parts(String v) {
        int[] r = new int[3];
        String[] s = v.replaceAll("^[^0-9]*", "").split("[^0-9]+");
        for (int i = 0; i < 3 && i < s.length; i++) {
            try { r[i] = Integer.parseInt(s[i]); } catch (Exception ignored) {}
        }
        return r;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15_000);
        h.setReadTimeout(20_000);
        h.setRequestProperty("Accept", "application/vnd.github+json");
        h.setRequestProperty("User-Agent", "BYD-Toolkit");
        int code = h.getResponseCode();
        if (code == 404) throw new Exception("no release published yet");
        if (code != 200) throw new Exception("GitHub answered " + code);
        InputStream in = h.getInputStream();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toString("UTF-8");
    }

    private static void download(String url, File to) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15_000);
        h.setReadTimeout(30_000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "BYD-Toolkit");
        if (h.getResponseCode() != 200) throw new Exception("download answered " + h.getResponseCode());
        InputStream in = h.getInputStream();
        FileOutputStream out = new FileOutputStream(to);
        byte[] b = new byte[65536];
        int n;
        long total = 0;
        while ((n = in.read(b)) > 0) {
            out.write(b, 0, n);
            total += n;
            if (total > 100L * 1048576L) { out.close(); in.close(); throw new Exception("file too large"); }
        }
        out.close();
        in.close();
    }

    static void log(Context c, String s) { Daemon.adbLog(c, "update: " + s); }
}
