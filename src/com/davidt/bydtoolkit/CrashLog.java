package com.davidt.bydtoolkit;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.util.Date;

/** Keeps the last app crashes in the app's private folder so the diagnostics report can include them. */
final class CrashLog {
    private CrashLog() {}

    private static boolean installed;

    static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final File dir = new File(c.getApplicationContext().getFilesDir(), "crashes");
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try {
                    dir.mkdirs();
                    File[] old = dir.listFiles();
                    if (old != null && old.length >= 10) {
                        java.util.Arrays.sort(old);
                        old[0].delete();
                    }
                    PrintWriter w = new PrintWriter(new FileOutputStream(new File(dir, "crash-" + System.currentTimeMillis() + ".txt")));
                    w.println(new Date() + " thread=" + t.getName());
                    e.printStackTrace(w);
                    w.close();
                } catch (Throwable ignored) {}
                if (previous != null) previous.uncaughtException(t, e);
            }
        });
    }

    static File dir(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "crashes");
    }
}
