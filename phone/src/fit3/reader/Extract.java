// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Text out of the common document files: txt, md, csv, html, docx, odt, pptx, xlsx, epub. Plain Java: tested on a PC. */
final class Extract {
    private static final int LIMIT = 40 << 20;
    private Extract() {}

    static boolean isPdf(byte[] b) { return new String(b, 0, Math.min(b.length, 1024), StandardCharsets.ISO_8859_1).contains("%PDF-"); }
    static String text(String name, byte[] b) throws IOException {
        if (b.length > 3 && b[0] == 'P' && b[1] == 'K' && b[2] == 3) return tidy(zip(b));
        if (b.length > 3 && (b[0] & 255) == 0xD0 && (b[1] & 255) == 0xCF) throw new IOException("Old Office files (.doc, .xls, .ppt) are not supported. Save it as PDF or .docx first.");
        String t = decode(b); int nul = 0; for (int i = 0; i < Math.min(t.length(), 4000); i++) if (t.charAt(i) == 0) nul++;
        if (nul > 0) throw new IOException("This kind of file is not supported.");
        String low = name.toLowerCase(java.util.Locale.ROOT), head = t.substring(0, Math.min(t.length(), 500)).toLowerCase(java.util.Locale.ROOT);
        if (low.endsWith(".rtf") || head.startsWith("{\\rtf")) throw new IOException("RTF is not supported. Save it as PDF or .docx first.");
        return tidy(low.matches(".*\\.x?html?$") || head.contains("<html") || head.contains("<!doctype html") ? html(t) : t);
    }
    static String decode(byte[] b) {
        if (b.length >= 2 && (b[0] & 255) == 0xFF && (b[1] & 255) == 0xFE) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        if (b.length >= 2 && (b[0] & 255) == 0xFE && (b[1] & 255) == 0xFF) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        int from = b.length >= 3 && (b[0] & 255) == 0xEF && (b[1] & 255) == 0xBB ? 3 : 0;
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b, from, b.length - from)).toString(); } catch (CharacterCodingException e) { return new String(b, Charset.forName("windows-1252")); }
    }
    static String tidy(String t) { return t.replace("\r\n", "\n").replace('\r', '\n').replace('\u00a0', ' ').replace("\t", "  ").replaceAll("[\\x00-\\x08\\x0b-\\x1f]", "").replaceAll("(?m)[ ]+$", "").replaceAll("\n{3,}", "\n\n").trim(); }

    private static String zip(byte[] b) throws IOException {
        Map<String, byte[]> f = new TreeMap<>(); long total = 0;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(b))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (!e.getName().toLowerCase(java.util.Locale.ROOT).matches(".*\\.(xml|opf|x?html?|rels)$")) continue;
                ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] q = new byte[16384]; for (int n; (n = z.read(q)) > 0; ) { o.write(q, 0, n); if ((total += n) > LIMIT) throw new IOException("This file is too large."); }
                f.put(e.getName(), o.toByteArray());
            }
        }
        if (f.containsKey("word/document.xml")) return xml(s(f, "word/document.xml"), "w:p", "<w:(br|cr)\\b[^>]*>", "<w:tab\\b[^>]*/>");
        if (f.containsKey("META-INF/container.xml")) return epub(f);
        if (f.containsKey("xl/workbook.xml")) return sheet(f);
        StringBuilder out = new StringBuilder();
        for (int i = 1; f.containsKey("ppt/slides/slide" + i + ".xml"); i++) out.append("Slide ").append(i).append("\n").append(xml(s(f, "ppt/slides/slide" + i + ".xml"), "a:p", "<a:br\\b[^>]*>", "\u0001")).append("\n\n");
        if (out.length() > 0) return out.toString();
        if (f.containsKey("content.xml")) return xml(s(f, "content.xml").replaceAll("(?s)^.*?<office:body", "<office:body").replaceAll("</text:h>", "</text:p>"), "text:p", "<text:line-break\\b[^>]*>", "<text:(tab|s)\\b[^>]*>");
        throw new IOException("This kind of file is not supported.");
    }
    private static String s(Map<String, byte[]> f, String n) { return new String(f.get(n), StandardCharsets.UTF_8); }
    private static String xml(String x, String para, String br, String tab) {
        return unescape(x.replaceAll("(?s)<(w:instrText|w:del)\\b.*?</\\1>", "").replaceAll("[\r\n]+", "").replaceAll(br, "\n").replaceAll(tab, "  ").replace("</" + para + ">", "\n").replace("</w:tc>", " | ").replaceAll("\n \\| ", " | ").replaceAll("<[^>]*>", ""));
    }
    private static String epub(Map<String, byte[]> f) throws IOException {
        Matcher m = Pattern.compile("full-path=\"([^\"]+)\"").matcher(s(f, "META-INF/container.xml")); if (!m.find() || !f.containsKey(m.group(1))) throw new IOException("This EPUB is damaged.");
        String opf = m.group(1), base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "", x = s(f, opf); Map<String, String> item = new TreeMap<>(); StringBuilder out = new StringBuilder();
        for (m = Pattern.compile("<(?:\\w+:)?item\\s[^>]*>").matcher(x); m.find(); ) { String id = attr(m.group(), "id"), h = attr(m.group(), "href"); if (id != null && h != null) item.put(id, h); }
        for (m = Pattern.compile("<(?:\\w+:)?itemref\\s[^>]*>").matcher(x); m.find(); ) { String h = item.get(attr(m.group(), "idref") + ""); if (h == null) continue; String p = base + java.net.URLDecoder.decode(h.replace("+", "%2B"), "UTF-8"); if (f.containsKey(p)) out.append(html(s(f, p))).append("\n\n"); }
        if (out.toString().trim().isEmpty()) throw new IOException("No text found. The book may be copy protected."); return out.toString();
    }
    private static String attr(String tag, String name) { Matcher m = Pattern.compile("\\s" + name + "=[\"']([^\"']*)").matcher(tag); return m.find() ? unescape(m.group(1)) : null; }
    private static String sheet(Map<String, byte[]> f) {
        List<String> shared = new ArrayList<>(); if (f.containsKey("xl/sharedStrings.xml")) for (Matcher m = Pattern.compile("(?s)<si>(.*?)</si>").matcher(s(f, "xl/sharedStrings.xml")); m.find(); ) shared.add(unescape(m.group(1).replaceAll("<[^>]*>", "")));
        StringBuilder out = new StringBuilder();
        for (int i = 1; f.containsKey("xl/worksheets/sheet" + i + ".xml"); i++) {
            if (i > 1) out.append("\nSheet ").append(i).append("\n");
            for (Matcher r = Pattern.compile("(?s)<row\\b.*?</row>").matcher(s(f, "xl/worksheets/sheet" + i + ".xml")); r.find(); ) {
                StringBuilder row = new StringBuilder();
                for (Matcher c = Pattern.compile("(?s)<c\\b([^>]*[^/])>(.*?)</c>").matcher(r.group()); c.find(); ) {
                    Matcher v = Pattern.compile("(?s)<(v|t)\\b[^>]*>(.*?)</\\1>").matcher(c.group(2)); if (!v.find()) continue; String q = unescape(v.group(2));
                    if (c.group(1).contains("t=\"s\"")) try { q = shared.get(Integer.parseInt(q.trim())); } catch (RuntimeException e) { q = ""; }
                    if (row.length() > 0) row.append(" | "); row.append(q);
                }
                if (row.length() > 0) out.append(row).append("\n");
            }
        }
        return out.toString();
    }
    static String html(String h) {
        return unescape(h.replaceAll("(?is)<(script|style|head|svg)\\b.*?</\\1>", " ").replaceAll("(?s)<!--.*?-->", " ").replaceAll("\\s+", " ").replaceAll("(?i)<br\\b[^>]*>", "\n").replaceAll("(?i)<li\\b[^>]*>", "\n- ")
            .replaceAll("(?i)</(p|div|h[1-6]|tr|ul|ol|table|blockquote|section)>", "\n\n").replaceAll("(?i)</t[dh]>", " | ").replaceAll("<[^>]*>", "")).replaceAll("\n +", "\n");
    }
    static String unescape(String t) {
        Matcher m = Pattern.compile("&(#x?[0-9a-fA-F]+|\\w+);").matcher(t); StringBuffer b = new StringBuffer();
        while (m.find()) {
            String e = m.group(1), r;
            switch (e) { case "amp": r = "&"; break; case "lt": r = "<"; break; case "gt": r = ">"; break; case "quot": r = "\""; break; case "apos": r = "'"; break; case "nbsp": r = " "; break; case "mdash": r = "\u2014"; break; case "ndash": r = "\u2013"; break;
                case "rsquo": r = "\u2019"; break; case "lsquo": r = "\u2018"; break; case "ldquo": r = "\u201c"; break; case "rdquo": r = "\u201d"; break; case "hellip": r = "\u2026"; break; case "copy": r = "\u00a9"; break;
                default: r = m.group(); if (e.charAt(0) == '#') try { r = new String(Character.toChars(e.charAt(1) == 'x' ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1)))); } catch (RuntimeException x) { r = ""; } }
            m.appendReplacement(b, Matcher.quoteReplacement(r));
        }
        return m.appendTail(b).toString();
    }

    /** A PDF's text keeps the line ends of the printed page; joins them back into paragraphs. */
    static String reflow(String t) {
        String[] l = tidy(t).split("\n"); int max = 0; for (String s : l) max = Math.max(max, Math.min(s.length(), 120)); StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.length; i++) {
            String s = l[i].trim(); b.append(s); if (i + 1 == l.length) break; String n = l[i + 1].trim();
            if (s.isEmpty() || n.isEmpty() || s.length() < max * 0.6 || n.matches("^([-*\u2022\u25cf]|\\(?[0-9a-zA-Z]{1,3}[.)]) .*")) b.append('\n');
            else if (s.endsWith("-") && Character.isLowerCase(n.charAt(0))) b.setLength(b.length() - 1);
            else b.append(' ');
        }
        return b.toString().replaceAll("\n{3,}", "\n\n");
    }
}
