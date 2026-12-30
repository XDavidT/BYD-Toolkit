package com.davidt.bydtoolkit;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One day as a horizontal time bar: recorded stretches in teal, event clips in amber, saved clips
 * in green. Touch and slide to see the time under the finger; lift to play from that moment.
 * Follows the layout direction, so in Hebrew the day runs from right to left.
 */
public class TimelineView extends View {

    public interface Listener { void onPick(long timeMs); }

    static final class Seg {
        long start, end;
        int kind; // 0 normal, 1 event, 2 saved
    }

    private final List<Seg> segs = new ArrayList<Seg>();
    private long dayStart;
    private float fromH = 0, toH = 24;
    private long cursor = -1;
    private Listener listener;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    public TimelineView(Context c) {
        super(c);
        setMinimumHeight(Ui.dp(c, 120));
    }

    void setListener(Listener l) { listener = l; }

    /** Segments of one day; fit = zoom to the recorded hours, else the whole 24 hours. */
    void setDay(long dayStartMs, List<Seg> s, boolean fit) {
        dayStart = dayStartMs;
        segs.clear();
        segs.addAll(s);
        fromH = 0;
        toH = 24;
        if (fit && !s.isEmpty()) {
            long a = Long.MAX_VALUE, b = 0;
            for (Seg g : s) { a = Math.min(a, g.start); b = Math.max(b, g.end); }
            fromH = Math.max(0, (float) Math.floor((a - dayStart) / 3600_000f));
            toH = Math.min(24, (float) Math.ceil((b - dayStart) / 3600_000f));
            if (toH - fromH < 2) {
                toH = Math.min(24, fromH + 2);
                fromH = Math.max(0, toH - 2);
            }
        }
        cursor = -1;
        invalidate();
    }

    void setCursor(long ms) { cursor = ms; invalidate(); }

    private boolean rtl() { return getLayoutDirection() == LAYOUT_DIRECTION_RTL; }

    private float pad() { return Ui.dp(getContext(), 20); }

    private float xOf(long ms) {
        float w = getWidth() - 2 * pad();
        float f = ((ms - dayStart) / 3600_000f - fromH) / (toH - fromH);
        f = Math.max(0, Math.min(1, f));
        return rtl() ? getWidth() - pad() - f * w : pad() + f * w;
    }

    private long msOf(float x) {
        float w = getWidth() - 2 * pad();
        float f = rtl() ? (getWidth() - pad() - x) / w : (x - pad()) / w;
        f = Math.max(0, Math.min(1, f));
        return dayStart + (long) ((fromH + f * (toH - fromH)) * 3600_000f);
    }

    @Override protected void onDraw(Canvas cv) {
        Context c = getContext();
        float h = getHeight();
        float barTop = Ui.dp(c, 34), barBottom = h - Ui.dp(c, 34);
        // bar background
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.CARD_2);
        r.set(pad(), barTop, getWidth() - pad(), barBottom);
        cv.drawRoundRect(r, Ui.dp(c, 8), Ui.dp(c, 8), p);
        // hour ticks and labels
        float span = toH - fromH;
        int step = span <= 4 ? 1 : span <= 8 ? 1 : span <= 14 ? 2 : 3;
        p.setTextSize(Ui.dp(c, 15));
        p.setTextAlign(Paint.Align.CENTER);
        for (int hr = (int) Math.ceil(fromH); hr <= toH; hr++) {
            float x = xOf(dayStart + hr * 3600_000L);
            p.setColor(Ui.STROKE);
            p.setStrokeWidth(Ui.dp(c, 1));
            cv.drawLine(x, barTop, x, barBottom, p);
            if (hr % step == 0) {
                p.setColor(Ui.TEXT_2);
                cv.drawText(String.format(Locale.US, "%02d:00", hr % 24), x, h - Ui.dp(c, 10), p);
            }
        }
        // recordings: normal first, then saved and events on top
        for (int pass = 0; pass < 3; pass++) {
            for (Seg g : segs) {
                if ((pass == 0 && g.kind != 0) || (pass == 1 && g.kind != 2) || (pass == 2 && g.kind != 1)) continue;
                p.setColor(g.kind == 1 ? Ui.AMBER : g.kind == 2 ? Ui.GREEN : Ui.ACCENT);
                float x1 = xOf(g.start), x2 = xOf(g.end);
                float a = Math.min(x1, x2), b = Math.max(x1, x2);
                if (b - a < Ui.dp(c, 3)) b = a + Ui.dp(c, 3);
                float inset = g.kind == 0 ? Ui.dp(c, 6) : Ui.dp(c, 2);
                r.set(a, barTop + inset, b, barBottom - inset);
                cv.drawRoundRect(r, Ui.dp(c, 3), Ui.dp(c, 3), p);
            }
        }
        // cursor with its time
        if (cursor >= 0) {
            float x = xOf(cursor);
            p.setColor(Ui.TEXT);
            p.setStrokeWidth(Ui.dp(c, 3));
            cv.drawLine(x, barTop - Ui.dp(c, 4), x, barBottom + Ui.dp(c, 4), p);
            String t = new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date(cursor));
            p.setTextSize(Ui.dp(c, 18));
            p.setFakeBoldText(true);
            float tw = p.measureText(t) / 2 + Ui.dp(c, 10);
            float cx = Math.max(tw, Math.min(getWidth() - tw, x));
            p.setColor(Ui.TEXT);
            r.set(cx - tw, 0, cx + tw, Ui.dp(c, 28));
            cv.drawRoundRect(r, Ui.dp(c, 14), Ui.dp(c, 14), p);
            p.setColor(Ui.BG);
            cv.drawText(t, cx, Ui.dp(c, 21), p);
            p.setFakeBoldText(false);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                // fall through
            case MotionEvent.ACTION_MOVE:
                setCursor(msOf(e.getX()));
                return true;
            case MotionEvent.ACTION_UP:
                long ms = msOf(e.getX());
                setCursor(ms);
                if (listener != null) listener.onPick(ms);
                return true;
            case MotionEvent.ACTION_CANCEL:
                setCursor(-1);
                return true;
        }
        return super.onTouchEvent(e);
    }
}
