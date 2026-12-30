package com.davidt.bydtoolkit;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * BYD Toolkit home: a display-only vehicle dashboard (speed, gear, battery, range, tyres, temperatures,
 * 12V, consumption) with the dashcam and other tools below. Missing values show a dash.
 */
public class MainActivity extends Activity {

    private Gauges.Speed speed;
    private Gauges.Battery battery;
    private Gauges.Tyres tyres;
    private TextView socText, rangeText, tyreNote, banner, recPill;
    private VehicleTabs tabs;
    private final TextView[] tabButtons = new TextView[4];
    private final View[] pages = new View[4];

    private void showTab(int i) {
        if (i < 0 || i > 3) i = 0;
        for (int k = 0; k < 4; k++) {
            pages[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
            tabButtons[k].setBackground(k == i ? Ui.round(this, Ui.ACCENT, 22, 0) : Ui.round(this, Ui.CARD, 22, Ui.STROKE));
            tabButtons[k].setTextColor(k == i ? android.graphics.Color.BLACK : Ui.TEXT_2);
        }
        Daemon.prefs(this).edit().putInt("_tab", i).apply();
    }

    private TextView odo, avg, last50, outside, tyreTemp, acSet, v12, power, fuelText, chargeChip, doorChip;
    private TextView dashcamDetail;
    private Ui.Dot recDot;
    private final Handler handler = new Handler();
    private HandlerThread worker;
    private Handler bg;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        CrashLog.install(this);
        worker = new HandlerThread("dash");
        worker.start();
        bg = new Handler(worker.getLooper());

        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 28);
        root.setPadding(pad, Ui.dp(this, 20), pad, pad);

        // header with the recording pill
        LinearLayout header = Ui.row(this);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        header.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));
        TextView name = Ui.bold(this, getString(R.string.app_name), 26, Ui.TEXT);
        name.setPadding(Ui.dp(this, 14), 0, 0, 0);
        header.addView(name, Ui.weight(1));
        LinearLayout pill = Ui.row(this);
        pill.setBackground(Ui.round(this, Ui.CARD, 22, Ui.STROKE));
        pill.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 8));
        recDot = new Ui.Dot(this);
        pill.addView(recDot, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
        recPill = Ui.bold(this, "", 16, Ui.TEXT);
        recPill.setPadding(Ui.dp(this, 8), 0, 0, 0);
        pill.addView(recPill);
        pill.setOnClickListener(open(DashcamActivity.class));
        header.addView(pill);
        root.addView(header);

        banner = Ui.text(this, "", 15, Ui.AMBER);
        banner.setBackground(Ui.round(this, Ui.CARD, 14, Ui.AMBER));
        banner.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        root.addView(banner, Ui.gap(this, 0, 8));
        LinearLayout chipRow = Ui.row(this);
        chargeChip = Ui.chip(this, "", Ui.TEXT_2);
        doorChip = Ui.chip(this, "", Ui.TEXT_2);
        chipRow.addView(chargeChip);
        chipRow.addView(doorChip);
        root.addView(chipRow);

        // tabs: Drive | Vehicle | Health | Charging, so no screen is crowded
        tabs = new VehicleTabs(this);
        LinearLayout tabBar = Ui.row(this);
        int[] tabNames = {R.string.tab_drive, R.string.tab_vehicle, R.string.tab_health, R.string.tab_charging};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView t = Ui.bold(this, getString(tabNames[i]), 17, Ui.TEXT_2);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(this, 26), Ui.dp(this, 10), Ui.dp(this, 26), Ui.dp(this, 10));
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showTab(idx); }
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.setMarginEnd(Ui.dp(this, 10));
            tabBar.addView(t, tlp);
            tabButtons[i] = t;
        }
        root.addView(tabBar, Ui.gap(this, 0, 12));
        LinearLayout drive = Ui.column(this);
        pages[0] = drive;
        pages[1] = tabs.vehicle;
        pages[2] = tabs.health;
        pages[3] = tabs.charging;
        for (View page : pages) root.addView(page, Ui.gap(this, 0, 12));

        // row 1: speed, battery, tyres
        LinearLayout row1 = new LinearLayout(this);
        row1.setBaselineAligned(false);
        LinearLayout speedCard = Ui.card(this);
        speedCard.addView(Ui.section(this, getString(R.string.dash_drive)));
        speed = new Gauges.Speed(this);
        speedCard.addView(speed, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 250)));
        row1.addView(speedCard, cardLp(1.2f, false));

        LinearLayout batCard = Ui.card(this);
        batCard.addView(Ui.section(this, getString(R.string.dash_battery)));
        socText = Ui.text(this, "—", 64, Ui.TEXT);
        socText.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        batCard.addView(socText);
        battery = new Gauges.Battery(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        blp.topMargin = Ui.dp(this, 8);
        batCard.addView(battery, blp);
        rangeText = Ui.text(this, "", 20, Ui.TEXT_2);
        rangeText.setPadding(0, Ui.dp(this, 16), 0, 0);
        batCard.addView(rangeText);
        fuelText = Ui.text(this, "", 16, Ui.TEXT_2);
        batCard.addView(fuelText);
        row1.addView(batCard, cardLp(1f, true));

        LinearLayout tyreCard = Ui.card(this);
        tyreCard.addView(Ui.section(this, getString(R.string.dash_tyres)));
        tyres = new Gauges.Tyres(this);
        tyreCard.addView(tyres, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 210)));
        tyreNote = Ui.text(this, "", 13, Ui.MUTED);
        tyreNote.setGravity(Gravity.CENTER_HORIZONTAL);
        tyreCard.addView(tyreNote);
        row1.addView(tyreCard, cardLp(1f, true));
        drive.addView(row1);

        // row 2: energy and car figures (evenly spaced cells, value above label) + a separate temperatures card
        LinearLayout row2 = new LinearLayout(this);
        row2.setBaselineAligned(false);
        LinearLayout stats = Ui.card(this);
        stats.addView(Ui.section(this, getString(R.string.dash_trip)));
        LinearLayout srow = new LinearLayout(this);
        srow.setBaselineAligned(false);
        odo = stat(srow, R.string.dash_odometer, false);
        avg = stat(srow, R.string.dash_avg, true);
        last50 = stat(srow, R.string.dash_last50, true);
        v12 = stat(srow, R.string.dash_12v, true);
        power = stat(srow, R.string.dash_power, true);
        stats.addView(srow);
        row2.addView(stats, cardLp(1.75f, false));

        LinearLayout temps = Ui.card(this);
        temps.addView(Ui.section(this, getString(R.string.dash_temps)));
        LinearLayout trow = new LinearLayout(this);
        trow.setBaselineAligned(false);
        outside = stat(trow, R.string.dash_outside, false);
        tyreTemp = stat(trow, R.string.dash_tyre_temp, true);
        acSet = stat(trow, R.string.dash_ac_set, true);
        temps.addView(trow);
        row2.addView(temps, cardLp(1f, true));
        drive.addView(row2, Ui.gap(this, 0, 12));
        showTab(Daemon.prefs(this).getInt("_tab", 0));

        // tools
        root.addView(Ui.section(this, getString(R.string.tools)));
        LinearLayout tiles = new LinearLayout(this);
        dashcamDetail = Ui.text(this, "", 14, Ui.TEXT_2);
        tiles.addView(Ui.tile(this, Ui.Icon.PLAY, Ui.RED, getString(R.string.tool_dashcam), dashcamDetail,
                open(DashcamActivity.class)), tileLp(false));
        tiles.addView(Ui.tile(this, Ui.Icon.GALLERY, Ui.ACCENT, getString(R.string.gallery),
                Ui.text(this, getString(R.string.tile_rec_short), 14, Ui.TEXT_2), open(GalleryActivity.class)), tileLp(true));
        tiles.addView(Ui.tile(this, Ui.Icon.EVENT, Ui.TEXT_2, getString(R.string.vehicle_report),
                Ui.text(this, getString(R.string.vehicle_report_sum), 14, Ui.TEXT_2), new View.OnClickListener() {
                    @Override public void onClick(View v) { makeReport(); }
                }), tileLp(true));
        tiles.addView(Ui.tile(this, Ui.Icon.EVENT, Ui.AMBER, getString(R.string.diagnostics),
                Ui.text(this, getString(R.string.diagnostics_sum), 14, Ui.TEXT_2), new View.OnClickListener() {
                    @Override public void onClick(View v) { Diagnostics.run(MainActivity.this); }
                }), tileLp(true));
        tiles.addView(Ui.tile(this, Ui.Icon.SETTINGS, Ui.TEXT_2, getString(R.string.settings),
                Ui.text(this, getString(R.string.tile_settings_short), 14, Ui.TEXT_2), open(SettingsActivity.class)), tileLp(true));
        root.addView(tiles);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        sv.setFillViewport(true);
        sv.addView(root);
        setContentView(sv);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);

        askPermissions();
        startService(new Intent(this, RecorderService.class));
    }

    private LinearLayout.LayoutParams cardLp(float w, boolean start) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w);
        if (start) lp.setMarginStart(Ui.dp(this, 12));
        return lp;
    }

    private LinearLayout.LayoutParams tileLp(boolean start) {
        LinearLayout.LayoutParams lp = Ui.weight(1);
        if (start) lp.setMarginStart(Ui.dp(this, 12));
        return lp;
    }

    /** One cell: its own rounded panel, value centred above its label, never wider than the cell. */
    private TextView stat(LinearLayout row, int label, boolean start) {
        LinearLayout cell = Ui.column(this);
        cell.setGravity(Gravity.CENTER);
        cell.setBackground(Ui.round(this, Ui.CARD_2, 14, 0));
        cell.setPadding(Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14));
        TextView v = Ui.bold(this, "—", 26, Ui.TEXT);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            // shrink long values to fit the cell (API 26+, called by name since we build against API 23)
            try {
                TextView.class.getMethod("setAutoSizeTextTypeUniformWithConfiguration", int.class, int.class, int.class, int.class)
                        .invoke(v, 14, 26, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            } catch (Exception ignored) {}
        }
        TextView l = Ui.text(this, getString(label), 13, Ui.MUTED);
        l.setGravity(Gravity.CENTER);
        l.setMaxLines(2);
        cell.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 36)));
        cell.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        if (start) lp.setMarginStart(Ui.dp(this, 8));
        row.addView(cell, lp);
        return v;
    }

    private View.OnClickListener open(final Class<?> cls) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, cls)); }
        };
    }

    private void askPermissions() {
        List<String> want = new ArrayList<String>();
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            want.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            want.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (Daemon.prefs(this).getBoolean("gps_overlay", true)
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            want.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!want.isEmpty()) requestPermissions(want.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        startService(new Intent(this, RecorderService.class));
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        worker.quitSafely();
        super.onDestroy();
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            bg.post(new Runnable() {
                @Override public void run() {
                    final JSONObject v = Daemon.vehicle();
                    handler.post(new Runnable() { @Override public void run() { render(v); } });
                }
            });
            handler.postDelayed(this, 1000);
        }
    };

    private static double d(JSONObject j, String k) {
        if (j == null || j.isNull(k)) return Double.NaN;
        return j.optDouble(k, Double.NaN);
    }

    private static String fmt(double v, int decimals, String unit) {
        if (Double.isNaN(v)) return "—";
        return String.format(Locale.US, "%." + decimals + "f", v) + unit;
    }

    private void render(JSONObject v) {
        if (tabs != null) tabs.render(v);
        SharedPreferences p = Daemon.prefs(this);
        String state = v == null ? "down" : v.optString("state", "");
        String volWarn = Storage.warning(this);
        if (Daemon.storageLow(this)) {
            banner.setVisibility(View.VISIBLE);
            long[] st = Daemon.storage(this);
            banner.setText(getString(R.string.storage_low, Ui.gb(st[1]), Ui.gb(st[0])));
        } else if (!volWarn.isEmpty()) {
            banner.setVisibility(View.VISIBLE);
            banner.setText(volWarn);
        } else if ("ok".equals(state)) {
            banner.setVisibility(View.GONE);
        } else {
            banner.setVisibility(View.VISIBLE);
            // Short message only; the technical reason is in vehicle.log and the vehicle data report.
            banner.setText("down".equals(state) || "starting".equals(state) ? getString(R.string.dash_connecting)
                    : "no_devices".equals(state) ? getString(R.string.dash_no_devices)
                    : getString(R.string.dash_reader_failed));
        }

        speed.set(d(v, "speedKmh"), (int) (Double.isNaN(d(v, "gear")) ? -1 : d(v, "gear")), d(v, "accelPct"), d(v, "brakePct"));
        double soc = d(v, "socPct");
        battery.set(soc);
        socText.setText(Double.isNaN(soc) ? "—" : Math.round(soc) + "%");
        double range = d(v, "rangeKm");
        rangeText.setText(Double.isNaN(range) ? getString(R.string.dash_range_na) : getString(R.string.dash_range, Math.round(range)));

        String unit = p.getString("tyre_unit", "bar");
        tyres.set(d(v, "tyreFL"), d(v, "tyreFR"), d(v, "tyreRL"), d(v, "tyreRR"),
                new double[]{d(v, "tyreTempFL"), d(v, "tyreTempFR"), d(v, "tyreTempRL"), d(v, "tyreTempRR")}, unit);
        // Only say the car doesn't share pressures when the reader works and still got none.
        tyreNote.setText("ok".equals(state) && Double.isNaN(d(v, "tyreFL")) && Double.isNaN(d(v, "tyreRR"))
                ? getString(R.string.dash_tyres_na) : "");

        double km = d(v, "odometerKm");
        odo.setText(Double.isNaN(km) ? "—" : String.format(Locale.US, "%,d", Math.round(km)));
        avg.setText(fmt(d(v, "avgKwh100"), 1, ""));
        last50.setText(fmt(d(v, "lastKwh100"), 1, ""));
        double tmin = Double.NaN, tmax = Double.NaN;
        for (String k : new String[]{"tyreTempFL", "tyreTempFR", "tyreTempRL", "tyreTempRR"}) {
            double t = d(v, k);
            if (Double.isNaN(t)) continue;
            tmin = Double.isNaN(tmin) ? t : Math.min(tmin, t);
            tmax = Double.isNaN(tmax) ? t : Math.max(tmax, t);
        }
        tyreTemp.setText(Double.isNaN(tmin) ? "—" : Math.round(tmin) == Math.round(tmax)
                ? Math.round(tmin) + "°" : Math.round(tmin) + "–" + Math.round(tmax) + "°");
        double al = d(v, "acSetL"), ar = d(v, "acSetR");
        acSet.setText(Double.isNaN(al) && Double.isNaN(ar) ? "—"
                : Double.isNaN(ar) || al == ar ? fmt(al, 0, "°")
                : Double.isNaN(al) ? fmt(ar, 0, "°") : fmt(al, 0, "°") + " / " + fmt(ar, 0, "°"));
        double fuel = d(v, "fuelPct"), fuelRange = d(v, "fuelRangeKm");
        if (Double.isNaN(fuel) && Double.isNaN(fuelRange)) {
            fuelText.setVisibility(View.GONE);
        } else {
            fuelText.setVisibility(View.VISIBLE);
            fuelText.setText(getString(R.string.dash_fuel, fmt(fuel, 0, "%"), fmt(fuelRange, 0, " km")));
        }
        double gun = d(v, "chargeGun");
        chargeChip.setVisibility(Double.isNaN(gun) ? View.GONE : View.VISIBLE);
        chargeChip.setText(gun >= 2 ? getString(R.string.dash_charger_in) : getString(R.string.dash_charger_out));
        chargeChip.setTextColor(gun >= 2 ? Ui.GREEN : Ui.TEXT_2);
        double doors = d(v, "doorsOpen");
        doorChip.setVisibility(Double.isNaN(doors) ? View.GONE : View.VISIBLE);
        doorChip.setText(doors > 0 ? getString(R.string.dash_doors_open, (int) doors) : getString(R.string.dash_doors_closed));
        doorChip.setTextColor(doors > 0 ? Ui.AMBER : Ui.TEXT_2);
        outside.setText(fmt(d(v, "outsideC"), 0, "°"));
        v12.setText(fmt(d(v, "v12"), 1, ""));
        power.setText(fmt(d(v, "powerKw"), 0, ""));

        String rs = RecorderService.lastState;
        recPill.setText(RecorderService.labelFor(this, rs).replace("● ", ""));
        if ("recording".equals(rs)) recDot.set(Ui.RED, true);
        else if ("paused".equals(rs) || "stopped".equals(rs)) recDot.set(Ui.MUTED, false);
        else recDot.set(Ui.AMBER, true);
        dashcamDetail.setText(RecorderService.labelFor(this, rs).replace("● ", "")
                + ("error".equals(rs) || "adb".equals(RecorderService.lastErrorKind) ? " · " + getString(R.string.open_for_help) : ""));
    }

    private void makeReport() {
        Ui.toast(this, getString(R.string.vehicle_report_running));
        final String path = Daemon.OUT_DIR + "/vehicle-report.txt";
        bg.post(new Runnable() {
            @Override public void run() {
                final JSONObject r = Daemon.vehicleReport(path);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (r != null && r.optBoolean("ok")) {
                            showReport(path);
                        } else {
                            Ui.toast(MainActivity.this, getString(R.string.vehicle_report_failed));
                        }
                    }
                });
            }
        });
    }

    private void showReport(String path) {
        String text;
        try {
            java.io.RandomAccessFile f = new java.io.RandomAccessFile(path, "r");
            byte[] buf = new byte[(int) Math.min(f.length(), 200_000)];
            f.readFully(buf);
            f.close();
            text = new String(buf, "UTF-8");
        } catch (Exception e) {
            text = e.getMessage();
        }
        TextView tv = Ui.text(this, text, 12, Ui.TEXT_2);
        tv.setTextIsSelectable(true);
        tv.setPadding(24, 24, 24, 24);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle(getString(R.string.vehicle_report_saved, path)).setView(sv)
                .setPositiveButton(android.R.string.ok, null).show();
    }
}
