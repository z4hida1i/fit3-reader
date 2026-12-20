// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import java.io.IOException;

/** One session with the band: read the library, then send, remove or pin. Plain Java: tested on a PC against a pretend band. */
final class Sync {
    /** The phone's copy of the last index, used only when the band's own copy was damaged by an interrupted transfer. */
    interface Cache { byte[] load(); void save(byte[] index); }
    static int waitMs = 3500;          // the band looks at the index every 3 s: time for it to stop cleaning a slot that is about to be reused
    final BandFiles files; final Cache cache; Format.Library lib;

    Sync(BandFiles files, Cache cache) throws IOException {
        this.files = files; this.cache = cache;
        byte[] ib = files.read(Format.INDEX, 4096); if (ib == null) { sleep(500); ib = files.read(Format.INDEX, 4096); }
        byte[] sb = files.read(Format.STATE, 4096);
        Format.Index ix = Format.Index.decode(ib); if (ix == null && (ib != null || sb != null)) ix = Format.Index.decode(cache.load());     // both files missing: a new or reset band
        lib = new Format.Library(ix == null ? new Format.Index() : ix, Format.State.decode(sb));
    }
    private static void sleep(long ms) throws IOException { try { Thread.sleep(ms); } catch (InterruptedException e) { throw new IOException("Stopped."); } }
    private void writeIndex() throws IOException { byte[] b = lib.ix.encode(); files.write(Format.INDEX, b, n -> {}); cache.save(b); }

    void send(Format.Packed p, long quota, BandFiles.Progress progress) throws IOException {
        if (p.pages == 0) throw new IOException("There is nothing to show in this file.");
        if (p.bytes > quota) throw new IOException("This document needs " + mb(p.bytes) + ". Raise the storage limit, or send fewer pages.");
        int slot = lib.begin(p.bytes, quota); if (slot < 0) throw new IOException("No room: pinned documents fill the limit. Unpin or remove one.");
        writeIndex(); if (lib.ix.doc[slot].hw > 0) sleep(waitMs);
        for (int c = 0; c < p.chunkCount(); c++) files.write(Format.chunkPath(slot, c), p.chunk(c, lib.ix.doc[slot].gen), progress);
        lib.commit(slot, p); writeIndex();
    }
    /** The document as the user saw it: the band may have changed since the list was drawn. */
    private int find(int gen) throws IOException { for (int i = 0; i < Format.DOCS; i++) if (lib.ix.doc[i].gen == gen && lib.live(i)) return i; throw new IOException("It is no longer on the band."); }
    void remove(int gen) throws IOException { lib.remove(find(gen)); writeIndex(); }
    void pin(int gen, boolean on) throws IOException { Format.Doc d = lib.ix.doc[find(gen)]; d.flags = on ? d.flags | Format.PINNED : d.flags & ~Format.PINNED; writeIndex(); }
    static String mb(long n) { return n < 100_000 ? Math.max(1, n / 1000) + " KB" : String.format(java.util.Locale.ROOT, "%.1f MB", n / 1e6); }
}
