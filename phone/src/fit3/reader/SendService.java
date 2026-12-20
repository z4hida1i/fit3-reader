// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.UUID;

/** Does the work one job at a time: convert, connect to the band, transfer. Runs in the foreground only while there is something to do. */
public final class SendService extends Service {
    static final UUID FILES = UUID.fromString("db764ac8-4b08-7f25-aafe-59d03c27bae3");
    interface Work { void run(Context c) throws IOException; }
    private static final ArrayDeque<Work> queue = new ArrayDeque<>();
    /** What the screen shows. Changed on the main thread only. */
    static Format.Library library; static String status = ""; static boolean busy, failed; static int percent = -1; static Runnable onChange;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean stop; private static volatile BluetoothSocket open;
    private Thread worker;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("reader", MODE_PRIVATE); }
    static int textPx(Context c) { return new int[]{20, 24, 30}[prefs(c).getInt("text", 1)]; }
    static long quota(Context c) { return new long[]{20_000_000L, 40_000_000L, 80_000_000L}[prefs(c).getInt("quota", 1)]; }

    private static void say(String s, int pct, boolean bad) { main.post(() -> { status = s; percent = pct; failed = bad; if (onChange != null) onChange.run(); }); }
    static void cancel() { stop = true; synchronized (queue) { queue.clear(); } BluetoothSocket s = open; if (s != null) new Thread(() -> { try { s.close(); } catch (IOException e) { /* closing */ } }).start(); }

    static void sendFile(Context c, Uri uri) { add(c, uri, x -> send(x, p -> p.file(uri), Pages.name(x.getContentResolver(), uri))); }
    static void sendText(Context c, String text, String subject) {
        String first = subject != null && !subject.trim().isEmpty() ? subject : text.trim().split("\n", 2)[0]; add(c, null, x -> send(x, p -> p.text(text, Pages.title(first, "Note")), "text"));
    }
    static void refresh(Context c) { add(c, null, x -> { boolean[] any = {false}; session(x, s -> any[0] = s.tidy()); say(any[0] ? "An unfinished transfer was removed. Open Reader on the band to free its space." : "", -1, false); }); }
    static void remove(Context c, int gen) { add(c, null, x -> { session(x, s -> s.remove(gen)); say("Removed. The band frees the space next time you open Reader.", -1, false); }); }
    static void pin(Context c, int gen, boolean on) { add(c, null, x -> { session(x, s -> s.pin(gen, on)); say(on ? "Pinned: never removed automatically." : "Unpinned.", -1, false); }); }

    private interface Convert { Format.Packed make(Pages p) throws IOException; }
    private interface InSession { void run(Sync s) throws IOException; }

    private static void send(Context c, Convert how, String name) throws IOException {
        say("Preparing " + name, 0, false); long[] t = {0};
        Pages pages = new Pages(c, textPx(c), prefs(c).getInt("pdf", 0) == 1, prefs(c).getInt("scan", 0) == 0, (done, of) -> { if (stop) throw new IOException("Stopped."); long now = System.currentTimeMillis(); if (now - t[0] > 200) { t[0] = now; say("Preparing " + name, (int) (100L * done / Math.max(1, of)), false); } });
        Format.Packed p;
        try { p = how.make(pages); } catch (OutOfMemoryError e) { throw new IOException("This file is too large for the phone to convert."); }
        Sync.Resume r = new Sync.Resume(); long[] sent = {0}, at = {0}; String what = p.title + " (" + Sync.mb(p.bytes) + ")"; int failed = 0, reached = 0;
        while (true) {
            try {
                session(c, s -> { sent[0] = r.sent; say((r.slot < 0 ? "Sending " : "Continuing ") + what, (int) (100 * sent[0] / Math.max(1, p.bytes)), false);
                    s.send(p, quota(c), n -> { if (stop) throw new IOException("Stopped."); sent[0] += n; long now = System.currentTimeMillis(); if (now - at[0] > 200) { at[0] = now; say("Sending " + what, (int) Math.min(100, 100 * sent[0] / Math.max(1, p.bytes)), false); } }, r); });
                break;
            } catch (IOException e) {
                if (stop && r.slot >= 0) { stop = false; say("Stopping", -1, false); try { session(c, Sync::tidy); } catch (IOException x) { /* the next connection does it */ } stop = true; }
                if (r.next > reached) { reached = r.next; failed = 0; }
                if (stop || r.slot < 0 || ++failed > 4) throw e;                            // nothing was sent yet, or no progress in five connections
                say("Connection lost. Keep the band close: continuing " + what + " soon", -1, false);
                for (int i = 0; i < 10 * failed; i++) { if (stop) throw new IOException("Stopped."); try { Thread.sleep(500); } catch (InterruptedException x) { throw new IOException("Stopped."); } }
            }
        }
        say("On your band: " + p.title + ", " + p.pages + (p.pages == 1 ? " page" : " pages") + (pages.note.isEmpty() ? "" : "\n" + pages.note), -1, false);
    }

    @SuppressLint("MissingPermission")                     // the screen asks for it before starting a job
    private static void session(Context c, InSession work) throws IOException {
        BluetoothAdapter a = c.getSystemService(BluetoothManager.class).getAdapter(); BluetoothDevice band = null;
        if (a == null || !a.isEnabled()) throw new IOException("Bluetooth is off.");
        try { for (BluetoothDevice d : a.getBondedDevices()) { String n = d.getName(); if (n != null && n.startsWith("Galaxy Fit3")) band = d; } } catch (SecurityException e) { throw new IOException("Allow Nearby devices for Fit3 Reader."); }
        if (band == null) throw new IOException("No Galaxy Fit3 is paired with this phone.");
        BluetoothSocket s = null; Thread guard = null;
        try {
            for (int attempt = 0; ; attempt++) {           // the first connection after a pause often fails and the second works
                if (stop) throw new IOException("Stopped.");
                s = band.createRfcommSocketToServiceRecord(FILES); open = s;
                try { s.connect(); break; } catch (IOException e) {
                    try { s.close(); } catch (IOException x) { /* closing */ }
                    if (stop) throw new IOException("Stopped.");
                    if (attempt == 2) throw new IOException("Cannot reach the band. Keep it close, let Fit 3 Companion finish what it is doing, and try again.");
                    say("Connecting to the band", -1, false); try { Thread.sleep(4000); } catch (InterruptedException x) { throw new IOException("Stopped."); }
                }
            }
            final BluetoothSocket live = s; final long[] last = {System.currentTimeMillis()};
            java.io.InputStream in = new java.io.FilterInputStream(s.getInputStream()) { @Override public int read(byte[] b, int o, int n) throws IOException { int k = super.read(b, o, n); last[0] = System.currentTimeMillis(); return k; } };
            guard = new Thread(() -> { try { while (true) { Thread.sleep(2000); if (System.currentTimeMillis() - last[0] > 45_000) { live.close(); return; } } } catch (InterruptedException | IOException e) { /* done */ } }); guard.start();   // Bluetooth sockets have no read timeout
            SharedPreferences p = prefs(c);
            Sync sync = new Sync(new BandFiles(in, s.getOutputStream()), new Sync.Cache() {
                public byte[] load() { String v = p.getString("index", null); return v == null ? null : Base64.decode(v, 0); }
                public void save(byte[] b) { p.edit().putString("index", Base64.encodeToString(b, Base64.NO_WRAP)).commit(); }
            });
            try { work.run(sync); } finally { Format.Library l = sync.lib; main.post(() -> { library = l; if (onChange != null) onChange.run(); }); }
        } finally { open = null; if (guard != null) guard.interrupt(); if (s != null) try { s.close(); } catch (IOException e) { /* closing */ } }
    }

    private static void add(Context c, Uri grant, Work w) {
        synchronized (queue) { queue.add(w); } busy = true; stop = false; failed = false; status = "Connecting to the band"; percent = -1; if (onChange != null) onChange.run();
        Intent i = new Intent(c, SendService.class); if (grant != null) { i.setClipData(android.content.ClipData.newRawUri("", grant)); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        c.startForegroundService(i);
    }

    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i, int flags, int id) {
        NotificationManager m = getSystemService(NotificationManager.class); m.createNotificationChannel(new NotificationChannel("send", "Transfers", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "send").setSmallIcon(R.drawable.ic_stat).setContentTitle("Sending to your band").setOngoing(true).setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build();
        try { startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE); } catch (RuntimeException e) { synchronized (queue) { queue.clear(); } busy = false; say("Allow Nearby devices for Fit3 Reader, then try again.", -1, true); stopSelf(); return START_NOT_STICKY; }
        if (worker == null) { worker = new Thread(this::work); worker.start(); }
        return START_NOT_STICKY;
    }
    private void work() {
        while (true) {
            Work w; synchronized (queue) { w = queue.poll(); }
            if (w == null) { main.post(() -> { synchronized (queue) { if (!queue.isEmpty()) { worker = new Thread(this::work); worker.start(); return; } } worker = null; busy = false; percent = -1; if (onChange != null) onChange.run(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }); return; }
            android.os.PowerManager.WakeLock awake = getSystemService(android.os.PowerManager.class).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "fit3reader:send"); awake.acquire(3_600_000L);      // a long book goes on with the screen off
            try { w.run(getApplicationContext()); }
            catch (IOException e) { say(stop ? "Stopped." : e.getMessage() == null || e.getMessage().contains("socket") || e.getMessage().contains("Broken pipe") ? "The connection to the band was lost. Keep the band close and try again. If it fails again, restart the band first." : e.getMessage(), -1, !stop); }
            catch (RuntimeException e) { android.util.Log.e("Fit3Reader", "job", e); say("Something went wrong with this file.", -1, true); }
            finally { if (awake.isHeld()) awake.release(); }
        }
    }
}
