package com.davidt.bydtoolkit;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Keeps BYD's "start with the car" permission for this app across updates.
 *
 * Where BYD stores that switch is not documented. A two-step helper takes a snapshot of Android
 * settings, app-ops and package state with the switch blocked and again with it allowed, keeps the
 * difference as restore rules, and the rules are re-applied by the shell user after every
 * self-update and at every recorder start.
 */
public final class Autostart {

    static final String PREF_RULES = "_autostart_rules";
    static final String SNAP_A = "autostart-blocked.txt";
    static final String SNAP_B = "autostart-allowed.txt";
    static final String DIFF = "autostart-diff.txt";
    static final String RESTORE_LOG = Daemon.OUT_DIR + "/autostart-restore.log";
    static final String RESTORE_SH = "/data/local/tmp/bydtk_restore.sh";

    private Autostart() {}

    static File dir() {
        File d = new File(Daemon.OUT_DIR, "autostart");
        d.mkdirs();
        return d;
    }

    private static String snapshotCmd(Context c) {
        String p = c.getPackageName();
        return "echo '##system'; settings list system; "
                + "echo '##secure'; settings list secure; "
                + "echo '##global'; settings list global; "
                + "echo '##appops'; appops get " + p + "; "
                + "echo '##package'; dumpsys package " + p + " | grep -i -E 'enabled|stopped|disabled|hidden|suspended|installed=|flags=|pkgFlags|privateFlags'; "
                + "echo '##disabled-packages'; pm list packages -d; "
                + "echo '##deviceidle'; dumpsys deviceidle whitelist 2>/dev/null; "
                + "echo '##byd-packages'; pm list packages | grep -i -E 'byd|launcher|manager|boot|start|safe|guard'; "
                + "echo '##end'";
    }

    static String snapshot(Context c) throws Exception {
        return new AdbClient(c).shell("127.0.0.1", Daemon.adbPort(c), snapshotCmd(c), 10_000, 60_000);
    }

    /** section -> (line key -> full line) */
    static Map<String, Map<String, String>> parse(String snap) {
        Map<String, Map<String, String>> out = new LinkedHashMap<String, Map<String, String>>();
        Map<String, String> cur = null;
        String curName = "";
        for (String raw : snap.split("\n")) {
            String line = raw.replace("\r", "");
            if (line.startsWith("##")) {
                cur = new LinkedHashMap<String, String>();
                curName = line.substring(2).trim();
                out.put(curName, cur);
                continue;
            }
            if (cur == null || line.trim().isEmpty()) continue;
            String t = line.trim();
            // app-ops lines carry "time=+5m ago" that changes by itself; keep "OP: mode" only
            if (curName.equals("appops") && t.indexOf(';') > 0) t = t.substring(0, t.indexOf(';')).trim();
            String key;
            int eq = t.indexOf('=');
            int colon = t.indexOf(':');
            if (eq > 0 && (colon < 0 || eq < colon)) key = t.substring(0, eq);
            else if (colon > 0) key = t.substring(0, colon);
            else key = t;
            if (cur.containsKey(key)) key = key + "#" + cur.size();
            cur.put(key, t);
        }
        return out;
    }

    static final class Diff {
        final StringBuilder text = new StringBuilder();
        final JSONArray rules = new JSONArray();
        int changes;
    }

    static Diff diff(Context c, String blocked, String allowed) throws Exception {
        String pkg = c.getPackageName();
        Map<String, Map<String, String>> a = parse(blocked), b = parse(allowed);
        Diff d = new Diff();
        for (String sec : b.keySet()) {
            Map<String, String> sa = a.containsKey(sec) ? a.get(sec) : new LinkedHashMap<String, String>();
            Map<String, String> sb = b.get(sec);
            List<String> keys = new ArrayList<String>(sa.keySet());
            for (String k : sb.keySet()) if (!keys.contains(k)) keys.add(k);
            for (String k : keys) {
                String la = sa.get(k), lb = sb.get(k);
                if (la != null && la.equals(lb)) continue;
                d.changes++;
                d.text.append('[').append(sec).append("] ").append(k).append("\n  blocked: ").append(la)
                        .append("\n  allowed: ").append(lb).append('\n');
                JSONObject r = rule(sec, k, la, lb, pkg);
                if (r != null) d.rules.put(r);
            }
        }
        return d;
    }

    private static String value(String line) {
        if (line == null) return null;
        int i = line.indexOf('=');
        return i < 0 ? null : line.substring(i + 1);
    }

    private static JSONObject rule(String sec, String key, String la, String lb, String pkg) throws Exception {
        boolean settings = sec.equals("system") || sec.equals("secure") || sec.equals("global");
        if (settings) {
            if (key.contains("#") || !key.matches("[A-Za-z0-9_.:\\-]+")) return null;
            String va = value(la), vb = value(lb);
            // Only keys that look like an app start list or name this app; other settings change by themselves.
            boolean mentions = (va != null && va.contains(pkg)) || (vb != null && vb.contains(pkg));
            if (!mentions && !key.toLowerCase(Locale.US).matches(".*(auto|start|boot|white|black|forbid|allow|launch|self|disable|byd).*")) return null;
            JSONObject r = new JSONObject().put("t", "settings").put("ns", sec).put("key", key);
            boolean inA = va != null && tokens(va).contains(pkg), inB = vb != null && tokens(vb).contains(pkg);
            if (inA != inB && va != null && vb != null) {
                r.put("op", inB ? "add" : "remove").put("sep", sep(inB ? vb : va));
            } else if (vb == null) {
                r.put("op", "delete");
            } else {
                if (vb.contains("'") || vb.length() > 2000) return null;
                r.put("op", "set").put("value", vb);
            }
            return r;
        }
        if (sec.equals("appops") && lb != null) {
            // "RUN_IN_BACKGROUND: allow; time=..." -> op and mode
            int colon = lb.indexOf(':');
            if (colon <= 0) return null;
            String op = lb.substring(0, colon).trim();
            String mode = lb.substring(colon + 1).trim().split("[;\\s]")[0];
            if (!op.matches("[A-Z_0-9]+") || !mode.matches("[a-z_]+")) return null;
            return new JSONObject().put("t", "appops").put("op", op).put("mode", mode);
        }
        if (sec.equals("disabled-packages") && key.equals("package:" + pkg) && la != null && lb == null) {
            return new JSONObject().put("t", "enable");
        }
        return null;
    }

    private static List<String> tokens(String v) {
        List<String> t = new ArrayList<String>();
        for (String s : v.split("[,;| ]")) if (!s.isEmpty()) t.add(s.trim());
        return t;
    }

    private static String sep(String v) {
        for (String s : new String[]{",", ";", "|", " "}) if (v.contains(s)) return s;
        return ",";
    }

    /** Shell lines that put every learned switch back to "allowed". Empty when nothing was learned. */
    static String restoreScript(Context c) {
        String pkg = c.getPackageName();
        StringBuilder s = new StringBuilder();
        try {
            JSONArray rules = new JSONArray(Daemon.prefs(c).getString(PREF_RULES, "[]"));
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.getJSONObject(i);
                String t = r.optString("t");
                if (t.equals("settings")) {
                    String ns = r.getString("ns"), key = r.getString("key"), op = r.getString("op");
                    if (op.equals("set")) s.append("settings put ").append(ns).append(' ').append(key).append(" '").append(r.getString("value")).append("'; ");
                    else if (op.equals("delete")) s.append("settings delete ").append(ns).append(' ').append(key).append("; ");
                    else {
                        String sp = r.optString("sep", ",");
                        String q = sp; // a plain "|" is literal in sed's basic regex
                        s.append("v=$(settings get ").append(ns).append(' ').append(key).append("); ");
                        if (op.equals("add")) {
                            s.append("case \"").append(sp).append("$v").append(sp).append("\" in *\"").append(sp).append(pkg).append(sp)
                                    .append("\"*) ;; *) if [ -z \"$v\" ] || [ \"$v\" = null ]; then settings put ").append(ns).append(' ').append(key)
                                    .append(" '").append(pkg).append("'; else settings put ").append(ns).append(' ').append(key)
                                    .append(" \"$v").append(sp).append(pkg).append("\"; fi ;; esac; ");
                        } else {
                            s.append("n=$(echo \"").append(sp).append("$v").append(sp).append("\" | sed \"s/").append(q).append(pkg.replace(".", "\\.")).append(q)
                                    .append("/").append(q).append("/g; s/^").append(q).append("//; s/").append(q).append("$//\"); ")
                                    .append("[ \"$n\" != \"$v\" ] && settings put ").append(ns).append(' ').append(key).append(" \"$n\"; ");
                        }
                    }
                } else if (t.equals("appops")) {
                    s.append("appops set ").append(pkg).append(' ').append(r.getString("op")).append(' ').append(r.getString("mode")).append("; ");
                } else if (t.equals("enable")) {
                    s.append("pm enable ").append(pkg).append(" >/dev/null; ");
                }
            }
        } catch (Exception ignored) {}
        if (s.length() == 0) return "";
        // settings/appops/pm pass their output files to system services, which may not write to /sdcard
        // ("Failed transaction"), so they log to the shell's temp folder; a copy goes to /sdcard.
        String tl = "/data/local/tmp/bydtk-autostart.log";
        return "{ " + s + "echo \"$(date '+%m-%d %H:%M:%S') restored autostart\"; } 2>&1 | cat >> " + tl + "; "
                + "tail -n 200 " + tl + " > " + RESTORE_LOG + "; ";
    }

    /**
     * Shell lines, run just before pm install, that leave a detached helper behind: it waits for
     * the new version, then re-applies the rules a few times (BYD resets the switch shortly after
     * an install). Empty when nothing was learned.
     */
    static String afterInstallScript(Context c) {
        String r = restoreScript(c);
        if (r.isEmpty()) return "";
        String body = "for i in 1 2 3 4 5 6 7 8; do sleep 8; " + r + "done";
        return "echo '" + body.replace("'", "'\\''") + "' > " + RESTORE_SH + "; "
                + "if command -v setsid >/dev/null; then setsid nohup sh " + RESTORE_SH + " >/dev/null 2>&1 < /dev/null & "
                + "else nohup sh " + RESTORE_SH + " >/dev/null 2>&1 < /dev/null & fi; ";
    }

    // ------------------------------------------------------------------ helper dialog

    static void startHelper(final Activity a) {
        new AlertDialog.Builder(a).setTitle(R.string.as_title).setMessage(R.string.as_step1)
                .setCancelable(false)
                .setPositiveButton(R.string.as_next, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { take(a, true, null); }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private static void take(final Activity a, final boolean first, final String blocked) {
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(a);
        pd.setMessage(a.getString(R.string.as_reading));
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override public void run() {
                String snap = null, err = null;
                try { snap = snapshot(a); } catch (Exception e) { err = String.valueOf(e.getMessage()); }
                final String s = snap, e = err;
                String msg = null;
                if (s != null && !first) {
                    try { msg = finish(a, blocked, s); } catch (Exception ex) { msg = a.getString(R.string.as_failed, String.valueOf(ex.getMessage())); }
                }
                final String m = msg;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { pd.dismiss(); } catch (Exception ignored) {}
                        if (s == null || !s.contains("##end")) {
                            new AlertDialog.Builder(a).setTitle(R.string.as_title)
                                    .setMessage(a.getString(R.string.as_failed, e == null ? "no answer" : e))
                                    .setPositiveButton(android.R.string.ok, null).show();
                        } else if (first) {
                            write(SNAP_A, s);
                            new AlertDialog.Builder(a).setTitle(R.string.as_title).setMessage(R.string.as_step2)
                                    .setCancelable(false)
                                    .setPositiveButton(R.string.as_done, new DialogInterface.OnClickListener() {
                                        @Override public void onClick(DialogInterface d, int w) { take(a, false, s); }
                                    })
                                    .setNegativeButton(android.R.string.cancel, null).show();
                        } else {
                            new AlertDialog.Builder(a).setTitle(R.string.as_title).setMessage(m)
                                    .setPositiveButton(android.R.string.ok, null).show();
                        }
                    }
                });
            }
        }).start();
    }

    private static String finish(Activity a, String blocked, String allowed) throws Exception {
        write(SNAP_B, allowed);
        Diff d = diff(a, blocked, allowed);
        String head = "BYD autostart helper " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                + "\nchanges: " + d.changes + "\nrules: " + d.rules.toString(2) + "\n\n";
        write(DIFF, head + d.text);
        if (d.rules.length() > 0) {
            Daemon.prefs(a).edit().putString(PREF_RULES, d.rules.toString()).apply();
            return a.getString(R.string.as_found, d.rules.length());
        }
        return a.getString(d.changes > 0 ? R.string.as_unusable : R.string.as_nothing);
    }

    private static void write(String name, String text) {
        try {
            FileWriter w = new FileWriter(new File(dir(), name));
            w.write(text);
            w.close();
        } catch (Exception ignored) {}
    }

    static String summary(Context c) {
        return "autostart rules: " + Daemon.prefs(c).getString(PREF_RULES, "none");
    }
}
