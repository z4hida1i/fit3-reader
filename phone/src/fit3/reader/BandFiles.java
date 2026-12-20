// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The band's file service over an open connection. The message sequence follows docs/protocol.md of fit3-toolkit and BandFiles.kt of Fit3-Workbench (both Apache-2.0).
 * Only files directly in /user/rd can be read or written through this class: nothing else on the band can be touched.
 */
final class BandFiles {
    interface Progress { void sent(int bytes) throws IOException; }
    static final class FolderMissing extends IOException { FolderMissing() { super("Open the Reader app on your band once, then try again."); } }
    static final int BLOCK = 39600; static int hurry = 1;          // tests wait this many times shorter
    private final InputStream in; private final OutputStream out;
    BandFiles(InputStream in, OutputStream out) { this.in = in; this.out = out; }

    private static String check(String path) { if (!path.matches("/user/rd/(index|state|s[0-9]{5})\\.bin")) throw new IllegalArgumentException(path); return path; }
    private static void pause(long ms) throws IOException { try { Thread.sleep(ms / hurry); } catch (InterruptedException e) { throw new IOException("Stopped."); } }
    private void send(byte[] b) throws IOException { out.write(b); out.flush(); }
    private void send(String s) throws IOException { send(s.getBytes(StandardCharsets.ISO_8859_1)); }
    private byte[] take(int n) throws IOException { byte[] b = new byte[n]; int at = 0; while (at < n) { int k = in.read(b, at, n - at); if (k < 0) throw new IOException("The band closed the connection."); at += k; } return b; }
    /** waits until the band has been silent for `ms`; returns what it said */
    private String drain(long ms) throws IOException {
        StringBuilder s = new StringBuilder(); long quiet = 0;
        while (quiet < ms) { int n = in.available(); if (n > 0) { byte[] b = new byte[Math.min(n, 512)]; int k = in.read(b); if (k > 0 && s.length() < 256) s.append(new String(b, 0, k, StandardCharsets.ISO_8859_1)); quiet = 0; } else { pause(50); quiet += 50; } }
        return s.toString();
    }
    private void expect(String want) throws IOException {
        String got = new String(take(want.length()), StandardCharsets.ISO_8859_1); if (got.equals(want)) return;
        got += drain(500); if (got.startsWith("open error:-2")) throw new FolderMissing();
        throw new IOException("The band refused the transfer (" + got.replaceAll("[^ -~]", "?") + "). Try again.");
    }
    private static long be(byte[] b, int at) { return (b[at] & 255L) << 24 | (b[at + 1] & 255L) << 16 | (b[at + 2] & 255L) << 8 | (b[at + 3] & 255L); }

    /** A small file, or null when the band cannot open it (usually: it does not exist). */
    byte[] read(String path, int limit) throws IOException {
        drain(300); send("061" + check(path) + "\0"); byte[] h = take(5);
        if (h[0] != 0x40) { drain(300); if (new String(h, StandardCharsets.ISO_8859_1).equals("AT^FI")) return null; throw new IOException("Unexpected answer from the band. Try again."); }
        long total = be(h, 1); if (total > limit) throw new IOException("Unexpected file on the band.");
        byte[] data = new byte[(int) total]; int at = 0;
        while (at < total) {
            send("062"); h = take(5); long n = be(h, 1); if (h[0] != 0x40 || n <= 0 || n > total - at) throw new IOException("Reading from the band failed. Try again.");
            byte[] b = take((int) n); long sum = 0; for (byte x : b) sum += x & 255; if (sum != be(take(4), 0)) throw new IOException("Reading from the band failed. Try again.");
            System.arraycopy(b, 0, data, at, b.length); at += b.length;
        }
        send("062"); pause(100); return data;
    }

    void write(String path, byte[] data, Progress progress) throws IOException {
        check(path); if (data.length == 0) throw new IllegalArgumentException("empty");
        drain(300); send("300"); expect("300"); send("33bin," + path + "," + data.length); expect("330");
        for (int at = 0; at < data.length; ) {
            int n = Math.min(BLOCK, data.length - at); byte[] b = Arrays.copyOf(Arrays.copyOfRange(data, at, at + n), n + 4); int c = Format.crc(data, at, at + n);
            for (int i = 0; i < 4; i++) b[n + i] = (byte) (c >> 8 * i);
            send(b); expect("310"); at += n; progress.sent(n);
        }
        send("32"); expect("320"); pause(250); send("34"); expect("340");
    }
}
