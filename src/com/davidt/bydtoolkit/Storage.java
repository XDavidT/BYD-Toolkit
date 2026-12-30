package com.davidt.bydtoolkit;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Where clips are saved: the car's internal storage (default) or a removable card.
 * Logs, status and settings files always stay in {@link Daemon#OUT_DIR} on internal storage.
 */
public final class Storage {

    /** Preference: "internal" or the root path of a removable volume, e.g. /storage/1234-ABCD. */
    public static final String PREF = "storage_volume";
    public static final String INTERNAL = "internal";
    /** Folder the recorder actually used at its last start, and why it fell back if it did. */
    static final String PREF_MEDIA = "_media_dir";
    static final String PREF_WARN = "_media_warn";
    static final String PREF_PROBE = "_media_probe";

    private Storage() {}

    public static final class Vol {
        public String id;       // "internal" or root path
        public String root;     // filesystem root
        public String label;
        public boolean removable;
        public long total, free;
    }

    private static final String SAFE = "[A-Za-z0-9/_.\\-]+";

    /** Internal storage first, then every mounted removable volume (SD card, USB). */
    public static List<Vol> volumes(Context c) {
        List<Vol> out = new ArrayList<Vol>();
        Vol in = new Vol();
        in.id = INTERNAL;
        in.root = "/sdcard";
        in.label = c.getString(R.string.vol_internal);
        stats(in);
        out.add(in);
        StorageManager sm = (StorageManager) c.getSystemService(Context.STORAGE_SERVICE);
        File[] dirs = null;
        try { dirs = c.getExternalFilesDirs(null); } catch (Exception ignored) {}
        if (dirs != null) {
            for (int i = 1; i < dirs.length; i++) {
                File d = dirs[i];
                if (d == null) continue;
                String p = d.getAbsolutePath();
                int k = p.indexOf("/Android/data/");
                if (k <= 0) continue;
                try {
                    if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(d))) continue;
                } catch (Exception ignored) {}
                Vol v = new Vol();
                v.root = p.substring(0, k);
                v.id = v.root;
                v.removable = true;
                try { // API 24 StorageManager.getStorageVolume(File).getDescription(Context), by reflection
                    Object sv = sm.getClass().getMethod("getStorageVolume", File.class).invoke(sm, d);
                    if (sv != null) v.label = (String) sv.getClass().getMethod("getDescription", Context.class).invoke(sv, c);
                } catch (Exception ignored) {}
                add(out, v, c);
            }
        }
        // Some head units mount cards without telling apps; list readable /storage folders too.
        File[] st = new File("/storage").listFiles();
        if (st != null) {
            for (File f : st) {
                String n = f.getName();
                if (n.equals("emulated") || n.equals("self") || !f.isDirectory() || !f.canRead()) continue;
                Vol v = new Vol();
                v.root = f.getAbsolutePath();
                v.id = v.root;
                v.removable = true;
                add(out, v, c);
            }
        }
        return out;
    }

    private static void add(List<Vol> out, Vol v, Context c) {
        if (!v.root.matches(SAFE)) return;
        for (Vol o : out) if (o.root.equals(v.root)) return;
        if (v.label == null || v.label.isEmpty()) v.label = c.getString(R.string.vol_sd);
        stats(v);
        if (v.total <= 0) return;
        out.add(v);
    }

    private static void stats(Vol v) {
        try {
            StatFs fs = new StatFs(v.root);
            v.total = fs.getTotalBytes();
            v.free = fs.getAvailableBytes();
        } catch (Exception ignored) {}
    }

    public static String selected(Context c) {
        return Daemon.prefs(c).getString(PREF, INTERNAL);
    }

    public static Vol find(Context c, String id) {
        for (Vol v : volumes(c)) if (v.id.equals(id)) return v;
        return null;
    }

    /** Folder clips are in now: the chosen card's folder when the recorder could use it, else internal. */
    public static String mediaDir(Context c) {
        if (INTERNAL.equals(selected(c))) return Daemon.OUT_DIR;
        String m = Daemon.prefs(c).getString(PREF_MEDIA, null);
        if (m == null || m.isEmpty() || !new File(m).isDirectory()) return Daemon.OUT_DIR;
        return m;
    }

    /** All clip roots to show and count: the current one plus internal (older clips stay there). */
    public static List<String> roots(Context c) {
        List<String> r = new ArrayList<String>();
        String m = mediaDir(c);
        r.add(m);
        if (!m.equals(Daemon.OUT_DIR)) r.add(Daemon.OUT_DIR);
        return r;
    }

    /** Short warning when a card was chosen but clips go to internal storage, or "" when all is fine. */
    public static String warning(Context c) {
        if (INTERNAL.equals(selected(c))) return "";
        String w = Daemon.prefs(c).getString(PREF_WARN, "");
        if ("missing".equals(w)) return c.getString(R.string.vol_warn_missing);
        if ("not_writable".equals(w)) return c.getString(R.string.vol_warn_not_writable);
        if (!w.isEmpty()) return w;
        if (find(c, selected(c)) == null) return c.getString(R.string.vol_warn_missing);
        return "";
    }

    /**
     * Shell lines that pick the clip folder at recorder start. They set $M to a folder the
     * shell user can write and print it as "media=...". Returns "" when internal is chosen.
     */
    static String probeScript(Context c) {
        SharedPreferences p = Daemon.prefs(c);
        String sel = selected(c);
        if (INTERNAL.equals(sel)) {
            p.edit().putString(PREF_MEDIA, Daemon.OUT_DIR).putString(PREF_WARN, "").apply();
            return "M=" + Daemon.OUT_DIR + "; ";
        }
        Vol v = find(c, sel);
        if (v == null) {
            p.edit().putString(PREF_MEDIA, Daemon.OUT_DIR).putString(PREF_WARN, "missing").apply();
            return "M=" + Daemon.OUT_DIR + "; ";
        }
        String a = v.root + "/BydToolkit";
        String b = v.root + "/Android/data/" + c.getPackageName() + "/files/BydToolkit";
        new File(b).mkdirs(); // the app may create its own folder on the card
        // The card root is used only when both this app (gallery: save/delete) and the recorder can write it.
        boolean appA = appCanWrite(a);
        StringBuilder s = new StringBuilder("M=" + Daemon.OUT_DIR + "; W=; ");
        if (appA) s.append(test("'" + a + "'")).append(" && M='").append(a).append("' && W=1; ");
        s.append("[ -z \"$W\" ] && ").append(test("'" + b + "'")).append(" && M='").append(b).append("' && W=1; ");
        s.append("echo media=$M appA=").append(appA ? 1 : 0).append("; ");
        return s.toString();
    }

    private static String test(String d) {
        return "( mkdir -p " + d + " && touch " + d + "/.w && rm -f " + d + "/.w ) 2>/dev/null";
    }

    private static boolean appCanWrite(String dir) {
        try {
            File d = new File(dir);
            d.mkdirs();
            File t = new File(d, ".app_write_test");
            FileOutputStream os = new FileOutputStream(t);
            os.write(1);
            os.close();
            return t.delete();
        } catch (Exception e) {
            return false;
        }
    }

    /** Reads "media=..." from the launch output and remembers where clips go. */
    static void afterLaunch(Context c, String out) {
        if (INTERNAL.equals(selected(c)) || out == null) return;
        SharedPreferences p = Daemon.prefs(c);
        for (String line : out.split("\n")) {
            line = line.trim();
            if (!line.startsWith("media=")) continue;
            String m = line.substring(6).split(" ")[0];
            p.edit().putString(PREF_PROBE, line)
                    .putString(PREF_MEDIA, m)
                    .putString(PREF_WARN, m.equals(Daemon.OUT_DIR) ? "not_writable" : "").apply();
            return;
        }
    }

    /** The recorder reports the folder it really used; trust it over the launch probe. */
    static void fromStatus(Context c, org.json.JSONObject st) {
        if (st == null || INTERNAL.equals(selected(c))) return;
        String m = st.optString("media", "");
        if (m.isEmpty()) return;
        SharedPreferences p = Daemon.prefs(c);
        if (m.equals(p.getString(PREF_MEDIA, "")) && !st.optBoolean("mediaFallback", false)) return;
        boolean bad = st.optBoolean("mediaFallback", false) || m.equals(Daemon.OUT_DIR);
        p.edit().putString(PREF_MEDIA, m).putString(PREF_WARN, bad ? "not_writable" : "").apply();
    }

    /** Clip root a recording belongs to (parent of its Recordings/Saved/Events folder). */
    static File rootOf(File f) {
        File d = f.getParentFile();
        while (d != null) {
            String n = d.getName();
            if (n.equals("Recordings") || n.equals("Saved") || n.equals("Events")) return d.getParentFile();
            d = d.getParentFile();
        }
        return new File(Daemon.OUT_DIR);
    }
}
