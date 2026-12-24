package app.bloodstremio;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Posters and backdrops: downloaded once, cached decoded at the size they are drawn (RGB_565),
 * most urgent first. A new list from the screen replaces what was still waiting.
 */
final class Images {
    private static final long CACHE_BYTES = 150L * 1024 * 1024;
    private static final int BACKDROP_WIDTH = 960;

    private final HomeActivity screen;
    private final File cache;
    private final int posterWidth, posterHeight, thumbWidth, thumbHeight, qrSize;
    private final ThreadPoolExecutor pool =
            new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    // Guarded by `busy`.
    private final Set<String> busy = new HashSet<>();

    Images(HomeActivity screen, float dp) {
        this.screen = screen;
        this.cache = new File(screen.getCacheDir(), "img");
        // A home card and an episode row's thumbnail (`bloodstremio.core`), in pixels.
        this.posterWidth = Math.round(124 * dp);
        this.posterHeight = Math.round(186 * dp);
        this.thumbWidth = Math.round(82 * dp);
        this.thumbHeight = Math.round(46 * dp);
        this.qrSize = Math.round(200 * dp);
        pool.execute(this::trim);
    }

    void want(byte[][] urls, boolean[] wide) {
        pool.getQueue().clear();
        for (int i = 0; i < urls.length; i++) {
            String url = urls[i] == null ? null : Stremio.text(urls[i]);
            boolean backdrop = wide[i];
            if (url != null) pool.execute(() -> load(url, backdrop));
        }
    }

    void close() {
        pool.shutdownNow();
    }

    private void load(String url, boolean backdrop) {
        synchronized (busy) {
            if (!busy.add(url)) return;
        }
        Bitmap bitmap = null;
        try {
            if (url.startsWith("txt:")) {
                bitmap = text(url);
            } else if (url.startsWith("qr:")) {
                bitmap = qr(url.substring(3));
            } else {
                boolean thumb = url.endsWith("#thumb"), qr = url.endsWith("#qr");
                int width = backdrop ? BACKDROP_WIDTH : thumb ? thumbWidth : qr ? qrSize : posterWidth;
                int height = backdrop ? 0 : thumb ? thumbHeight : qr ? qrSize : posterHeight;
                // TMDB serves originals of several megabytes; the TV needs far less.
                String from = backdrop ? url.replace("image.tmdb.org/t/p/original/", "image.tmdb.org/t/p/w1280/")
                        : url.replace("image.tmdb.org/t/p/w600_and_h900_bestv2/", "image.tmdb.org/t/p/w342/");
                if (thumb || qr) from = from.substring(0, from.lastIndexOf('#'));
                // Cached as the pixels drawn: decoding a JPEG again costs this TV 70-200 ms.
                File f = new File(cache, Http.name((backdrop ? "b" : (thumb ? "t" : "p") + width + "x" + height) + from));
                if (f.exists()) {
                    bitmap = readPixels(f);
                } else {
                    bitmap = decode(Http.get(from, 8 << 20), width, height);
                    if (bitmap != null) writePixels(f, bitmap);
                }
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Reported as failed below; the placeholder stays.
        } finally {
            synchronized (busy) {
                busy.remove(url);
            }
        }
        screen.deliverImage(Stremio.bytes(url), bitmap);
    }

    /** The pairing code. Never cached to disk: it carries the pairing secret. */
    private Bitmap qr(String content) {
        try {
            BitMatrix m = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, qrSize, qrSize,
                    Collections.singletonMap(EncodeHintType.MARGIN, 1));
            int[] pixels = new int[m.getWidth() * m.getHeight()];
            for (int y = 0; y < m.getHeight(); y++) {
                for (int x = 0; x < m.getWidth(); x++) pixels[y * m.getWidth() + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            }
            return Bitmap.createBitmap(pixels, m.getWidth(), m.getHeight(), Bitmap.Config.RGB_565);
        } catch (WriterException e) {
            return null;
        }
    }

    /**
     * A line of text with colour emoji (flags), drawn by Android: {@code txt:width:height:size:rgba:line}
     * in dp, the colour as Blood's RGBA number.
     */
    private Bitmap text(String url) {
        String[] p = url.split(":", 6);
        if (p.length != 6) return null;
        float dp = screen.getResources().getDisplayMetrics().density;
        int w = Math.round(Integer.parseInt(p[1]) * dp), h = Math.round(Integer.parseInt(p[2]) * dp);
        // An addon's poster may pose as such a line; the screen's own are far smaller.
        if (w > 4096 || h > 256) return null;
        long rgba = Long.parseLong(p[4]);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        paint.setTextSize(Integer.parseInt(p[3]) * dp);
        paint.setColor(Color.argb((int) rgba & 255, (int) (rgba >> 24) & 255, (int) (rgba >> 16) & 255, (int) (rgba >> 8) & 255));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Paint.FontMetrics fm = paint.getFontMetrics();
        Canvas canvas = new Canvas(b);
        if (p[3].equals("0")) {
            if (p[5].equals("gear")) gear(canvas, paint, dp);
            else if (p[5].equals("search")) magnifier(canvas, paint, dp);
            else eye(canvas, paint, dp);
            return b;
        }
        float baseline = (h - fm.ascent - fm.descent) / 2;
        if (p[2].equals("20") && p[3].equals("16")) {
            // One cached texture per flag group. Each pair of regional indicators occupies four UTF-16 units.
            for (int i = 0; i + 4 <= p[5].length(); i += 4)
                canvas.drawText(p[5], i, i + 4, (i / 4) * 22 * dp, baseline, paint);
        } else canvas.drawText(p[5], 0, baseline, paint);
        return b;
    }

    /** A gear in an 18 by 18 dp box. */
    private static void gear(Canvas canvas, Paint paint, float dp) {
        canvas.scale(dp, dp);
        for (int i = 0; i < 8; i++) {
            canvas.save();
            canvas.rotate(45 * i, 9, 9);
            canvas.drawRoundRect(7.2f, .8f, 10.8f, 5, 1, 1, paint);
            canvas.restore();
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3.2f);
        canvas.drawCircle(9, 9, 5, paint);
    }

    /** A magnifying glass in an 18 by 18 dp box. */
    private static void magnifier(Canvas canvas, Paint paint, float dp) {
        canvas.scale(dp, dp);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.2f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawCircle(7.5f, 7.5f, 5.5f, paint);
        canvas.drawLine(11.8f, 11.8f, 16, 16, paint);
    }

    /** An open eye in a 16 by 12 dp box. */
    private static void eye(Canvas canvas, Paint paint, float dp) {
        canvas.scale(dp, dp);
        Path almond = new Path();
        almond.moveTo(1, 6);
        almond.quadTo(8, -2.5f, 15, 6);
        almond.quadTo(8, 14.5f, 1, 6);
        almond.close();
        canvas.drawCircle(8, 6, 2.4f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.4f);
        paint.setStrokeJoin(Paint.Join.ROUND);
        canvas.drawPath(almond, paint);
    }

    /** The image scaled down to just cover `width` by `height`; a height of 0 asks for the width only. */
    private Bitmap decode(byte[] data, int width, int height) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        float scale = Math.max((float) width / o.outWidth, (float) height / o.outHeight);
        o.inJustDecodeBounds = false;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        o.inSampleSize = 1;
        if (scale < 1) {
            while (o.inSampleSize * 2 <= 1 / scale) o.inSampleSize *= 2;
            o.inScaled = true;
            o.inDensity = o.outWidth / o.inSampleSize;
            o.inTargetDensity = Math.max(1, Math.round(o.outWidth * scale));
        }
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        // PNGs may still come out as ARGB_8888.
        if (b == null || b.getConfig() == Bitmap.Config.RGB_565) return b;
        Bitmap opaque = b.copy(Bitmap.Config.RGB_565, false);
        b.recycle();
        return opaque;
    }

    // A cache file: the RGB_565 pixels, then width and height as 16-bit. The pixels come first
    // because Android 9 corrupts the heap copying to or from a heap buffer at a non-zero position.
    private static void writePixels(File f, Bitmap b) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(b.getByteCount() + 4);
        b.copyPixelsToBuffer(data);
        data.putShort((short) b.getWidth()).putShort((short) b.getHeight());
        Http.write(f, data.array());
    }

    private static Bitmap readPixels(File f) throws IOException {
        ByteBuffer data = ByteBuffer.wrap(Http.read(f));
        int n = data.limit() - 4;
        int w = n < 0 ? 0 : data.getShort(n) & 0xffff, h = n < 0 ? 0 : data.getShort(n + 2) & 0xffff;
        Bitmap b = w == 0 || h == 0 ? null : Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        if (b == null || b.getByteCount() != n) {
            f.delete();
            return null;
        }
        b.copyPixelsFromBuffer(data);
        return b;
    }

    private void trim() {
        File[] files = cache.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= CACHE_BYTES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File f : files) {
            if (total <= CACHE_BYTES / 2) return;
            total -= f.length();
            f.delete();
        }
    }
}
