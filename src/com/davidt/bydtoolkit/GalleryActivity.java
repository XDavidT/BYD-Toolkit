package com.davidt.bydtoolkit;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ThumbnailUtils;
import android.os.Bundle;
import android.os.Handler;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Recordings one day at a time. A slim bar on top holds the day (tap it for a list of days),
 * earlier/later day arrows and the all/events/saved filter. The rest of the screen is the day's
 * hours that have recordings, newest hour first, each a row of clips that scrolls sideways.
 */
public class GalleryActivity extends Activity {

    private int mode = 0; // 0 all, 1 saved, 2 events
    private String day; // yyyyMMdd shown now
    /** day -> clips of that day, oldest first */
    private final TreeMap<String, List<File>> days = new TreeMap<String, List<File>>();
    /** every clip of the filter, newest first: the player's list, so playback runs on across days */
    private final ArrayList<String> playlist = new ArrayList<String>();
    /** the day's hours, newest first; each hour's clips oldest first */
    private final List<List<File>> hours = new ArrayList<List<File>>();

    private TextView prevBtn, nextBtn, dayBtn, summary, empty;
    private final TextView[] filters = new TextView[3];
    private ListView hourList;
    private HourAdapter adapter;
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(160);
    private final ExecutorService thumbLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService lister = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler();
    private int loadSeq;

    private static final SimpleDateFormat KEY = new SimpleDateFormat("yyyyMMdd", Locale.US);
    /** Keeps numbers like "08:39–19:10" and "12.7 GB" in their own order inside Hebrew text. */
    static String ltr(String s) { return "\u2066" + s + "\u2069"; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mode = getIntent().getIntExtra("mode", 0);
        if (b != null) {
            day = b.getString("day");
            mode = b.getInt("mode", mode);
        }
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.BG);
        getWindow().setStatusBarColor(Ui.BG);

        // ---- slim top bar ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(20), dp(10), dp(20), dp(6));
        TextView title = Ui.bold(this, getString(R.string.gallery), 22, Ui.TEXT);
        title.setPadding(0, 0, dp(20), 0);
        bar.addView(title);
        // Earlier day sits at the start side and points there (right in Hebrew), later day at the end side.
        boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        prevBtn = iconBtn(rtl ? "\u203A" : "\u2039", getString(R.string.day_prev));
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { step(-1); }
        });
        bar.addView(prevBtn);
        dayBtn = new TextView(this);
        dayBtn.setTextSize(18);
        dayBtn.setTextColor(Ui.TEXT);
        dayBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        dayBtn.setGravity(Gravity.CENTER);
        dayBtn.setSingleLine(true);
        dayBtn.setPadding(dp(18), 0, dp(18), 0);
        dayBtn.setBackground(Ui.round(this, Ui.CARD_2, 20, Ui.STROKE));
        dayBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickDay(); }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        dlp.setMarginStart(dp(8));
        dlp.setMarginEnd(dp(8));
        bar.addView(dayBtn, dlp);
        nextBtn = iconBtn(rtl ? "\u2039" : "\u203A", getString(R.string.day_next));
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { step(1); }
        });
        bar.addView(nextBtn);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        // segmented filter
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Ui.round(this, Ui.CARD_2, 20, Ui.STROKE));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        int[] names = {R.string.filter_all, R.string.filter_events, R.string.filter_saved};
        final int[] modes = {0, 2, 1};
        for (int i = 0; i < 3; i++) {
            final int m = modes[i];
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextSize(15);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(16), 0, dp(16), 0);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { mode = m; reload(); }
            });
            t.setTag(m);
            filters[i] = t;
            seg.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        }
        bar.addView(seg);
        root.addView(bar);

        summary = Ui.text(this, "", 14, Ui.TEXT_2);
        summary.setPadding(dp(22), 0, dp(22), dp(6));
        root.addView(summary);

        empty = Ui.text(this, getString(R.string.no_recordings), 18, Ui.TEXT_2);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, dp(60), 0, 0);
        root.addView(empty);

        hourList = new ListView(this);
        hourList.setDivider(null);
        hourList.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        hourList.setClipToPadding(false);
        hourList.setPadding(0, 0, 0, dp(12));
        adapter = new HourAdapter();
        hourList.setAdapter(adapter);
        root.addView(hourList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        paintFilters();
    }

    private int dp(float v) { return Ui.dp(this, v); }

    private TextView iconBtn(String glyph, String desc) {
        TextView t = new TextView(this);
        t.setText(glyph);
        t.setTextSize(26);
        t.setTextColor(Ui.TEXT);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setTextDirection(View.TEXT_DIRECTION_LTR); // draw the arrow as written, not mirrored
        t.setPadding(0, 0, 0, dp(3));
        t.setContentDescription(desc);
        t.setBackground(Ui.round(this, Ui.CARD_2, 20, Ui.STROKE));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return t;
    }

    private void paintFilters() {
        for (TextView t : filters) {
            boolean on = (Integer) t.getTag() == mode;
            t.setBackground(on ? Ui.round(this, Ui.ACCENT, 17, 0) : null);
            t.setTextColor(on ? Color.BLACK : Ui.TEXT_2);
            t.setTypeface(on ? Typeface.create("sans-serif-medium", Typeface.BOLD) : Typeface.DEFAULT);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("day", day);
        out.putInt("mode", mode);
    }

    @Override protected void onResume() {
        super.onResume();
        reload();
    }

    @Override protected void onDestroy() {
        thumbLoader.shutdownNow();
        lister.shutdownNow();
        super.onDestroy();
    }

    /** mode 0: everything, 1: saved, 2: event clips. Newest first. Both clip folders (card and internal). */
    static List<File> listRecordings(android.content.Context c, int mode) {
        List<File> out = new ArrayList<File>();
        for (String root : Storage.roots(c)) {
            if (mode == 0) collect(new File(root, "Recordings"), out);
            if (mode != 2) collect(new File(root, "Saved"), out);
            if (mode != 1) collect(new File(root, "Events"), out);
            if (mode == 2) { // parking-mode clips count as events too
                List<File> rec = new ArrayList<File>();
                collect(new File(root, "Recordings"), rec);
                for (File f : rec) if (isParking(f)) out.add(f);
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) { return b.getName().compareTo(a.getName()); }
        });
        return out;
    }

    private static void collect(File dir, List<File> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".mp4") && f.length() > 0) out.add(f);
        }
    }

    private void reload() {
        paintFilters();
        final int seq = ++loadSeq;
        final int m = mode;
        final String current = RecorderService.lastStatus != null ? RecorderService.lastStatus.optString("file", "") : "";
        lister.execute(new Runnable() {
            @Override public void run() {
                final List<File> all = listRecordings(GalleryActivity.this, m);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (seq != loadSeq || isFinishing()) return;
                        days.clear();
                        playlist.clear();
                        for (File f : all) {
                            if (f.getAbsolutePath().equals(current)) continue; // still being written
                            playlist.add(f.getAbsolutePath());
                            String k = KEY.format(parseStart(f));
                            List<File> l = days.get(k);
                            if (l == null) days.put(k, l = new ArrayList<File>());
                            l.add(0, f); // all is newest first, so this keeps each day oldest first
                        }
                        if (day == null || !days.containsKey(day)) day = days.isEmpty() ? null : days.lastKey();
                        renderDay();
                    }
                });
            }
        });
    }

    private void show(String k) {
        day = k;
        renderDay();
        hourList.setSelection(0);
    }

    /** -1 = the previous day with recordings, +1 = the next one. */
    private void step(int dir) {
        if (day == null) return;
        String k = dir < 0 ? days.lowerKey(day) : days.higherKey(day);
        if (k != null) show(k);
    }

    private String dayName(String k) {
        if (isToday(k)) return getString(R.string.today) + ", " + new SimpleDateFormat("d MMMM", Locale.getDefault()).format(keyDate(k));
        if (isYesterday(k)) return getString(R.string.yesterday) + ", " + new SimpleDateFormat("d MMMM", Locale.getDefault()).format(keyDate(k));
        return new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(keyDate(k));
    }

    private void renderDay() {
        boolean none = day == null;
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        hourList.setVisibility(none ? View.GONE : View.VISIBLE);
        setEnabled(prevBtn, !none && days.lowerKey(day) != null);
        setEnabled(nextBtn, !none && days.higherKey(day) != null);
        hours.clear();
        if (none) {
            dayBtn.setText(R.string.no_recordings_short);
            summary.setText("");
            adapter.notifyDataSetChanged();
            return;
        }
        dayBtn.setText(dayName(day) + "  \u25BE");
        List<File> l = days.get(day);
        long bytes = 0;
        int ev = 0;
        List<File> hour = null;
        int lastHour = -1;
        Calendar cal = Calendar.getInstance();
        for (File f : l) {
            bytes += f.length();
            if (isEvent(f)) ev++;
            cal.setTime(parseStart(f));
            int h = cal.get(Calendar.HOUR_OF_DAY);
            if (h != lastHour) {
                hour = new ArrayList<File>();
                hours.add(0, hour); // newest hour first
                lastHour = h;
            }
            hour.add(f);
        }
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        String span = l.isEmpty() ? "" : ltr(hm.format(parseStart(l.get(0))) + "–"
                + hm.format(new Date(endOf(l.get(l.size() - 1), parseStart(l.get(l.size() - 1)).getTime()))));
        String s = getString(R.string.day_summary, l.size(), span, ltr(Ui.gb(bytes)));
        if (ev > 0) s += "  ·  " + events(ev);
        summary.setText(s);
        adapter.notifyDataSetChanged();
    }

    private void setEnabled(TextView t, boolean on) {
        t.setEnabled(on);
        t.setAlpha(on ? 1f : 0.3f);
    }

    /** Clip end: its last write time, kept within 15 minutes of its start. */
    static long endOf(File f, long start) {
        long e = f.lastModified();
        if (e <= start || e - start > 15 * 60_000L) e = start + 60_000L;
        return e;
    }

    private static Date keyDate(String k) {
        try { return KEY.parse(k); } catch (Exception e) { return new Date(); }
    }

    private String events(int n) { return n == 1 ? getString(R.string.events_one) : getString(R.string.events_short, n); }

    private String clips(int n) { return n == 1 ? getString(R.string.clips_one) : getString(R.string.clips_count, n); }

    private static boolean isYesterday(String k) {
        Calendar y = Calendar.getInstance();
        y.add(Calendar.DAY_OF_MONTH, -1);
        return k.equals(KEY.format(y.getTime()));
    }

    private static boolean isToday(String k) {
        return k.equals(KEY.format(new Date()));
    }

    /** Days that have recordings, newest first, as a grid of tiles. */
    private void pickDay() {
        if (days.isEmpty()) return;
        final AlertDialog[] dlg = new AlertDialog[1];
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(5);
        grid.setPadding(dp(16), dp(8), dp(16), dp(8));
        SimpleDateFormat wd = new SimpleDateFormat("EEEE", Locale.getDefault());
        SimpleDateFormat dm = new SimpleDateFormat("d.M", Locale.getDefault());
        for (final String k : days.descendingKeySet()) {
            List<File> l = days.get(k);
            int ev = 0;
            for (File f : l) if (isEvent(f)) ev++;
            boolean sel = k.equals(day);
            LinearLayout t = Ui.column(this);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(8), dp(10), dp(8), dp(10));
            t.setBackground(Ui.round(this, sel ? Ui.ACCENT : Ui.CARD_2, 14, 0));
            int fg = sel ? Color.BLACK : Ui.TEXT;
            TextView a = Ui.text(this, isToday(k) ? getString(R.string.today) : isYesterday(k) ? getString(R.string.yesterday)
                    : wd.format(keyDate(k)), 13, sel ? Color.BLACK : Ui.TEXT_2);
            TextView bb = Ui.bold(this, dm.format(keyDate(k)), 20, fg);
            TextView c = Ui.text(this, clips(l.size()) + (ev > 0 ? " · " + events(ev) : ""),
                    12, sel ? Color.BLACK : ev > 0 ? Ui.AMBER : Ui.TEXT_2);
            for (TextView x : new TextView[]{a, bb, c}) { x.setGravity(Gravity.CENTER); t.addView(x); }
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (dlg[0] != null) dlg[0].dismiss();
                    show(k);
                }
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = dp(132);
            lp.setMargins(dp(5), dp(5), dp(5), dp(5));
            grid.addView(t, lp);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(grid);
        dlg[0] = new AlertDialog.Builder(this).setTitle(R.string.pick_day).setView(sv)
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void play(File f, long offsetMs) {
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("playlist", playlist);
        i.putExtra("index", playlist.indexOf(f.getAbsolutePath()));
        i.putExtra("seek", (int) offsetMs);
        startActivity(i);
    }

    // ---- hour rows ----

    private final class HourAdapter extends BaseAdapter {
        @Override public int getCount() { return hours.size(); }
        @Override public Object getItem(int i) { return hours.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            List<File> clips = hours.get(pos);
            LinearLayout row = new LinearLayout(GalleryActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPaddingRelative(dp(16), dp(6), 0, dp(6));
            // hour label
            LinearLayout lab = Ui.column(GalleryActivity.this);
            lab.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            lab.setPadding(0, dp(8), 0, 0);
            Calendar cal = Calendar.getInstance();
            cal.setTime(parseStart(clips.get(0)));
            TextView h = Ui.bold(GalleryActivity.this, String.format(Locale.US, "%02d:00", cal.get(Calendar.HOUR_OF_DAY)), 20, Ui.TEXT);
            lab.addView(h);
            int ev = 0;
            for (File f : clips) if (isEvent(f)) ev++;
            lab.addView(Ui.text(GalleryActivity.this, clips(clips.size()), 13, Ui.TEXT_2));
            if (ev > 0) lab.addView(Ui.text(GalleryActivity.this, events(ev), 13, Ui.AMBER));
            row.addView(lab, new LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
            HorizontalScrollView hs = new HorizontalScrollView(GalleryActivity.this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setClipToPadding(false);
            hs.setPaddingRelative(0, 0, dp(20), 0);
            LinearLayout strip = new LinearLayout(GalleryActivity.this);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            for (File f : clips) strip.addView(card(f));
            hs.addView(strip);
            row.addView(hs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return row;
        }
    }

    static final int PARKING = Color.rgb(100, 170, 255);

    /** A clip that parking mode recorded because something moved near the car. */
    static boolean isParking(File f) { return f.getName().contains("_P"); }

    static final int THUMB_W = 224, THUMB_H = 168; // dp, 4:3 like the 2x2 recording

    /** One clip: the picture with its start time on it, and a tag for event or saved clips. */
    private View card(final File f) {
        final String path = f.getAbsolutePath();
        FrameLayout c = new FrameLayout(this);
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(Ui.round(this, Ui.CARD_2, 12, 0));
        iv.setClipToOutline(true);
        iv.setTag(path);
        c.addView(iv, new FrameLayout.LayoutParams(dp(THUMB_W), dp(THUMB_H)));
        // dark band at the bottom with the time
        View scrim = new View(this);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Color.argb(210, 0, 0, 0), Color.argb(0, 0, 0, 0)});
        g.setCornerRadii(new float[]{0, 0, 0, 0, dp(12), dp(12), dp(12), dp(12)});
        scrim.setBackground(g);
        c.addView(scrim, new FrameLayout.LayoutParams(dp(THUMB_W), dp(56), Gravity.BOTTOM));
        long s = parseStart(f).getTime();
        long mins = Math.max(1, (endOf(f, s) - s + 30_000) / 60_000);
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.HORIZONTAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(dp(12), 0, dp(12), dp(8));
        TextView time = Ui.bold(this, new SimpleDateFormat("HH:mm", Locale.US).format(new Date(s)), 18, Color.WHITE);
        info.addView(time, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        info.addView(Ui.text(this, getString(R.string.minutes_short, mins), 13, Color.argb(220, 255, 255, 255)));
        c.addView(info, new FrameLayout.LayoutParams(dp(THUMB_W), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        // event / saved tag in the top corner
        int mark = isEvent(f) ? Ui.AMBER : isSaved(f) ? Ui.GREEN : isParking(f) ? PARKING : 0;
        if (mark != 0) {
            TextView tag = Ui.bold(this, getString(isEvent(f) ? R.string.event_badge : isSaved(f) ? R.string.saved_badge
                    : R.string.parking_badge), 13, Color.BLACK);
            tag.setBackground(Ui.round(this, mark, 10, 0));
            tag.setPadding(dp(10), dp(2), dp(10), dp(2));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            tl.setMargins(dp(8), dp(8), dp(8), 0);
            c.addView(tag, tl);
            View frame = new View(this);
            frame.setBackground(Ui.round(this, Color.TRANSPARENT, 12, mark));
            c.addView(frame, new FrameLayout.LayoutParams(dp(THUMB_W), dp(THUMB_H)));
        }
        c.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { play(f, 0); }
        });
        c.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                fileActions(GalleryActivity.this, f, new Runnable() {
                    @Override public void run() { reload(); }
                });
                return true;
            }
        });
        c.setForeground(getDrawable(android.R.drawable.list_selector_background));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(THUMB_W), dp(THUMB_H));
        lp.setMarginEnd(dp(10));
        c.setLayoutParams(lp);
        Bitmap bm = thumbs.get(path);
        if (bm != null) iv.setImageBitmap(bm);
        else loadThumb(iv, path);
        return c;
    }

    /** For a test render: pictures to show instead of reading the videos. */
    static Bitmap testThumb;

    private void loadThumb(final ImageView iv, final String path) {
        if (testThumb != null) { iv.setImageBitmap(testThumb); return; }
        thumbLoader.execute(new Runnable() {
            @Override public void run() {
                final Bitmap bm = ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND);
                if (bm == null) return;
                main.post(new Runnable() {
                    @Override public void run() {
                        thumbs.put(path, bm);
                        if (path.equals(iv.getTag())) iv.setImageBitmap(bm);
                    }
                });
            }
        });
    }

    static Date parseStart(File f) {
        try {
            return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(f.getName().substring(0, 15));
        } catch (Exception e) {
            return new Date(f.lastModified());
        }
    }

    static String dayOf(File f) {
        return new SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(parseStart(f));
    }

    static String timeRange(File f) {
        SimpleDateFormat t = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        return t.format(parseStart(f)) + " – " + t.format(new Date(f.lastModified()));
    }

    static boolean isSaved(File f) {
        return f.getParentFile() != null && f.getParentFile().getName().equals("Saved");
    }

    static boolean isEvent(File f) {
        return f.getParentFile() != null && f.getParentFile().getName().equals("Events");
    }

    /** Copies a recording to Download/BYD Toolkit, where other apps and USB can reach it. */
    static void export(final Activity a, final File f) {
        Ui.toast(a, a.getString(R.string.exporting));
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                File dest = new File(new File("/sdcard/Download", "BYD Toolkit"), f.getName());
                try {
                    dest.getParentFile().mkdirs();
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    java.io.FileOutputStream out = new java.io.FileOutputStream(dest);
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    out.close();
                    ok = true;
                } catch (Exception e) {
                    dest.delete();
                }
                final boolean done = ok;
                final String path = dest.getAbsolutePath();
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Ui.toast(a, done ? a.getString(R.string.exported, path) : a.getString(R.string.action_failed));
                    }
                });
            }
        }).start();
    }

    /** Keep (move to Saved, never rotated out) or delete a recording. */
    static void fileActions(final Activity a, final File f, final Runnable done) {
        final boolean saved = isSaved(f) || isEvent(f);
        String[] opts = {a.getString(saved ? R.string.unsave : R.string.save), a.getString(R.string.export),
                a.getString(R.string.delete), a.getString(R.string.share_link)};
        new AlertDialog.Builder(a).setTitle(f.getName()).setItems(opts, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                if (which == 3) {
                    Share.start(a, f);
                } else if (which == 1) {
                    export(a, f);
                } else if (which == 0) {
                    File dest;
                    if (saved) {
                        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(parseStart(f));
                        File dir = new File(new File(Storage.rootOf(f), "Recordings"), day);
                        dir.mkdirs();
                        dest = new File(dir, f.getName());
                    } else {
                        File dir = new File(Storage.rootOf(f), "Saved");
                        dir.mkdirs();
                        dest = new File(dir, f.getName());
                    }
                    if (!f.renameTo(dest)) Ui.toast(a, a.getString(R.string.action_failed));
                    done.run();
                } else {
                    new AlertDialog.Builder(a).setMessage(R.string.confirm_delete)
                            .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d2, int w) {
                                    if (!f.delete()) Ui.toast(a, a.getString(R.string.action_failed));
                                    done.run();
                                }
                            })
                            .setNegativeButton(android.R.string.cancel, null).show();
                }
            }
        }).show();
    }

}
