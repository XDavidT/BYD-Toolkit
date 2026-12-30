package com.davidt.bydtoolkit;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Plays a 2x2 mosaic recording. "All" shows the four cameras; Front/Rear/Left/Right
 * zoom into one quarter of the frame. Plays on to the next segment automatically.
 */
public class PlayerActivity extends Activity implements TextureView.SurfaceTextureListener {

    // Mosaic quadrant per view: {column, row}. Order matches the daemon: TL front, TR rear, BL left, BR right.
    private static final int[][] QUAD = {{0, 0}, {1, 0}, {0, 1}, {1, 1}};

    private ArrayList<String> playlist;
    private int index;
    private int view = -1; // -1 = all, 0..3 = one camera
    private TextureView tv;
    private MediaPlayer player;
    private Surface surface;
    private SeekBar seek;
    private TextView title, timeText;
    private Button playBtn;
    private final Button[] viewBtns = new Button[5];
    private final Handler handler = new Handler();
    private boolean userSeeking;
    private LinearLayout topBar, bottomBar;
    private boolean fullscreen;
    /** Where to start in the first clip (ms), from a moment picked on the timeline. */
    private int seekOnce;
    private long clipStart;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        playlist = getIntent().getStringArrayListExtra("playlist");
        if (playlist == null) playlist = new ArrayList<String>();
        index = Math.max(0, getIntent().getIntExtra("index", 0));
        seekOnce = b == null ? getIntent().getIntExtra("seek", 0) : 0;
        if (b != null) {
            index = b.getInt("index", index);
            view = b.getInt("view", view);
        }

        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout top = Ui.row(this);
        topBar = top;
        top.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 4));
        String[] names = {getString(R.string.view_all), getString(R.string.cam_front), getString(R.string.cam_rear),
                getString(R.string.cam_left), getString(R.string.cam_right)};
        for (int i = 0; i < 5; i++) {
            final int v = i - 1;
            viewBtns[i] = Ui.button(this, names[i], new View.OnClickListener() {
                @Override public void onClick(View x) { setView(v); }
            });
            top.addView(viewBtns[i]);
        }
        title = Ui.text(this, "", 16, Color.LTGRAY);
        top.addView(title);
        root.addView(top);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        tv = new TextureView(this);
        tv.setSurfaceTextureListener(this);
        tv.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int bt, int ol, int ot, int or, int ob) {
                applyTransform();
            }
        });
        frame.addView(tv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Tap a camera in the 2x2 view to open it alone; tap again to toggle full screen.
        tv.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getAction() != android.view.MotionEvent.ACTION_UP) return true;
                if (view < 0) {
                    int col = e.getX() < v.getWidth() / 2f ? 0 : 1;
                    int row = e.getY() < v.getHeight() / 2f ? 0 : 1;
                    for (int q = 0; q < 4; q++) {
                        if (QUAD[q][0] == col && QUAD[q][1] == row) setView(q);
                    }
                    setFullscreen(true);
                } else {
                    setFullscreen(!fullscreen);
                }
                return true;
            }
        });
        root.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottom = Ui.row(this);
        bottomBar = bottom;
        bottom.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 4));
        bottom.addView(Ui.button(this, "◀◀", new View.OnClickListener() {
            @Override public void onClick(View v) { open(index + 1); } // list is newest first: +1 is earlier
        }));
        playBtn = Ui.button(this, "||", new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        bottom.addView(playBtn);
        bottom.addView(Ui.button(this, "▶▶", new View.OnClickListener() {
            @Override public void onClick(View v) { open(index - 1); }
        }));
        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser && player != null) player.seekTo(p);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { userSeeking = false; }
        });
        bottom.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        timeText = Ui.text(this, "", 16, Color.LTGRAY);
        bottom.addView(timeText);
        bottom.addView(Ui.button(this, getString(R.string.share), new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (index < 0 || index >= playlist.size()) return;
                if (player != null && player.isPlaying()) togglePlay();
                Share.start(PlayerActivity.this, new File(playlist.get(index)));
            }
        }));
        bottom.addView(Ui.button(this, getString(R.string.more), new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (index < 0 || index >= playlist.size()) return;
                GalleryActivity.fileActions(PlayerActivity.this, new File(playlist.get(index)), new Runnable() {
                    @Override public void run() { finish(); }
                });
            }
        }));
        root.addView(bottom);
        setContentView(root);
        updateViewButtons();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("index", index);
        out.putInt("view", view);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        surface = new Surface(st);
        open(index);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { applyTransform(); }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        releasePlayer();
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}

    @Override protected void onPause() {
        if (player != null && player.isPlaying()) {
            player.pause();
            playBtn.setText("▶");
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
        super.onDestroy();
    }

    private void releasePlayer() {
        if (player != null) {
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    private void open(int i) {
        if (i < 0 || i >= playlist.size() || surface == null) return;
        index = i;
        releasePlayer();
        final File f = new File(playlist.get(i));
        title.setText(GalleryActivity.dayOf(f) + "  " + GalleryActivity.timeRange(f));
        clipStart = GalleryActivity.parseStart(f).getTime();
        try {
            player = new MediaPlayer();
            player.setDataSource(f.getAbsolutePath());
            player.setSurface(surface);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer mp) {
                    seek.setMax(mp.getDuration());
                    if (seekOnce > 0 && seekOnce < mp.getDuration()) mp.seekTo(seekOnce);
                    seekOnce = 0;
                    applyTransform();
                    mp.start();
                    playBtn.setText("||");
                    handler.removeCallbacks(progress);
                    handler.post(progress);
                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) { open(index - 1); }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                    Ui.toast(PlayerActivity.this, getString(R.string.play_error, f.getName()));
                    return true;
                }
            });
            player.prepareAsync();
        } catch (Exception e) {
            Ui.toast(this, getString(R.string.play_error, f.getName()));
        }
    }

    private final Runnable progress = new Runnable() {
        @Override public void run() {
            if (player != null) {
                try {
                    int pos = player.getCurrentPosition();
                    if (!userSeeking) seek.setProgress(pos);
                    // the clock time on the road, then the place in this clip
                    timeText.setText(new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(clipStart + pos))
                            + "   " + fmt(pos) + " / " + fmt(player.getDuration()));
                } catch (Exception ignored) {}
            }
            handler.postDelayed(this, 500);
        }
    };

    private static String fmt(int ms) {
        int s = ms / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
            playBtn.setText("▶");
        } else {
            player.start();
            playBtn.setText("||");
        }
    }

    private void setFullscreen(boolean on) {
        fullscreen = on;
        topBar.setVisibility(on ? View.GONE : View.VISIBLE);
        bottomBar.setVisibility(on ? View.GONE : View.VISIBLE);
        getWindow().getDecorView().setSystemUiVisibility(on
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                : 0);
    }

    @Override public void onBackPressed() {
        if (fullscreen) {
            setFullscreen(false);
        } else if (view >= 0) {
            setView(-1);
        } else {
            super.onBackPressed();
        }
    }

    private void setView(int v) {
        view = v;
        updateViewButtons();
        applyTransform();
    }

    private void updateViewButtons() {
        for (int i = 0; i < 5; i++) viewBtns[i].setEnabled(i - 1 != view);
    }

    /**
     * Sizes the view to the video's aspect ratio inside the black frame, then shows either the
     * whole mosaic or one quarter of it scaled 2x (each quarter has the same aspect as the whole).
     */
    private void applyTransform() {
        if (player == null) return;
        View frame = (View) tv.getParent();
        float fw = frame.getWidth(), fh = frame.getHeight();
        float w, h;
        try {
            w = player.getVideoWidth();
            h = player.getVideoHeight();
        } catch (Exception e) {
            return;
        }
        if (w <= 0 || h <= 0 || fw <= 0 || fh <= 0) return;
        float s = Math.min(fw / w, fh / h);
        int tw = Math.round(w * s), th = Math.round(h * s);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) tv.getLayoutParams();
        if (lp.width != tw || lp.height != th) {
            lp.width = tw;
            lp.height = th;
            lp.gravity = android.view.Gravity.CENTER;
            tv.setLayoutParams(lp);
            return; // the layout change listener calls back here
        }
        Matrix m = new Matrix();
        if (view >= 0) {
            m.setScale(2f, 2f);
            m.postTranslate(-QUAD[view][0] * tw, -QUAD[view][1] * th);
        }
        tv.setTransform(m);
        tv.invalidate();
    }
}
