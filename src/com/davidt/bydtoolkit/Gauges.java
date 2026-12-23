package com.davidt.bydtoolkit;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Display-only dashboard widgets, drawn in code. */
final class Gauges {
    private Gauges() {}

    static Paint paint(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        return p;
    }

    /** Speed arc (0–max km/h) with the number in the middle and the gear row under it. */
    static final class Speed extends View {
        private double speed = Double.NaN;
        private int gear = -1;
        private float accel, brake;
        private final Paint track = paint(Ui.CARD_2), arc = paint(Ui.ACCENT), big = paint(Ui.TEXT),
                small = paint(Ui.TEXT_2), gearOn = paint(Ui.TEXT), gearOff = paint(Ui.MUTED);

        Speed(Context c) {
            super(c);
            for (Paint p : new Paint[]{track, arc}) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
            }
            big.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            big.setTextAlign(Paint.Align.CENTER);
            small.setTextAlign(Paint.Align.CENTER);
            gearOn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            gearOn.setTextAlign(Paint.Align.CENTER);
            gearOff.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            gearOff.setTextAlign(Paint.Align.CENTER);
        }

        void set(double speed, int gear, double accel, double brake) {
            this.speed = speed;
            this.gear = gear;
            this.accel = Double.isNaN(accel) ? 0 : (float) accel;
            this.brake = Double.isNaN(brake) ? 0 : (float) brake;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            // Two separate zones, nothing drawn on top of anything else:
            // the speed arc in the top ~78%, the gear row in its own strip below it.
            float gearH = h * 0.2f;
            float arcH = h - gearH;
            // A 240-degree arc is 1.5 radii tall (top to its two ends).
            float stroke = Math.max(6, Math.min(w, arcH) * 0.045f);
            float rad = Math.min(w * 0.36f, (arcH - stroke * 2) / 1.5f);
            float cx = w / 2, cy = stroke + rad;
            track.setStrokeWidth(stroke);
            arc.setStrokeWidth(stroke);
            RectF r = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);
            c.drawArc(r, 150, 240, false, track);
            if (!Double.isNaN(speed)) {
                float frac = (float) Math.min(1, speed / 180.0);
                if (frac > 0.005f) c.drawArc(r, 150, 240 * frac, false, arc);
            }
            big.setTextSize(rad * 0.62f);
            c.drawText(Double.isNaN(speed) ? "—" : String.valueOf(Math.round(speed)), cx, cy + rad * 0.2f, big);
            small.setTextSize(rad * 0.16f);
            c.drawText("km/h", cx, cy + rad * 0.48f, small);

            // gear row: the current gear in a filled pill, the others dimmed
            String[] gears = {"P", "R", "N", "D"};
            float gy = h - gearH / 2;
            float ts = Math.min(gearH * 0.5f, rad * 0.24f);
            float step = ts * 2.1f;
            float gx = cx - step * 1.5f;
            gearOn.setTextSize(ts);
            gearOff.setTextSize(ts);
            gearOn.setColor(android.graphics.Color.BLACK);
            Paint pill = paint(Ui.ACCENT);
            Paint.FontMetrics fm = gearOn.getFontMetrics();
            float base = gy - (fm.ascent + fm.descent) / 2;
            for (int i = 0; i < 4; i++) {
                boolean on = gear == i + 1 || (i == 3 && (gear == 5 || gear == 6));
                float x = gx + i * step;
                if (on) {
                    float pw = ts * 0.85f, ph = ts * 0.78f;
                    c.drawRoundRect(new RectF(x - pw, gy - ph, x + pw, gy + ph), ph, ph, pill);
                    String label = gear == 5 ? "M" : gear == 6 ? "S" : gears[i];
                    c.drawText(label, x, base, gearOn);
                } else {
                    c.drawText(gears[i], x, base, gearOff);
                }
            }
        }
    }

    /** Battery shape filled to the state of charge. */
    static final class Battery extends View {
        private double soc = Double.NaN;
        private final Paint shell = paint(Ui.TEXT_2), fill = paint(Ui.GREEN), bg = paint(Ui.CARD_2);

        Battery(Context c) {
            super(c);
            shell.setStyle(Paint.Style.STROKE);
        }

        void set(double soc) {
            this.soc = soc;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float d = getResources().getDisplayMetrics().density;
            shell.setStrokeWidth(2 * d);
            float capW = 6 * d;
            RectF body = new RectF(d, d, w - capW - 2 * d, h - d);
            float rad = h * 0.22f;
            c.drawRoundRect(body, rad, rad, bg);
            if (!Double.isNaN(soc)) {
                fill.setColor(soc < 15 ? Ui.RED : soc < 30 ? Ui.AMBER : Ui.GREEN);
                float inset = 4 * d;
                RectF f = new RectF(body.left + inset, body.top + inset,
                        body.left + inset + (body.width() - 2 * inset) * (float) (soc / 100.0), body.bottom - inset);
                c.drawRoundRect(f, rad * 0.6f, rad * 0.6f, fill);
            }
            c.drawRoundRect(body, rad, rad, shell);
            c.drawRoundRect(new RectF(w - capW - d, h * 0.32f, w - d, h * 0.68f), 2 * d, 2 * d, paint(Ui.TEXT_2));
        }
    }

    /** Top view of the car with the four tyre pressures. */
    static final class Tyres extends View {
        private final double[] kpa = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        private final double[] temp = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        private String unit = "bar";
        private final Paint body = paint(Ui.CARD_2), wheel = paint(Ui.TEXT_2), text = paint(Ui.TEXT), label = paint(Ui.MUTED);

        Tyres(Context c) {
            super(c);
            text.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            text.setTextAlign(Paint.Align.CENTER);
            label.setTextAlign(Paint.Align.CENTER);
        }

        void set(double fl, double fr, double rl, double rr, String unit) {
            set(fl, fr, rl, rr, null, unit);
        }

        void set(double fl, double fr, double rl, double rr, double[] temps, String unit) {
            kpa[0] = fl; kpa[1] = fr; kpa[2] = rl; kpa[3] = rr;
            for (int i = 0; i < 4; i++) temp[i] = temps == null ? Double.NaN : temps[i];
            this.unit = unit;
            invalidate();
        }

        static String format(double kpa, String unit) {
            if (Double.isNaN(kpa)) return "—";
            if ("psi".equals(unit)) return String.format(java.util.Locale.US, "%.1f", kpa * 0.1450377);
            if ("kpa".equals(unit)) return String.valueOf(Math.round(kpa));
            return String.format(java.util.Locale.US, "%.1f", kpa / 100.0);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float carW = Math.min(w * 0.26f, h * 0.42f), carH = h * 0.86f;
            float cx = w / 2, top = (h - carH) / 2;
            RectF car = new RectF(cx - carW / 2, top, cx + carW / 2, top + carH);
            c.drawRoundRect(car, carW * 0.35f, carW * 0.35f, body);
            Paint glass = paint(Ui.STROKE);
            c.drawRoundRect(new RectF(car.left + carW * 0.14f, top + carH * 0.2f, car.right - carW * 0.14f, top + carH * 0.36f), carW * 0.08f, carW * 0.08f, glass);
            c.drawRoundRect(new RectF(car.left + carW * 0.14f, top + carH * 0.74f, car.right - carW * 0.14f, top + carH * 0.84f), carW * 0.08f, carW * 0.08f, glass);
            float ww = carW * 0.16f, wh = carH * 0.16f;
            float[][] pos = {{car.left - ww * 0.6f, top + carH * 0.14f}, {car.right - ww * 0.4f, top + carH * 0.14f},
                    {car.left - ww * 0.6f, top + carH * 0.7f}, {car.right - ww * 0.4f, top + carH * 0.7f}};
            text.setTextSize(Math.min(w * 0.075f, h * 0.13f));
            label.setTextSize(text.getTextSize() * 0.45f);
            for (int i = 0; i < 4; i++) {
                boolean low = !Double.isNaN(kpa[i]) && kpa[i] < 200;
                wheel.setColor(Double.isNaN(kpa[i]) ? Ui.MUTED : low ? Ui.AMBER : Ui.ACCENT);
                c.drawRoundRect(new RectF(pos[i][0], pos[i][1], pos[i][0] + ww, pos[i][1] + wh), ww * 0.35f, ww * 0.35f, wheel);
                boolean left = i % 2 == 0;
                float tx = left ? (car.left - ww) / 2 : (car.right + ww + w) / 2;
                float ty = pos[i][1] + wh * 0.62f;
                text.setColor(low ? Ui.AMBER : Ui.TEXT);
                c.drawText(format(kpa[i], unit), tx, ty, text);
                String sub = unit.toUpperCase();
                if (!Double.isNaN(temp[i])) sub += "  ·  " + Math.round(temp[i]) + "°C";
                c.drawText(sub, tx, ty + label.getTextSize() * 1.4f, label);
            }
        }
    }
}
