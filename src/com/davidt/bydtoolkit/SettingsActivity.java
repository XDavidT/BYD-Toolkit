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
        // Storage limit as a share of the car's storage, with the size in GB next to each choice.
        android.preference.ListPreference lp = (android.preference.ListPreference) findPreference("storage_pct");
        long total = Daemon.storage()[0];
        String[] names = new String[9], values = new String[9];
        for (int i = 0; i < 9; i++) {
            int pct = (i + 1) * 10;
            values[i] = String.valueOf(pct);
            names[i] = pct + "%  ·  " + Ui.gb(total * pct / 100);
        }
        lp.setEntries(names);
        lp.setEntryValues(values);
        lp.setDialogTitle(getString(R.string.pref_cap_dialog, Ui.gb(total), Ui.gb(Daemon.storage()[1])));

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
