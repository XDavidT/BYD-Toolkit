package com.davidt.bydtoolkit.daemon;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/**
 * A tiny built-in 5x7 bitmap font for the date/time stamp. The daemon runs outside a normal
 * app process, where system fonts can be unsafe to load, so it draws its own glyphs.
 */
final class PixelFont {

    private static final Map<Character, String[]> G = new HashMap<Character, String[]>();

    private static void g(char c, String... rows) { G.put(c, rows); }

    static {
        g('0', ".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###.");
        g('1', "..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###.");
        g('2', ".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####");
        g('3', "#####", "...#.", "..#..", "...#.", "....#", "#...#", ".###.");
        g('4', "...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#.");
        g('5', "#####", "#....", "####.", "....#", "....#", "#...#", ".###.");
        g('6', "..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###.");
        g('7', "#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#...");
        g('8', ".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###.");
        g('9', ".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##..");
        g('-', ".....", ".....", ".....", ".###.", ".....", ".....", ".....");
        g(':', ".....", "..#..", "..#..", ".....", "..#..", "..#..", ".....");
        g('.', ".....", ".....", ".....", ".....", ".....", ".##..", ".##..");
        g('/', "....#", "....#", "...#.", "..#..", ".#...", "#....", "#....");
        g(',', ".....", ".....", ".....", ".....", ".##..", "..#..", ".#...");
        g(' ', ".....", ".....", ".....", ".....", ".....", ".....", ".....");
        g('A', ".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#");
        g('E', "#####", "#....", "#....", "####.", "#....", "#....", "#####");
        g('F', "#####", "#....", "#....", "####.", "#....", "#....", "#....");
        g('G', ".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".####");
        g('H', "#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#");
        g('I', ".###.", "..#..", "..#..", "..#..", "..#..", "..#..", ".###.");
        g('K', "#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#");
        g('L', "#....", "#....", "#....", "#....", "#....", "#....", "#####");
        g('M', "#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#");
        g('N', "#...#", "#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#");
        g('O', ".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###.");
        g('P', "####.", "#...#", "#...#", "####.", "#....", "#....", "#....");
        g('R', "####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#");
        g('S', ".####", "#....", "#....", ".###.", "....#", "....#", "####.");
        g('T', "#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#..");
        g('V', "#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#..");
        g('W', "#...#", "#...#", "#...#", "#.#.#", "#.#.#", "#.#.#", ".#.#.");
    }

    static final class Image {
        final int width, height;
        final ByteBuffer rgba;

        Image(int w, int h, ByteBuffer b) { width = w; height = h; rgba = b; }
    }

    /**
     * Renders lines of text, white on a translucent black box, into an RGBA buffer whose first row
     * is the bottom of the image (GL texture order).
     */
    static Image render(String[] lines, int scale) {
        int maxChars = 1;
        for (String l : lines) maxChars = Math.max(maxChars, l.length());
        int pad = 3 * scale;
        int lineH = 9 * scale;
        int w = maxChars * 6 * scale - scale + 2 * pad;
        int h = lines.length * lineH - 2 * scale + 2 * pad;
        w = (w + 3) & ~3;
        byte[] px = new byte[w * h * 4];
        // background
        for (int i = 0; i < w * h; i++) {
            px[i * 4 + 3] = (byte) 120;
        }
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li].toUpperCase();
            for (int ci = 0; ci < line.length(); ci++) {
                String[] glyph = G.get(line.charAt(ci));
                if (glyph == null) glyph = G.get(' ');
                int ox = pad + ci * 6 * scale;
                int oy = pad + li * lineH; // from the top
                for (int gy = 0; gy < 7; gy++) {
                    for (int gx = 0; gx < 5; gx++) {
                        if (glyph[gy].charAt(gx) != '#') continue;
                        for (int sy = 0; sy < scale; sy++) {
                            int yTop = oy + gy * scale + sy;
                            int row = h - 1 - yTop; // flip: buffer row 0 is the bottom
                            for (int sx = 0; sx < scale; sx++) {
                                int x = ox + gx * scale + sx;
                                int o = (row * w + x) * 4;
                                px[o] = (byte) 255;
                                px[o + 1] = (byte) 255;
                                px[o + 2] = (byte) 255;
                                px[o + 3] = (byte) 255;
                            }
                        }
                    }
                }
            }
        }
        ByteBuffer b = ByteBuffer.allocateDirect(px.length).order(ByteOrder.nativeOrder());
        b.put(px).position(0);
        return new Image(w, h, b);
    }
}
