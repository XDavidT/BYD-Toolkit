package com.davidt.bydtoolkit;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Locale;

/** The Vehicle, Health and Charging tabs of the dashboard. Display-only. */
final class VehicleTabs {
    private final Context c;
    final LinearLayout vehicle, health, charging;

    // vehicle
    private TextView tripKm, tripTime, tripAvg, epb, sunroof;
    private final TextView[] doors = new TextView[4], windows = new TextView[4], belts = new TextView[4];
    // health
    private LinearLayout warnList;
    private TextView faults, v12, tyreHealth;
    // charging
    private TextView chState, chPower, chTime, chSoc, chRange, chAdded;

    private static final String[] POS = {"FL", "FR", "RL", "RR"};

    VehicleTabs(Context c) {
        this.c = c;
        vehicle = buildVehicle();
        health = buildHealth();
        charging = buildCharging();
    }

    // ------------------------------------------------------------------ build

    private LinearLayout buildVehicle() {
        LinearLayout col = Ui.column(c);
        LinearLayout row = new LinearLayout(c);
        row.setBaselineAligned(false);
        LinearLayout trip = Ui.card(c);
        trip.addView(Ui.section(c, s(R.string.tab_trip)));
        LinearLayout tr = new LinearLayout(c);
        tripKm = cell(tr, R.string.trip_km, false);
        tripTime = cell(tr, R.string.trip_time, true);
        tripAvg = cell(tr, R.string.trip_avg, true);
        trip.addView(tr);
        row.addView(trip, lp(1f, false));
        LinearLayout status = Ui.card(c);
        status.addView(Ui.section(c, s(R.string.tab_status)));
        LinearLayout sr = new LinearLayout(c);
        epb = cell(sr, R.string.status_epb, false);
        sunroof = cell(sr, R.string.status_sunroof, true);
        status.addView(sr);
        row.addView(status, lp(0.8f, true));
        col.addView(row);

        LinearLayout row2 = new LinearLayout(c);
        row2.setBaselineAligned(false);
        row2.addView(seatGrid(R.string.tab_doors, doors), lp(1f, false));
        row2.addView(seatGrid(R.string.tab_windows, windows), lp(1f, true));
        row2.addView(seatGrid(R.string.tab_belts, belts), lp(1f, true));
        col.addView(row2, Ui.gap(c, 0, 12));
        return col;
    }

    /** A 2x2 grid, front row on top, driver side first. */
    private LinearLayout seatGrid(int title, TextView[] out) {
        LinearLayout card = Ui.card(c);
        card.addView(Ui.section(c, s(title)));
        String[] names = {s(R.string.pos_fl), s(R.string.pos_fr), s(R.string.pos_rl), s(R.string.pos_rr)};
        for (int r = 0; r < 2; r++) {
            LinearLayout line = new LinearLayout(c);
            for (int k = 0; k < 2; k++) {
                int i = r * 2 + k;
                out[i] = cellWithLabel(line, names[i], k == 1);
            }
            card.addView(line, Ui.gap(c, 0, r == 0 ? 0 : 8));
        }
        return card;
    }

    private LinearLayout buildHealth() {
        LinearLayout col = Ui.column(c);
        LinearLayout row = new LinearLayout(c);
        row.setBaselineAligned(false);
        LinearLayout warn = Ui.card(c);
        warn.addView(Ui.section(c, s(R.string.tab_warnings)));
        warnList = Ui.column(c);
        warn.addView(warnList);
        row.addView(warn, lp(1.4f, false));
        LinearLayout side = Ui.card(c);
        side.addView(Ui.section(c, s(R.string.tab_health_more)));
        LinearLayout sr = new LinearLayout(c);
        faults = cell(sr, R.string.health_faults, false);
        v12 = cell(sr, R.string.dash_12v, true);
        side.addView(sr);
        tyreHealth = Ui.text(c, "", 16, Ui.TEXT_2);
        tyreHealth.setPadding(Ui.dp(c, 4), Ui.dp(c, 14), 0, 0);
        side.addView(tyreHealth);
        row.addView(side, lp(1f, true));
        col.addView(row);
        return col;
    }

    private LinearLayout buildCharging() {
        LinearLayout col = Ui.column(c);
        LinearLayout card = Ui.card(c);
        card.addView(Ui.section(c, s(R.string.tab_charging)));
        chState = Ui.bold(c, "—", 28, Ui.TEXT);
        chState.setPadding(Ui.dp(c, 4), 0, 0, Ui.dp(c, 16));
        card.addView(chState);
        LinearLayout r = new LinearLayout(c);
        chSoc = cell(r, R.string.charge_soc, false);
        chRange = cell(r, R.string.charge_range, true);
        chPower = cell(r, R.string.charge_power, true);
        chTime = cell(r, R.string.charge_time, true);
        chAdded = cell(r, R.string.charge_added, true);
        card.addView(r);
        col.addView(card);
        return col;
    }

    // ------------------------------------------------------------------ render

    void render(JSONObject v) {
        // vehicle
        tripKm.setText(fmt(d(v, "tripKm"), 1));
        double h = d(v, "tripH");
        tripTime.setText(Double.isNaN(h) ? "—" : minutes(h * 60));
        tripAvg.setText(fmt(d(v, "tripAvgKmh"), 0));
        double e = d(v, "epbLight");
        epb.setText(e == 1 ? s(R.string.epb_on) : e == 2 || e == 0 ? s(R.string.epb_off) : "—");
        epb.setTextColor(e == 1 ? Ui.AMBER : Ui.TEXT);
        double sr = d(v, "sunroofState");
        sunroof.setText(Double.isNaN(sr) ? "—" : sr == 1 ? s(R.string.sunroof_closed) : s(R.string.sunroof_open));
        for (int i = 0; i < 4; i++) {
            double dv = d(v, "door" + POS[i]);
            set(doors[i], Double.isNaN(dv) ? "—" : dv == 1 ? s(R.string.door_open) : s(R.string.door_closed), dv == 1 ? Ui.AMBER : Ui.TEXT);
            double w = d(v, "win" + POS[i]);
            set(windows[i], Double.isNaN(w) ? "—" : w == 0 ? s(R.string.window_closed) : Math.round(w) + "%", w > 0 ? Ui.AMBER : Ui.TEXT);
            double b = d(v, "belt" + POS[i]);
            set(belts[i], Double.isNaN(b) ? "—" : b == 1 ? s(R.string.belt_on) : s(R.string.belt_off), b == 1 ? Ui.ACCENT : Ui.TEXT_2);
        }
        // health
        warnList.removeAllViews();
        String on = v == null ? "" : v.optString("warnUnclear", ""), off = v == null ? "" : v.optString("warnOff", "");
        if (on.isEmpty() && off.isEmpty()) {
            warnList.addView(Ui.text(c, "—", 18, Ui.MUTED));
        } else {
            // Values other than "off" are shown as unclear, not as a warning, until a lit light is seen on this car.
            if (!on.isEmpty()) for (String k : on.split(",")) warnList.addView(warnRow(k, false));
            TextView ok = Ui.text(c, off.isEmpty() ? "" : c.getString(R.string.warn_all_off, off.split(",").length), 16,
                    Ui.GREEN);
            ok.setPadding(Ui.dp(c, 4), Ui.dp(c, 8), 0, 0);
            if (!off.isEmpty()) warnList.addView(ok);
            if (!off.isEmpty()) {
                StringBuilder names = new StringBuilder();
                for (String k : off.split(",")) names.append(names.length() > 0 ? " · " : "").append(lightName(k));
                TextView list = Ui.text(c, names.toString(), 14, Ui.MUTED);
                list.setPadding(Ui.dp(c, 4), Ui.dp(c, 4), 0, 0);
                warnList.addView(list);
            }
        }
        double fc = d(v, "faultCount");
        faults.setText(Double.isNaN(fc) ? "—" : String.valueOf((int) fc));
        faults.setTextColor(fc > 0 ? Ui.AMBER : Ui.TEXT);
        v12.setText(fmt(d(v, "v12"), 1));
        StringBuilder t = new StringBuilder();
        boolean tyreWarn = false, tyreRead = false;
        for (int i = 0; i < 4; i++) {
            double ps = d(v, "tyreState" + POS[i]), lk = d(v, "tyreLeak" + POS[i]);
            if (!Double.isNaN(ps) || !Double.isNaN(lk)) tyreRead = true;
            if (ps > 0 || lk > 0) {
                tyreWarn = true;
                t.append(t.length() > 0 ? ", " : "").append(posName(i));
            }
        }
        tyreHealth.setText(!tyreRead ? "" : tyreWarn ? c.getString(R.string.tyre_warn, t.toString()) : s(R.string.tyre_ok));
        tyreHealth.setTextColor(tyreWarn ? Ui.AMBER : Ui.TEXT_2);
        // charging
        double gun = d(v, "chargeGun"), st = d(v, "chargeState"), kw = d(v, "chargeKw");
        boolean plugged = gun >= 2;
        boolean charging = plugged && (kw > 0.1 || st > 0);
        chState.setText(Double.isNaN(gun) ? "—" : !plugged ? s(R.string.charge_unplugged)
                : charging ? s(R.string.charge_charging) : s(R.string.charge_plugged));
        chState.setTextColor(charging ? Ui.GREEN : Ui.TEXT);
        chSoc.setText(fmt(d(v, "socPct"), 0) + (Double.isNaN(d(v, "socPct")) ? "" : "%"));
        chRange.setText(fmt(d(v, "rangeKm"), 0));
        chPower.setText(plugged ? fmt(kw, 1) : "—");
        double rh = d(v, "chargeRestH"), rm = d(v, "chargeRestM");
        chTime.setText(plugged && !Double.isNaN(rh) ? minutes(rh * 60 + rm) : "—");
        chAdded.setText(plugged ? fmt(d(v, "chargeAddedKwh"), 1) : "—");
    }

    // ------------------------------------------------------------------ helpers

    private View warnRow(String key, boolean lit) {
        TextView t = Ui.text(c, "○  " + lightName(key) + " · " + c.getString(R.string.warn_unclear), 16, lit ? Ui.AMBER : Ui.TEXT_2);
        t.setPadding(Ui.dp(c, 4), Ui.dp(c, 6), 0, Ui.dp(c, 6));
        return t;
    }

    private String lightName(String key) {
        int id = c.getResources().getIdentifier("light_" + key, "string", c.getPackageName());
        return id == 0 ? key : c.getString(id);
    }

    private String posName(int i) {
        int[] ids = {R.string.pos_fl, R.string.pos_fr, R.string.pos_rl, R.string.pos_rr};
        return s(ids[i]);
    }

    private String minutes(double m) {
        int total = (int) Math.round(m);
        return total >= 60 ? (total / 60) + ":" + String.format(Locale.US, "%02d", total % 60) : total + " " + s(R.string.unit_min);
    }

    private static void set(TextView t, String s, int color) { t.setText(s); t.setTextColor(color); }

    private String s(int id) { return c.getString(id); }

    private static double d(JSONObject j, String k) {
        if (j == null || j.isNull(k)) return Double.NaN;
        return j.optDouble(k, Double.NaN);
    }

    private static String fmt(double v, int decimals) {
        if (Double.isNaN(v)) return "—";
        return String.format(Locale.US, "%." + decimals + "f", v);
    }

    private LinearLayout.LayoutParams lp(float w, boolean start) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w);
        if (start) p.setMarginStart(Ui.dp(c, 12));
        return p;
    }

    private TextView cell(LinearLayout row, int label, boolean start) {
        return cellWithLabel(row, s(label), start);
    }

    /** Same cell style as the Drive tab: own panel, value centred above its label. */
    private TextView cellWithLabel(LinearLayout row, String label, boolean start) {
        LinearLayout cell = Ui.column(c);
        cell.setGravity(Gravity.CENTER);
        cell.setBackground(Ui.round(c, Ui.CARD_2, 14, 0));
        cell.setPadding(Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 12));
        TextView v = Ui.bold(c, "—", 22, Ui.TEXT);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        TextView l = Ui.text(c, label, 13, Ui.MUTED);
        l.setGravity(Gravity.CENTER);
        l.setMaxLines(2);
        cell.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 32)));
        cell.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        if (start) p.setMarginStart(Ui.dp(c, 8));
        row.addView(cell, p);
        return v;
    }
}
