package com.davidt.bydtoolkit.daemon;

import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.StatFs;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs as the shell user, started with app_process over the head unit's own ADB.
 * Opens BYD's panoramic AVMCamera (a 4-camera strip), draws it as a 2x2 mosaic
 * into a hardware H.264 encoder and writes fixed-length MP4 segments.
 * It makes no network connections; its only socket is a control port on 127.0.0.1.
 */
public final class RecorderDaemon {

    public static final int CONTROL_PORT = 47331;

    // ---- config (key=value args) ----
    private String outDir = "/sdcard/BydToolkit";
    /** Where clips go (Recordings/Saved/Events). Same as outDir unless an SD card was chosen. */
    private String mediaDir = null;
    private volatile boolean mediaFallback = false;
    /** Storage limit as % of the clip volume; 0 = use capmb/minfreemb as given. */
    private int capPct = 0;
    private String token = "";
    private int segmentSec = 180;
    private long capBytes = 16L * 1024 * 1024 * 1024;
    private int outW = 1920, outH = 1440;
    private int fps = 20;
    private int bitrate = 6_000_000;
    private int cameraId = 0;
    private int stripW = 5120, stripH = 960;
    private int surfaceMode = 0;
    /** Strip slice index painted into TL, TR, BL, BR (front, rear, left, right). */
    private int[] order = {3, 0, 1, 2};
    private long minFreeBytes = 2L * 1024 * 1024 * 1024;
    private boolean watermark = true;
    private static final String[] QUAD_LABELS = {"FRONT", "REAR", "LEFT", "RIGHT"};

    // ---- parking / sentry config (key=value args) ----
    private boolean sentryOn = true;
    private int sentrySens = 1; // 0 low, 1 medium, 2 high
    private final boolean[] sentryCams = {true, true, true, true}; // per mosaic position TL, TR, BL, BR
    private int minSoc = 20;
    private double minV12 = 11.8;
    private int maxParkHours = 24;
    private int parkAfterMin = 5;
    private int preSec = 8, postSec = 10;

    // ---- parking state ----
    static final int DRIVE = 0, SENTRY = 1, PARKED_OFF = 2;
    private volatile int mode = DRIVE;
    private volatile long parkedSince = 0;
    private volatile String parkReason = "", stopReason = "";
    private volatile long motionUntilMs = 0;
    private volatile int sentryClips = 0;
    private volatile String motionCams = "";
    private volatile double lastSoc = Double.NaN, lastV12 = Double.NaN, parkSoc = Double.NaN;
    private volatile long lastMoveMs = System.currentTimeMillis();
    private volatile boolean muxerIsParking = false;
    private Motion motion;
    private long lastMotionCheck = 0;
    private int fbo = 0, fboTex = 0;
    private static final int MW = 160, MH = 120;
    private ByteBuffer motionBuf;
    private byte[] motionBytes;

    /** Encoded frames kept while parked and idle, so a motion clip starts some seconds before the motion. */
    private static final class Sample {
        byte[] data;
        long pts;
        int flags;
    }
    private final ArrayList<Sample> preroll = new ArrayList<Sample>();

    // ---- state ----
    private volatile String state = "starting";
    private volatile String lastError = "";
    private volatile String currentFile = "";
    private volatile long frames = 0;
    private volatile long encodedFrames = 0;
    private volatile long lastFrameMs = 0;
    private volatile long segmentStartMs = 0;
    private volatile boolean paused = false;
    private volatile boolean stopping = false;
    private volatile boolean rotatePending = false;
    private volatile int openedCameraId = -1;
    private volatile boolean lockCurrent = false;
    private volatile String lastClosedFile = "";
    private volatile long lastEventMs = 0;
    private volatile int eventCount = 0;
    // last GPS fix pushed by the app: lat, lon, speed km/h, time
    private volatile double lat, lon;
    private volatile float speedKmh = -1;
    private volatile long locMs = 0;

    private HandlerThread glThread;
    private Handler gl;
    private MediaCodec encoder;
    private Surface encoderSurface;
    private MediaFormat outFormat;
    private MediaMuxer muxer;
    private int muxerTrack = -1;
    private final Object muxLock = new Object();

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private int program, texId, aPos, aTex, uTexMatrix, uSliceX;
    private FloatBuffer quad;
    private SurfaceTexture camTexture;
    private Surface camSurface;
    private Object camera;
    private final float[] texMatrix = new float[16];
    private long lastDrawNs = 0;
    private int wmProgram, wmPos, wmTex;
    private final int[] wmTextures = new int[4];
    private final int[][] wmSize = new int[4][2];
    private String wmLastText = "";

    public static void main(String[] args) {
        try {
            new RecorderDaemon().run(args);
        } catch (Throwable t) {
            log("fatal: " + t);
            t.printStackTrace();
            System.exit(1);
        }
    }

    static void log(String s) {
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        System.out.println(ts + " " + s);
        System.out.flush();
    }

    private void parseArgs(String[] args) {
        Map<String, String> m = new HashMap<String, String>();
        for (String a : args) {
            int i = a.indexOf('=');
            if (i > 0) m.put(a.substring(0, i), a.substring(i + 1));
        }
        if (m.containsKey("out")) outDir = m.get("out");
        if (m.containsKey("media") && !m.get("media").isEmpty()) mediaDir = m.get("media");
        if (m.containsKey("pct")) capPct = Integer.parseInt(m.get("pct"));
        if (m.containsKey("token")) token = m.get("token");
        if (m.containsKey("seg")) segmentSec = Math.max(30, Integer.parseInt(m.get("seg")));
        if (m.containsKey("capmb")) capBytes = Long.parseLong(m.get("capmb")) * 1024L * 1024L;
        if (m.containsKey("w")) outW = Integer.parseInt(m.get("w"));
        if (m.containsKey("h")) outH = Integer.parseInt(m.get("h"));
        if (m.containsKey("fps")) fps = Integer.parseInt(m.get("fps"));
        if (m.containsKey("br")) bitrate = Integer.parseInt(m.get("br"));
        if (m.containsKey("cam")) cameraId = Integer.parseInt(m.get("cam"));
        if (m.containsKey("sw")) stripW = Integer.parseInt(m.get("sw"));
        if (m.containsKey("sh")) stripH = Integer.parseInt(m.get("sh"));
        if (m.containsKey("mode")) surfaceMode = Integer.parseInt(m.get("mode"));
        if (m.containsKey("order")) {
            String[] p = m.get("order").split(",");
            if (p.length == 4) {
                for (int i = 0; i < 4; i++) order[i] = Integer.parseInt(p[i].trim());
            }
        }
        if (m.containsKey("paused")) paused = "1".equals(m.get("paused"));
        if (m.containsKey("minfreemb")) minFreeBytes = Long.parseLong(m.get("minfreemb")) * 1024L * 1024L;
        if (m.containsKey("wm")) watermark = "1".equals(m.get("wm"));
        if (m.containsKey("sentry")) sentryOn = "1".equals(m.get("sentry"));
        if (m.containsKey("sens")) sentrySens = Integer.parseInt(m.get("sens"));
        if (m.containsKey("scams") && m.get("scams").length() == 4) {
            for (int i = 0; i < 4; i++) sentryCams[i] = m.get("scams").charAt(i) == '1';
        }
        if (m.containsKey("minsoc")) minSoc = Integer.parseInt(m.get("minsoc"));
        if (m.containsKey("minv12")) minV12 = Double.parseDouble(m.get("minv12"));
        if (m.containsKey("maxh")) maxParkHours = Integer.parseInt(m.get("maxh"));
        if (m.containsKey("parkmin")) parkAfterMin = Math.max(1, Integer.parseInt(m.get("parkmin")));
        if (m.containsKey("pre")) preSec = Math.max(2, Integer.parseInt(m.get("pre")));
    }

    private void run(String[] args) throws Exception {
        parseArgs(args);
        log("BYD Toolkit recorder v" + Proto.VERSION + " starting, uid=" + android.os.Process.myUid()
                + " out=" + outDir + " seg=" + segmentSec + "s " + outW + "x" + outH + "@" + fps
                + " cam=" + cameraId + " order=" + Arrays.toString(order));

        final ServerSocket server;
        try {
            server = Proto.takeOver("bydtk_rec", CONTROL_PORT, new Proto.Logger() {
                public void log(String m) { RecorderDaemon.log(m); }
            });
        } catch (Exception e) {
            log("could not take the control port, exiting: " + e);
            return;
        }

        Looper.prepareMainLooper();
        chooseMediaDir();
        new File(mediaDir, "Recordings").mkdirs();
        new File(mediaDir, "Saved").mkdirs();
        new File(mediaDir, "Events").mkdirs();

        Thread ctl = new Thread(new Runnable() {
            public void run() { controlLoop(server); }
        }, "control");
        ctl.setDaemon(true);
        ctl.start();

        glThread = new HandlerThread("gl");
        glThread.start();
        gl = new Handler(glThread.getLooper());
        gl.post(new Runnable() {
            public void run() {
                try {
                    setupEncoder();
                    setupGl();
                    openCamera(cameraId);
                } catch (Throwable t) {
                    fail("setup failed: " + t);
                }
            }
        });

        Thread housekeeping = new Thread(new Runnable() {
            public void run() { housekeepingLoop(); }
        }, "housekeeping");
        housekeeping.setDaemon(true);
        housekeeping.start();
        Thread pk = new Thread(new Runnable() {
            public void run() { parkingLoop(); }
        }, "parking");
        pk.setDaemon(true);
        pk.start();

        Looper.loop();
    }

    private void fail(String msg) {
        lastError = msg;
        state = "error";
        log(msg);
    }

    // ------------------------------------------------------------------ encoder

    private void setupEncoder() throws Exception {
        int[][] sizes = {{outW, outH}, {1920, 1440}, {1280, 960}};
        Exception last = null;
        for (int[] s : sizes) {
            try {
                MediaFormat f = MediaFormat.createVideoFormat("video/avc", s[0], s[1]);
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                MediaCodec c = MediaCodec.createEncoderByType("video/avc");
                c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                encoderSurface = c.createInputSurface();
                c.start();
                encoder = c;
                outW = s[0];
                outH = s[1];
                log("encoder ready " + outW + "x" + outH + " " + bitrate / 1000 + " kbps");
                break;
            } catch (Exception e) {
                last = e;
                log("encoder " + s[0] + "x" + s[1] + " failed: " + e);
            }
        }
        if (encoder == null) throw last;

        Thread drain = new Thread(new Runnable() {
            public void run() { drainLoop(); }
        }, "drain");
        drain.start();
    }

    private void drainLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (!stopping) {
            int idx;
            try {
                idx = encoder.dequeueOutputBuffer(info, 100_000);
            } catch (Exception e) {
                fail("encoder dequeue failed: " + e);
                return;
            }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outFormat = encoder.getOutputFormat();
                log("encoder format " + outFormat);
                continue;
            }
            if (idx < 0) continue;
            try {
                ByteBuffer buf = encoder.getOutputBuffer(idx);
                boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                if (!config && info.size > 0 && buf != null && outFormat != null) {
                    synchronized (muxLock) {
                        boolean parking = mode == SENTRY;
                        boolean want = !paused && (mode == DRIVE || (parking && System.currentTimeMillis() < motionUntilMs));
                        if (muxer != null && (!want || muxerIsParking != parking)) closeMuxerLocked();
                        if (want) {
                            if (muxer == null && !preroll.isEmpty()) {
                                // starts with a key frame: open now and write the seconds before
                                openMuxerLocked(parking, preroll.get(0).pts);
                                MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                                for (Sample sm : preroll) {
                                    bi.set(0, sm.data.length, sm.pts, sm.flags);
                                    muxer.writeSampleData(muxerTrack, ByteBuffer.wrap(sm.data), bi);
                                    encodedFrames++;
                                }
                                preroll.clear();
                                rotatePending = false;
                            } else if (key && (muxer == null || rotatePending)) {
                                closeMuxerLocked();
                                openMuxerLocked(parking, info.presentationTimeUs);
                                rotatePending = false;
                            }
                        }
                        if (muxer != null) {
                            buf.position(info.offset);
                            buf.limit(info.offset + info.size);
                            muxer.writeSampleData(muxerTrack, buf, info);
                            encodedFrames++;
                        } else if (parking && !paused) {
                            keepPreroll(buf, info, key);
                        }
                    }
                }
            } catch (Exception e) {
                log("write failed: " + e);
                synchronized (muxLock) { closeMuxerLocked(); }
            } finally {
                try { encoder.releaseOutputBuffer(idx, false); } catch (Exception ignored) {}
            }
        }
    }

    /** Keeps the newest preSec seconds of encoded frames, always starting at a key frame. */
    private void keepPreroll(ByteBuffer buf, MediaCodec.BufferInfo info, boolean key) {
        if (preroll.isEmpty() && !key) return;
        Sample sm = new Sample();
        sm.data = new byte[info.size];
        buf.position(info.offset);
        buf.limit(info.offset + info.size);
        buf.get(sm.data);
        sm.pts = info.presentationTimeUs;
        sm.flags = info.flags;
        preroll.add(sm);
        long keepFrom = info.presentationTimeUs - preSec * 1_000_000L;
        while (true) {
            int next = -1;
            for (int i = 1; i < preroll.size(); i++) {
                if ((preroll.get(i).flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) { next = i; break; }
            }
            if (next < 0 || preroll.get(next).pts > keepFrom) break;
            preroll.subList(0, next).clear();
        }
    }

    /** startPtsUs: encoder time of the first frame, so a parking clip is named after the moment it starts. */
    private void openMuxerLocked(boolean parking, long startPtsUs) throws Exception {
        long nowUs = System.nanoTime() / 1000;
        Date now = new Date(System.currentTimeMillis() - Math.max(0, Math.min(60_000_000L, nowUs - startPtsUs)) / 1000);
        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now);
        String name = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now) + (parking ? "_P" : "") + ".mp4";
        muxerIsParking = parking;
        if (parking) sentryClips++;
        File dir = new File(new File(mediaDir, "Recordings"), day);
        dir.mkdirs();
        File f = new File(dir, name);
        muxer = new MediaMuxer(f.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        muxerTrack = muxer.addTrack(outFormat);
        muxer.start();
        currentFile = f.getAbsolutePath();
        segmentStartMs = System.currentTimeMillis();
        if (parking) state = "sentry_rec";
        else if ("waiting_camera".equals(state) || "starting".equals(state) || "paused".equals(state)
                || "sentry".equals(state) || "sentry_rec".equals(state)) {
            state = "recording";
        }
        log("segment started " + currentFile);
    }

    private void closeMuxerLocked() {
        if (muxer == null) return;
        try {
            muxer.stop();
        } catch (Exception e) {
            log("muxer stop: " + e);
        }
        try { muxer.release(); } catch (Exception ignored) {}
        muxer = null;
        muxerTrack = -1;
        String closed = currentFile;
        try { new File(closed).setReadable(true, false); } catch (Exception ignored) {}
        if (lockCurrent) {
            lockCurrent = false;
            closed = moveToEvents(closed);
        }
        log("segment closed " + closed);
        lastClosedFile = closed;
        currentFile = "";
        if (mode == SENTRY && "sentry_rec".equals(state)) state = "sentry";
    }

    private void requestKeyFrame() {
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(b);
        } catch (Exception e) {
            log("sync frame request failed: " + e);
        }
    }

    /** Moves a finished segment into Events/, where storage rotation never deletes it. */
    private String moveToEvents(String path) {
        if (path == null || path.isEmpty() || path.contains("/Events/")) return path;
        File src = new File(path);
        File dst = new File(new File(mediaDir, "Events"), src.getName());
        if (src.renameTo(dst)) {
            log("event clip kept: " + dst.getName());
            return dst.getAbsolutePath();
        }
        log("could not move event clip " + path);
        return path;
    }

    /** Hard brake or impact reported by the app: keep the current clip, and the previous one if the event came early. */
    private void onEvent(String kind) {
        long now = System.currentTimeMillis();
        if (now - lastEventMs < 10_000) return;
        lastEventMs = now;
        eventCount++;
        log("event: " + kind);
        synchronized (muxLock) {
            if (muxer != null) lockCurrent = true;
            if (now - segmentStartMs < 30_000 && !lastClosedFile.isEmpty()) {
                lastClosedFile = moveToEvents(lastClosedFile);
            }
        }
    }

    // ------------------------------------------------------------------ GL

    private static final String VS =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "uniform float uSliceX;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_Position = aPos;\n" +
            "  vec2 t = vec2(uSliceX + aTex.x * 0.25, aTex.y);\n" +
            "  vTex = (uTexMatrix * vec4(t, 0.0, 1.0)).xy;\n" +
            "}\n";
    private static final String FS =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "varying vec2 vTex;\n" +
            "uniform samplerExternalOES sTex;\n" +
            "void main() { gl_FragColor = texture2D(sTex, vTex); }\n";

    private static final String WM_VS =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "varying vec2 vTex;\n" +
            "void main() { gl_Position = aPos; vTex = aTex; }\n";
    private static final String WM_FS =
            "precision mediump float;\n" +
            "varying vec2 vTex;\n" +
            "uniform sampler2D sTex;\n" +
            "void main() { gl_FragColor = texture2D(sTex, vTex); }\n";

    private void setupWatermark() {
        wmProgram = buildProgram(WM_VS, WM_FS);
        wmPos = GLES20.glGetAttribLocation(wmProgram, "aPos");
        wmTex = GLES20.glGetAttribLocation(wmProgram, "aTex");
        GLES20.glGenTextures(4, wmTextures, 0);
        for (int t : wmTextures) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        }
    }

    /** Re-renders the four stamps when the second (or the GPS line) changes. */
    private void updateWatermark() {
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        String gps = "";
        if (locMs > 0 && System.currentTimeMillis() - locMs < 10_000) {
            gps = String.format(Locale.US, "%d KM/H  %.5f, %.5f", Math.round(Math.max(0, speedKmh)), lat, lon);
        }
        String key = time + "|" + gps;
        if (key.equals(wmLastText)) return;
        wmLastText = key;
        int scale = Math.max(2, outW / 640);
        for (int i = 0; i < 4; i++) {
            String first = QUAD_LABELS[i] + "  " + time;
            String[] lines = gps.isEmpty() ? new String[]{first} : new String[]{first, gps};
            PixelFont.Image img = PixelFont.render(lines, scale);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wmTextures[i]);
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, img.width, img.height, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, img.rgba);
            wmSize[i][0] = img.width;
            wmSize[i][1] = img.height;
        }
    }

    private void drawWatermark(int[][] vp, int hw, int hh) {
        updateWatermark();
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glUseProgram(wmProgram);
        quad.position(0);
        GLES20.glVertexAttribPointer(wmPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(wmPos);
        quad.position(2);
        GLES20.glVertexAttribPointer(wmTex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(wmTex);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        int margin = Math.max(6, hw / 80);
        for (int i = 0; i < 4; i++) {
            int tw = Math.min(wmSize[i][0], hw - 2 * margin), th = wmSize[i][1];
            if (tw <= 0 || th <= 0) continue;
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wmTextures[i]);
            GLES20.glViewport(vp[i][0] + margin, vp[i][1] + hh - margin - th, tw, th);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private void setupGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) throw new RuntimeException("eglInitialize");
        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
                EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0);
        if (num[0] < 1) throw new RuntimeException("no EGL config");
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], encoderSurface,
                new int[]{EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw new RuntimeException("eglMakeCurrent");
        }

        program = buildProgram(VS, FS);
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aTex = GLES20.glGetAttribLocation(program, "aTex");
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix");
        uSliceX = GLES20.glGetUniformLocation(program, "uSliceX");
        float[] q = {
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f};
        quad = ByteBuffer.allocateDirect(q.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(q).position(0);

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        texId = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        camTexture = new SurfaceTexture(texId);
        camTexture.setDefaultBufferSize(stripW, stripH);
        camTexture.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            public void onFrameAvailable(SurfaceTexture st) { onFrame(); }
        }, gl);
        camSurface = new Surface(camTexture);
        if (watermark) {
            try {
                setupWatermark();
            } catch (Throwable wmErr) {
                watermark = false;
                log("timestamp disabled: " + wmErr);
            }
        }
        log("GL ready, camera buffer " + stripW + "x" + stripH);
    }

    private static int buildProgram(String vs, String fs) {
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("link: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    /** Runs on the GL thread for every camera frame. */
    private void onFrame() {
        if (stopping || camTexture == null) return;
        try {
            camTexture.updateTexImage();
        } catch (Exception e) {
            log("updateTexImage: " + e);
            return;
        }
        frames++;
        lastFrameMs = System.currentTimeMillis();
        if (frames == 1) {
            log("first camera frame");
            if (!paused) state = mode == SENTRY ? "sentry" : "recording";
        }
        long now = System.nanoTime();
        // while parked, 10 frames a second is enough and saves power
        int drawFps = mode == SENTRY && System.currentTimeMillis() >= motionUntilMs ? Math.min(fps, 10) : fps;
        long minGap = 1_000_000_000L / Math.max(1, drawFps) - 3_000_000L;
        if (now - lastDrawNs < minGap) return;
        lastDrawNs = now;

        camTexture.getTransformMatrix(texMatrix);
        if (mode == SENTRY && System.currentTimeMillis() - lastMotionCheck >= 500) {
            lastMotionCheck = System.currentTimeMillis();
            try {
                checkMotion();
            } catch (Throwable t) {
                log("motion check failed, parking mode records continuously: " + t);
                motionUntilMs = Long.MAX_VALUE;
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        }
        GLES20.glViewport(0, 0, outW, outH);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0);
        quad.position(0);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aPos);
        quad.position(2);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aTex);

        int hw = outW / 2, hh = outH / 2;
        // GL viewport origin is bottom-left. Positions: TL, TR, BL, BR.
        int[][] vp = {{0, hh}, {hw, hh}, {0, 0}, {hw, 0}};
        for (int i = 0; i < 4; i++) {
            GLES20.glViewport(vp[i][0], vp[i][1], hw, hh);
            GLES20.glUniform1f(uSliceX, order[i] * 0.25f);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
        if (watermark) {
            try {
                drawWatermark(vp, hw, hh);
            } catch (Throwable t) {
                watermark = false;
                log("timestamp disabled: " + t);
            }
        }
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, now);
        EGL14.eglSwapBuffers(eglDisplay, eglSurface);
    }

    // ------------------------------------------------------------------ camera

    private void openCamera(int id) throws Exception {
        Class<?> avm = Class.forName("android.hardware.AVMCamera");
        Object cam = null;
        try {
            Constructor<?> c = avm.getDeclaredConstructor(int.class);
            c.setAccessible(true);
            cam = c.newInstance(id);
            Method open = avm.getDeclaredMethod("open");
            open.setAccessible(true);
            Object ok = open.invoke(cam);
            if (ok instanceof Boolean && !((Boolean) ok)) {
                throw new RuntimeException("AVMCamera.open() returned false");
            }
            log("camera " + id + " opened (constructor)");
        } catch (NoSuchMethodException e) {
            Method open = avm.getDeclaredMethod("open", int.class);
            open.setAccessible(true);
            cam = open.invoke(null, id);
            if (cam == null) throw new RuntimeException("AVMCamera.open(" + id + ") returned null");
            log("camera " + id + " opened (static factory)");
        }
        try {
            Method m = avm.getDeclaredMethod("setCameraFps", int.class);
            m.setAccessible(true);
            m.invoke(cam, Math.max(fps, 15));
        } catch (Throwable ignored) {}
        Method add = avm.getDeclaredMethod("addPreviewSurface", Surface.class, int.class);
        add.setAccessible(true);
        add.invoke(cam, camSurface, surfaceMode);
        Method start = avm.getDeclaredMethod("startPreview");
        start.setAccessible(true);
        start.invoke(cam);
        camera = cam;
        openedCameraId = id;
        lastFrameMs = System.currentTimeMillis();
        if (!paused) state = "waiting_camera";
        log("camera " + id + " preview started, waiting for frames");
    }

    private void closeCamera() {
        Object cam = camera;
        camera = null;
        if (cam == null) return;
        String[] calls = {"stopPreview", "close"};
        for (String name : calls) {
            try {
                Method m = cam.getClass().getDeclaredMethod(name);
                m.setAccessible(true);
                m.invoke(cam);
            } catch (Throwable t) {
                log(name + ": " + t);
            }
        }
        try {
            Method m = cam.getClass().getDeclaredMethod("removePreviewSurface", Surface.class, int.class);
            m.setAccessible(true);
            m.invoke(cam, camSurface, surfaceMode);
        } catch (Throwable ignored) {}
    }

    /** If no frames arrive, reopen the camera; after repeated failures try the other panoramic id. */
    private int reopenAttempts = 0;

    private void checkCameraHealth() {
        if (stopping || encoder == null || paused || mode == PARKED_OFF) {
            lastFrameMs = Math.max(lastFrameMs, System.currentTimeMillis() - 5_000);
            return;
        }
        long silence = System.currentTimeMillis() - lastFrameMs;
        if (silence < 15_000) {
            reopenAttempts = 0;
            return;
        }
        reopenAttempts++;
        final int nextId = (reopenAttempts % 3 == 0) ? (openedCameraId == 0 ? 1 : 0) : Math.max(openedCameraId, cameraId);
        log("no camera frames for " + silence / 1000 + "s, reopening camera " + nextId
                + " (attempt " + reopenAttempts + ")");
        if (!paused) state = "waiting_camera";
        gl.post(new Runnable() {
            public void run() {
                closeCamera();
                try {
                    openCamera(nextId);
                } catch (Throwable t) {
                    lastError = "camera open failed: " + t;
                    log(lastError);
                    lastFrameMs = System.currentTimeMillis();
                }
            }
        });
    }

    // ------------------------------------------------------------------ housekeeping

    /** Uses the requested clip folder if this process can write there, else the internal one. */
    private void chooseMediaDir() {
        if (mediaDir == null) mediaDir = outDir;
        if (!mediaDir.equals(outDir) && !canWrite(mediaDir)) {
            log("cannot write clips to " + mediaDir + ", using " + outDir);
            mediaFallback = true;
            mediaDir = outDir;
        }
        if (capPct > 0) {
            try {
                long total = new StatFs(mediaDir).getTotalBytes();
                capBytes = total * capPct / 100;
                minFreeBytes = minFreeFor(mediaDir, total);
            } catch (Exception e) {
                log("statfs " + mediaDir + ": " + e);
            }
        }
        log("clips in " + mediaDir + " cap=" + (capBytes >> 20) + "MB minfree=" + (minFreeBytes >> 20) + "MB");
    }

    /** Free space always left: car storage 5% (at least 2 GB), a removable card 2% (at least 512 MB). */
    public static long minFreeFor(String path, long total) {
        boolean internal = path.startsWith("/sdcard") || path.startsWith("/storage/emulated") || path.startsWith("/data");
        return internal ? Math.max(2048L << 20, total / 20) : Math.max(512L << 20, total / 50);
    }

    private static boolean canWrite(String dir) {
        try {
            File d = new File(dir);
            d.mkdirs();
            File t = new File(d, ".write_test");
            FileOutputStream os = new FileOutputStream(t);
            os.write(1);
            os.close();
            return t.delete();
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ parking / sentry

    /** Draws the four cameras small into an offscreen buffer, reads it back and looks for motion. GL thread. */
    private void checkMotion() {
        if (fbo == 0) {
            int[] t = new int[1];
            GLES20.glGenTextures(1, t, 0);
            fboTex = t[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, MW, MH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glGenFramebuffers(1, t, 0);
            fbo = t[0];
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0);
            int st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
            if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) throw new RuntimeException("framebuffer " + st);
            motionBuf = ByteBuffer.allocateDirect(MW * MH * 4).order(ByteOrder.nativeOrder());
            motionBytes = new byte[MW * MH * 4];
        }
        if (motion == null) motion = new Motion(MW, MH, sentrySens);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0);
        quad.position(0);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aPos);
        quad.position(2);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aTex);
        int hw = MW / 2, hh = MH / 2;
        int[][] vp = {{0, hh}, {hw, hh}, {0, 0}, {hw, 0}};
        for (int i = 0; i < 4; i++) {
            GLES20.glViewport(vp[i][0], vp[i][1], hw, hh);
            GLES20.glUniform1f(uSliceX, order[i] * 0.25f);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
        motionBuf.position(0);
        GLES20.glReadPixels(0, 0, MW, MH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, motionBuf);
        motionBuf.position(0);
        motionBuf.get(motionBytes);
        int mask = motion.feed(motionBytes, sentryCams);
        if (mask != 0) {
            long now = System.currentTimeMillis();
            boolean started = now >= motionUntilMs;
            motionUntilMs = now + postSec * 1000L;
            StringBuilder c = new StringBuilder();
            for (int q = 0; q < 4; q++) if ((mask & (1 << q)) != 0) c.append(c.length() > 0 ? "," : "").append(QUAD_LABELS[q]);
            motionCams = c.toString();
            if (started) {
                log("motion near the car: " + motionCams + " " + Arrays.toString(motion.lastFrac));
                parkLog("motion " + motionCams);
            }
        }
    }

    /** Every few seconds: decides from the car's own data whether it is parked, and switches modes. */
    private void parkingLoop() {
        long lastBeat = 0, lastBeatUp = 0, lastBeatWall = 0;
        while (!stopping) {
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
            try {
                org.json.JSONObject v = vehicleStatus();
                long now = System.currentTimeMillis();
                if (v == null) continue; // no car data: keep the current mode
                double speed = v.optDouble("speedKmh", Double.NaN);
                double gear = v.optDouble("gear", Double.NaN); // 1 P, 2 R, 3 N, 4 D, 5 M, 6 S
                lastSoc = v.optDouble("socPct", Double.NaN);
                lastV12 = v.optDouble("v12", Double.NaN);
                boolean moving = (!Double.isNaN(speed) && speed > 1) || (!Double.isNaN(gear) && gear != 1 && gear != 3);
                if (moving) lastMoveMs = now;
                boolean accOff = accOffSince() > lastMoveMs;
                // Standing still long enough also counts. Missing speed/gear (some cars stop reporting
                // them once switched off) counts as standing still; a known D or R never does.
                boolean stillLong = (Double.isNaN(speed) || speed <= 1) && now - lastMoveMs >= parkAfterMin * 60_000L;
                boolean parked = !moving && (accOff || stillLong);
                if (mode == DRIVE && parked) {
                    parkedSince = now;
                    parkSoc = lastSoc;
                    parkReason = accOff ? "ignition off" : "standing in P for " + parkAfterMin + " min";
                    String limit = limitReached(now);
                    if (sentryOn && limit == null) enterSentry();
                    else enterParkedOff(sentryOn ? limit : "parking mode off");
                } else if (mode != DRIVE && moving) {
                    enterDrive();
                } else if (mode == SENTRY) {
                    String limit = limitReached(now);
                    if (limit != null) enterParkedOff(limit);
                }
                // heartbeat every 10 minutes while parked; the gap between wall time and uptime shows sleep
                long up = android.os.SystemClock.uptimeMillis();
                if (mode != DRIVE && now - lastBeat >= 600_000) {
                    String gap = lastBeat == 0 ? "" : " gapWall=" + (now - lastBeatWall) / 1000 + "s gapUp=" + (up - lastBeatUp) / 1000 + "s";
                    double hours = (now - parkedSince) / 3_600_000.0;
                    String drop = Double.isNaN(parkSoc) || Double.isNaN(lastSoc) || hours < 0.1 ? "-"
                            : String.format(Locale.US, "%.2f%%/h", (parkSoc - lastSoc) / hours);
                    parkLog(String.format(Locale.US, "beat mode=%s parked=%.1fh soc=%s v12=%s socDrop=%s clips=%d%s",
                            modeName(), hours, num(lastSoc), num(lastV12), drop, sentryClips, gap));
                    lastBeat = now;
                    lastBeatUp = up;
                    lastBeatWall = now;
                }
                if (mode == DRIVE) lastBeat = 0;
            } catch (Throwable t) {
                log("parking loop: " + t);
            }
        }
    }

    private static String num(double d) { return Double.isNaN(d) ? "-" : String.format(Locale.US, "%.1f", d); }

    private String modeName() { return mode == SENTRY ? "sentry" : mode == PARKED_OFF ? "parked" : "drive"; }

    /** Null while parking mode may go on, else why it must stop. */
    private String limitReached(long now) {
        if (!Double.isNaN(lastSoc) && lastSoc < minSoc) return "battery " + num(lastSoc) + "% below " + minSoc + "%";
        if (minV12 > 0 && !Double.isNaN(lastV12) && lastV12 < minV12) return "12V " + num(lastV12) + " below " + minV12;
        if (parkedSince > 0 && now - parkedSince > maxParkHours * 3_600_000L) return "parked longer than " + maxParkHours + "h";
        return null;
    }

    private void enterSentry() {
        synchronized (muxLock) {
            mode = SENTRY;
            closeMuxerLocked();
            preroll.clear();
        }
        motionUntilMs = 0;
        stopReason = "";
        if (motion != null) motion.reset();
        state = "sentry";
        log("parked (" + parkReason + "): parking mode on, recording only when something moves");
        parkLog("parked (" + parkReason + ") -> sentry, soc=" + num(lastSoc) + " v12=" + num(lastV12));
    }

    private void enterParkedOff(String why) {
        synchronized (muxLock) {
            mode = PARKED_OFF;
            closeMuxerLocked();
            preroll.clear();
        }
        stopReason = why;
        state = "parked";
        gl.post(new Runnable() { public void run() { closeCamera(); } });
        log("parked: cameras off (" + why + ")");
        parkLog("cameras off: " + why + ", soc=" + num(lastSoc) + " v12=" + num(lastV12) + " clips=" + sentryClips);
    }

    private void enterDrive() {
        int was = mode;
        synchronized (muxLock) {
            mode = DRIVE;
        }
        parkLog("driving again after " + String.format(Locale.US, "%.1f", (System.currentTimeMillis() - parkedSince) / 3_600_000.0)
                + "h parked, soc=" + num(lastSoc) + " clips=" + sentryClips);
        log("driving: continuous recording");
        stopReason = "";
        parkedSince = 0;
        state = frames > 0 ? "recording" : "waiting_camera";
        if (was == PARKED_OFF) {
            lastFrameMs = System.currentTimeMillis();
            gl.post(new Runnable() {
                public void run() {
                    try {
                        openCamera(Math.max(openedCameraId, cameraId));
                    } catch (Throwable t) {
                        lastError = "camera open failed: " + t;
                        log(lastError);
                    }
                }
            });
        }
        requestKeyFrame();
    }

    /** Time the app last saw the ignition go off (from its .acc file), or 0. */
    private long accOffSince() {
        try {
            BufferedReader r = new BufferedReader(new java.io.FileReader(new File(outDir, ".acc")));
            String[] p = r.readLine().trim().split(" ");
            r.close();
            return "off".equals(p[0]) ? Long.parseLong(p[1]) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static org.json.JSONObject vehicleStatus() {
        Socket s = new Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", VehicleDaemon.PORT), 800);
            s.setSoTimeout(2500);
            OutputStream os = s.getOutputStream();
            os.write("STATUS\n".getBytes("UTF-8"));
            os.flush();
            String line = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8")).readLine();
            if (line == null) return null;
            org.json.JSONObject j = new org.json.JSONObject(line);
            return "ok".equals(j.optString("state")) ? j : null;
        } catch (Exception e) {
            return null;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** Short parking diary for diagnostics: parked/driving, motion, battery, sleep gaps. */
    private void parkLog(String line) {
        try {
            File f = new File(outDir, "parking-mode.log");
            if (f.length() > 1_000_000) {
                File old = new File(outDir, "parking-mode.log.1");
                old.delete();
                f.renameTo(old);
            }
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + line + "\n");
            w.close();
            f.setReadable(true, false);
        } catch (Exception ignored) {}
    }

    private void housekeepingLoop() {
        long lastClean = 0;
        while (!stopping) {
            try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
            if (!paused && segmentStartMs > 0 && !currentFile.isEmpty()
                    && System.currentTimeMillis() - segmentStartMs >= segmentSec * 1000L
                    && !rotatePending) {
                rotatePending = true;
                requestKeyFrame();
            }
            checkCameraHealth();
            if (System.currentTimeMillis() - lastClean > 30_000) {
                lastClean = System.currentTimeMillis();
                try { enforceStorageCap(); } catch (Throwable t) { log("cleanup: " + t); }
            }
            writeStatusFile();
        }
    }

    private void enforceStorageCap() {
        File root = new File(mediaDir, "Recordings");
        List<File> files = new ArrayList<File>();
        collect(root, files);
        long total = 0;
        for (File f : files) total += f.length();
        List<File> kept = new ArrayList<File>();
        collect(new File(mediaDir, "Saved"), kept);
        collect(new File(mediaDir, "Events"), kept);
        for (File f : kept) total += f.length();
        Collections.sort(files, new Comparator<File>() {
            public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); }
        });
        long minFree = minFreeBytes;
        long free;
        try {
            StatFs fs = new StatFs(mediaDir);
            free = fs.getAvailableBytes();
        } catch (Exception e) {
            free = Long.MAX_VALUE;
        }
        for (File f : files) {
            if (total <= capBytes && free >= minFree) break;
            if (f.getAbsolutePath().equals(currentFile)) continue;
            long len = f.length();
            if (f.delete()) {
                total -= len;
                free += len;
                log("rotated out " + f.getName());
                File parent = f.getParentFile();
                String[] left = parent.list();
                if (left != null && left.length == 0) parent.delete();
            }
        }
    }

    private static void collect(File dir, List<File> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".mp4")) out.add(f);
        }
    }

    private String statusJson() {
        return "{\"ver\":" + Proto.VERSION + ",\"pid\":" + android.os.Process.myPid()
                + ",\"state\":\"" + state + "\",\"paused\":" + paused
                + ",\"file\":\"" + esc(currentFile) + "\",\"frames\":" + frames
                + ",\"encoded\":" + encodedFrames + ",\"lastFrameMs\":" + lastFrameMs
                + ",\"segStart\":" + segmentStartMs + ",\"events\":" + eventCount
                + ",\"lastEventMs\":" + lastEventMs + ",\"gps\":" + (locMs > 0 && System.currentTimeMillis() - locMs < 10_000)
                + ",\"camera\":" + openedCameraId + ",\"size\":\"" + outW + "x" + outH
                + "\",\"media\":\"" + esc(mediaDir) + "\",\"mediaFallback\":" + mediaFallback
                + ",\"mode\":\"" + modeName() + "\",\"parkedSince\":" + parkedSince
                + ",\"parkReason\":\"" + esc(parkReason) + "\",\"stopReason\":\"" + esc(stopReason)
                + "\",\"sentryClips\":" + sentryClips + ",\"motion\":" + (System.currentTimeMillis() < motionUntilMs)
                + ",\"motionCams\":\"" + esc(motionCams) + "\""
                + ",\"error\":\"" + esc(lastError) + "\",\"now\":" + System.currentTimeMillis() + "}";
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "'");
    }

    private void writeStatusFile() {
        try {
            File f = new File(outDir, ".status.json");
            OutputStream os = new FileOutputStream(f);
            os.write(statusJson().getBytes("UTF-8"));
            os.close();
            f.setReadable(true, false);
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ control

    private void controlLoop(ServerSocket server) {
        while (!stopping) {
            Socket s = null;
            try {
                s = server.accept();
                s.setSoTimeout(3000);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                String line = in.readLine();
                String reply = handle(line == null ? "" : line.trim());
                OutputStream os = s.getOutputStream();
                os.write((reply + "\n").getBytes("UTF-8"));
                os.flush();
            } catch (Exception e) {
                if (!stopping) log("control: " + e);
            } finally {
                try { if (s != null) s.close(); } catch (Exception ignored) {}
            }
        }
    }

    private String handle(String cmd) {
        if (cmd.equals("STATUS")) return statusJson();
        String[] p = cmd.split(" ", 2);
        if (p.length < 2 || token.isEmpty() || !p[1].split(" ")[0].equals(token)) return "{\"error\":\"denied\"}";
        if (p[0].equals("LOC")) {
            // LOC <token> lat lon speedKmh
            String[] a = p[1].split(" ");
            if (a.length >= 4) {
                try {
                    lat = Double.parseDouble(a[1]);
                    lon = Double.parseDouble(a[2]);
                    speedKmh = Float.parseFloat(a[3]);
                    locMs = System.currentTimeMillis();
                } catch (NumberFormatException ignored) {}
            }
            return "{\"ok\":true}";
        }
        if (p[0].equals("EVENT")) {
            String[] a = p[1].split(" ");
            onEvent(a.length > 1 ? a[1] : "impact");
            return statusJson();
        }
        if (p[0].equals("PAUSE")) {
            paused = true;
            state = "paused";
            synchronized (muxLock) { closeMuxerLocked(); }
            log("paused");
            return statusJson();
        }
        if (p[0].equals("RESUME")) {
            paused = false;
            state = mode == SENTRY ? "sentry" : mode == PARKED_OFF ? "parked" : frames > 0 ? "recording" : "waiting_camera";
            requestKeyFrame();
            log("resumed");
            return statusJson();
        }
        if (p[0].equals("STOP")) {
            log("stop requested");
            new Thread(new Runnable() {
                public void run() { shutdown(); }
            }).start();
            return "{\"state\":\"stopping\"}";
        }
        return "{\"error\":\"unknown command\"}";
    }

    private void shutdown() {
        stopping = true;
        synchronized (muxLock) { closeMuxerLocked(); }
        try {
            gl.post(new Runnable() { public void run() { closeCamera(); } });
            Thread.sleep(800);
        } catch (Exception ignored) {}
        try { encoder.stop(); encoder.release(); } catch (Exception ignored) {}
        state = "stopped";
        writeStatusFile();
        log("daemon stopped");
        System.exit(0);
    }
}
