package com.davidt.bydtoolkit;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.ThumbnailUtils;
import android.os.Bundle;
import android.os.Handler;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.DatePicker;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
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
 * Recordings one day at a time: a strip of the days that have recordings, a 24-hour timeline of
 * the chosen day (tap a moment to play from it), and the day's clips grouped by hour.
 */
public class GalleryActivity extends Activity {

    private int mode = 0; // 0 all, 1 saved, 2 events
    private boolean fit = true; // timeline zoomed to the recorded hours
    private String day; // yyyyMMdd shown now
    /** day -> clips of that day, oldest first */
    private final TreeMap<String, List<File>> days = new TreeMap<String, List<File>>();
    /** every clip of the filter, newest first: the player's list, so playback runs on across days */
    private final ArrayList<String> playlist = new ArrayList<String>();
    private final List<List<File>> hours = new ArrayList<List<File>>();

    private Button allBtn, savedBtn, eventsBtn, prevBtn, nextBtn, fitBtn;
    private TextView dayTitle, daySummary, empty;
    private LinearLayout dayStrip;
    private HorizontalScrollView dayScroll;
    private TimelineView timeline;
    private ListView hourList;
    private HourAdapter adapter;
    private String highlight; // clip path picked on the timeline
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(120);
    private final ExecutorService thumbLoader = Executors.newSingleThreadExecutor();
    private final ExecutorService lister = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler();
    private int loadSeq;

    private static final SimpleDateFormat KEY = new SimpleDateFormat("yyyyMMdd", Locale.US);

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mode = getIntent().getIntExtra("mode", 0);
        if (b != null) {
            day = b.getString("day");
            mode = b.getInt("mode", mode);
            fit = b.getBoolean("fit", true);
        }
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.BG);
        getWindow().setStatusBarColor(Ui.BG);
        int pad = Ui.dp(this, 24);
        root.setPadding(pad, Ui.dp(this, 12), pad, 0);

        // Title and filters
        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.title(this, getString(R.string.gallery));
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        allBtn = Ui.button(this, getString(R.string.filter_all), new View.OnClickListener() {
            @Override public void onClick(View v) { mode = 0; reload(); }
        });
        eventsBtn = Ui.button(this, getString(R.string.filter_events), new View.OnClickListener() {
            @Override public void onClick(View v) { mode = 2; reload(); }
        });
        savedBtn = Ui.button(this, getString(R.string.filter_saved), new View.OnClickListener() {
            @Override public void onClick(View v) { mode = 1; reload(); }
        });
        top.addView(allBtn);
        top.addView(eventsBtn);
        top.addView(savedBtn);
        root.addView(top);

        // Day navigation: earlier day, the day's name, later day, today, pick a date
        LinearLayout nav = Ui.row(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(0, Ui.dp(this, 10), 0, 0);
        prevBtn = Ui.button(this, getString(R.string.day_prev), new View.OnClickListener() {
            @Override public void onClick(View v) { step(-1); }
        });
        nav.addView(prevBtn);
        dayTitle = Ui.bold(this, "", 24, Ui.TEXT);
        dayTitle.setGravity(Gravity.CENTER);
        nav.addView(dayTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nextBtn = Ui.button(this, getString(R.string.day_next), new View.OnClickListener() {
            @Override public void onClick(View v) { step(1); }
        });
        nav.addView(nextBtn);
        nav.addView(Ui.button(this, getString(R.string.day_latest), new View.OnClickListener() {
            @Override public void onClick(View v) { if (!days.isEmpty()) show(days.lastKey(), true); }
        }));
        nav.addView(Ui.button(this, getString(R.string.day_pick), new View.OnClickListener() {
            @Override public void onClick(View v) { pickDate(); }
        }));
        root.addView(nav);

        // Days that have recordings
        dayScroll = new HorizontalScrollView(this);
        dayScroll.setHorizontalScrollBarEnabled(false);
        dayStrip = Ui.row(this);
        dayStrip.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        dayScroll.addView(dayStrip);
        root.addView(dayScroll);

        // Summary and timeline
        LinearLayout sumRow = Ui.row(this);
        sumRow.setGravity(Gravity.CENTER_VERTICAL);
        daySummary = Ui.text(this, "", 16, Ui.TEXT_2);
        sumRow.addView(daySummary, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fitBtn = Ui.button(this, "", new View.OnClickListener() {
            @Override public void onClick(View v) { fit = !fit; renderDay(); }
        });
        sumRow.addView(fitBtn);
        root.addView(sumRow);
        timeline = new TimelineView(this);
        timeline.setListener(new TimelineView.Listener() {
            @Override public void onPick(long ms) { playAt(ms); }
        });
        root.addView(timeline, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 120)));
        root.addView(Ui.text(this, getString(R.string.timeline_hint), 14, Ui.MUTED));

        empty = Ui.text(this, getString(R.string.no_recordings), 18, Color.GRAY);
        empty.setPadding(0, Ui.dp(this, 24), 0, 0);
        root.addView(empty);

        hourList = new ListView(this);
        hourList.setDivider(null);
        adapter = new HourAdapter();
        hourList.setAdapter(adapter);
        root.addView(hourList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("day", day);
        out.putInt("mode", mode);
        out.putBoolean("fit", fit);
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
        allBtn.setEnabled(mode != 0);
        savedBtn.setEnabled(mode != 1);
        eventsBtn.setEnabled(mode != 2);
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
                        buildStrip();
                        renderDay();
                    }
                });
            }
        });
    }

    private void buildStrip() {
        dayStrip.removeAllViews();
        SimpleDateFormat wd = new SimpleDateFormat("EEE", Locale.getDefault());
        SimpleDateFormat dm = new SimpleDateFormat("d.M", Locale.getDefault());
        for (final String k : days.descendingKeySet()) {
            Date d = keyDate(k);
            List<File> l = days.get(k);
            int ev = 0;
            for (File f : l) if (isEvent(f)) ev++;
            LinearLayout chip = Ui.column(this);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 8));
            boolean sel = k.equals(day);
            chip.setBackground(Ui.round(this, sel ? Ui.ACCENT : Ui.CARD_2, 16, 0));
            int fg = sel ? Color.BLACK : Ui.TEXT;
            chip.addView(Ui.text(this, isToday(k) ? getString(R.string.today) : wd.format(d), 14, sel ? Color.BLACK : Ui.TEXT_2));
            chip.addView(Ui.bold(this, dm.format(d), 20, fg));
            TextView cnt = Ui.text(this, ev > 0 ? l.size() + " · " + getString(R.string.events_short, ev) : String.valueOf(l.size()),
                    13, sel ? Color.BLACK : ev > 0 ? Ui.AMBER : Ui.TEXT_2);
            chip.addView(cnt);
            for (int i = 0; i < chip.getChildCount(); i++) ((TextView) chip.getChildAt(i)).setGravity(Gravity.CENTER);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { show(k, true); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(Ui.dp(this, 10));
            chip.setMinimumWidth(Ui.dp(this, 96));
            dayStrip.addView(chip, lp);
            if (sel) {
                final View target = chip;
                dayScroll.post(new Runnable() {
                    @Override public void run() { dayScroll.requestChildRectangleOnScreen(dayStrip, new android.graphics.Rect(target.getLeft(), 0, target.getRight(), target.getHeight()), false); }
                });
            }
        }
    }

    private void show(String k, boolean rebuildStrip) {
        day = k;
        highlight = null;
        if (rebuildStrip) buildStrip();
        renderDay();
        hourList.setSelection(0);
    }

    /** -1 = the previous day with recordings, +1 = the next one. */
    private void step(int dir) {
        if (day == null) return;
        String k = dir < 0 ? days.lowerKey(day) : days.higherKey(day);
        if (k != null) show(k, true);
    }

    private void renderDay() {
        fitBtn.setText(fit ? R.string.timeline_24h : R.string.timeline_fit);
        boolean none = day == null;
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        timeline.setVisibility(none ? View.INVISIBLE : View.VISIBLE);
        prevBtn.setEnabled(!none && days.lowerKey(day) != null);
        nextBtn.setEnabled(!none && days.higherKey(day) != null);
        hours.clear();
        if (none) {
            dayTitle.setText("");
            daySummary.setText("");
            adapter.notifyDataSetChanged();
            return;
        }
        Date d = keyDate(day);
        dayTitle.setText(new SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(d));
        List<File> l = days.get(day);
        List<TimelineView.Seg> segs = new ArrayList<TimelineView.Seg>();
        long bytes = 0;
        int ev = 0;
        List<File> hour = null;
        int lastHour = -1;
        Calendar cal = Calendar.getInstance();
        for (File f : l) {
            TimelineView.Seg g = new TimelineView.Seg();
            g.start = parseStart(f).getTime();
            g.end = endOf(f, g.start);
            g.kind = isEvent(f) ? 1 : isSaved(f) ? 2 : 0;
            segs.add(g);
            bytes += f.length();
            if (g.kind == 1) ev++;
            cal.setTimeInMillis(g.start);
            int h = cal.get(Calendar.HOUR_OF_DAY);
            if (h != lastHour) {
                hour = new ArrayList<File>();
                hours.add(hour);
                lastHour = h;
            }
            hour.add(f);
        }
        timeline.setDay(d.getTime(), segs, fit);
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        String span = segs.isEmpty() ? "" : hm.format(new Date(segs.get(0).start)) + "–" + hm.format(new Date(segs.get(segs.size() - 1).end));
        daySummary.setText(getString(R.string.day_summary, l.size(), span, Ui.gb(bytes))
                + (ev > 0 ? "  ·  " + getString(R.string.events_short, ev) : ""));
        adapter.notifyDataSetChanged();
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

    private static boolean isToday(String k) {
        return k.equals(KEY.format(new Date()));
    }

    private void pickDate() {
        Calendar c = Calendar.getInstance();
        if (day != null) c.setTime(keyDate(day));
        DatePickerDialog dp = new DatePickerDialog(this, new DatePickerDialog.OnDateSetListener() {
            @Override public void onDateSet(DatePicker v, int y, int m, int dd) {
                Calendar p = Calendar.getInstance();
                p.set(y, m, dd);
                String k = KEY.format(p.getTime());
                if (days.containsKey(k)) {
                    show(k, true);
                    return;
                }
                // nearest day that has recordings
                String lo = days.lowerKey(k), hi = days.higherKey(k);
                String best = lo == null ? hi : hi == null ? lo
                        : Math.abs(keyDate(hi).getTime() - p.getTimeInMillis()) < Math.abs(p.getTimeInMillis() - keyDate(lo).getTime()) ? hi : lo;
                if (best != null) {
                    Ui.toast(GalleryActivity.this, getString(R.string.day_none_nearest));
                    show(best, true);
                }
            }
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        if (!days.isEmpty()) {
            dp.getDatePicker().setMinDate(keyDate(days.firstKey()).getTime());
            dp.getDatePicker().setMaxDate(keyDate(days.lastKey()).getTime() + 86_399_000L);
        }
        dp.show();
    }

    /** Plays from the moment picked on the timeline, or the nearest clip when nothing was recorded then. */
    private void playAt(long ms) {
        if (day == null) return;
        List<File> l = days.get(day);
        File best = null;
        long offset = 0, bestGap = Long.MAX_VALUE;
        for (File f : l) {
            long s = parseStart(f).getTime(), e = endOf(f, s);
            if (ms >= s && ms < e) { best = f; offset = ms - s; bestGap = 0; break; }
            long gap = ms < s ? s - ms : ms - e;
            if (gap < bestGap) { bestGap = gap; best = f; offset = 0; }
        }
        if (best == null) return;
        if (bestGap > 0) {
            // nothing then: show the nearest clip in the list rather than start something unexpected
            highlight = best.getAbsolutePath();
            timeline.setCursor(parseStart(best).getTime());
            adapter.notifyDataSetChanged();
            for (int i = 0; i < hours.size(); i++) if (hours.get(i).contains(best)) hourList.smoothScrollToPosition(i);
            Ui.toast(this, getString(R.string.timeline_nothing));
            return;
        }
        play(best, offset);
    }

    private void play(File f, long offsetMs) {
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("playlist", playlist);
        i.putExtra("index", playlist.indexOf(f.getAbsolutePath()));
        i.putExtra("seek", (int) offsetMs);
        startActivity(i);
    }

    private final class HourAdapter extends BaseAdapter {
        @Override public int getCount() { return hours.size(); }
        @Override public Object getItem(int i) { return hours.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            List<File> clips = hours.get(pos);
            LinearLayout row = Ui.row(GalleryActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(GalleryActivity.this, 8), 0, Ui.dp(GalleryActivity.this, 8));
            String h = new SimpleDateFormat("HH:00", Locale.US).format(parseStart(clips.get(0)));
            TextView label = Ui.bold(GalleryActivity.this, h, 22, Ui.TEXT);
            label.setGravity(Gravity.CENTER);
            row.addView(label, new LinearLayout.LayoutParams(Ui.dp(GalleryActivity.this, 96), ViewGroup.LayoutParams.WRAP_CONTENT));
            HorizontalScrollView hs = new HorizontalScrollView(GalleryActivity.this);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout strip = Ui.row(GalleryActivity.this);
            for (File f : clips) strip.addView(card(f));
            hs.addView(strip);
            row.addView(hs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return row;
        }
    }

    /** One clip: picture, start time and a coloured mark for event or saved clips. */
    private View card(final File f) {
        final String path = f.getAbsolutePath();
        LinearLayout c = Ui.column(this);
        c.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        boolean hl = path.equals(highlight);
        int mark = isEvent(f) ? Ui.AMBER : isSaved(f) ? Ui.GREEN : 0;
        c.setBackground(Ui.round(this, Ui.CARD, 12, hl ? Ui.TEXT : mark));
        FrameLayout pic = new FrameLayout(this);
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(Ui.round(this, Ui.CARD_2, 8, 0));
        iv.setClipToOutline(true);
        iv.setTag(path);
        pic.addView(iv, new FrameLayout.LayoutParams(Ui.dp(this, 176), Ui.dp(this, 132)));
        c.addView(pic);
        LinearLayout info = Ui.row(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2), 0);
        long s = parseStart(f).getTime();
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        info.addView(Ui.bold(this, hm.format(new Date(s)), 18, Ui.TEXT),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        long mins = Math.max(1, (endOf(f, s) - s + 30_000) / 60_000);
        String badge = isEvent(f) ? getString(R.string.event_badge) : isSaved(f) ? getString(R.string.saved_badge)
                : getString(R.string.minutes_short, mins);
        info.addView(Ui.text(this, badge, 14, mark != 0 ? mark : Ui.TEXT_2));
        c.addView(info);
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Ui.dp(this, 10));
        c.setLayoutParams(lp);
        Bitmap bm = thumbs.get(path);
        if (bm != null) iv.setImageBitmap(bm);
        else loadThumb(iv, path);
        return c;
    }

    private void loadThumb(final ImageView iv, final String path) {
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
            return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(f.getName().replace(".mp4", ""));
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
