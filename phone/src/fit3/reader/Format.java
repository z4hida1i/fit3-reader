// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/** The files band/reader.c reads (see the comment at its top), and which documents stay on the band. Plain Java: tested on a PC. */
final class Format {
    static final int DOCS = 20, TITLE = 44, PACK_MAX = 220000, PIX_MAX = 417024, MAX_CHUNKS = 250;
    static final int PINNED = 1, BUSY = 2, DELETED = 1, CLEANED = 2;
    static final int NO_ROOM = -1, CLEAN_FIRST = -2; static final long DISK_MAX = 95_000_000;      // of the about 110 MB a band has free
    static final String DIR = "/user/rd", INDEX = DIR + "/index.bin", STATE = DIR + "/state.bin";
    static final int INDEX_SIZE = 1296, STATE_SIZE = 256;

    private Format() {}

    static String chunkPath(int slot, int chunk) { return String.format(java.util.Locale.ROOT, "%s/s%02d%03d.bin", DIR, slot, chunk); }
    static int crc(byte[] b, int from, int to) { CRC32 c = new CRC32(); c.update(b, from, to - from); return (int) c.getValue(); }
    private static ByteBuffer le(int n) { return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN); }

    // ---- index and state ----
    static final class Doc {
        int gen, bytes, added, pages, ppc, hw, chunks, kind, flags; String title = "";
        boolean pinned() { return (flags & PINNED) != 0; }
    }

    static final class Index {
        int clock; final Doc[] doc = new Doc[DOCS];
        Index() { for (int i = 0; i < DOCS; i++) doc[i] = new Doc(); }

        byte[] encode() {
            ByteBuffer b = le(INDEX_SIZE); b.putInt(0x31584452).putInt(0).putInt(clock).putInt(DOCS);
            for (Doc d : doc) {
                b.putInt(d.gen).putInt(d.bytes).putInt(d.added).putShort((short) d.pages).put((byte) d.ppc).put((byte) d.hw).put((byte) d.chunks).put((byte) d.kind).put((byte) d.flags).put((byte) 0);
                byte[] t = d.title.getBytes(StandardCharsets.US_ASCII); b.put(Arrays.copyOf(Arrays.copyOf(t, Math.min(t.length, TITLE - 1)), TITLE));
            }
            b.putInt(4, crc(b.array(), 8, INDEX_SIZE)); return b.array();
        }

        /** null when the bytes are not a whole, intact index */
        static Index decode(byte[] a) {
            if (a == null || a.length != INDEX_SIZE) return null;
            ByteBuffer b = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt() != 0x31584452 || b.getInt() != crc(a, 8, INDEX_SIZE)) return null;
            Index x = new Index(); x.clock = b.getInt(); if (b.getInt() != DOCS) return null;
            for (Doc d : x.doc) {
                d.gen = b.getInt(); d.bytes = b.getInt(); d.added = b.getInt(); d.pages = b.getShort() & 0xffff; d.ppc = b.get() & 255; d.hw = b.get() & 255; d.chunks = b.get() & 255; d.kind = b.get() & 255; d.flags = b.get() & 255; b.get();
                byte[] t = new byte[TITLE]; b.get(t); int n = 0; while (n < TITLE && t[n] != 0) n++; d.title = new String(t, 0, n, StandardCharsets.US_ASCII);
            }
            return x;
        }
    }

    static final class State {
        int clock; final int[] gen = new int[DOCS], opened = new int[DOCS], page = new int[DOCS], flags = new int[DOCS];

        static State decode(byte[] a) {
            if (a == null || a.length != STATE_SIZE) return null;
            ByteBuffer b = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt() != 0x31534452 || b.getInt() != crc(a, 8, STATE_SIZE)) return null;
            State s = new State(); s.clock = b.getInt(); b.getInt();
            for (int i = 0; i < DOCS; i++) { s.gen[i] = b.getInt(); s.opened[i] = b.getInt(); s.page[i] = b.getShort() & 0xffff; s.flags[i] = b.get() & 255; b.get(); }
            return s;
        }
    }

    /** What is on the band: the phone's index seen through the band's own state. */
    static final class Library {
        final Index ix; final State st;
        Library(Index ix, State st) { this.ix = ix; this.st = st == null ? new State() : st; }

        boolean live(int i) { return ix.doc[i].pages > 0 && !(st.gen[i] == ix.doc[i].gen && (st.flags[i] & DELETED) != 0); }
        int rank(int i) { return Math.max(ix.doc[i].added, st.gen[i] == ix.doc[i].gen ? st.opened[i] : 0); }
        int page(int i) { return st.gen[i] == ix.doc[i].gen ? st.page[i] : 0; }
        long used() { long n = 0; for (int i = 0; i < DOCS; i++) if (live(i)) n += ix.doc[i].bytes; return n; }
        private int newGen() { int g = (int) (System.currentTimeMillis() / 1000); for (Doc d : ix.doc) if (d.gen >= g) g = d.gen + 1; return g; }

        /** The band has emptied every file of this slot and says so. */
        private boolean cleaned(int i) { return !live(i) && st.gen[i] == ix.doc[i].gen && (st.flags[i] & CLEANED) != 0; }
        /** Bytes a slot without a document may still take on the band. A removed or half-sent document keeps its size in the index until the band has cleaned it. */
        long leftover(int i) { return live(i) || cleaned(i) ? 0 : ix.doc[i].bytes & 0xffffffffL; }

        void remove(int i) { Doc d = ix.doc[i], n = new Doc(); boolean c = cleaned(i); n.gen = newGen(); n.hw = c ? 0 : Math.max(d.hw, d.chunks); n.bytes = c ? 0 : d.bytes; ix.doc[i] = n; }

        /** Gives up documents whose transfer never finished, so the band cleans them. True when there were any. */
        boolean release() {
            boolean any = false;
            for (int i = 0; i < DOCS; i++) if ((ix.doc[i].flags & BUSY) != 0) { any = true; Doc d = ix.doc[i]; if (d.bytes == 0) { d.hw = MAX_CHUNKS; d.bytes = 20_000_000; } remove(i); }      // version 1.1 did not note how much it was sending: look everywhere
            return any;
        }
        /** Nothing is known about what the band holds: have it look through every slot. */
        void suspectAll() { for (int i = 0; i < DOCS; i++) { remove(i); ix.doc[i].hw = MAX_CHUNKS; } }

        /** Slots to free, oldest first, so a document of `need` bytes fits under `quota`; null when pinned documents leave no room. */
        List<Integer> evict(long need, long quota) {
            List<Integer> out = new ArrayList<>(), live = new ArrayList<>(); long used = used();
            for (int i = 0; i < DOCS; i++) if (live(i)) live.add(i);
            int count = live.size(); live.sort((a, b) -> Integer.compareUnsigned(rank(a), rank(b)));
            for (int i : live) {
                if (used + need <= quota && count < DOCS) break;
                if (ix.doc[i].pinned()) continue;
                out.add(i); used -= ix.doc[i].bytes; count--;
            }
            return used + need <= quota && count < DOCS ? out : null;
        }

        /** Makes room and reserves a slot: the index to write before the chunks. Returns the slot, NO_ROOM, or CLEAN_FIRST when the band has to empty removed documents before this one fits. */
        int begin(long need, int chunks, long quota) {
            release(); List<Integer> out = evict(need, quota); if (out == null) return NO_ROOM;
            for (int i : out) remove(i);
            int slot = -1;
            for (int i = 0; i < DOCS; i++) if (!live(i) && (slot < 0 || leftover(i) > leftover(slot) || (leftover(i) == leftover(slot) && ix.doc[i].hw < ix.doc[slot].hw))) slot = i;     // writing over the largest leftover needs the least new space
            long disk = used() + Math.max(need, leftover(slot)); for (int i = 0; i < DOCS; i++) if (i != slot) disk += leftover(i);
            tick(); if (disk > DISK_MAX) return CLEAN_FIRST;
            remove(slot); Doc d = ix.doc[slot]; d.flags = BUSY; d.hw = Math.max(d.hw, chunks); d.bytes = (int) Math.max(d.bytes, need); return slot;
        }
        private void tick() { ix.clock = Math.max(ix.clock, st.clock) + 1; }

        /** The document is complete on the band: the index to write last. */
        void commit(int slot, Packed p) {
            Doc d = ix.doc[slot]; d.flags = 0; d.title = p.title; d.pages = p.pages; d.ppc = p.ppc; d.chunks = p.chunkCount(); d.hw = Math.max(d.hw, d.chunks); d.kind = p.kind; d.bytes = (int) p.bytes; d.added = ix.clock;
        }
    }

    // ---- a document: pages packed into chunks ----
    static final class Packed {
        final String title; final int kind, ppc; int pages; long bytes; private final List<byte[]> page = new ArrayList<>();
        Packed(String title, int kind, int ppc) { this.title = title; this.kind = kind; this.ppc = ppc; }
        void add(byte[] record) { page.add(record); pages++; bytes += record.length + 8; }
        boolean full() { return pages >= ppc * MAX_CHUNKS; }
        int chunkCount() { return (pages + ppc - 1) / ppc; }
        byte[] chunk(int c, int gen) {
            int first = c * ppc, n = Math.min(ppc, pages - first), at = 12 + 4 * (n + 1), size = at;
            for (int i = 0; i < n; i++) size += page.get(first + i).length;
            ByteBuffer b = le(size); b.putInt(0x31434452).putInt(gen).putShort((short) first).putShort((short) n).putInt(at);
            for (int i = 0; i < n; i++) b.putInt(at += page.get(first + i).length);
            for (int i = 0; i < n; i++) b.put(page.get(first + i));
            return b.array();
        }
    }

    private static byte[] record(int type, int w, int h, byte[] payload) {
        ByteBuffer b = le(16 + payload.length); b.putShort((short) type).putShort((short) w).putShort((short) h).putShort((short) 0).putInt(payload.length).putInt(crc(payload, 0, payload.length)).put(payload); return b.array();
    }

    /** A page of writing from ARGB pixels: 16 levels of ink. null when it packs too large for the band (use a smaller picture). */
    static byte[] inkPage(int[] argb, int w, int h) {
        int stride = (w + 1) / 2; byte[] px = new byte[stride * h]; if (px.length > PIX_MAX) return null;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = argb[y * w + x], lum = (77 * (p >> 16 & 255) + 150 * (p >> 8 & 255) + 29 * (p & 255)) >> 8, v = (255 - lum) * 15 + 127; v /= 255;
            px[y * stride + x / 2] |= (byte) ((x & 1) == 0 ? v << 4 : v);
        }
        byte[] z = lz4(px); return z.length > PACK_MAX ? null : record(1, w, h, z);
    }

    interface Jpeg { byte[] at(int quality) throws IOException; }

    /** A colour picture: the band shows it in 256 chosen colours. The JPEG must be w x h, baseline. */
    static byte[] colourPage(int[] argb, int w, int h, Jpeg jpeg) throws IOException {
        if (512 + w * h > PIX_MAX) throw new IOException("picture too large");
        byte[] j = null; for (int q = 88; q >= 20; q -= 10) { j = jpeg.at(q); if (j.length + 4608 <= PACK_MAX) break; }
        if (j == null || j.length + 4608 > PACK_MAX) throw new IOException("picture too large");
        int[] pal = palette(argb); ByteBuffer b = le(4608 + j.length);
        for (int i = 0; i < 256; i++) { int c = i < pal.length ? pal[i] : 0; b.putShort((short) ((c >> 19 & 31) << 11 | (c >> 10 & 63) << 5 | (c >> 3 & 31))); }
        for (int k = 0; k < 4096; k++) {
            int r = (k >> 8) * 17, g = (k >> 4 & 15) * 17, bl = (k & 15) * 17, best = 0, bd = Integer.MAX_VALUE;
            for (int i = 0; i < pal.length; i++) { int dr = (pal[i] >> 16 & 255) - r, dg = (pal[i] >> 8 & 255) - g, db = (pal[i] & 255) - bl, d = 3 * dr * dr + 4 * dg * dg + 2 * db * db; if (d < bd) { bd = d; best = i; } }
            b.put((byte) best);
        }
        return record(2, w, h, b.put(j).array());
    }

    /** Median cut over the RGB444 cells the band's lookup can tell apart. */
    static int[] palette(int[] argb) {
        long[][] cell = new long[4096][];
        for (int p : argb) { int k = (p >> 12 & 0xf00) | (p >> 8 & 0xf0) | (p >> 4 & 15); long[] c = cell[k]; if (c == null) c = cell[k] = new long[4]; c[0]++; c[1] += p >> 16 & 255; c[2] += p >> 8 & 255; c[3] += p & 255; }
        List<long[]> all = new ArrayList<>(); for (long[] c : cell) if (c != null) all.add(c);
        List<List<long[]>> box = new ArrayList<>(); box.add(all);
        while (box.size() < 256) {
            int pick = -1, ch = 1; double top = 0;
            for (int i = 0; i < box.size(); i++) {
                List<long[]> b = box.get(i); if (b.size() < 2) continue;
                long n = 0; for (long[] c : b) n += c[0];
                for (int k = 1; k <= 3; k++) { double lo = 256, hi = -1; for (long[] c : b) { double v = (double) c[k] / c[0]; lo = Math.min(lo, v); hi = Math.max(hi, v); } double s = (hi - lo) * Math.pow(n, 0.35); if (s > top) { top = s; pick = i; ch = k; } }
            }
            if (pick < 0) break;
            final int k = ch; List<long[]> b = new ArrayList<>(box.get(pick)); b.sort((x, y) -> Double.compare((double) x[k] / x[0], (double) y[k] / y[0]));
            long n = 0, acc = 0; for (long[] c : b) n += c[0];
            int cut = 0; while (cut < b.size() - 1 && (cut == 0 || acc + b.get(cut)[0] <= n / 2)) acc += b.get(cut++)[0];
            box.set(pick, new ArrayList<>(b.subList(0, cut))); box.add(new ArrayList<>(b.subList(cut, b.size())));
        }
        int[] out = new int[box.size()];
        for (int i = 0; i < out.length; i++) { long n = 0, r = 0, g = 0, bl = 0; for (long[] c : box.get(i)) { n += c[0]; r += c[1]; g += c[2]; bl += c[3]; } if (n > 0) out[i] = (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (bl / n); }
        return out;
    }

    // ---- LZ4 block ----
    /** Looks through earlier places with the same 4 bytes for the longest match: slower for the phone, smaller to send, nothing changes for the band. */
    static byte[] lz4(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length / 4 + 64); int[] head = new int[65536], prev = new int[in.length]; Arrays.fill(head, -1); int n = in.length, end = n - 12, anchor = 0, i = 0, seen = 0; int[] a = new int[2], b = new int[2];
        while (i < end) {
            for (; seen <= i; seen++) { int h = hash(in, seen); prev[seen] = head[h]; head[h] = seen; }
            longest(in, prev, i, a); if (a[0] < 4) { i++; continue; }
            while (i + 1 < end) {                          // a longer match one byte later is worth one more literal
                for (; seen <= i + 1; seen++) { int h = hash(in, seen); prev[seen] = head[h]; head[h] = seen; }
                longest(in, prev, i + 1, b); if (b[0] <= a[0] + 1) break; i++; a[0] = b[0]; a[1] = b[1];
            }
            sequence(out, in, anchor, i - anchor, i - a[1], a[0]); i += a[0]; anchor = i;
            for (; seen < Math.min(i, end); seen++) { int h = hash(in, seen); prev[seen] = head[h]; head[h] = seen; }
        }
        sequence(out, in, anchor, n - anchor, 0, 0); return out.toByteArray();
    }
    private static int hash(byte[] in, int i) { return ((in[i] & 255) | (in[i + 1] & 255) << 8 | (in[i + 2] & 255) << 16 | (in[i + 3] & 255) << 24) * -1640531535 >>> 16; }
    private static void longest(byte[] in, int[] prev, int i, int[] best) {
        best[0] = 0; int max = in.length - 5 - i;
        for (int m = prev[i], tries = 96; m >= 0 && i - m <= 65535 && tries > 0; m = prev[m], tries--) {
            if (best[0] > 0 && (best[0] >= max || in[m + best[0]] != in[i + best[0]])) continue;
            int len = 0; while (len < max && in[m + len] == in[i + len]) len++;
            if (len > best[0]) { best[0] = len; best[1] = m; if (len >= max || len > 2000) return; }
        }
    }
    private static void sequence(ByteArrayOutputStream out, byte[] in, int from, int lit, int off, int len) {
        int m = off == 0 ? 0 : len - 4; out.write(Math.min(lit, 15) << 4 | Math.min(m, 15)); if (lit >= 15) more(out, lit - 15);
        out.write(in, from, lit); if (off == 0) return;
        out.write(off); out.write(off >> 8); if (m >= 15) more(out, m - 15);
    }
    private static void more(ByteArrayOutputStream out, int v) { while (v >= 255) { out.write(255); v -= 255; } out.write(v); }

    /** The band's font has Latin letters only: what to show there for any title. `latin` is the title already transliterated. */
    static String title(String latin, String fallback) {
        StringBuilder b = new StringBuilder(); for (char c : latin.replace('_', ' ').toCharArray()) if (c >= 32 && c < 127) b.append(c); else if (Character.isWhitespace(c)) b.append(' ');
        String t = b.toString().trim().replaceAll(" +", " "); boolean word = false; for (char c : t.toCharArray()) word |= Character.isLetterOrDigit(c);
        if (!word) t = fallback;
        return t.length() > 32 ? t.substring(0, 30).trim() + ".." : t;
    }
}
