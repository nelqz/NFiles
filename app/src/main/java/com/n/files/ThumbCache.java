package com.n.files;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.util.LruCache;

import java.io.File;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/** Small sampled-thumbnail cache. One shared worker thread keeps scrolling smooth.
 *  The pool MUST be static/shared: a per-adapter executor was never shut
 *  down, leaking one non-daemon thread on every list/grid toggle. */
public class ThumbCache {

    public interface Callback {
        void onReady(String path, Bitmap bmp);
    }

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "nfiles-thumb");
            t.setDaemon(true);
            return t;
        }
    });

    private final LruCache<String, Bitmap> cache;
    private final Handler handler;
    private final HashSet<String> inFlight = new HashSet<String>();

    public ThumbCache(Handler handler) {
        this.handler = handler;
        int maxKb = (int) (8 * 1024); // 8 MB
        cache = new LruCache<String, Bitmap>(maxKb) {
            @Override protected int sizeOf(String key, Bitmap b) {
                return Math.max(1, b.getByteCount() / 1024);
            }
        };
    }

    public Bitmap get(String path) { return cache.get(path); }

    public void load(final String path, final Callback cb) {
        if (cache.get(path) != null) return;
        synchronized (inFlight) {
            if (!inFlight.add(path)) return; // already queued/decoding
        }
        POOL.execute(new Runnable() {
            @Override public void run() {
                final Bitmap bmp = decodeSampled(path, 160);
                synchronized (inFlight) { inFlight.remove(path); }
                if (bmp == null) return;
                cache.put(path, bmp);
                handler.post(new Runnable() {
                    @Override public void run() { cb.onReady(path, bmp); }
                });
            }
        });
    }

    public static Bitmap decodeSampled(String path, int maxSize) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(opts.outWidth, opts.outHeight) / (sample * 2) >= maxSize) sample *= 2;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeFile(path, opts);
            return b;
        } catch (Throwable t) {
            return null;
        }
    }
}
