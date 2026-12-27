package com.davidt.bydtoolkit;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;

/** Files the app shares with the vehicle process for the parking wake test. */
final class ParkingFiles {
    private ParkingFiles() {}

    static final String FLAG = Daemon.OUT_DIR + "/.parking_test";
    static final String ACC = Daemon.OUT_DIR + "/.acc";
    static final String LOG = Daemon.OUT_DIR + "/parking.log";

    static void writeAcc(boolean on) {
        try {
            new File(Daemon.OUT_DIR).mkdirs();
            FileWriter w = new FileWriter(ACC, false);
            w.write((on ? "on " : "off ") + System.currentTimeMillis() + "\n");
            w.close();
            new File(ACC).setReadable(true, false);
        } catch (Exception ignored) {}
    }

    /** The vehicle process logs only while this file exists. */
    static void syncFlag(Context c) {
        File f = new File(FLAG);
        if (Daemon.prefs(c).getBoolean("parking_test", false)) {
            try {
                new File(Daemon.OUT_DIR).mkdirs();
                if (!f.isFile()) { f.createNewFile(); f.setReadable(true, false); }
            } catch (Exception ignored) {}
        } else {
            f.delete();
        }
    }
}
