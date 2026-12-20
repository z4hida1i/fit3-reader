// SPDX-License-Identifier: Apache-2.0
package fit3.reader;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import java.io.File;
import java.nio.file.Files;

/** Test build only: converts every file in files/in with the app's own code and writes what the band would receive to files/out. */
public final class TestActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        new Thread(() -> {
            File in = new File(getFilesDir(), "in"), out = new File(getFilesDir(), "out"); out.mkdirs(); Format.Library lib = new Format.Library(new Format.Index(), null);
            File[] all = in.listFiles(); java.util.Arrays.sort(all);
            for (File f : all) try {
                long t = System.currentTimeMillis(); Pages p = new Pages(this, 24, f.getName().contains("exact"), true, (d, n) -> {}); Format.Packed k = p.file(Uri.fromFile(f)); int slot = lib.begin(k.bytes, k.chunkCount(), 80_000_000);
                for (int c = 0; c < k.chunkCount(); c++) Files.write(new File(out, new File(Format.chunkPath(slot, c)).getName()).toPath(), k.chunk(c, lib.ix.doc[slot].gen));
                lib.commit(slot, k); Log.i("ReaderTest", f.getName() + ": " + k.title + ", " + k.pages + " pages, " + Sync.mb(k.bytes) + ", " + (System.currentTimeMillis() - t) + " ms " + p.note);
            } catch (Throwable e) { Log.i("ReaderTest", f.getName() + ": " + e.getClass().getSimpleName() + " " + e.getMessage()); if (!(e instanceof java.io.IOException)) Log.e("ReaderTest", "trace", e); }
            try { Files.write(new File(out, "index.bin").toPath(), lib.ix.encode()); } catch (java.io.IOException e) { Log.e("ReaderTest", "index", e); }
            Log.i("ReaderTest", "DONE");
        }).start();
    }
}
