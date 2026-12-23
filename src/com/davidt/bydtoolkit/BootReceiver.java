package com.davidt.bydtoolkit;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts recording when the head unit boots or the car's ACC turns on. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            // The APK path changed: restart the daemon from the new APK.
            c.startService(new Intent(c, RecorderService.class).setAction(RecorderService.ACTION_RESTART)
                    .putExtra("kill_all", true));
            return;
        }
        if (!Daemon.prefs(c).getBoolean("auto_start", true)) return;
        // Each ignition starts recording again, even if it was stopped by hand last drive.
        c.startService(new Intent(c, RecorderService.class).setAction(RecorderService.ACTION_START));
    }
}
