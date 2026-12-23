package com.davidt.bydtoolkit.daemon;

import java.io.File;
import java.io.FileInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;

/** Shared by the app and both background processes. */
public final class Proto {
    private Proto() {}

    /**
     * Bumped whenever daemon code changes. Each process reports it in STATUS; the app replaces any
     * process that reports another number (or none, like 1.1-1.4), so an update always takes effect
     * without restarting the car.
     */
    public static final int VERSION = 10;

    /** Kills every other process with this name (same shell user), then binds the port. */
    static ServerSocket takeOver(String niceName, int port, Logger log) throws Exception {
        int me = android.os.Process.myPid();
        boolean killed = false;
        File[] procs = new File("/proc").listFiles();
        if (procs != null) for (File p : procs) {
            String n = p.getName();
            if (!n.matches("\\d+")) continue;
            int pid = Integer.parseInt(n);
            if (pid == me) continue;
            String cmd = cmdline(new File(p, "cmdline"));
            if (cmd != null && (cmd.equals(niceName) || cmd.startsWith(niceName + "\0") || cmd.startsWith(niceName + " "))) {
                log.log("replacing older " + niceName + " pid " + pid);
                try { android.os.Process.sendSignal(pid, 15); } catch (Throwable ignored) {}
                killed = true;
            }
        }
        Exception last = null;
        for (int i = 0; i < 20; i++) {
            try {
                return new ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"));
            } catch (Exception e) {
                last = e;
                if (i == 8 && procs != null) {
                    // still busy after ~2.5 s: force it
                    for (File p : procs) {
                        String n = p.getName();
                        if (!n.matches("\\d+") || Integer.parseInt(n) == me) continue;
                        String cmd = cmdline(new File(p, "cmdline"));
                        if (cmd != null && cmd.startsWith(niceName)) {
                            try { android.os.Process.sendSignal(Integer.parseInt(n), 9); } catch (Throwable ignored) {}
                        }
                    }
                }
                Thread.sleep(300);
            }
        }
        throw new Exception("port " + port + " still busy" + (killed ? " after replacing the old process" : "") + ": " + last);
    }

    private static String cmdline(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[256];
            int n = in.read(b);
            in.close();
            if (n <= 0) return null;
            int end = 0;
            while (end < n && b[end] != 0) end++;
            return new String(b, 0, end, "UTF-8").trim();
        } catch (Exception e) {
            return null;
        }
    }

    interface Logger { void log(String s); }
}
