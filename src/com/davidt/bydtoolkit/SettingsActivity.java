package com.davidt.bydtoolkit;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.preference.PreferenceActivity;

/** Recorder settings. Changes that affect recording restart the recorder. */
@SuppressWarnings("deprecation")
public class SettingsActivity extends PreferenceActivity
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        addPreferencesFromResource(R.xml.prefs);
        fillStorage();

        findPreference("autostart_helper").setOnPreferenceClickListener(new android.preference.Preference.OnPreferenceClickListener() {
            @Override public boolean onPreferenceClick(android.preference.Preference pref) {
                Autostart.startHelper(SettingsActivity.this);
                return true;
            }
        });
        android.preference.Preference up = findPreference("check_update");
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        up.setSummary(getString(R.string.pref_check_update_sum, ver));
        up.setOnPreferenceClickListener(new android.preference.Preference.OnPreferenceClickListener() {
            @Override public boolean onPreferenceClick(android.preference.Preference pref) {
                checkNow();
                return true;
            }
        });
    }

    /** Clip location list (internal + cards, with free/total) and the limit list sized from the chosen one. */
    private void fillStorage() {
        java.util.List<Storage.Vol> vols = Storage.volumes(this);
        String sel = Storage.selected(this);
        Storage.Vol cur = null;
        String[] vn = new String[vols.size()], vv = new String[vols.size()];
        for (int i = 0; i < vols.size(); i++) {
            Storage.Vol v = vols.get(i);
            vv[i] = v.id;
            vn[i] = getString(R.string.vol_entry, v.label, Ui.gb(v.free), Ui.gb(v.total));
            if (v.id.equals(sel)) cur = v;
        }
        android.preference.ListPreference vp = (android.preference.ListPreference) findPreference(Storage.PREF);
        vp.setEntries(vn);
        vp.setEntryValues(vv);
        String sum;
        if (cur == null) {
            sum = getString(R.string.vol_warn_missing);
        } else {
            sum = getString(R.string.vol_entry, cur.label, Ui.gb(cur.free), Ui.gb(cur.total));
            if (!Storage.INTERNAL.equals(sel)) sum += "\n" + getString(R.string.vol_clips_in, Storage.mediaDir(this));
            String w = Storage.warning(this);
            if (!w.isEmpty()) sum += "\n" + w;
        }
        if (vols.size() == 1) sum += "\n" + getString(R.string.vol_none_found);
        vp.setSummary(sum);

        // Storage limit as a share of the chosen storage, with the size in GB next to each choice.
        long total = cur != null ? cur.total : vols.get(0).total;
        long free = cur != null ? cur.free : vols.get(0).free;
        android.preference.ListPreference lp = (android.preference.ListPreference) findPreference("storage_pct");
        String[] names = new String[9], values = new String[9];
        for (int i = 0; i < 9; i++) {
            int pct = (i + 1) * 10;
            values[i] = String.valueOf(pct);
            names[i] = pct + "%  ·  " + Ui.gb(total * pct / 100);
        }
        lp.setEntries(names);
        lp.setEntryValues(values);
        lp.setDialogTitle(getString(R.string.pref_cap_dialog, Ui.gb(total), Ui.gb(free)));
    }

    private void checkNow() {
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(this);
        pd.setMessage(getString(R.string.update_checking));
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    msg = Updater.check(SettingsActivity.this, true).message;
                } catch (Exception e) {
                    msg = getString(R.string.update_failed, String.valueOf(e.getMessage()));
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { pd.dismiss(); } catch (Exception ignored) {}
                        new android.app.AlertDialog.Builder(SettingsActivity.this).setTitle(R.string.pref_check_update)
                                .setMessage(m).setPositiveButton(android.R.string.ok, null).show();
                    }
                });
            }
        }).start();
    }

    @Override protected void onResume() {
        super.onResume();
        getPreferenceScreen().getSharedPreferences().registerOnSharedPreferenceChangeListener(this);
    }

    @Override protected void onPause() {
        getPreferenceScreen().getSharedPreferences().unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (key.equals(Storage.PREF)) {
            p.edit().remove(Storage.PREF_WARN).remove(Storage.PREF_MEDIA).apply();
            fillStorage();
        }
        if (key.equals("parking_test")) {
            ParkingFiles.syncFlag(this);
            return;
        }
        if (key.startsWith("_") || key.startsWith("r2_") || key.startsWith("share_")
                || key.equals("recording_enabled") || key.equals("auto_start") || key.equals("tyre_unit")
                || key.equals("auto_update")) return;
        if (key.equals("show_overlay") || key.equals("gps_overlay") || key.equals("impact_sensitivity")) {
            startService(new Intent(this, RecorderService.class));
            return;
        }
        startService(new Intent(this, RecorderService.class).setAction(RecorderService.ACTION_RESTART));
    }
}
