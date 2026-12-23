package app.bloodstremio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Draws a block the brain describes (boxes, pictures, text in dp) and reports taps and holds in dp. */
final class PaneView extends View {
    interface Taps {
        void tap(String type, String block, float x, float y);
    }

    private static final class Item {
        String kind, url;
        float x, y, w, h, r;
        int color, end;
        StaticLayout text;
    }

    private final float dp;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Pictures pictures;
    private final GestureDetector touch;
    private List<Item> items = new ArrayList<>();
    private float width, height;
    private String id = "", drawn = "";

    PaneView(Context context, Pictures pictures, Taps taps) {
        super(context);
        this.dp = context.getResources().getDisplayMetrics().density;
        this.pictures = pictures;
        this.touch = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override public boolean onSingleTapUp(MotionEvent e) {
                performClick();
                taps.tap("tap", id, e.getX() / dp, e.getY() / dp);
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                taps.tap("hold", id, e.getX() / dp, e.getY() / dp);
            }
        });
    }

    void set(JSONObject block) {
        String next = block.toString();
        if (next.equals(drawn)) return;
        drawn = next;
        id = block.optString("id");
        float wide = (float) block.optDouble("width", 0), tall = (float) block.optDouble("height", 0);
        List<Item> made = new ArrayList<>();
        JSONArray all = block.optJSONArray("items");
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o == null) continue;
            Item item = new Item();
            item.kind = o.optString("k");
            item.x = (float) o.optDouble("x") * dp;
            item.y = (float) o.optDouble("y") * dp;
            item.w = (float) o.optDouble("w") * dp;
            item.h = (float) o.optDouble("h") * dp;
            item.r = (float) o.optDouble("r") * dp;
            item.url = o.optString("u");
            item.color = argb(o.optLong("c"));
            item.end = argb(o.optLong("e"));
            if (item.kind.equals("txt")) item.text = layout(o, Math.max(1, Math.round(item.w)), item.color);
            made.add(item);
        }
        items = made;
        if (wide != width || tall != height) {
            width = wide;
            height = tall;
            requestLayout();
        }
        invalidate();
    }

    /** Blood's colours are RGBA. */
    private static int argb(long rgba) {
        return (int) (((rgba & 255) << 24) | (rgba >>> 8));
    }

    private StaticLayout layout(JSONObject o, int width, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        // Lines are placed in dp, so the system's font size does not push them into each other.
        p.setTextSize((float) o.optDouble("s") * dp);
        p.setTypeface(o.optInt("wt") > 0 ? Typeface.create(Typeface.DEFAULT, 600, false) : Typeface.DEFAULT);
        String text = o.optString("t");
        int align = o.optInt("a");
        return StaticLayout.Builder.obtain(text, 0, text.length(), p, width)
                .setAlignment(align == 1 ? Layout.Alignment.ALIGN_CENTER
                        : align == 2 ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(Math.max(1, o.optInt("n", 1))).setEllipsize(TextUtils.TruncateAt.END).build();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(width > 0 ? Math.round(width * dp) : MeasureSpec.getSize(widthSpec), Math.round(height * dp));
    }

    @Override protected void onDraw(Canvas canvas) {
        RectF rect = new RectF();
        // Only what is on screen is drawn, so only its pictures are fetched.
        Rect seen = new Rect();
        if (!getLocalVisibleRect(seen)) return;
        for (Item item : items) {
            float bottom = item.y + (item.text != null ? item.text.getHeight() : item.h);
            if (bottom < seen.top || item.y > seen.bottom || item.x + item.w < seen.left || item.x > seen.right) continue;
            rect.set(item.x, item.y, item.x + item.w, item.y + item.h);
            switch (item.kind) {
                case "box":
                    paint.setColor(item.end == 0 ? item.color : 0xFF000000);
                    paint.setShader(item.end == 0 ? null : new LinearGradient(0, rect.top, 0, rect.bottom,
                            item.color, item.end, Shader.TileMode.CLAMP));
                    canvas.drawRoundRect(rect, item.r, item.r, paint);
                    paint.setShader(null);
                    break;
                case "img":
                    Bitmap b = pictures.get(item.url, Math.round(item.w), this);
                    if (b == null) break;
                    // Cover the box, keeping the picture's shape.
                    float scale = Math.max(item.w / b.getWidth(), item.h / b.getHeight());
                    Matrix m = new Matrix();
                    m.setScale(scale, scale);
                    m.postTranslate(item.x + (item.w - b.getWidth() * scale) / 2, item.y + (item.h - b.getHeight() * scale) / 2);
                    BitmapShader shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    shader.setLocalMatrix(m);
                    paint.setColor(0xFF000000);
                    paint.setShader(shader);
                    canvas.drawRoundRect(rect, item.r, item.r, paint);
                    paint.setShader(null);
                    break;
                case "eye":
                    eye(canvas, item);
                    break;
                case "txt":
                    canvas.save();
                    canvas.translate(item.x, item.y);
                    item.text.draw(canvas);
                    canvas.restore();
                    break;
                default:
                    break;
            }
        }
    }

    /** The TV's watched mark, an open eye in a 16 by 12 dp box. */
    private void eye(Canvas canvas, Item item) {
        canvas.save();
        canvas.translate(item.x, item.y);
        canvas.scale(dp, dp);
        Path almond = new Path();
        almond.moveTo(1, 6);
        almond.quadTo(8, -2.5f, 15, 6);
        almond.quadTo(8, 14.5f, 1, 6);
        almond.close();
        paint.setColor(item.color);
        canvas.drawCircle(8, 6, 2.4f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.4f);
        paint.setStrokeJoin(Paint.Join.ROUND);
        canvas.drawPath(almond, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.restore();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        return touch.onTouchEvent(e);
    }

    @Override public boolean performClick() {
        return super.performClick();
    }
}
