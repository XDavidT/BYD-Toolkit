package com.davidt.bydtoolkit;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.io.File;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/** Share a clip: upload it to the user's private R2 bucket and show a time-limited link and QR code. */
final class Share {
    private Share() {}

    static boolean configured(Context c) {
        SharedPreferences p = Daemon.prefs(c);
        return !p.getString("r2_account", "").trim().isEmpty() && !p.getString("r2_bucket", "").trim().isEmpty()
                && !p.getString("r2_key_id", "").trim().isEmpty() && !p.getString("r2_secret", "").trim().isEmpty();
    }

    @SuppressWarnings("deprecation")
    static void start(final Activity a, final File f) {
        if (!configured(a)) {
            new AlertDialog.Builder(a).setTitle(R.string.share_setup_title).setMessage(R.string.share_setup_msg)
                    .setPositiveButton(R.string.settings, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            a.startActivity(new Intent(a, SettingsActivity.class));
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null).show();
            return;
        }
        final SharedPreferences p = Daemon.prefs(a);
        final int seconds = Integer.parseInt(p.getString("share_validity", "86400"));
        final ProgressDialog pd = new ProgressDialog(a);
        pd.setTitle(R.string.share_uploading);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        new Thread(new Runnable() {
            @Override public void run() {
                String url = null, error = null;
                try {
                    R2Client r2 = new R2Client(p.getString("r2_account", ""), p.getString("r2_bucket", ""),
                            p.getString("r2_key_id", ""), p.getString("r2_secret", ""));
                    byte[] rnd = new byte[4];
                    new SecureRandom().nextBytes(rnd);
                    String tag = String.format("%02x%02x%02x%02x", rnd[0], rnd[1], rnd[2], rnd[3]);
                    String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(f.lastModified()));
                    String key = "byd-toolkit/" + day + "/" + f.getName().replace(".mp4", "") + "-" + tag + ".mp4";
                    r2.upload(f, key, new R2Client.Progress() {
                        int last = -1;
                        @Override public void onProgress(long sent, long total) {
                            final int pct = (int) (sent * 100 / Math.max(1, total));
                            if (pct == last) return;
                            last = pct;
                            a.runOnUiThread(new Runnable() { @Override public void run() { pd.setProgress(pct); } });
                        }
                    });
                    url = r2.presignGet(key, seconds);
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final String link = url, err = error;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { pd.dismiss(); } catch (Exception ignored) {}
                        if (link != null) showLink(a, link, seconds);
                        else Ui.toast(a, a.getString(R.string.share_failed, err));
                    }
                });
            }
        }).start();
    }

    private static void showLink(final Activity a, final String url, int seconds) {
        showLink(a, url, seconds, a.getString(R.string.share_ready), null);
    }

    static void showLink(final Activity a, final String url, int seconds, String title, String extra) {
        LinearLayout box = Ui.column(a);
        int pad = Ui.dp(a, 20);
        box.setPadding(pad, pad, pad, pad);
        ImageView qr = new ImageView(a);
        try {
            qr.setImageBitmap(qr(url, Ui.dp(a, 300)));
        } catch (Exception ignored) {}
        box.addView(qr, new LinearLayout.LayoutParams(Ui.dp(a, 300), Ui.dp(a, 300)));
        String validity = seconds >= 86400 ? a.getString(R.string.share_days, seconds / 86400)
                : a.getString(R.string.share_hours, seconds / 3600);
        if (extra != null) box.addView(Ui.bold(a, extra, 18, Ui.TEXT));
        box.addView(Ui.text(a, a.getString(R.string.share_scan, validity), 16, Ui.TEXT));
        TextView link = Ui.text(a, url, 12, Ui.TEXT_2);
        link.setTextIsSelectable(true);
        link.setMaxLines(3);
        box.addView(link);
        new AlertDialog.Builder(a).setTitle(title).setView(box)
                .setPositiveButton(R.string.share_copy, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("clip link", url));
                        Ui.toast(a, a.getString(R.string.share_copied));
                    }
                })
                .setNegativeButton(android.R.string.ok, null).show();
    }

    static Bitmap qr(String text, int size) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<EncodeHintType, Object>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
        hints.put(EncodeHintType.MARGIN, 2);
        BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
        int w = m.getWidth(), h = m.getHeight();
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) px[y * w + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.setPixels(px, 0, w, 0, 0, w, h);
        return b;
    }
}
