package com.davidt.bydtoolkit.daemon;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Reads vehicle data from BYD's hidden android.hardware.bydauto API. Runs as the shell user in its
 * own process (separate from the recorder, so a problem here can never stop recording) and serves
 * one JSON snapshot on 127.0.0.1. Getter names follow what the open-source OverDrive project reads.
 * Values the car doesn't expose stay null; nothing is guessed.
 */
public final class VehicleDaemon {

    public static final int PORT = 47332;
    private static final String PKG = "com.davidt.bydtoolkit";
    private static final String BASE = "android.hardware.bydauto.";

    private static final String[][] DEVICES = {
            {"speed", "speed.BYDAutoSpeedDevice"},
            {"statistic", "statistic.BYDAutoStatisticDevice"},
            {"tyre", "tyre.BYDAutoTyreDevice"},
            {"gearbox", "gearbox.BYDAutoGearboxDevice"},
            {"instrument", "instrument.BYDAutoInstrumentDevice"},
            {"ac", "ac.BYDAutoAcDevice"},
            {"ota", "ota.BYDAutoOtaDevice"},
            {"bodywork", "bodywork.BYDAutoBodyworkDevice"},
            {"engine", "engine.BYDAutoEngineDevice"},
            {"charging", "charging.BYDAutoChargingDevice"},
            {"power", "power.BYDAutoPowerDevice"},
            {"energy", "energy.BYDAutoEnergyDevice"},
            {"setting", "setting.BYDAutoSettingDevice"},
            {"light", "light.BYDAutoLightDevice"},
            {"safetybelt", "safetybelt.BYDAutoSafetyBeltDevice"},
            {"sensor", "sensor.BYDAutoSensorDevice"},
            {"radar", "radar.BYDAutoRadarDevice"},
    };

    private final Map<String, Object> devices = new LinkedHashMap<String, Object>();
    private final ExecutorService calls = Executors.newSingleThreadExecutor();
    private volatile String state = "starting";
    private volatile String error = "";
    private volatile String snapshot = "{}";
    private Context ctx;

    public static void main(String[] args) {
        try {
            new VehicleDaemon().run();
        } catch (Throwable t) {
            log("fatal: " + t);
            t.printStackTrace();
            System.exit(1);
        }
    }

    static void log(String s) {
        System.out.println(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + s);
        System.out.flush();
    }

    private void run() throws Exception {
        log("vehicle daemon v" + Proto.VERSION + " starting, uid=" + android.os.Process.myUid());
        final ServerSocket server;
        try {
            server = Proto.takeOver("bydtk_car", PORT, new Proto.Logger() {
                public void log(String m) { VehicleDaemon.log(m); }
            });
        } catch (Exception e) {
            log("could not take the control port, exiting: " + e);
            return;
        }
        try { Looper.prepareMainLooper(); } catch (Throwable ignored) {}
        Thread ctl = new Thread(new Runnable() { public void run() { serve(server); } }, "control");
        ctl.setDaemon(true);
        ctl.start();
        // The context has to be built on this (main) thread, before the loop starts.
        try {
            ctx = createContext();
        } catch (Throwable t) {
            state = "error";
            error = "context: " + t;
            log(error);
        }
        // Parking wake test: one log line a minute while the app's setting is on.
        ParkingTest.start(ctx, new ParkingTest.Reader() {
            public String read() { return parkingValues(); }
        });
        Thread poll = new Thread(new Runnable() { public void run() { pollLoop(); } }, "poll");
        poll.setDaemon(true);
        poll.start();
        Looper.loop();
    }

    // ------------------------------------------------------------------ context + devices

    /**
     * Builds a system Context inside app_process. Must run on the main thread with its Looper
     * prepared: ActivityThread creates a Handler in its constructor, which is why calling it from
     * a plain thread failed with "no ActivityThread". First the lightweight route used by scrcpy
     * (construct ActivityThread, mark it current), then ActivityThread.systemMain() as a fallback.
     */
    private Context createContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Context sys = null;
        Throwable first = null;
        try {
            java.lang.reflect.Constructor<?> c = at.getDeclaredConstructor();
            c.setAccessible(true);
            Object thread = c.newInstance();
            java.lang.reflect.Field cur = at.getDeclaredField("sCurrentActivityThread");
            cur.setAccessible(true);
            cur.set(null, thread);
            try {
                java.lang.reflect.Field sysFlag = at.getDeclaredField("mSystemThread");
                sysFlag.setAccessible(true);
                sysFlag.setBoolean(thread, true);
            } catch (Throwable ignored) {}
            sys = (Context) at.getMethod("getSystemContext").invoke(thread);
            log("context: ActivityThread constructor route OK");
        } catch (Throwable t) {
            first = t;
            log("context: constructor route failed: " + t);
        }
        if (sys == null) {
            try {
                Object thread = at.getMethod("systemMain").invoke(null);
                sys = (Context) at.getMethod("getSystemContext").invoke(thread);
                log("context: systemMain route OK");
            } catch (Throwable t) {
                log("context: systemMain route failed: " + t);
                throw new IllegalStateException("no system context (" + first + " / " + t + ")");
            }
        }
        Context app;
        try {
            app = sys.createPackageContext(PKG, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        } catch (Throwable e) {
            log("context: package context failed, using system context: " + e);
            app = sys;
        }
        return new GrantedContext(app);
    }

    /** Context that reports every permission as granted, so the BYD SDK's local checks pass. */
    private static final class GrantedContext extends ContextWrapper {
        GrantedContext(Context base) { super(base); }
        @Override public void enforceCallingOrSelfPermission(String p, String m) {}
        @Override public void enforcePermission(String p, int pid, int uid, String m) {}
        @Override public void enforceCallingPermission(String p, String m) {}
        @Override public int checkCallingOrSelfPermission(String p) { return PackageManager.PERMISSION_GRANTED; }
        @Override public int checkPermission(String p, int pid, int uid) { return PackageManager.PERMISSION_GRANTED; }
        @Override public int checkSelfPermission(String p) { return PackageManager.PERMISSION_GRANTED; }
        @Override public Context getApplicationContext() { return this; }
        @Override public Looper getMainLooper() {
            try { return super.getMainLooper(); } catch (Throwable t) { return Looper.getMainLooper(); }
        }
    }

    private void initDevices() {
        for (String[] d : DEVICES) {
            Object dev = null;
            try {
                Class<?> c = Class.forName(BASE + d[1]);
                dev = timed(c.getMethod("getInstance", Context.class), null, ctx);
            } catch (Throwable t) {
                // class missing on this firmware
            }
            if (dev != null) {
                devices.put(d[0], dev);
                log("enable " + d[0] + ": " + enable(dev));
            }
        }
        log("devices: " + devices.keySet());
    }

    /**
     * Activates a device through BYDAutoDeviceManager.enableDevice(IBYDAutoDevice), as OverDrive does
     * before polling. The result is only logged: most firmware needs no activation.
     */
    private String enable(Object dev) {
        try {
            Class<?> mgrCls = Class.forName(BASE + "BYDAutoDeviceManager");
            Object mgr = timed(mgrCls.getMethod("getInstance", Context.class), null, ctx);
            if (mgr == null) return "no manager";
            Class<?> iface = Class.forName("android.hardware.IBYDAutoDevice");
            if (!iface.isInstance(dev)) return "not IBYDAutoDevice";
            Method m = findMethod(mgr.getClass(), "enableDevice", new Class<?>[]{iface});
            if (m == null) return "no enableDevice";
            return "result " + timed(m, mgr, dev);
        } catch (Throwable t) {
            return "failed " + t.getClass().getSimpleName();
        }
    }

    private boolean loggedFirstRead = false;

    /** Calls a getter with a 2 s limit: a stuck binder call must not freeze the dashboard. */
    private Object timed(final Method m, final Object target, final Object... args) {
        Future<Object> f = calls.submit(new Callable<Object>() {
            public Object call() throws Exception {
                m.setAccessible(true);
                return m.invoke(target, args);
            }
        });
        try {
            return f.get(2, TimeUnit.SECONDS);
        } catch (Throwable t) {
            f.cancel(true);
            return null;
        }
    }

    private Object get(String dev, String getter, Object... args) {
        Object d = devices.get(dev);
        if (d == null) return null;
        try {
            Class<?>[] types = new Class<?>[args.length];
            for (int i = 0; i < args.length; i++) types[i] = int.class;
            Method m = findMethod(d.getClass(), getter, types);
            if (m == null) return null;
            return timed(m, d, args);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Generic feature read: device.get(int[]{id}, Integer.TYPE) as OverDrive does for values without a named getter. */
    private Object feature(String dev, int id) {
        Object d = devices.get(dev);
        if (d == null) return null;
        Method m = findMethod(d.getClass(), "get", new Class<?>[]{int[].class, Class.class});
        if (m == null) return null;
        Object v = timed(m, d, new int[]{id}, Integer.TYPE);
        if (v instanceof int[]) return ((int[]) v).length > 0 ? ((int[]) v)[0] : null;
        return v;
    }

    private static Method findMethod(Class<?> c, String name, Class<?>[] types) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try { return k.getDeclaredMethod(name, types); } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    /** A number in [min, max], or NaN. BYD getters return sentinel values like -1 or 65535 when unsupported. */
    private double num(Object v, double min, double max) {
        if (!(v instanceof Number)) return Double.NaN;
        double d = ((Number) v).doubleValue();
        // "No value" markers seen on DiLink 3 (report of Dec 23): -10011..-10013, Integer.MIN_VALUE+1000/+1003,
        // all-ones 8/12/16/20-bit fields and their scaled forms.
        if (d == -10011 || d == -10012 || d == -10013 || d == -2147482645.0 || d == -2147482648.0
                || d == 255 && max <= 100 || d == 65535 || d == 4095 || d == 8191 || d == 1048575
                || d == 104857.5 || d == 409.5 || d == 2046 || d == 2047) return Double.NaN;
        return d >= min && d <= max ? d : Double.NaN;
    }

    // ------------------------------------------------------------------ polling

    private void pollLoop() {
        if (ctx != null) {
            try {
                initDevices();
                state = devices.isEmpty() ? "no_devices" : "ok";
                if (devices.isEmpty()) error = "no BYD devices answered";
            } catch (Throwable t) {
                state = "error";
                error = "devices: " + t;
                log(error);
            }
        }
        while (true) {
            if ("ok".equals(state)) {
                try { snapshot = read(); } catch (Throwable t) { log("read: " + t); }
            } else {
                snapshot = "{\"state\":\"" + state + "\",\"error\":\"" + esc(error) + "\"}";
            }
            try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
        }
    }

    private String read() {
        StringBuilder j = new StringBuilder("{\"state\":\"ok\",\"t\":").append(System.currentTimeMillis());
        put(j, "speedKmh", num(get("speed", "getCurrentSpeed"), 0, 300));
        put(j, "gear", num(get("gearbox", "getGearboxAutoModeType"), 1, 6));
        put(j, "powerLevel", num(get("bodywork", "getPowerLevel"), 0, 20));
        double soc = num(get("statistic", "getElecPercentageValue"), 0, 100);
        if (Double.isNaN(soc)) soc = num(get("statistic", "getSOCBatteryPercentage"), 0, 100);
        put(j, "socPct", soc);
        put(j, "rangeKm", num(get("statistic", "getElecDrivingRangeValue"), 0, 1500));
        put(j, "odometerKm", num(get("statistic", "getTotalMileageValue"), 0, 2_000_000));
        put(j, "avgKwh100", num(get("statistic", "getTotalElecConPHMValue"), 0, 100));
        double last = num(get("statistic", "getLastElecConPHMValue"), 0, 100);
        if (Double.isNaN(last)) last = num(get("instrument", "getLast50KmPowerConsume"), 0, 100);
        put(j, "lastKwh100", last);
        put(j, "outsideC", num(get("instrument", "getOutCarTemperature"), -50, 70));
        double v12 = num(get("ota", "getBatteryPowerVoltage"), 5, 20);
        if (Double.isNaN(v12)) {
            double raw = num(get("bodywork", "getBatteryPowerValue"), 50, 200);
            if (!Double.isNaN(raw)) v12 = raw / 10.0;
        }
        put(j, "v12", v12);
        put(j, "powerKw", num(get("engine", "getEnginePower"), -400, 600));
        put(j, "accelPct", num(get("speed", "getAccelerateDeepness"), 0, 100));
        put(j, "brakePct", num(get("speed", "getBrakeDeepness"), 0, 100));
        put(j, "fuelPct", num(get("statistic", "getFuelPercentageValue"), 0, 100));
        put(j, "fuelRangeKm", num(get("statistic", "getFuelDrivingRangeValue"), 0, 2000));
        // A/C set temperatures (slots 1 and 2), as on the car's own bottom bar. Not a cabin reading.
        put(j, "acSetL", num(get("ac", "getTemprature", 1), 10, 35));
        put(j, "acSetR", num(get("ac", "getTemprature", 2), 10, 35));
        put(j, "chargeGun", num(get("charging", "getChargingGunState"), 1, 4));
        int doorsRead = 0, doorsOpen = 0;
        for (int i = 1; i <= 4; i++) {
            double dv = num(get("bodywork", "getDoorState", i), 0, 1);
            if (!Double.isNaN(dv)) {
                doorsRead++;
                if (dv == 1) doorsOpen++;
            }
        }
        put(j, "doorsOpen", doorsRead == 0 ? Double.NaN : doorsOpen);
        String[] wheels = {"tyreFL", "tyreFR", "tyreRL", "tyreRR"};
        for (int i = 0; i < 4; i++) {
            put(j, wheels[i], num(get("tyre", "getTyrePressureValue", i + 1), 50, 500));
        }
        // Tyre temperatures come from the instrument cluster, which numbers the wheels differently:
        // 1=FR, 2=RR, 3=FL, 4=RL (same mapping as OverDrive; matches getWheelPressure vs tyre kPa).
        int[] tempSlot = {3, 1, 4, 2};
        String[] temps = {"tyreTempFL", "tyreTempFR", "tyreTempRL", "tyreTempRR"};
        for (int i = 0; i < 4; i++) {
            put(j, temps[i], num(get("instrument", "getWheelTemperature", tempSlot[i]), -40, 150));
        }
        readExtra(j);
        j.append(",\"devices\":\"").append(esc(devices.keySet().toString())).append("\"}");
        if (!loggedFirstRead) {
            loggedFirstRead = true;
            log("first read: " + j);
            Object[] raw = new Object[4];
            for (int i = 0; i < 4; i++) raw[i] = get("tyre", "getTyrePressureValue", i + 1);
            log("tyre raw getTyrePressureValue(1..4) = " + Arrays.toString(raw));
            for (int i = 0; i < 4; i++) raw[i] = get("instrument", "getWheelTemperature", i + 1);
            log("instrument raw getWheelTemperature(1..4) = " + Arrays.toString(raw));
        }
        return j.toString();
    }

    /** Vehicle, health and charging values for the extra dashboard tabs. All display-only. */
    private void readExtra(StringBuilder j) {
        // current trip, from the instrument cluster
        put(j, "tripKm", num(get("instrument", "getCurrentJourneyDriveMileage"), 0, 20000));
        put(j, "tripH", num(get("instrument", "getCurrentJourneyDriveTime"), 0, 1000));
        put(j, "tripAvgKmh", num(get("instrument", "getAverageSpeed"), 0, 300));
        // doors (0 closed, 1 open) and windows (% open), wheel order 1=FL 2=FR 3=RL 4=RR
        String[] pos = {"FL", "FR", "RL", "RR"};
        for (int i = 0; i < 4; i++) {
            put(j, "door" + pos[i], num(get("bodywork", "getDoorState", i + 1), 0, 1));
            put(j, "win" + pos[i], num(get("bodywork", "getWindowOpenPercent", i + 1), 0, 100));
        }
        put(j, "sunroofState", num(get("bodywork", "getSunroofState"), 0, 20));
        put(j, "sunroofPos", num(get("bodywork", "getSunroofPosition"), 0, 100));
        // electric parking brake indicator: 1 = lit (brake on), 2 = off
        put(j, "epbLight", num(get("instrument", "getELECParkingState"), 0, 2));
        // seat belts from the belt module: 1 = buckled, 0 = not buckled, anything else unknown
        for (int i = 0; i < 4; i++) {
            Object b = get("safetybelt", "getSafetyBeltStatus", i + 1);
            double v = b instanceof Number ? (((Number) b).intValue() & 0xFFFF) : Double.NaN;
            put(j, "belt" + pos[i], v == 0 || v == 1 ? v : Double.NaN);
        }
        // warning lights: 0 or 2 = off (seen on a healthy car). Any other value is reported as "unclear",
        // not as a warning: the low-battery light reads 1 while the cluster shows it off.
        String[][] lights = {
                {"abs", "getABSFaultWarningLight"}, {"esp", "getESPFailWarnLightState"},
                {"airbag", "getSRSFaultWarningLight"}, {"brake", "getBrakeSysFaultLightState"},
                {"battery", "getPowerBatFailWarnLightState"}, {"battery_heat", "getPowerBatteryHeatWarnLightState"},
                {"power_system", "getPowerSysFailWarnLightState"}, {"tpms", "getTyrePressureSYSFailWarnLightState"},
                {"steering", "getSteeringSYSFailWarnLightState"}, {"smart_key", "getSmartKeySysWarnLightState"},
                {"coolant", "getCoolantTempHighWarnLightState"}, {"headlamp", "getHeadlampFailWarnLightState"},
                {"pressure_supply", "getPressureSupplySysFailWarnLightState"}};
        StringBuilder on = new StringBuilder(), off = new StringBuilder();
        for (String[] l : lights) {
            Object v = get("instrument", l[1]);
            if (!(v instanceof Number)) continue;
            int x = ((Number) v).intValue();
            if (x == 1) on.append(on.length() > 0 ? "," : "").append(l[0]);
            else if (x == 0 || x == 2) off.append(off.length() > 0 ? "," : "").append(l[0]);
        }
        j.append(",\"warnUnclear\":\"").append(on).append("\",\"warnOff\":\"").append(off).append("\"");
        // Kept for the report only: reads 1 while the cluster shows no light (checked on the car, Dec 23 2026), so 1 is not "lit".
        Object lowBat = get("instrument", "getLowPowerBatteryWarnLightState");
        put(j, "lowPowerBatteryRaw", lowBat instanceof Number ? ((Number) lowBat).doubleValue() : Double.NaN);
        Object faults = get("instrument", "getMalfunctionList");
        int faultCount = -1;
        if (faults instanceof java.util.Collection) faultCount = ((java.util.Collection<?>) faults).size();
        else if (faults instanceof int[]) faultCount = ((int[]) faults).length;
        else if (faults instanceof Object[]) faultCount = ((Object[]) faults).length;
        put(j, "faultCount", faultCount < 0 ? Double.NaN : faultCount);
        if (faultCount > 0) {
            String f = faults instanceof int[] ? Arrays.toString((int[]) faults)
                    : faults instanceof Object[] ? Arrays.toString((Object[]) faults) : String.valueOf(faults);
            j.append(",\"faults\":\"").append(esc(f.length() > 300 ? f.substring(0, 300) : f)).append("\"");
        }
        // tyre warnings per wheel: pressure state and leak state, 0 = normal
        for (int i = 0; i < 4; i++) {
            put(j, "tyreState" + pos[i], num(get("tyre", "getTyrePressureState", i + 1), 0, 10));
            put(j, "tyreLeak" + pos[i], num(get("tyre", "getTyreAirLeakState", i + 1), 0, 10));
        }
        // charging
        put(j, "chargeState", num(get("charging", "getChargingState"), 0, 20));
        put(j, "chargeKw", num(get("charging", "getChargingPower"), 0, 400));
        put(j, "chargeWork", num(get("charging", "getChargerWorkState"), 0, 20));
        Object rest = get("charging", "getChargingRestTime");
        double rh = Double.NaN, rm = Double.NaN;
        if (rest instanceof int[] && ((int[]) rest).length >= 2) {
            int[] r = (int[]) rest;
            if (r[0] >= 0 && r[0] < 100 && r[1] >= 0 && r[1] < 60) { rh = r[0]; rm = r[1]; }
        }
        put(j, "chargeRestH", rh);
        put(j, "chargeRestM", rm);
        put(j, "chargeAddedKwh", num(get("charging", "getChargingCapacity"), 0.05, 500));
    }

    /** Short vehicle values for the parking test log. */
    private String parkingValues() {
        if (!"ok".equals(state)) return "car=" + state;
        double v12 = num(get("ota", "getBatteryPowerVoltage"), 5, 20);
        double soc = num(get("statistic", "getElecPercentageValue"), 0, 100);
        Object power = get("bodywork", "getPowerLevel");
        return String.format(Locale.US, "v12=%s soc=%s power=%s",
                Double.isNaN(v12) ? "-" : String.format(Locale.US, "%.1f", v12),
                Double.isNaN(soc) ? "-" : String.valueOf(Math.round(soc)),
                power instanceof Number ? String.valueOf(power) : "-");
    }

    private static void put(StringBuilder j, String key, double v) {
        j.append(",\"").append(key).append("\":");
        if (Double.isNaN(v)) j.append("null");
        else j.append(String.format(Locale.US, "%.2f", v));
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "'");
    }

    // ------------------------------------------------------------------ report

    /** Writes every no-argument getter of every BYD device and its current value, like DiCar's export. */
    private String dump(String path) {
        try {
            PrintWriter w = new PrintWriter(new FileOutputStream(path));
            w.println("BYD Toolkit vehicle data report " + new Date());
            w.println("uid: " + android.os.Process.myUid() + ", devices: " + devices.keySet());
            w.println("state: " + state + (error.isEmpty() ? "" : " (" + error + ")"));
            for (Map.Entry<String, Object> e : devices.entrySet()) {
                w.println();
                w.println("== " + e.getKey() + " (" + e.getValue().getClass().getName() + ")");
                Method[] ms = e.getValue().getClass().getMethods();
                Arrays.sort(ms, new Comparator<Method>() {
                    public int compare(Method a, Method b) { return a.getName().compareTo(b.getName()); }
                });
                for (Method m : ms) {
                    String n = m.getName();
                    if (!(n.startsWith("get") || n.startsWith("is")) || Modifier.isStatic(m.getModifiers())) continue;
                    if (m.getDeclaringClass() == Object.class) continue;
                    if (m.getParameterTypes().length == 0) {
                        w.println(n + "() = " + str(timed(m, e.getValue())));
                    } else if (m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == int.class) {
                        StringBuilder sb = new StringBuilder(n + "(1..4) =");
                        for (int i = 1; i <= 4; i++) sb.append(' ').append(str(timed(m, e.getValue(), i)));
                        w.println(sb);
                    }
                }
            }
            w.close();
            new File(path).setReadable(true, false);
            return "{\"ok\":true,\"path\":\"" + esc(path) + "\"}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"" + esc(String.valueOf(t)) + "\"}";
        }
    }

    private static String str(Object o) {
        if (o == null) return "-";
        if (o.getClass().isArray()) {
            if (o instanceof int[]) return Arrays.toString((int[]) o);
            if (o instanceof double[]) return Arrays.toString((double[]) o);
            if (o instanceof float[]) return Arrays.toString((float[]) o);
            if (o instanceof Object[]) return Arrays.toString((Object[]) o);
        }
        return String.valueOf(o);
    }

    private void serve(ServerSocket server) {
        while (true) {
            Socket s = null;
            try {
                s = server.accept();
                s.setSoTimeout(3000);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                String line = in.readLine();
                String reply;
                if (line != null && line.startsWith("DUMP ")) {
                    s.setSoTimeout(0);
                    reply = dump(line.substring(5).trim());
                } else {
                    String snap = snapshot;
                    reply = "{\"ver\":" + Proto.VERSION + ",\"pid\":" + android.os.Process.myPid()
                            + (snap.length() > 2 ? "," + snap.substring(1) : "}");
                }
                OutputStream os = s.getOutputStream();
                os.write((reply + "\n").getBytes("UTF-8"));
                os.flush();
            } catch (Throwable t) {
                log("control: " + t);
            } finally {
                try { if (s != null) s.close(); } catch (Exception ignored) {}
            }
        }
    }
}
