package com.davidt.bydtoolkit;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Recordings grouped by day, newest first. Tap to play, long-press to keep or delete. */
public class GalleryActivity extends Activity {

    static final class Item {
        String header;
        File file;
    }

    private final List<Item> items = new ArrayList<Item>();
    private final ArrayList<String> playlist = new ArrayList<String>();
    private int mode = 0; // 0 all, 1 saved, 2 events
    private Adapter adapter;
    private TextView empty;
    private Button allBtn, savedBtn, eventsBtn;
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(80);
    private final ExecutorService thumbLoader = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mode = getIntent().getIntExtra("mode", 0);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.BG);
        getWindow().setStatusBarColor(Ui.BG);
        root.setPadding(Ui.dp(this, 24), Ui.dp(this, 16), Ui.dp(this, 24), 0);
        LinearLayout top = Ui.row(this);
        TextView title = Ui.title(this, getString(R.string.gallery));
        title.setPadding(0, 0, Ui.dp(this, 24), 0);
        top.addView(title);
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
        empty = Ui.text(this, getString(R.string.no_recordings), 18, Color.GRAY);
        root.addView(empty);

        ListView list = new ListView(this);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                Item it = items.get(pos);
                if (it.file == null) return;
                Intent i = new Intent(GalleryActivity.this, PlayerActivity.class);
                i.putStringArrayListExtra("playlist", playlist);
                i.putExtra("index", playlist.indexOf(it.file.getAbsolutePath()));
                startActivity(i);
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                final Item it = items.get(pos);
                if (it.file == null) return false;
                fileActions(GalleryActivity.this, it.file, new Runnable() {
                    @Override public void run() { reload(); }
                });
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        reload();
    }

    @Override protected void onDestroy() {
        thumbLoader.shutdownNow();
        super.onDestroy();
    }

    /** mode 0: everything, 1: saved, 2: event clips. Newest first. */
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
        items.clear();
        playlist.clear();
        String lastDay = null;
        String current = "";
        if (RecorderService.lastStatus != null) current = RecorderService.lastStatus.optString("file", "");
        for (File f : listRecordings(this, mode)) {
            if (f.getAbsolutePath().equals(current)) continue; // still being written
            String day = dayOf(f);
            if (!day.equals(lastDay)) {
                Item h = new Item();
                h.header = day;
                items.add(h);
                lastDay = day;
            }
            Item it = new Item();
            it.file = f;
            items.add(it);
            playlist.add(f.getAbsolutePath());
        }
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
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

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return items.get(i).file == null ? 0 : 1; }
        @Override public boolean isEnabled(int i) { return items.get(i).file != null; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            Item it = items.get(pos);
            if (it.file == null) {
                TextView t = convert instanceof TextView ? (TextView) convert
                        : Ui.bold(GalleryActivity.this, "", 20, Ui.TEXT);
                t.setPadding(0, Ui.dp(GalleryActivity.this, 18), 0, Ui.dp(GalleryActivity.this, 6));
                t.setText(it.header);
                return t;
            }
            Row r;
            if (convert != null && convert.getTag() instanceof Row) {
                r = (Row) convert.getTag();
            } else {
                r = new Row();
                LinearLayout l = Ui.row(GalleryActivity.this);
                l.setPadding(0, Ui.dp(GalleryActivity.this, 6), 0, Ui.dp(GalleryActivity.this, 6));
                r.thumb = new ImageView(GalleryActivity.this);
                r.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                r.thumb.setBackground(Ui.round(GalleryActivity.this, Ui.CARD_2, 10, 0));
                r.thumb.setClipToOutline(true);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        Ui.dp(GalleryActivity.this, 160), Ui.dp(GalleryActivity.this, 120));
                lp.setMarginEnd(Ui.dp(GalleryActivity.this, 16));
                l.addView(r.thumb, lp);
                LinearLayout texts = Ui.column(GalleryActivity.this);
                r.time = Ui.bold(GalleryActivity.this, "", 20, Ui.TEXT);
                r.info = Ui.text(GalleryActivity.this, "", 14, Color.GRAY);
                texts.addView(r.time);
                texts.addView(r.info);
                l.addView(texts);
                l.setTag(r);
                convert = l;
            }
            final File f = it.file;
            r.path = f.getAbsolutePath();
            r.time.setText(timeRange(f));
            r.info.setText(String.format(Locale.getDefault(), "%.0f MB%s", f.length() / 1048576.0,
                    isEvent(f) ? "  •  " + getString(R.string.event_badge)
                            : isSaved(f) ? "  •  " + getString(R.string.saved_badge) : ""));
            r.info.setTextColor(isEvent(f) ? Ui.AMBER : Ui.TEXT_2);
            Bitmap bm = thumbs.get(r.path);
            r.thumb.setImageBitmap(bm);
            if (bm == null) loadThumb(r, r.path);
            r.thumb.setLayoutParams(r.thumb.getLayoutParams());
            ((LinearLayout) convert).setGravity(Gravity.CENTER_VERTICAL);
            return convert;
        }
    }

    private static final class Row {
        ImageView thumb;
        TextView time, info;
        String path;
    }

    private void loadThumb(final Row r, final String path) {
        thumbLoader.execute(new Runnable() {
            @Override public void run() {
                final Bitmap bm = ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND);
                if (bm == null) return;
                main.post(new Runnable() {
                    @Override public void run() {
                        thumbs.put(path, bm);
                        if (path.equals(r.path)) r.thumb.setImageBitmap(bm);
                    }
                });
            }
        });
    }
}
