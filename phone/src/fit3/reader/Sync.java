// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import java.io.IOException;

/** One session with the band: read the library, then send, remove or pin. Plain Java: tested on a PC against a pretend band. */
final class Sync {
    /** The phone's copy of the last index, used only when the band's own copy was damaged by an interrupted transfer. */
    interface Cache { byte[] load(); void save(byte[] index); }
    static int waitMs = 3500;          // the band looks at the index every 3 s: time for it to stop cleaning a slot that is about to be reused
    final BandFiles files; final Cache cache; Format.Library lib; private boolean repair;
    /** How far a transfer got, so that a new connection can go on from there. */
    static final class Resume { int slot = -1, gen, next; long sent; }

    Sync(BandFiles files, Cache cache) throws IOException {
        this.files = files; this.cache = cache;
        byte[] ib = files.read(Format.INDEX, 4096), sb = files.read(Format.STATE, 4096); Format.Index ix = Format.Index.decode(ib);
        for (int i = 0; i < 2 && ix == null && (ib != null || sb != null); i++) { sleep(waitMs / 5); ib = files.read(Format.INDEX, 4096); ix = Format.Index.decode(ib); }
        boolean lost = false; if (ix == null && (ib != null || sb != null)) { repair = true; ix = Format.Index.decode(cache.load()); lost = ix == null; }              // both files missing: a new or reset band
        lib = new Format.Library(ix == null ? new Format.Index() : ix, Format.State.decode(sb)); if (lost) lib.suspectAll();
    }
    private static void sleep(long ms) throws IOException { try { Thread.sleep(ms); } catch (InterruptedException e) { throw new IOException("Stopped."); } }
    private void writeIndex() throws IOException { byte[] b = lib.ix.encode(); files.write(Format.INDEX, b, n -> {}); cache.save(b); repair = false; }

    /** After a broken transfer: hands the half-sent document to the band for cleaning, and replaces a damaged index. True when there was something to do. */
    boolean tidy() throws IOException { boolean any = lib.release(); if (any || repair) writeIndex(); return any; }

    void send(Format.Packed p, long quota, BandFiles.Progress progress) throws IOException { send(p, quota, progress, new Resume()); }
    void send(Format.Packed p, long quota, BandFiles.Progress progress, Resume r) throws IOException {
        if (p.pages == 0) throw new IOException("There is nothing to show in this file.");
        if (p.bytes > quota) throw new IOException("This document needs " + mb(p.bytes) + ". Raise the storage limit, or send fewer pages.");
        Format.Doc d = r.slot < 0 ? null : lib.ix.doc[r.slot];
        if (d != null && d.gen == r.gen && d.pages == p.pages && (d.flags & Format.BUSY) == 0) return;                // only the last answer was lost: it is complete
        if (d == null || d.gen != r.gen || (d.flags & Format.BUSY) == 0) {
            r.next = 0; r.sent = 0; r.slot = -1; int slot = lib.begin(p.bytes, p.chunkCount(), quota);
            if (slot == Format.NO_ROOM) throw new IOException("No room: pinned documents fill the limit. Unpin or remove one.");
            boolean used = slot >= 0 && lib.ix.doc[slot].hw > 0; writeIndex();
            if (slot == Format.CLEAN_FIRST) throw new IOException("The band has to free space first. Open Reader on the band, leave its list open for a minute, then send this again.");
            r.slot = slot; r.gen = lib.ix.doc[slot].gen; if (used) sleep(waitMs);
        }
        for (; r.next < p.chunkCount(); r.next++) { byte[] b = p.chunk(r.next, r.gen); files.write(Format.chunkPath(r.slot, r.next), b, progress); r.sent += b.length; }
        lib.commit(r.slot, p); writeIndex();
    }
    /** The document as the user saw it: the band may have changed since the list was drawn. */
    private int find(int gen) throws IOException { for (int i = 0; i < Format.DOCS; i++) if (lib.ix.doc[i].gen == gen && lib.live(i)) return i; throw new IOException("It is no longer on the band."); }
    void remove(int gen) throws IOException { lib.remove(find(gen)); lib.release(); writeIndex(); }
    void pin(int gen, boolean on) throws IOException { Format.Doc d = lib.ix.doc[find(gen)]; d.flags = on ? d.flags | Format.PINNED : d.flags & ~Format.PINNED; lib.release(); writeIndex(); }
    static String mb(long n) { return n < 100_000 ? Math.max(1, n / 1000) + " KB" : String.format(java.util.Locale.ROOT, "%.1f MB", n / 1e6); }
}
