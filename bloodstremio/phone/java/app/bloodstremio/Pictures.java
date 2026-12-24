package app.bloodstremio;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

/** Posters, fetched over https and kept in memory. */
final class Pictures {
    private static final int LIMIT = 8 * 1024 * 1024;
    private static final long MAX_PIXELS = 4_000_000;

    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(48 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    // UI thread only.
    private final Map<String, Set<View>> asked = new HashMap<>();
    private final ExecutorService net = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());

    /** The picture if it is here; otherwise it is fetched and {@code view} redrawn. UI thread. */
    Bitmap get(String url, int width, View view) {
        // Decoded to the width drawn: a title's full-width art is not its poster's small copy.
        String key = width + " " + url;
        Bitmap b = cache.get(key);
        if (b == null && url.startsWith("https://") && !net.isShutdown()) {
            Set<View> waiting = asked.get(key);
            // The same poster can stand in two rows: each is redrawn.
            if (waiting != null) {
                waiting.add(view);
                return null;
            }
            asked.put(key, waiting = new HashSet<>());
            waiting.add(view);
            net.execute(() -> {
                Bitmap made = load(url, width);
                main.post(() -> {
                    if (made == null) {
                        // Asked for again later, not on every draw.
                        main.postDelayed(() -> redraw(key), 20_000);
                        return;
                    }
                    cache.put(key, made);
                    redraw(key);
                });
            });
        }
        return b;
    }

    private void redraw(String key) {
        Set<View> waiting = asked.remove(key);
        if (waiting != null) for (View view : waiting) view.invalidate();
    }

    void close() {
        net.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }

    private static Bitmap load(String url, int width) {
        try {
            URLConnection c = new URL(url).openConnection();
            if (!(c instanceof HttpsURLConnection)) return null;
            c.setConnectTimeout(8_000);
            c.setReadTimeout(12_000);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] some = new byte[16384];
                for (int n; (n = in.read(some)) > 0; ) {
                    if (bytes.size() + n > LIMIT) return null;
                    bytes.write(some, 0, n);
                }
            }
            byte[] data = bytes.toByteArray();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            // Kept at the width drawn: a screen of posters, not all of a library, stays in memory.
            o.inSampleSize = 1;
            while (width > 0 && o.outWidth / (o.inSampleSize * 2) >= width) o.inSampleSize *= 2;
            if (width > 0 && o.outWidth / o.inSampleSize > width) {
                o.inScaled = true;
                o.inDensity = o.outWidth / o.inSampleSize;
                o.inTargetDensity = width;
            }
            // A very tall picture would not fit the cache: it would empty it and be fetched over and over.
            long wide = o.outWidth / o.inSampleSize, tall = o.outHeight / o.inSampleSize;
            if (width > 0 && wide > width) {
                tall = tall * width / wide;
                wide = width;
            }
            if (wide * tall > MAX_PIXELS) return null;
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (IOException | IllegalArgumentException e) {
            Log.i("BloodstremioRemote", "picture: " + e.getClass().getSimpleName());
            return null;
        }
    }
}
