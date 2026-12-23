package com.davidt.bydtoolkit;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** BYD Toolkit's small design system, built in code so the app needs no layout XML. */
final class Ui {
    private Ui() {}

    static final int BG = Color.rgb(11, 13, 16);
    static final int CARD = Color.rgb(21, 24, 29);
    static final int CARD_2 = Color.rgb(28, 32, 39);
    static final int STROKE = Color.rgb(38, 43, 51);
    static final int TEXT = Color.rgb(242, 244, 247);
    static final int TEXT_2 = Color.rgb(152, 162, 179);
    static final int MUTED = Color.rgb(102, 112, 133);
    static final int ACCENT = Color.rgb(61, 214, 198);
    static final int RED = Color.rgb(255, 69, 58);
    static final int GREEN = Color.rgb(48, 209, 88);
    static final int AMBER = Color.rgb(255, 176, 32);

    static int dp(Context c, float v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    static GradientDrawable round(Context c, int fill, float radiusDp, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) d.setStroke(dp(c, 1), stroke);
        return d;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(0, dp(c, 8), 0, dp(c, 8));
        return l;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = column(c);
        l.setBackground(round(c, CARD, 22, STROKE));
        int p = dp(c, 24);
        l.setPadding(p, p, p, p);
        return l;
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    static LinearLayout.LayoutParams gap(Context c, int startDp, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(c, startDp));
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    static TextView title(Context c, String s) {
        TextView t = text(c, s, 30, TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setPadding(0, 0, 0, dp(c, 12));
        return t;
    }

    static TextView text(Context c, String s, int sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setPadding(0, dp(c, 3), 0, dp(c, 3));
        return t;
    }

    static TextView bold(Context c, String s, int sp, int color) {
        TextView t = text(c, s, sp, color);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    /** Small capitals section label, e.g. "DASHCAM". */
    static TextView section(Context c, String s) {
        TextView t = text(c, s.toUpperCase(), 13, MUTED);
        t.setLetterSpacing(0.15f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setPadding(dp(c, 4), dp(c, 20), 0, dp(c, 10));
        return t;
    }

    static TextView chip(Context c, String s, int color) {
        TextView t = text(c, s, 14, color);
        t.setBackground(round(c, CARD_2, 14, STROKE));
        t.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(c, 8));
        t.setLayoutParams(lp);
        return t;
    }

    static void toast(Context c, String s) {
        android.widget.Toast.makeText(c, s, android.widget.Toast.LENGTH_LONG).show();
    }

    /** Rounded pill button. fill 0 = outlined. */
    static Button pill(Context c, String s, int fill, int textColor, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(18);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setStateListAnimator(null);
        b.setBackground(fill == 0 ? round(c, Color.TRANSPARENT, 28, textColor) : round(c, fill, 28, 0));
        b.setPadding(dp(c, 28), 0, dp(c, 28), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 56));
        lp.setMarginEnd(dp(c, 12));
        b.setLayoutParams(lp);
        b.setMinWidth(dp(c, 150));
        return b;
    }

    /** Plain button used on secondary screens. */
    static Button button(Context c, String s, View.OnClickListener l) {
        Button b = pill(c, s, CARD_2, TEXT, l);
        b.setTextSize(16);
        b.setMinWidth(dp(c, 110));
        return b;
    }

    /** Simple line icons drawn in code. */
    static final class Icon extends View {
        static final int GALLERY = 0, EVENT = 1, SETTINGS = 2, PLAY = 3;
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;

        Icon(Context c, int kind, int color) {
            super(c);
            this.kind = kind;
            this.color = color;
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), s = Math.min(w, h);
            p.setColor(color);
            p.setStrokeWidth(s * 0.08f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStyle(Paint.Style.STROKE);
            float m = s * 0.12f;
            RectF r = new RectF(m, m, s - m, s - m);
            if (kind == GALLERY) {
                RectF a = new RectF(m, m, s / 2 - s * 0.04f, s / 2 - s * 0.04f);
                float o = s / 2 - m + s * 0.04f;
                cv.drawRoundRect(a, s * 0.06f, s * 0.06f, p);
                a.offset(o, 0); cv.drawRoundRect(a, s * 0.06f, s * 0.06f, p);
                a.offset(-o, o); cv.drawRoundRect(a, s * 0.06f, s * 0.06f, p);
                a.offset(o, 0); cv.drawRoundRect(a, s * 0.06f, s * 0.06f, p);
            } else if (kind == EVENT) {
                Path z = new Path();
                z.moveTo(s * 0.58f, m);
                z.lineTo(s * 0.25f, s * 0.55f);
                z.lineTo(s * 0.5f, s * 0.55f);
                z.lineTo(s * 0.42f, s - m);
                z.lineTo(s * 0.75f, s * 0.42f);
                z.lineTo(s * 0.5f, s * 0.42f);
                z.close();
                cv.drawPath(z, p);
            } else if (kind == SETTINGS) {
                float cx = s / 2, cy = s / 2;
                cv.drawCircle(cx, cy, s * 0.14f, p);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI * i / 4;
                    cv.drawLine(cx + (float) Math.cos(a) * s * 0.26f, cy + (float) Math.sin(a) * s * 0.26f,
                            cx + (float) Math.cos(a) * s * 0.38f, cy + (float) Math.sin(a) * s * 0.38f, p);
                }
                cv.drawCircle(cx, cy, s * 0.26f, p);
            } else {
                cv.drawRoundRect(r, s * 0.12f, s * 0.12f, p);
                p.setStyle(Paint.Style.FILL);
                Path t = new Path();
                t.moveTo(s * 0.42f, s * 0.34f);
                t.lineTo(s * 0.66f, s * 0.5f);
                t.lineTo(s * 0.42f, s * 0.66f);
                t.close();
                cv.drawPath(t, p);
            }
        }
    }

    /** A big tappable tile with an icon, a title and one line of detail. */
    static LinearLayout tile(Context c, int icon, int color, String title, TextView detail, View.OnClickListener l) {
        LinearLayout t = card(c);
        t.setOnClickListener(l);
        t.setClickable(true);
        Icon i = new Icon(c, icon, color);
        LinearLayout box = new LinearLayout(c);
        box.setBackground(round(c, CARD_2, 14, 0));
        box.setGravity(Gravity.CENTER);
        box.addView(i, new LinearLayout.LayoutParams(dp(c, 30), dp(c, 30)));
        t.addView(box, new LinearLayout.LayoutParams(dp(c, 52), dp(c, 52)));
        TextView tt = bold(c, title, 20, TEXT);
        tt.setPadding(0, dp(c, 14), 0, 0);
        t.addView(tt);
        t.addView(detail);
        return t;
    }

    /** Pulsing status dot. */
    static final class Dot extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color = MUTED;
        private boolean pulse;
        private long start = System.currentTimeMillis();

        Dot(Context c) { super(c); }

        void set(int color, boolean pulse) {
            this.color = color;
            this.pulse = pulse;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float r = Math.min(getWidth(), getHeight()) / 2f;
            if (pulse) {
                float ph = ((System.currentTimeMillis() - start) % 1600) / 1600f;
                p.setColor(color);
                p.setAlpha((int) (110 * (1 - ph)));
                cv.drawCircle(r, r, r * (0.45f + 0.55f * ph), p);
                postInvalidateDelayed(40);
            }
            p.setColor(color);
            p.setAlpha(255);
            cv.drawCircle(r, r, r * 0.42f, p);
        }
    }

    /** Storage bar: recordings, other data, free space, and a marker at the recording limit. */
    static final class StorageBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float rec, other, limit;

        StorageBar(Context c) { super(c); }

        void set(float recFraction, float otherFraction, float limitFraction) {
            rec = recFraction;
            other = otherFraction;
            limit = limitFraction;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), rad = h / 2;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            cv.save();
            Path clip = new Path();
            clip.addRoundRect(new RectF(0, 0, w, h), rad, rad, Path.Direction.CW);
            cv.clipPath(clip);
            p.setColor(CARD_2);
            cv.drawRect(0, 0, w, h, p);
            float x0 = 0, x1 = w * Math.min(1, rec), x2 = w * Math.min(1, rec + other);
            p.setColor(RED);
            drawSpan(cv, x0, x1, h, w, rtl);
            p.setColor(Color.rgb(88, 96, 112));
            drawSpan(cv, x1, x2, h, w, rtl);
            cv.restore();
            if (limit > 0) {
                p.setColor(TEXT);
                float lx = w * Math.min(1, limit);
                if (rtl) lx = w - lx;
                cv.drawRect(lx - dp(getContext(), 1.5f), 0, lx + dp(getContext(), 1.5f), h, p);
            }
        }

        private void drawSpan(Canvas cv, float a, float b, float h, float w, boolean rtl) {
            if (rtl) cv.drawRect(w - b, 0, w - a, h, p);
            else cv.drawRect(a, 0, b, h, p);
        }
    }

    static String gb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0);
    }
}
