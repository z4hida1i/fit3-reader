// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.zip.*;
import javax.imageio.*;

/** The phone app's own classes against a pretend band; leaves the pretend band's files in args[0] for sim.mjs. */
public class PhoneTest {
    static int done;
    static void ok(boolean c, String what) { if (!c) throw new AssertionError(what); done++; }
    interface Run { void run() throws Exception; }
    static String fails(Run r) throws Exception { try { r.run(); } catch (IOException e) { return e.getMessage(); } throw new AssertionError("should have failed"); }

    /** The band's side of docs/protocol.md: files in a directory. */
    static class Band extends Thread {
        final Path dir; final InputStream in; final OutputStream out; final PipedInputStream phoneIn = new PipedInputStream(1 << 20); final PipedOutputStream phoneOut = new PipedOutputStream(); int cutAfter = -1; final List<String> log = new ArrayList<>();
        Band(Path dir) throws IOException { this.dir = dir; in = new PipedInputStream(phoneOut, 1 << 20); out = new PipedOutputStream(phoneIn); setDaemon(true); start(); }
        Path at(String p) { return dir.resolve(p.substring("/user/rd/".length())); }
        String word(int n) throws IOException { byte[] b = new byte[n]; for (int i = 0; i < n; i++) { int c = in.read(); if (c < 0) throw new EOFException(); b[i] = (byte) c; } return new String(b, StandardCharsets.ISO_8859_1); }
        String rest() throws IOException { try { Thread.sleep(2); } catch (InterruptedException e) { } return word(in.available()); }
        void say(String s) throws IOException { out.write(s.getBytes(StandardCharsets.ISO_8859_1)); out.flush(); }
        static byte[] be(int v) { return new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v}; }
        @Override public void run() {
            byte[] exp = null; int ep = 0; String path = null; int left = 0; ByteArrayOutputStream f = null;
            try { while (true) {
                if (left > 0) {
                    int n = Math.min(39600, left); byte[] b = in.readNBytes(n), c = in.readNBytes(4); if (cutAfter >= 0 && cutAfter-- == 0) { Files.write(at(path), f.toByteArray()); phoneIn.close(); out.close(); return; }
                    int crc = Format.crc(b, 0, n); for (int i = 0; i < 4; i++) ok(c[i] == (byte) (crc >> 8 * i), "block checksum"); f.write(b); left -= n; say("310"); continue;
                }
                String w = word(2);
                if (w.equals("30")) { ok(word(1).equals("0"), "300"); say("300"); }
                else if (w.equals("33")) { String[] a = rest().split(","); path = a[1]; left = Integer.parseInt(a[2]); log.add("write " + path); if (!Files.isDirectory(dir)) { left = 0; say("open error:-2, 331"); } else { f = new ByteArrayOutputStream(); say("330"); } }
                else if (w.equals("32")) say("320");
                else if (w.equals("34")) { Files.write(at(path), f.toByteArray()); say("340"); }
                else if (w.equals("06")) { String k = word(1); if (k.equals("1")) { String p = rest(); p = p.substring(0, p.length() - 1); log.add("read " + p); if (!Files.exists(at(p))) say("AT^FI error"); else { exp = Files.readAllBytes(at(p)); ep = 0; out.write(0x40); out.write(be(exp.length)); out.flush(); } }
                    else if (exp != null && ep < exp.length) { int n = Math.min(1000, exp.length - ep), s = 0; for (int i = 0; i < n; i++) s += exp[ep + i] & 255; out.write(0x40); out.write(be(n)); out.write(exp, ep, n); out.write(be(s)); out.flush(); ep += n; } }
                else throw new IOException("unknown command " + w);
            } } catch (IOException e) { /* the phone hung up */ }
        }
    }
    static byte[] cache;
    static Sync open(Band b) throws IOException { return new Sync(new BandFiles(b.phoneIn, b.phoneOut), new Sync.Cache() { public byte[] load() { return cache; } public void save(byte[] x) { cache = x; } }); }

    static int[] px(BufferedImage i) { return i.getRGB(0, 0, i.getWidth(), i.getHeight(), null, 0, i.getWidth()); }
    static Graphics2D g(BufferedImage i) { Graphics2D g = i.createGraphics(); g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(Color.WHITE); g.fillRect(0, 0, i.getWidth(), i.getHeight()); g.setColor(Color.BLACK); return g; }
    static byte[] textPage(int n, int w, int h, int size) {
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); Graphics2D g = g(i); g.setFont(new Font("SansSerif", Font.PLAIN, size)); int y = size + 12; g.drawString("Page " + n, 13, y);
        String words = "The quick brown fox jumps over the lazy dog while the band shows a page of plain reading text in a size that suits the wrist"; String line = ""; for (String s : String.join(" ", Collections.nCopies(30, words)).split(" ")) { if (g.getFontMetrics().stringWidth(line + " " + s) > w - 26) { y += size * 5 / 4; if (y > h - 12) break; g.drawString(line, 13, y); line = s; } else line = line.isEmpty() ? s : line + " " + s; }
        return Format.inkPage(px(i), w, h);
    }
    static byte[] photo(int w, int h) throws IOException {
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); Graphics2D g = g(i); g.setPaint(new GradientPaint(0, 0, new Color(250, 160, 60), 0, h, new Color(40, 70, 160))); g.fillRect(0, 0, w, h); g.setColor(new Color(255, 240, 200)); g.fillOval(w / 2 - 60, h / 4, 120, 120); g.setColor(new Color(20, 60, 40)); g.fillPolygon(new int[]{0, w / 3, w / 2, w, w, 0}, new int[]{h * 3 / 4, h / 2, h * 2 / 3, h / 2 + 30, h, h}, 6); g.setColor(Color.WHITE); g.setFont(new Font("SansSerif", Font.BOLD, 40)); g.drawString("Colour test", 40, h - 60);
        return Format.colourPage(px(i), w, h, q -> { ByteArrayOutputStream o = new ByteArrayOutputStream(); ImageWriter wr = ImageIO.getImageWritersByFormatName("jpeg").next(); ImageWriteParam p = wr.getDefaultWriteParam(); p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); p.setCompressionQuality(q / 100f); wr.setOutput(ImageIO.createImageOutputStream(o)); wr.write(null, new IIOImage(i, null, null), p); ((javax.imageio.stream.ImageOutputStream) wr.getOutput()).close(); return o.toByteArray(); });
    }
    static Format.Packed doc(String t, int kind, int ppc, int pages) { Format.Packed p = new Format.Packed(t, kind, ppc); for (int i = 1; i <= pages; i++) p.add(textPage(i, 256, 402, 24)); return p; }
    static byte[] zip(String... f) throws IOException { ByteArrayOutputStream o = new ByteArrayOutputStream(); try (ZipOutputStream z = new ZipOutputStream(o)) { for (int i = 0; i < f.length; i += 2) { z.putNextEntry(new ZipEntry(f[i])); z.write(f[i + 1].getBytes(StandardCharsets.UTF_8)); } } return o.toByteArray(); }

    static void extract() throws Exception {
        ok(Extract.text("a.txt", "\u00ef\u00bb\u00bfHi\r\nthere".getBytes(StandardCharsets.ISO_8859_1)).equals("Hi\nthere"), "bom");
        ok(Extract.text("a.txt", "caf\u00e9".getBytes("windows-1252")).equals("caf\u00e9"), "cp1252"); ok(Extract.text("a.txt", "\u0627\u0631\u062f\u0648".getBytes(StandardCharsets.UTF_8)).equals("\u0627\u0631\u062f\u0648"), "urdu");
        ok(Extract.text("a.docx", zip("word/document.xml", "<w:document><w:p><w:r><w:t>One &amp; two</w:t><w:tab/><w:t>x</w:t></w:r></w:p><w:p><w:t>Three</w:t></w:p></w:document>")).equals("One & two  x\nThree"), "docx");
        ok(Extract.text("a.pptx", zip("ppt/slides/slide1.xml", "<a:p><a:t>Title</a:t></a:p>", "ppt/slides/slide2.xml", "<a:p><a:t>End</a:t></a:p>")).equals("Slide 1\nTitle\n\nSlide 2\nEnd"), "pptx");
        ok(Extract.text("a.xlsx", zip("xl/workbook.xml", "", "xl/sharedStrings.xml", "<si><t>Name</t></si><si><t>Ali</t></si>", "xl/worksheets/sheet1.xml", "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\"><v>5</v></c><c r=\"C1\"/></row><row r=\"2\"><c r=\"A2\" t=\"s\"><v>1</v></c></row>")).equals("Name | 5\nAli"), "xlsx");
        ok(Extract.text("a.epub", zip("META-INF/container.xml", "<rootfile full-path=\"O/b.opf\"/>", "O/b.opf", "<item id=\"b\" href=\"b.xhtml\"/><item href=\"a%20c.xhtml\" id=\"a\"/><spine><itemref idref=\"a\"/><itemref idref=\"b\"/></spine>", "O/a c.xhtml", "<html><head><title>no</title></head><body><h1>Ch 1</h1><p>First</p></body></html>", "O/b.xhtml", "<p>Second</p>")).equals("Ch 1\n\nFirst\n\nSecond"), "epub: " + "order");
        ok(Extract.text("a.odt", zip("content.xml", "<office:styles>no</office:styles><office:body><text:h>Head</text:h><text:p>Body</text:p></office:body>")).equals("Head\nBody"), "odt");
        ok(fails(() -> Extract.text("a.bin", new byte[]{1, 0, 0, 2})).contains("not supported"), "binary"); ok(fails(() -> Extract.text("a.doc", new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0})).contains("Old Office"), "doc");
        ok(Extract.reflow("This is a long first line of a paragraph\nthat goes on to the next line of exam-\nple text here.\n\n1. First item is on its own line here\n2. Second").equals("This is a long first line of a paragraph that goes on to the next line of example text here.\n\n1. First item is on its own line here\n2. Second"), "reflow");
        ok(Format.title("My_file  name", "x").equals("My file name") && Format.title("\u0627\u0631", "Document").equals("Document") && Format.title("a".repeat(60), "x").length() == 32, "titles");
    }

    static void scan() {
        int w = 400, h = 560; int[] p = new int[w * h], q; Random r = new Random(5);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { int paper = 225 - x / 8 + r.nextInt(13) - 6, v = y % 20 < 3 && x > 40 && x < 360 && x % 7 < 4 ? 50 : paper; p[y * w + x] = v << 16 | v << 8 | v * 9 / 10; }
        q = p.clone(); Scan.Paper s = Scan.paper(q, w, h); ok(Scan.useful(s), "a grey scan needs cleaning"); Scan.clean(q, w, h, s, 0, 0, 1, 1); int wrong = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { int v = q[y * w + x] & 255; boolean ink = y % 20 < 3 && x > 40 && x < 360 && x % 7 < 4; if (ink ? v > 60 : v < 250) wrong++; } ok(wrong < w * h / 500, "paper white, ink dark: " + wrong);
        ok(Format.inkPage(q, w, h).length * 3 < Format.inkPage(p, w, h).length, "much smaller");
        int[] part = new int[200 * 280]; for (int y = 0; y < 280; y++) System.arraycopy(p, (y + 140) * w + 100, part, y * 200, 200); Scan.clean(part, 200, 280, s, .25f, .25f, .5f, .5f); wrong = 0; for (int y = 0; y < 280; y++) for (int x = 0; x < 200; x++) if (Math.abs((part[y * 200 + x] & 255) - (q[(y + 140) * w + x + 100] & 255)) > 3) wrong++; ok(wrong == 0, "a cut-out is cleaned as the whole page is");
        Arrays.fill(p, 0xffffff); ok(!Scan.useful(Scan.paper(p, w, h)), "white stays"); Arrays.fill(p, 0x202020); ok(!Scan.useful(Scan.paper(p, w, h)), "a dark page stays"); Scan.paper(new int[]{0}, 1, 1);
    }

    static long disk(Path d, int slot) throws IOException { long n = 0; File[] f = d.toFile().listFiles(); for (File x : f) if (x.getName().startsWith(String.format("s%02d", slot))) n += x.length(); return n; }
    static int named(Sync s, String t) { for (int i = 0; i < 20; i++) if (s.lib.live(i) && s.lib.ix.doc[i].title.equals(t)) return i; return -1; }

    /** Everything that can go wrong half-way. The folder "broken" is then cleaned by the band's code in sim.mjs. */
    static void broken(Path root) throws Exception {
        Path d = root.resolve("broken"); Files.createDirectories(d); cache = null; Format.Packed book = doc("Book", 1, 16, 200); open(new Band(d)).send(doc("Keep", 1, 16, 5), 80_000_000, n -> {});
        // goes on where it stopped, at every possible point, the index writes included
        for (int at = 0; at < 60; at++) {
            Path e = root.resolve("resume" + at); Files.createDirectories(e); cache = null; open(new Band(e)).send(doc("Keep", 1, 16, 5), 80_000_000, n -> {}); Sync.Resume r = new Sync.Resume(); Band c = new Band(e); c.cutAfter = at; Sync x = open(c); boolean cut = false; long[] sent = {0};
            try { x.send(book, 80_000_000, n -> sent[0] += n, r); } catch (IOException z) { cut = true; }
            if (cut) { int from = r.next; Band again = new Band(e); open(again).send(book, 80_000_000, n -> {}, r); if (from > 0) ok(!again.log.contains("write /user/rd/s01000.bin"), "does not start over"); }
            x = open(new Band(e)); int i = named(x, "Book"); ok(i >= 0 && named(x, "Keep") >= 0 && x.lib.ix.doc[i].pages == 200, "complete after a break at " + at);
            for (int k = 0; k < book.chunkCount(); k++) ok(Arrays.equals(Files.readAllBytes(e.resolve(String.format("s%02d%03d.bin", i, k))), book.chunk(k, x.lib.ix.doc[i].gen)), "chunk " + k); ok(x.lib.ix.doc[i].hw >= book.chunkCount(), "knows its size");
            for (File f : e.toFile().listFiles()) f.delete(); Files.delete(e); if (!cut) break; ok(at < 59, "the cuts reached the end");
        }
        // given up: the same slot is used again, whatever comes next, and the rest is left to the band
        Band c = new Band(d); Sync s = open(c); c.cutAfter = 12; final Sync s1 = s; fails(() -> s1.send(book, 80_000_000, n -> {})); ok(disk(d, 1) > 200_000, "left behind");
        s = open(new Band(d)); ok(s.lib.ix.doc[1].flags == Format.BUSY && s.lib.ix.doc[1].hw == book.chunkCount(), "noted before sending"); ok(s.tidy() && !s.tidy(), "tidied once"); ok(s.lib.leftover(1) == book.bytes && s.lib.ix.doc[1].hw == 13 && s.lib.ix.doc[1].flags == 0, "for the band to clean");
        s = open(new Band(d)); s.send(doc("Small", 1, 16, 5), 80_000_000, n -> {}); ok(named(s, "Small") == 1 && s.lib.ix.doc[1].hw == 13, "reuses it, and the band still cleans all of it");
        // left by version 1.1, which noted nothing
        c = new Band(d); s = open(c); c.cutAfter = 12; final Sync s2 = s; fails(() -> s2.send(book, 80_000_000, n -> {})); s = open(new Band(d)); s.lib.ix.doc[2].hw = 0; s.lib.ix.doc[2].bytes = 0; Files.write(d.resolve("index.bin"), s.lib.ix.encode()); s = open(new Band(d)); ok(s.tidy() && s.lib.ix.doc[2].hw == 250, "an unfinished transfer of 1.1 is found");
        // a damaged index is written back by a refresh, with and without the phone's copy
        Path e = root.resolve("index"); Files.createDirectories(e); cache = null; open(new Band(e)).send(doc("One", 1, 16, 2), 80_000_000, n -> {}); byte[] good = Files.readAllBytes(e.resolve("index.bin")); Files.write(e.resolve("index.bin"), Arrays.copyOf(good, 700)); s = open(new Band(e)); s.tidy(); ok(Arrays.equals(good, Files.readAllBytes(e.resolve("index.bin"))), "repaired");
        Files.write(e.resolve("index.bin"), Arrays.copyOf(good, 700)); cache = null; s = open(new Band(e)); s.tidy(); Format.Index x = Format.Index.decode(Files.readAllBytes(e.resolve("index.bin"))); for (Format.Doc k : x.doc) ok(k.hw == 250 && k.pages == 0, "unknown leftovers are cleaned");
        // the disk: removed documents still count until the band has emptied them
        Format.Library l = new Format.Library(new Format.Index(), null); int mb = 1_000_000;
        for (int i = 0; i < 4; i++) { Format.Packed p = doc("D" + i, 1, 16, 1); p.bytes = 20 * mb; l.commit(l.begin(p.bytes, 1, 80 * mb), p); } ok(l.used() == 80 * mb, "full");
        Format.Index before = Format.Index.decode(l.ix.encode()); ok(l.begin(60 * mb, 100, 80 * mb) == Format.CLEAN_FIRST, "would not fit on the disk"); ok(l.used() == 20 * mb, "room is being made");
        Format.State st = new Format.State(); for (int i = 0; i < 20; i++) { st.gen[i] = l.ix.doc[i].gen; st.flags[i] = Format.CLEANED; } l = new Format.Library(l.ix, st); int slot = l.begin(60 * mb, 100, 80 * mb); ok(slot >= 0 && l.ix.doc[slot].hw == 100, "fits once the band has cleaned");
        l = new Format.Library(before, null); slot = l.begin(20 * mb, 10, 80 * mb); ok(slot == 0, "written over the document it replaces");
    }

    public static void main(String[] a) throws Exception {
        Sync.waitMs = 0; BandFiles.hurry = 50; Path root = Paths.get(a[0]); Path d = root.resolve("main"); extract(); scan();
        Random rnd = new Random(1); ByteArrayOutputStream vec = new ByteArrayOutputStream(); DataOutputStream v = new DataOutputStream(vec);
        for (int k = 0; k < 400; k++) { byte[] b = new byte[rnd.nextInt(k < 40 ? 30 : 3000)]; int m = rnd.nextInt(4); for (int i = 0; i < b.length; i++) b[i] = (byte) (m == 0 ? rnd.nextInt(256) : m == 1 ? 0 : m == 2 ? rnd.nextInt(2) : i / 20); byte[] z = Format.lz4(b); v.writeInt(z.length); v.writeInt(b.length); v.write(z); v.write(b); }
        Files.write(root.resolve("lz4.bin"), vec.toByteArray());

        ok(fails(() -> open(new Band(d)).send(doc("x", 1, 16, 1), 1 << 20, n -> {})).contains("Open the Reader app"), "missing folder"); Files.createDirectories(d);
        Band b = new Band(d); Sync s = open(b); long[] sent = {0}; s.send(doc("Short story about a fox", 1, 16, 37), 40_000_000, n -> sent[0] += n);
        ok(sent[0] > 37 * 1000 && b.log.get(b.log.size() - 1).endsWith("index.bin"), "index last"); System.out.println("text page: " + Sync.mb(sent[0] / 37) + " each");
        Format.Packed p = new Format.Packed("Exact PDF pages", 2, 2); for (int i = 1; i <= 5; i++) p.add(textPage(i, 768, 1086, 26)); System.out.println("pdf page: " + Sync.mb(p.bytes / 5) + " each"); s.send(p, 40_000_000, n -> {});
        p = new Format.Packed("Holiday picture", 3, 1); p.add(photo(512, 804)); p.add(photo(333, 501)); System.out.println("picture: " + Sync.mb(p.bytes / 2) + " each"); s.send(p, 40_000_000, n -> {});
        Sync again = open(new Band(d)); ok(again.lib.used() == s.lib.used() && again.lib.live(0) && again.lib.live(1) && again.lib.live(2) && !again.lib.live(3), "read back");

        // storage: oldest goes first, pinned stays, never over the limit, never over 20 documents
        Path q = root.resolve("quota"); Files.createDirectories(q); cache = null; s = open(new Band(q)); long one = doc("n", 1, 16, 3).bytes, quota = one * 6 + 10;
        for (int i = 0; i < 6; i++) s.send(doc("Doc " + i, 1, 16, 3), quota, n -> {});
        int g0 = 0; for (Format.Doc x : s.lib.ix.doc) if (x.title.equals("Doc 0")) g0 = x.gen; s.pin(g0, true);
        s.send(doc("Doc 6", 1, 16, 3), quota, n -> {}); s.send(doc("Doc 7", 1, 16, 3), quota, n -> {}); Set<String> t = new TreeSet<>(); for (int i = 0; i < 20; i++) if (s.lib.live(i)) t.add(s.lib.ix.doc[i].title);
        ok(t.equals(new TreeSet<>(Arrays.asList("Doc 0", "Doc 3", "Doc 4", "Doc 5", "Doc 6", "Doc 7"))) && s.lib.used() <= quota, "oldest removed first: " + t);
        for (int i = 0; i < 30; i++) s.send(doc("Many " + i, 1, 16, 1), 40_000_000, n -> {}); int live = 0; t.clear(); for (int i = 0; i < 20; i++) if (s.lib.live(i)) { live++; t.add(s.lib.ix.doc[i].title); } ok(live == 20 && t.contains("Doc 0") && t.contains("Many 29"), "20 documents");
        final Sync z = s; ok(fails(() -> z.send(doc("Big", 1, 16, 20), one, n -> {})).contains("Raise the storage limit"), "too big"); Set<Integer> gens = new HashSet<>(); for (Format.Doc x : s.lib.ix.doc) ok(gens.add(x.gen), "generations are unique");

        // a connection lost in the middle: what was there stays, the half document is not listed, the next one works
        Path c = root.resolve("cut"); Files.createDirectories(c); cache = null; open(new Band(c)).send(doc("Safe", 1, 16, 2), 40_000_000, n -> {}); Band cut = new Band(c); Sync cs = open(cut); cut.cutAfter = 2;
        fails(() -> cs.send(doc("Half", 1, 16, 40), 40_000_000, n -> {})); s = open(new Band(c)); live = 0; for (int i = 0; i < 20; i++) if (s.lib.live(i)) live++; ok(live == 1, "half a document is not listed"); s.send(doc("After", 1, 16, 2), 40_000_000, n -> {}); ok(open(new Band(c)).lib.used() > 0, "works again");
        // the index itself damaged while it was being written: the phone's copy is used
        Files.write(c.resolve("index.bin"), new byte[]{1, 2, 3}); s = open(new Band(c)); live = 0; for (int i = 0; i < 20; i++) if (s.lib.live(i)) live++; ok(live == 2, "recovers the index");
        s.remove(s.lib.ix.doc[0].gen);
        broken(root);
        System.out.println("phone: " + done + " checks passed");
    }
}
