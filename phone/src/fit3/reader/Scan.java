// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import java.util.Arrays;

/** Makes a scanned page look like print: grey or yellow paper, shadows and speckles become white, writing becomes darker. Plain Java, tested on a PC. */
final class Scan {
    private static final int CELL = 16;                    // the page is measured in about CELL x CELL parts
    /** The brightness of the paper in each part of a page, from any rendering of that page. */
    static final class Paper { final int[] level = new int[CELL * CELL]; int whole; }

    private static int lum(int p) { return (77 * (p >> 16 & 255) + 150 * (p >> 8 & 255) + 29 * (p & 255)) >> 8; }
    private static int high(int[] hist, int n) { int left = n / 5; for (int v = 255; v > 0; v--) if ((left -= hist[v]) < 0) return v; return 0; }       // brighter than 4 of 5 pixels

    static Paper paper(int[] argb, int w, int h) {
        Paper p = new Paper(); int[] all = new int[256], hist = new int[256];
        for (int c : argb) all[lum(c)]++;
        p.whole = high(all, w * h);
        for (int cy = 0; cy < CELL; cy++) for (int cx = 0; cx < CELL; cx++) {
            int x0 = w * cx / CELL, x1 = w * (cx + 1) / CELL, y0 = h * cy / CELL, y1 = h * (cy + 1) / CELL; Arrays.fill(hist, 0);
            for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) hist[lum(argb[y * w + x])]++;
            int v = (x1 - x0) * (y1 - y0) == 0 ? p.whole : high(hist, (x1 - x0) * (y1 - y0)); p.level[cy * CELL + cx] = v < p.whole * 3 / 4 ? p.whole : v;      // a photo or a dark box is not paper in shadow
        }
        return p;
    }
    /** False for pages that should stay as they are: dark ones, and clean white ones. */
    static boolean useful(Paper p) { if (p.whole < 130) return false; if (p.whole < 250) return true; for (int v : p.level) if (v < 246) return true; return false; }

    /** Rewrites the pixels as grey. left, top, pw, ph: the part of the measured page these pixels show, as fractions of it. */
    static void clean(int[] argb, int w, int h, Paper p, float left, float top, float pw, float ph) {
        for (int y = 0; y < h; y++) {
            float gy = Math.max(0, Math.min(CELL - 1.001f, (top + ph * (y + .5f) / h) * CELL - .5f)); int iy = (int) gy; float fy = gy - iy;
            for (int x = 0; x < w; x++) {
                float gx = Math.max(0, Math.min(CELL - 1.001f, (left + pw * (x + .5f) / w) * CELL - .5f)); int ix = (int) gx; float fx = gx - ix; int k = iy * CELL + ix;
                float paper = (p.level[k] * (1 - fx) + p.level[k + 1] * fx) * (1 - fy) + (p.level[k + CELL] * (1 - fx) + p.level[k + CELL + 1] * fx) * fy;
                float v = (lum(argb[y * w + x]) / paper - .18f) / (.86f - .18f); int g = v <= 0 ? 0 : v >= 1 ? 255 : (int) (v * 255); argb[y * w + x] = 0xff000000 | g * 0x010101;
            }
        }
    }
}
