package com.davidt.bydtoolkit.daemon;

/**
 * Motion check for parking mode, on a small RGBA picture of the 2x2 mosaic (quadrants TL, TR, BL,
 * BR as read back from GL, so rows start at the bottom). Each pixel is compared with a slowly
 * learned background. The quadrant's average change is taken off first, so the light getting
 * brighter or darker as a whole doesn't count as motion. A quadrant reports motion when enough of
 * its pixels changed in two checks in a row.
 */
final class Motion {
    private final int w, h, qw, qh;
    private final float[] bg;
    private final int[] hits = new int[4];
    private int feeds;
    private final int pixT;
    private final float fracT;
    /** Last share of changed pixels per quadrant, for the log. */
    final float[] lastFrac = new float[4];

    /** sens: 0 low, 1 medium, 2 high */
    Motion(int w, int h, int sens) {
        this.w = w;
        this.h = h;
        qw = w / 2;
        qh = h / 2;
        bg = new float[w * h];
        pixT = sens == 0 ? 40 : sens == 2 ? 22 : 30;
        fracT = sens == 0 ? 0.03f : sens == 2 ? 0.008f : 0.015f;
    }

    void reset() {
        feeds = 0;
        for (int i = 0; i < 4; i++) hits[i] = 0;
    }

    /**
     * rgba: w*h*4 bytes, rows bottom-up (glReadPixels). camsOn: per quadrant TL, TR, BL, BR.
     * Returns a bit per quadrant (1 = TL ... 8 = BR) that sees motion now.
     */
    int feed(byte[] rgba, boolean[] camsOn) {
        int n = w * h;
        float[] y = new float[n];
        for (int i = 0, p = 0; i < n; i++, p += 4) {
            y[i] = ((rgba[p] & 0xff) * 77 + (rgba[p + 1] & 0xff) * 150 + (rgba[p + 2] & 0xff) * 29) >> 8;
        }
        feeds++;
        if (feeds == 1) {
            System.arraycopy(y, 0, bg, 0, n);
            return 0;
        }
        int mask = 0;
        for (int q = 0; q < 4; q++) {
            // GL rows are bottom-up: rows qh..h-1 are the top quadrants (TL=0, TR=1).
            int x0 = (q % 2) * qw, y0 = q < 2 ? qh : 0;
            double sum = 0;
            for (int yy = y0; yy < y0 + qh; yy++) {
                int row = yy * w;
                for (int xx = x0; xx < x0 + qw; xx++) sum += y[row + xx] - bg[row + xx];
            }
            float mean = (float) (sum / (qw * qh));
            int changed = 0;
            for (int yy = y0; yy < y0 + qh; yy++) {
                int row = yy * w;
                for (int xx = x0; xx < x0 + qw; xx++) {
                    if (Math.abs(y[row + xx] - bg[row + xx] - mean) > pixT) changed++;
                }
            }
            float frac = changed / (float) (qw * qh);
            lastFrac[q] = frac;
            boolean warm = feeds > 6;
            if (warm && camsOn[q] && frac > fracT) hits[q]++;
            else hits[q] = 0;
            boolean moving = hits[q] >= 2;
            if (moving) mask |= 1 << q;
            // learn slowly, and slower still while something moves, so a person isn't absorbed at once
            float a = !warm ? 0.3f : moving ? 0.02f : 0.1f;
            for (int yy = y0; yy < y0 + qh; yy++) {
                int row = yy * w;
                for (int xx = x0; xx < x0 + qw; xx++) {
                    int i = row + xx;
                    bg[i] += a * (y[i] - bg[i]);
                }
            }
        }
        return mask;
    }
}
