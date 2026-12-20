// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** The whole app: choose or share something, see what is on the band. */
public final class MainActivity extends Activity {
    private static final int PICK = 1, ALLOW = 2;
    private LinearLayout page, docs; private TextView status, used, cancel; private ProgressBar bar; private boolean dark; private Intent waiting;
    private int ink, soft, card, accent, bad;

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private boolean allowed() { return Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        ink = dark ? 0xfff1f3f2 : 0xff16201d; soft = dark ? 0xffa3aeaa : 0xff5b6863; card = dark ? 0xff1c2422 : 0xffffffff; accent = dark ? 0xff6fd3c0 : 0xff12695b; bad = dark ? 0xffffa79b : 0xffb3261e;
        int back = dark ? 0xff101514 : 0xfff1f4f2; getWindow().getDecorView().setBackgroundColor(back);
        if (Build.VERSION.SDK_INT >= 30 && !dark) { int f = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS; getWindow().getInsetsController().setSystemBarsAppearance(f, f); }
        page = column(); page.setPadding(dp(20), dp(20), dp(20), dp(32)); ScrollView s = new ScrollView(this); s.addView(page); s.setClipToPadding(false);
        s.setOnApplyWindowInsetsListener((v, in) -> { if (Build.VERSION.SDK_INT >= 30) { Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout()); v.setPadding(i.left, i.top, i.right, i.bottom); } else v.setPadding(0, in.getSystemWindowInsetTop(), 0, in.getSystemWindowInsetBottom()); return in; });
        setContentView(s);
        add(page, text("Fit3 Reader", 28, ink, true), 0); add(page, text("Send PDFs, documents, text and pictures to your band.", 15, soft, false), 4);
        LinearLayout row = new LinearLayout(this); row.addView(button("Choose files", true, v -> pick()), new LinearLayout.LayoutParams(0, dp(52), 1)); LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(52), 1); lp.leftMargin = dp(12); row.addView(button("Paste text", false, v -> paste()), lp); add(page, row, 20);
        status = text("", 15, soft, false); add(page, status, 16); bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); bar.setProgressTintList(ColorStateList.valueOf(accent)); bar.setIndeterminateTintList(ColorStateList.valueOf(accent)); add(page, bar, 8);
        cancel = button("Stop", false, v -> SendService.cancel()); add(page, cancel, 8);
        LinearLayout head = new LinearLayout(this); head.setGravity(Gravity.CENTER_VERTICAL); LinearLayout names = column(); names.addView(text("On your band", 20, ink, true)); used = text("", 14, soft, false); names.addView(used); head.addView(names, new LinearLayout.LayoutParams(0, -2, 1)); head.addView(button("Refresh", false, v -> start(new Intent("refresh"))), new LinearLayout.LayoutParams(-2, dp(48))); add(page, head, 28);
        docs = column(); add(page, docs, 8);
        add(page, text("Settings", 20, ink, true), 28);
        choice("Text size", "text", 1, new String[]{"Small", "Medium", "Large"}); choice("PDF files", "pdf", 0, new String[]{"Readable text", "Exact pages"}); choice("Scanned pages", "scan", 0, new String[]{"Clean up", "Leave as they are"}); choice("Storage to use on the band", "quota", 1, new String[]{"20 MB", "40 MB", "80 MB"});
        add(page, text("These settings apply to the next file you send. When the storage limit is reached, the documents you opened longest ago are removed first. Pinned ones stay. Anything on the band can be read by whoever holds it.", 14, soft, false), 14);
        add(page, text("Version " + version(), 14, soft, false), 14);
        if (b == null) handle(getIntent());
        draw();
    }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); handle(i); }
    @Override protected void onStart() { super.onStart(); SendService.onChange = this::draw; draw(); }
    @Override protected void onStop() { super.onStop(); SendService.onChange = null; }

    private String version() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return "?"; } }

    // ---- what to do ----
    private void handle(Intent i) { String a = i.getAction(); if (Intent.ACTION_SEND.equals(a) || Intent.ACTION_SEND_MULTIPLE.equals(a) || Intent.ACTION_VIEW.equals(a)) start(i); }
    /** Asks for the Bluetooth permission first when needed, then does it. */
    private void start(Intent i) {
        if (!allowed()) { waiting = i; List<String> p = new ArrayList<>(); p.add(Manifest.permission.BLUETOOTH_CONNECT); if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS); requestPermissions(p.toArray(new String[0]), ALLOW); return; }
        String a = i.getAction(); if ("refresh".equals(a)) { SendService.refresh(this); return; }
        List<Uri> files = new ArrayList<>(); ClipData c = i.getClipData();
        if (Intent.ACTION_SEND_MULTIPLE.equals(a)) { ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (l != null) files.addAll(l); }
        else { Uri u = Intent.ACTION_SEND.equals(a) ? i.getParcelableExtra(Intent.EXTRA_STREAM) : i.getData(); if (u != null) files.add(u); else if (c != null) for (int k = 0; k < c.getItemCount(); k++) if (c.getItemAt(k).getUri() != null) files.add(c.getItemAt(k).getUri()); }
        CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        for (Uri u : files) if ("content".equals(u.getScheme())) SendService.sendFile(this, u);          // never a path inside this app
        if (files.isEmpty()) { if (t != null && t.toString().trim().length() > 0) SendService.sendText(this, t.toString(), i.getStringExtra(Intent.EXTRA_SUBJECT)); else { SendService.status = "There was nothing to send."; SendService.failed = true; draw(); } }
    }
    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code != ALLOW) return; Intent i = waiting; waiting = null;
        if (allowed()) { if (i != null) start(i); } else { SendService.status = "Allow Nearby devices in this app's settings, so it can reach the band."; SendService.failed = true; draw(); }
    }
    private void pick() { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK); }
    @Override protected void onActivityResult(int code, int result, Intent d) { if (code == PICK && result == RESULT_OK && d != null) start(d.setAction("picked")); }
    private void paste() {
        EditText e = new EditText(this); e.setHint("A note, a message or an AI answer"); e.setMinLines(5); e.setMaxLines(12); e.setGravity(Gravity.TOP); LinearLayout box = column(); box.setPadding(dp(20), dp(8), dp(20), 0); box.addView(e);
        new AlertDialog.Builder(this).setTitle("Text for the band").setView(box).setNegativeButton("Cancel", null).setPositiveButton("Send", (x, w) -> { if (e.getText().toString().trim().length() > 0) start(new Intent("text").putExtra(Intent.EXTRA_TEXT, e.getText().toString())); }).show();
    }

    // ---- drawing ----
    private void draw() {
        if (page == null) return; boolean busy = SendService.busy;
        String s = SendService.status; status.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE); status.setText(s); status.setTextColor(SendService.failed ? bad : busy ? ink : soft);
        bar.setVisibility(busy ? View.VISIBLE : View.GONE); bar.setIndeterminate(SendService.percent < 0); bar.setProgress(Math.max(0, SendService.percent)); cancel.setVisibility(busy ? View.VISIBLE : View.GONE);
        Format.Library l = SendService.library; docs.removeAllViews();
        if (l == null) { used.setText("Tap Refresh to see what is there."); return; }
        List<Integer> on = new ArrayList<>(); for (int i = 0; i < Format.DOCS; i++) if (l.live(i)) on.add(i); on.sort((a, b) -> Integer.compareUnsigned(l.rank(b), l.rank(a)));
        used.setText(on.isEmpty() ? "Nothing yet." : on.size() + " of " + Format.DOCS + ", " + Sync.mb(l.used()) + " used");
        for (int i : on) {
            Format.Doc d = l.ix.doc[i]; LinearLayout c = column(); c.setPadding(dp(16), dp(14), dp(8), dp(4)); GradientDrawable g = new GradientDrawable(); g.setColor(card); g.setCornerRadius(dp(16)); c.setBackground(g);
            c.addView(text(d.title, 17, ink, true)); c.addView(text(d.pages + (d.pages == 1 ? " page, " : " pages, ") + Sync.mb(d.bytes) + (l.page(i) > 0 ? ", reading page " + (l.page(i) + 1) : ""), 14, soft, false));
            LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.END); int gen = d.gen; boolean pin = d.pinned();
            r.addView(flat(pin ? "Unpin" : "Pin", accent, v -> { if (!SendService.busy) SendService.pin(this, gen, !pin); })); r.addView(flat("Remove", bad, v -> { if (!SendService.busy) new AlertDialog.Builder(this).setMessage("Remove \u201c" + d.title + "\u201d from the band?").setNegativeButton("Keep", null).setPositiveButton("Remove", (x, w) -> SendService.remove(this, gen)).show(); }));
            c.addView(r); add(docs, c, 8);
        }
    }
    private void choice(String name, String key, int def, String[] options) {
        add(page, text(name, 15, ink, false), 16); LinearLayout r = new LinearLayout(this); TextView[] all = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int k = i; all[i] = button(options[i], false, v -> { SendService.prefs(this).edit().putInt(key, k).apply(); mark(all, k); }); all[i].setTextSize(14); LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(48), 1); if (i > 0) p.leftMargin = dp(8); r.addView(all[i], p);
        }
        mark(all, SendService.prefs(this).getInt(key, def)); add(page, r, 8);
    }
    private void mark(TextView[] all, int on) { for (int i = 0; i < all.length; i++) { paint(all[i], i == on); all[i].setSelected(i == on); } }
    private void paint(TextView t, boolean strong) {
        GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(14)); g.setColor(strong ? accent : card); t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33888888), g, null)); t.setTextColor(strong ? (dark ? 0xff06231d : 0xffffffff) : ink);
    }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private void add(LinearLayout to, View v, int gap) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, v == cancel ? dp(48) : ViewGroup.LayoutParams.WRAP_CONTENT); p.topMargin = dp(gap); to.addView(v, p); }
    private TextView text(String s, float size, int colour, boolean strong) { TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(colour); if (strong) t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0)); return t; }
    private TextView button(String s, boolean strong, View.OnClickListener l) { TextView t = text(s, 16, ink, true); t.setGravity(Gravity.CENTER); t.setPadding(dp(12), 0, dp(12), 0); paint(t, strong); t.setOnClickListener(l); t.setFocusable(true); return t; }
    private TextView flat(String s, int colour, View.OnClickListener l) { TextView t = text(s, 15, colour, true); t.setGravity(Gravity.CENTER); t.setMinHeight(dp(48)); t.setPadding(dp(14), 0, dp(14), 0); t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33888888), null, null)); t.setOnClickListener(l); return t; }
}
