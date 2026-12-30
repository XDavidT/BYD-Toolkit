package com.davidt.bydtoolkit;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Dashcam tool: recording status, storage, the latest clip and dashcam tiles. */
public class DashcamActivity extends Activity {

    private TextView statusTitle, statusLine, errorText, storageHead, storageLine1, storageLine2;
    private TextView clipCaption, recDetail, eventDetail, settingsDetail;
    private LinearLayout chips, setupCard;
    private Ui.Dot dot;
    private Ui.StorageBar bar;
    private Button toggle, overlayBtn, storageBtn, locationBtn;
    private ImageView clipThumb;
    private final Handler handler = new Handler();
    private HandlerThread statsThread;
    private Handler stats;
    private volatile String latestClip;
    private String shownThumb;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        statsThread = new HandlerThread("home-stats");
        statsThread.start();
        stats = new Handler(statsThread.getLooper());

        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 32);
        root.setPadding(pad, Ui.dp(this, 24), pad, pad);

        // header
        LinearLayout header = Ui.row(this);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        header.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        TextView name = Ui.bold(this, getString(R.string.tool_dashcam), 28, Ui.TEXT);
        name.setPadding(Ui.dp(this, 14), 0, 0, 0);
        header.addView(name, Ui.weight(1));
        header.addView(Ui.text(this, "v" + versionName(), 14, Ui.MUTED));
        root.addView(header);


        // status + side column
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.HORIZONTAL);
        main.setBaselineAligned(false);

        LinearLayout status = Ui.card(this);
        LinearLayout titleRow = Ui.row(this);
        dot = new Ui.Dot(this);
        titleRow.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)));
        statusTitle = Ui.bold(this, "", 34, Ui.TEXT);
        statusTitle.setPadding(Ui.dp(this, 12), 0, 0, 0);
        titleRow.addView(statusTitle);
        status.addView(titleRow);
        statusLine = Ui.text(this, "", 17, Ui.TEXT_2);
        status.addView(statusLine);
        chips = Ui.row(this);
        status.addView(chips);
        errorText = Ui.text(this, "", 15, Ui.AMBER);
        status.addView(errorText);
        View spacer = new View(this);
        status.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));
        LinearLayout actions = Ui.row(this);
        actions.setPadding(0, Ui.dp(this, 16), 0, 0);
        toggle = Ui.pill(this, "", Ui.GREEN, Color.BLACK, new View.OnClickListener() {
            @Override public void onClick(View v) { onToggle(); }
        });
        actions.addView(toggle);
        actions.addView(Ui.pill(this, getString(R.string.gallery), 0, Ui.TEXT, new View.OnClickListener() {
            @Override public void onClick(View v) { openGallery(0); }
        }));
        status.addView(actions);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f);
        main.addView(status, slp);

        LinearLayout side = Ui.column(this);
        LinearLayout storage = Ui.card(this);
        storageHead = Ui.bold(this, getString(R.string.storage), 20, Ui.TEXT);
        storage.addView(storageHead);
        bar = new Ui.StorageBar(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 14));
        blp.topMargin = Ui.dp(this, 12);
        blp.bottomMargin = Ui.dp(this, 10);
        storage.addView(bar, blp);
        storageLine1 = Ui.text(this, "", 15, Ui.TEXT_2);
        storageLine2 = Ui.text(this, "", 15, Ui.MUTED);
        storage.addView(storageLine1);
        storage.addView(storageLine2);
        side.addView(storage);

        LinearLayout clip = Ui.card(this);
        clip.setClickable(true);
        clip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openLatest(); }
        });
        clip.addView(Ui.bold(this, getString(R.string.latest_clip), 20, Ui.TEXT));
        FrameLayout thumbFrame = new FrameLayout(this);
        thumbFrame.setBackground(Ui.round(this, Ui.CARD_2, 14, 0));
        thumbFrame.setClipToOutline(true);
        clipThumb = new ImageView(this);
        clipThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbFrame.addView(clipThumb, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        Ui.Icon play = new Ui.Icon(this, Ui.Icon.PLAY, Color.WHITE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48), Gravity.CENTER);
        thumbFrame.addView(play, plp);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 150));
        tlp.topMargin = Ui.dp(this, 10);
        clip.addView(thumbFrame, tlp);
        clipCaption = Ui.text(this, "", 14, Ui.TEXT_2);
        clip.addView(clipCaption);
        side.addView(clip, Ui.gap(this, 0, 16));

        LinearLayout.LayoutParams sidelp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f);
        sidelp.setMarginStart(Ui.dp(this, 16));
        main.addView(side, sidelp);
        root.addView(main);

        // tools
        root.addView(Ui.section(this, getString(R.string.tools)));
        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.HORIZONTAL);
        recDetail = Ui.text(this, "", 14, Ui.TEXT_2);
        eventDetail = Ui.text(this, "", 14, Ui.TEXT_2);
        settingsDetail = Ui.text(this, "", 14, Ui.TEXT_2);
        tiles.addView(Ui.tile(this, Ui.Icon.GALLERY, Ui.ACCENT, getString(R.string.gallery), recDetail,
                new View.OnClickListener() { @Override public void onClick(View v) { openGallery(0); } }), Ui.weight(1));
        View t2 = Ui.tile(this, Ui.Icon.EVENT, Ui.AMBER, getString(R.string.filter_events), eventDetail,
                new View.OnClickListener() { @Override public void onClick(View v) { openGallery(2); } });
        LinearLayout.LayoutParams mid = Ui.weight(1);
        mid.setMarginStart(Ui.dp(this, 16));
        mid.setMarginEnd(Ui.dp(this, 16));
        tiles.addView(t2, mid);
        tiles.addView(Ui.tile(this, Ui.Icon.SETTINGS, Ui.TEXT_2, getString(R.string.settings), settingsDetail,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { startActivity(new Intent(DashcamActivity.this, SettingsActivity.class)); }
                }), Ui.weight(1));
        root.addView(tiles);

        // setup (only when something is missing)
        setupCard = Ui.card(this);
        setupCard.setBackground(Ui.round(this, Ui.CARD, 22, Ui.AMBER));
        setupCard.addView(Ui.bold(this, getString(R.string.setup_title), 20, Ui.AMBER));
        setupCard.addView(Ui.text(this, getString(R.string.setup_hint), 15, Ui.TEXT_2));
        LinearLayout setupRow = Ui.row(this);
        overlayBtn = Ui.button(this, getString(R.string.grant_overlay), new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            }
        });
        storageBtn = Ui.button(this, getString(R.string.grant_storage), new View.OnClickListener() {
            @Override public void onClick(View v) { askPermissions(); }
        });
        locationBtn = Ui.button(this, getString(R.string.grant_location), new View.OnClickListener() {
            @Override public void onClick(View v) { askPermissions(); }
        });
        setupRow.addView(overlayBtn);
        setupRow.addView(storageBtn);
        setupRow.addView(locationBtn);
        setupCard.addView(setupRow);
        root.addView(setupCard, Ui.gap(this, 0, 24));

        TextView logLink = Ui.text(this, getString(R.string.show_log), 14, Ui.MUTED);
        logLink.setPadding(Ui.dp(this, 4), Ui.dp(this, 20), 0, 0);
        logLink.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showLog(); }
        });
        root.addView(logLink);
        TextView diagLink = Ui.text(this, getString(R.string.diagnostics), 14, Ui.MUTED);
        diagLink.setPadding(Ui.dp(this, 4), Ui.dp(this, 12), 0, 0);
        diagLink.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Diagnostics.run(DashcamActivity.this); }
        });
        root.addView(diagLink);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.BG);
        sv.setFillViewport(true);
        sv.addView(root);
        setContentView(sv);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);

        askPermissions();
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private boolean granted(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermissions() {
        List<String> want = new ArrayList<String>();
        if (!granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            want.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            want.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (Daemon.prefs(this).getBoolean("gps_overlay", true) && !granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            want.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!want.isEmpty()) requestPermissions(want.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        // GPS may have just been allowed: let the service pick it up.
        startService(new Intent(this, RecorderService.class));
    }

    private void onToggle() {
        boolean enabled = Daemon.prefs(this).getBoolean("recording_enabled", true);
        Intent i = new Intent(this, RecorderService.class);
        if (enabled) {
            i.setAction(RecorderService.ACTION_STOP);
        } else {
            i.setAction(RecorderService.ACTION_START);
            i.putExtra(RecorderService.EXTRA_INTERACTIVE, true);
        }
        startService(i);
        handler.postDelayed(refresh, 300);
    }

    private void openGallery(int mode) {
        startActivity(new Intent(this, GalleryActivity.class).putExtra("mode", mode));
    }

    private void openLatest() {
        String path = latestClip;
        if (path == null) {
            openGallery(0);
            return;
        }
        ArrayList<String> list = new ArrayList<String>();
        for (File f : GalleryActivity.listRecordings(this, 0)) list.add(f.getAbsolutePath());
        Intent i = new Intent(this, PlayerActivity.class);
        i.putStringArrayListExtra("playlist", list);
        i.putExtra("index", Math.max(0, list.indexOf(path)));
        startActivity(i);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refresh);
        stats.post(loadStats);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refresh);
        stats.removeCallbacks(loadStats);
        super.onPause();
    }

    @Override protected void onDestroy() {
        statsThread.quitSafely();
        super.onDestroy();
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            render();
            handler.postDelayed(this, 1000);
        }
    };

    private void render() {
        SharedPreferences p = Daemon.prefs(this);
        boolean enabled = p.getBoolean("recording_enabled", true);
        String state = RecorderService.lastState;
        statusTitle.setText(RecorderService.labelFor(this, state).replace("● ", ""));
        if ("recording".equals(state)) dot.set(Ui.RED, true);
        else if ("error".equals(state)) dot.set(Ui.AMBER, false);
        else if ("paused".equals(state) || "stopped".equals(state)) dot.set(Ui.MUTED, false);
        else dot.set(Ui.AMBER, true);

        JSONObject st = RecorderService.lastStatus;
        String fps = p.getString("fps", "20");
        if (st != null && "recording".equals(state)) {
            long seg = Math.max(0, System.currentTimeMillis() - st.optLong("segStart", System.currentTimeMillis()));
            statusLine.setText(getString(R.string.status_line_fmt, fmt(seg), st.optString("size", ""), fps,
                    Integer.parseInt(p.getString("segment_minutes", "3"))));
        } else if (st != null) {
            statusLine.setText(getString(R.string.status_line_idle, st.optString("size", ""), fps));
        } else {
            statusLine.setText(enabled ? getString(R.string.status_connecting) : getString(R.string.status_off));
        }

        chips.removeAllViews();
        Boolean gps = RecorderService.gpsActive;
        boolean fix = System.currentTimeMillis() - RecorderService.lastFixMs < 10_000;
        if (gps != null && gps) {
            float kmh = RecorderService.lastSpeedKmh;
            chips.addView(Ui.chip(this, fix ? getString(R.string.chip_gps_speed, Math.round(Math.max(0, kmh)))
                    : getString(R.string.chip_gps_wait), fix ? Ui.ACCENT : Ui.TEXT_2));
        } else if (p.getBoolean("gps_overlay", true)) {
            chips.addView(Ui.chip(this, getString(R.string.chip_gps_off), Ui.MUTED));
        }
        Boolean acc = RecorderService.hasAccelerometer;
        if ("off".equals(p.getString("impact_sensitivity", "medium"))) {
            chips.addView(Ui.chip(this, getString(R.string.chip_impact_off), Ui.MUTED));
        } else if (acc != null && !acc) {
            chips.addView(Ui.chip(this, getString(R.string.chip_no_sensor), Ui.AMBER));
        } else {
            chips.addView(Ui.chip(this, getString(R.string.chip_impact_on), Ui.TEXT_2));
        }
        if (p.getBoolean("watermark", true)) chips.addView(Ui.chip(this, getString(R.string.chip_stamp), Ui.TEXT_2));

        // One plain line: what is happening and whether anything is needed. Raw errors stay in the log.
        int hint;
        if (!enabled) hint = R.string.hint_off;
        else if ("adb".equals(RecorderService.lastErrorKind) && !"recording".equals(state)) hint = R.string.hint_adb;
        else if ("recording".equals(state)) hint = R.string.hint_ok;
        else if ("paused".equals(state)) hint = R.string.hint_paused;
        else if ("sentry".equals(state) || "sentry_rec".equals(state)) hint = R.string.hint_sentry;
        else if ("parked".equals(state)) hint = R.string.hint_parked;
        else if ("waiting_camera".equals(state)) hint = R.string.hint_waiting;
        else if ("error".equals(state)) hint = R.string.hint_error;
        else hint = R.string.hint_starting;
        boolean low = enabled && Daemon.storageLow(this);
        String volWarn = Storage.warning(this);
        if (low) {
            long[] stg = Daemon.storage(this);
            errorText.setText(getString(R.string.storage_low, Ui.gb(stg[1]), Ui.gb(stg[0])));
        } else if (!volWarn.isEmpty()) {
            low = true; // shown in amber
            errorText.setText(volWarn);
        } else {
            errorText.setText(hint);
        }
        boolean ok = !low && (hint == R.string.hint_ok || hint == R.string.hint_paused
                || hint == R.string.hint_sentry || hint == R.string.hint_parked);
        errorText.setTextColor(ok ? Ui.TEXT_2 : Ui.AMBER);
        errorText.setVisibility(View.VISIBLE);

        toggle.setText(enabled ? R.string.stop_recording : R.string.start_recording);
        toggle.setBackground(enabled ? Ui.round(this, 0, 28, Ui.RED) : Ui.round(this, Ui.GREEN, 28, 0));
        toggle.setTextColor(enabled ? Ui.RED : Color.BLACK);

        boolean needOverlay = !Settings.canDrawOverlays(this);
        boolean needStorage = !granted(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        boolean needLoc = p.getBoolean("gps_overlay", true) && !granted(Manifest.permission.ACCESS_FINE_LOCATION);
        overlayBtn.setVisibility(needOverlay ? View.VISIBLE : View.GONE);
        storageBtn.setVisibility(needStorage ? View.VISIBLE : View.GONE);
        locationBtn.setVisibility(needLoc ? View.VISIBLE : View.GONE);
        setupCard.setVisibility(needOverlay || needStorage || needLoc ? View.VISIBLE : View.GONE);
    }

    private static String fmt(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /** Storage, clip counts and the latest clip, read off the main thread every few seconds. */
    private final Runnable loadStats = new Runnable() {
        @Override public void run() {
            final long[] disk = Daemon.storage(DashcamActivity.this);
            final long rec = Daemon.recordingsBytes(DashcamActivity.this);
            String current = RecorderService.lastStatus != null ? RecorderService.lastStatus.optString("file", "") : "";
            List<File> all = GalleryActivity.listRecordings(DashcamActivity.this, 0);
            int today = 0;
            String todayKey = new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date());
            File latest = null;
            for (File f : all) {
                if (f.getName().startsWith(todayKey)) today++;
                if (latest == null && !f.getAbsolutePath().equals(current)) latest = f;
            }
            final int clips = all.size(), todayCount = today;
            final int events = GalleryActivity.listRecordings(DashcamActivity.this, 2).size();
            final File last = latest;
            latestClip = last == null ? null : last.getAbsolutePath();
            Bitmap thumb = null;
            if (last != null && !last.getAbsolutePath().equals(shownThumb)) {
                thumb = ThumbnailUtils.createVideoThumbnail(last.getAbsolutePath(), MediaStore.Images.Thumbnails.MINI_KIND);
            }
            final Bitmap newThumb = thumb;
            handler.post(new Runnable() {
                @Override public void run() { showStats(disk, rec, clips, todayCount, events, last, newThumb); }
            });
            stats.postDelayed(this, 5000);
        }
    };

    private void showStats(long[] disk, long rec, int clips, int today, int events, File last, Bitmap thumb) {
        SharedPreferences p = Daemon.prefs(this);
        int pct = Integer.parseInt(p.getString("storage_pct", "50"));
        long total = disk[0], free = disk[1];
        long limit = total * pct / 100;
        if (total > 0) {
            float recF = rec / (float) total;
            float otherF = Math.max(0, (total - free - rec) / (float) total);
            bar.set(recF, otherF, pct / 100f);
        }
        storageHead.setText(getString(R.string.storage_head_fmt, pct));
        storageLine1.setText(getString(R.string.storage_rec_fmt, Ui.gb(rec), Ui.gb(limit)));
        storageLine2.setText(getString(R.string.storage_disk_fmt, Ui.gb(total), Ui.gb(free)));

        recDetail.setText(getString(R.string.tile_rec_fmt, clips, today));
        eventDetail.setText(getString(R.string.tile_events_fmt, events));
        settingsDetail.setText(getString(R.string.tile_settings_fmt,
                Integer.parseInt(p.getString("segment_minutes", "3")), pct));

        if (last == null) {
            clipCaption.setText(R.string.no_recordings);
            clipThumb.setImageDrawable(null);
            shownThumb = null;
        } else {
            clipCaption.setText(GalleryActivity.dayOf(last) + " · " + GalleryActivity.timeRange(last));
            if (thumb != null) {
                clipThumb.setImageBitmap(thumb);
                shownThumb = last.getAbsolutePath();
            }
        }
    }

    private void showLog() {
        String text;
        try {
            File f = new File(Daemon.OUT_DIR, "daemon.log");
            RandomAccessFile r = new RandomAccessFile(f, "r");
            long start = Math.max(0, r.length() - 12_000);
            r.seek(start);
            byte[] buf = new byte[(int) (r.length() - start)];
            r.readFully(buf);
            r.close();
            text = new String(buf, "UTF-8");
        } catch (Exception e) {
            text = getString(R.string.no_log) + "\n" + e.getMessage();
        }
        TextView tv = Ui.text(this, text, 12, Color.LTGRAY);
        tv.setTextIsSelectable(true);
        tv.setPadding(24, 24, 24, 24);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle(R.string.show_log).setView(sv)
                .setPositiveButton(android.R.string.ok, null).show();
    }
}
