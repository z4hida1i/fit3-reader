// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.pdf.PdfRenderer;
import android.graphics.pdf.content.PdfPageTextContent;
import android.icu.text.Transliterator;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

/** Turns a shared file or text into pages the size of the band's screen. The phone draws the letters, so any language works. */
final class Pages {
    interface Step { void page(int done, int of) throws IOException; }
    static final int W = 256, H = 402, PAD_X = 13, PAD_TOP = 14, PAD_BOTTOM = 12, FILE_MAX = 60 << 20;
    static final int TEXT = 1, PDF = 2, IMAGE = 3;
    private final Context ctx; private final int textPx; private final boolean exactPdf, cleanScans; private final Step step;
    String note = "";                                     // something the user should know about the result

    Pages(Context ctx, int textPx, boolean exactPdf, boolean cleanScans, Step step) { this.cleanScans = cleanScans; this.ctx = ctx; this.textPx = textPx; this.exactPdf = exactPdf; this.step = step; }

    static String title(String name, String fallback) {
        String t = name; try { t = Transliterator.getInstance("Any-Latin; Latin-ASCII").transliterate(name); } catch (RuntimeException e) { /* keep the name */ }
        return Format.title(t, fallback);
    }
    static String name(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) { if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0); } catch (RuntimeException e) { /* below */ }
        String p = uri.getLastPathSegment(); return p == null ? "file" : p.substring(p.lastIndexOf('/') + 1);
    }

    Format.Packed file(Uri uri) throws IOException {
        ContentResolver cr = ctx.getContentResolver(); String name = name(cr, uri), mime = cr.getType(uri), plain = name.replaceAll("\\.[A-Za-z0-9]{1,5}$", ""); byte[] data;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("The file cannot be opened.");
            ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[65536]; for (int n; (n = in.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > FILE_MAX) throw new IOException("Files over 60 MB are not supported."); } data = o.toByteArray();
        } catch (SecurityException e) { throw new IOException("No permission to open this file. Share it again."); }
        if (data.length == 0) throw new IOException("This file is empty.");
        if (Extract.isPdf(data)) return pdf(uri, data, title(plain, "PDF"));
        if ((mime != null && mime.startsWith("image/")) || name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(png|jpe?g|webp|gif|bmp|heic|heif|avif)$")) return image(data, title(plain, "Picture"));
        return text(Extract.text(name, data), title(plain, "Document"));
    }

    // ---- writing ----
    Format.Packed text(String t, String title) throws IOException {
        t = Extract.tidy(t); if (t.isEmpty()) throw new IOException("There is no text in this file.");
        Format.Packed out = new Format.Packed(title, TEXT, 16); TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG); p.setColor(Color.BLACK); p.setTextSize(textPx);
        Bitmap bm = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); Canvas c = new Canvas(bm); int[] px = new int[W * H]; int room = H - PAD_TOP - PAD_BOTTOM, y = 0, total = t.length(); boolean any = false; c.drawColor(Color.WHITE);
        for (int at = 0; at < total; ) {                  // laid out in parts of whole paragraphs, so a long book does not need one huge layout
            int end = Math.min(total, at + 8000); if (end < total) { int nl = t.lastIndexOf('\n', end); if (nl > at) end = nl + 1; else { int sp = t.lastIndexOf(' ', end); if (sp > at) end = sp + 1; } }
            String part = t.substring(at, end); if (part.endsWith("\n")) part = part.substring(0, part.length() - 1);
            StaticLayout l = StaticLayout.Builder.obtain(part, 0, part.length(), p, W - 2 * PAD_X).setLineSpacing(0, 1.08f).setIncludePad(false).setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build();
            for (int i = 0; i < l.getLineCount(); i++) {
                int top = l.getLineTop(i), h = l.getLineBottom(i) - top; boolean blank = part.substring(l.getLineStart(i), l.getLineEnd(i)).trim().isEmpty();
                if (blank && y == 0) continue;            // no empty lines at the top of a page
                if (y + h > room && y > 0) { page(out, bm, px, c); y = 0; any = false; if (blank) continue; if (out.full()) { note = "Only the first " + out.pages + " pages fit."; return out; } }
                c.save(); c.clipRect(0, PAD_TOP + y, W, PAD_TOP + y + h); c.translate(PAD_X, PAD_TOP + y - top); l.draw(c); c.restore(); y += h; any |= !blank;
            }
            at = end; step.page(at, total);
        }
        if (any) page(out, bm, px, c);
        return out;
    }
    private static void page(Format.Packed out, Bitmap bm, int[] px, Canvas c) { bm.getPixels(px, 0, W, 0, 0, W, H); out.add(Format.inkPage(px, W, H)); c.drawColor(Color.WHITE); }

    // ---- PDF ----
    private Format.Packed pdf(Uri uri, byte[] data, String title) throws IOException {
        java.io.File[] old = ctx.getCacheDir().listFiles((d, f) -> f.startsWith("doc") && f.endsWith(".pdf")); if (old != null) for (java.io.File f : old) f.delete();        // left when the app was closed half-way
        java.io.File tmp = java.io.File.createTempFile("doc", ".pdf", ctx.getCacheDir());          // some apps share streams the renderer cannot seek in
        try {
            java.nio.file.Files.write(tmp.toPath(), data);
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY); PdfRenderer r = new PdfRenderer(fd)) {
                int n = r.getPageCount();
                if (!exactPdf && Build.VERSION.SDK_INT >= 35) {
                    StringBuilder b = new StringBuilder(); int blank = 0;
                    for (int i = 0; i < n; i++) { try (PdfRenderer.Page p = r.openPage(i)) { StringBuilder one = new StringBuilder(); for (PdfPageTextContent t : p.getTextContents()) one.append(t.getText()).append('\n'); if (one.toString().trim().length() < 25) blank++; b.append(Extract.reflow(one.toString())).append("\n\n"); } step.page(i, 2 * n); }
                    if (b.toString().replaceAll("\\s", "").length() >= 25 * n && blank * 2 <= n) {
                        Format.Packed out = text(b.toString(), title); if (blank > 0) note = (note.isEmpty() ? "" : note + " ") + blank + (blank == 1 ? " page" : " pages") + " had little or no text. To see every page as it looks, choose Exact pages and send it again."; return out;
                    }
                    note = blank == n ? "This PDF has no readable text, so its pages were sent as pictures." : "Most pages of this PDF are pictures, so all were sent as pictures.";
                }
                Format.Packed out = new Format.Packed(title, PDF, 2);
                for (int i = 0; i < n && !out.full(); i++) { try (PdfRenderer.Page p = r.openPage(i)) { out.add(pdfPage(p, cleanScans)); } step.page(i + 1, n); }
                if (out.pages < n) note = "Only the first " + out.pages + " pages fit.";
                return out;
            } catch (SecurityException e) { throw new IOException("This PDF has a password. Remove it first."); }
        } finally { tmp.delete(); }
    }
    /** One page without its empty margins, as large as the band can hold; a wide page is turned on its side. */
    private static byte[] pdfPage(PdfRenderer.Page p, boolean clean) throws IOException {
        float small = Math.min(1f, 400f / Math.max(p.getWidth(), p.getHeight())); int sw = Math.max(1, Math.round(p.getWidth() * small)), sh = Math.max(1, Math.round(p.getHeight() * small)); int[] px = render(p, scale(small), sw, sh);
        Scan.Paper paper = clean ? Scan.paper(px, sw, sh) : null; if (paper != null && !Scan.useful(paper)) paper = null; if (paper != null) Scan.clean(px, sw, sh, paper, 0, 0, 1, 1);
        int[] row = new int[sh], col = new int[sw]; for (int y = 0; y < sh; y++) for (int x = 0; x < sw; x++) { int c = px[y * sw + x]; if ((c >> 8 & 255) < 235 || (c >> 16 & 255) < 235 || (c & 255) < 235) { row[y]++; col[x]++; } }
        int few = paper == null ? 1 : 2, x0 = 0, y0 = 0, x1 = sw - 1, y1 = sh - 1; while (x0 < sw && col[x0] < few) x0++; while (x1 >= 0 && col[x1] < few) x1--; while (y0 < sh && row[y0] < few) y0++; while (y1 >= 0 && row[y1] < few) y1--;      // in a scan, one dark dot is dust
        if (x1 < x0 || y1 < y0) { x0 = y0 = 0; x1 = sw - 1; y1 = sh - 1; }
        x0 = Math.max(0, x0 - 4); y0 = Math.max(0, y0 - 4); x1 = Math.min(sw - 1, x1 + 4); y1 = Math.min(sh - 1, y1 + 4);
        float left = x0 / small, top = y0 / small, w = (x1 + 1 - x0) / small, h = (y1 + 1 - y0) / small; boolean turn = paper == null && w > h * 1.15f;
        for (float shrink = 1f; shrink > 0.3f; shrink *= 0.8f) {
            float s = shrink * Math.min(768f / (turn ? h : w), 1086f / (turn ? w : h)); int tw = Math.max(2, (int) ((turn ? h : w) * s)), th = Math.max(2, (int) ((turn ? w : h) * s));
            Matrix m = new Matrix(); m.setTranslate(-left, -top); if (turn) { m.postRotate(90); m.postTranslate(h, 0); } m.postScale(s, s);
            int[] big = render(p, m, tw, th); if (paper != null) Scan.clean(big, tw, th, paper, left / p.getWidth(), top / p.getHeight(), w / p.getWidth(), h / p.getHeight()); byte[] out = Format.inkPage(big, tw, th); if (out != null) return out;
        }
        throw new IOException("A page is too detailed for the band.");
    }
    private static Matrix scale(float s) { Matrix m = new Matrix(); m.setScale(s, s); return m; }
    private static int[] render(PdfRenderer.Page p, Matrix m, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(Color.WHITE); p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); int[] px = new int[w * h]; b.getPixels(px, 0, w, 0, 0, w, h); b.recycle(); return px;
    }

    // ---- pictures ----
    private Format.Packed image(byte[] data, String title) throws IOException {
        Bitmap b;
        try { b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data)), (d, info, src) -> {
            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE); int w = info.getSize().getWidth(), h = info.getSize().getHeight(); double s = Math.min(1, Math.sqrt(9e6 / ((double) w * h))); d.setTargetSize(Math.max(1, (int) (w * s)), Math.max(1, (int) (h * s)));
        }); } catch (IOException | RuntimeException e) { throw new IOException("This picture cannot be opened."); }
        int w = b.getWidth(), h = b.getHeight(); Format.Packed out = new Format.Packed(title, IMAGE, 1);
        if (h > w * 2.6f) {                               // a long screenshot: several pages, each overlapping the last a little
            int part = Math.round(w * 804f / 512f), move = part - part / 16; for (int y = 0; y < h && !out.full(); y += move) { out.add(picture(b, y, Math.min(part, h - y))); step.page(Math.min(h, y + part), h); if (y + part >= h) break; }
        } else { out.add(picture(b, 0, h)); step.page(1, 1); }
        b.recycle(); return out;
    }
    private static byte[] picture(Bitmap src, int y, int h) throws IOException {
        int w = src.getWidth(); boolean turn = w > h * 1.15f; float rw = turn ? h : w, rh = turn ? w : h, s = Math.min(512f / rw, 804f / rh); int tw = Math.max(8, Math.round(rw * s)), th = Math.max(8, Math.round(rh * s));
        Bitmap b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888); b.eraseColor(Color.WHITE); Matrix m = new Matrix(); m.setTranslate(0, -y); if (turn) { m.postRotate(90); m.postTranslate(h, 0); } m.postScale(s, s);
        Bitmap use = src; float fine = s; while (fine < 0.5f) fine *= 2;                                   // halve first: one big step down would drop thin lines
        if (fine != s) { float k = s / fine; use = src; for (float q = 1; q > k * 1.01f; q /= 2) { Bitmap n = Bitmap.createScaledBitmap(use, Math.max(1, use.getWidth() / 2), Math.max(1, use.getHeight() / 2), true); if (use != src) use.recycle(); use = n; } m.preScale((float) w / use.getWidth(), (float) src.getHeight() / use.getHeight()); }
        new Canvas(b).drawBitmap(use, m, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG)); if (use != src) use.recycle();
        int[] px = new int[tw * th]; b.getPixels(px, 0, tw, 0, 0, tw, th);
        byte[] out = Format.colourPage(px, tw, th, q -> { ByteArrayOutputStream o = new ByteArrayOutputStream(); if (!b.compress(Bitmap.CompressFormat.JPEG, q, o)) throw new IOException("This picture cannot be converted."); return o.toByteArray(); });
        b.recycle(); return out;
    }
}
