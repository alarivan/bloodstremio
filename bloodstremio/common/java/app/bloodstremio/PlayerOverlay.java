package app.bloodstremio;

import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Player chrome: the controls, the subtitle and audio panel on the left, and the skip or next-episode
 * button. Drawn in units of 1.4 px on the 1080p TV (70% of the browse screens' 960×540).
 */
final class PlayerOverlay extends View {
    /** Focusable things; the buttons are numbered left to right. */
    static final int SUBS = 0, AUDIO = 1, SETTINGS = 2, PREVIOUS = 3, PLAY = 4, NEXT = 5, ACTION = 6, SEEK = 7;
    /** The panel's settings tab, next to the two track types. */
    static final int OPTIONS = -100;
    /** What a finger can also land on: the hand-over to the TV, leaving, nothing, and a panel row or tab. */
    static final int CAST = 8, CLOSE = 9, NONE = -1, TAB = 20, PANEL_ROW = 100;

    /** A phone's taps and drags, as the buttons they land on. */
    interface Touch {
        void press(int what, float across);
        void seek(float fraction);
    }
    private static final int[] TABS = {C.TRACK_TYPE_TEXT, C.TRACK_TYPE_AUDIO, OPTIONS};
    private static final float MARGIN = 57, PANEL = 340, ROW = 56;
    private static final int WHITE = 0xfff5f5f7, BG = 0xff0e0e11, DIM = 0xffb9b9c3, FAINT = 0xff94949e;
    private static final Pattern EPISODE = Pattern.compile("^(.*) (S\\d+E\\d+.*)$");
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Path triangle = new Path();
    private final Theme theme;
    private final PlayerPrefs prefs;
    private final LinearGradient played, edge;
    private LinearGradient scrim;
    /** A phone is held close: fewer, larger units, and no D-pad cursor. */
    private final boolean fingers;
    private float W = 960 / .7f, H = 540 / .7f, BASE = H - 14;
    private float downX, downY, lastY;
    private boolean sliding, scrolling;
    /** Set on a phone. */
    Touch touch;
    /** The paired TV to hand playback to; empty: none. */
    String cast = "";
    private final Runnable timeout = this::hide;
    private final List<Choice> choices = new ArrayList<>();
    private String title = "", episode = "", minutes = "", times = "";
    private String subtitles = "Off", audio = "Audio", message;
    /** Why the video will not play: stays, whatever else comes and goes. */
    private String failure;
    /** Watch on TV's note: stays over the picture until the wait ends, controls or not. */
    private String waiting;
    /** The skip button ("Skip intro"), or with `upNext` the next episode's offer. null: none. */
    private String action, upNext;
    private boolean series, previous, next, playing, visible, panel, touched, counting;
    private int focus = PLAY, lastButton = PLAY, pickedType, at;
    private float fraction, buffered, scroll, scrollFrom, scrollTo;
    private long barTime, focusTime, panelTime, actionTime, scrollTime, countEnd, countLeft, countTotal;

    /** Told whenever the controls, panel or button appear or leave, so subtitles can move out of the way. */
    Runnable changed = () -> {};

    PlayerOverlay(Context context, PlayerPrefs prefs) {
        super(context);
        this.prefs = prefs;
        theme = new Theme(context);
        fingers = touched(context);
        if (fingers) H = 480;
        size(16f / 9);
        played = new LinearGradient(0, 0, 1, 0, theme.accent, theme.bright, Shader.TileMode.CLAMP);
        edge = new LinearGradient(PANEL, 0, PANEL + 30, 0, 0x88000000, 0, Shader.TileMode.CLAMP);
    }

    /** Whether the screen is worked by touch. Some TVs, emulated ones among them, claim a touchscreen. */
    static boolean touched(Context context) {
        return context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
                && context.getSystemService(UiModeManager.class).getCurrentModeType() != Configuration.UI_MODE_TYPE_TELEVISION;
    }

    /** The middle of the transport buttons: the screen's, unless the pills on the left reach it. */
    private float middle() { return Math.max(W / 2, MARGIN + 398); }

    /** Too narrow for the skip button and the time left side by side with the transport. */
    private boolean narrow() { return W < 1000; }

    private float actionX() { return W - MARGIN - (narrow() ? 88 : 200); }

    private void size(float aspect) {
        W = H * aspect;
        BASE = H - 14;
        scrim = new LinearGradient(0, H - 340, 0, H, 0, 0xe6000000, Shader.TileMode.CLAMP);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (h > 0) size((float) w / h);
    }

    void reset(String name, boolean isSeries) {
        removeCallbacks(timeout);
        visible = panel = previous = next = false;
        action = upNext = message = failure = waiting = null;
        barTime = panelTime = 0;
        Matcher match = EPISODE.matcher(name);
        boolean tagged = match.matches();
        title = tagged ? match.group(1) : name;
        episode = tagged ? match.group(2) : "";
        series = tagged || isSeries;
        changed.run();
        invalidate();
    }

    void position(Player player, long duration, boolean hasPrevious, boolean hasNext, String label) {
        previous = hasPrevious;
        next = hasNext;
        if (label != null) episode = label;
        // A finger on the bar shows where it will land.
        if (!visible || sliding) return;
        long pos = player.getCurrentPosition();
        fraction = duration > 0 ? Math.min(1, (float) pos / duration) : 0;
        buffered = duration > 0 ? Math.min(1, (float) player.getBufferedPosition() / duration) : 0;
        times = duration > 0 ? clock(pos) + "   /   " + clock(duration) : clock(pos);
        // Rounded up: "0 min left" only at the end.
        minutes = duration > 0 ? (Math.max(0, duration - pos) + 59_999) / 60_000 + " min left" : "";
        invalidate();
    }

    /** Shows the skip button (`label`) or the next episode's offer (`label` and `nextName`); null removes it. */
    void action(String label, String nextName) {
        if (java.util.Objects.equals(action, label) && java.util.Objects.equals(upNext, nextName)) return;
        boolean appeared = label != null && action == null;
        action = label;
        upNext = nextName;
        if (appeared) {
            actionTime = now();
            // Controls that came up by themselves must not take OK away from the button.
            if (visible && !touched) focus = lastButton = ACTION;
        } else if (label == null) {
            if (focus == ACTION) focus = PLAY;
            if (lastButton == ACTION) lastButton = PLAY;
        }
        changed.run();
        invalidate();
    }

    /** Time left of the next episode's countdown; frozen unless `running`. */
    void countdown(long left, long total, boolean running) {
        countLeft = left;
        countTotal = total;
        counting = running;
        countEnd = now() + left;
        invalidate();
    }

    void message(String say) { message = say; invalidate(); }
    void fail(String why) { failure = why; invalidate(); }
    void waiting(String say) { waiting = say; invalidate(); }
    boolean controls() { return visible; }
    boolean picking() { return panel; }
    /** Whether the arrows have moved the focus since the controls came up. */
    boolean steered() { return visible && touched; }
    int focus() { return focus; }
    int pickedType() { return pickedType; }

    /** The screen row, in pixels, that subtitles must stay above. */
    int subtitleBottom() {
        float top = H;
        if (!panel && visible) top = BASE - 188;
        else if (!panel && action != null) top = BASE - (upNext != null ? 104 : 80);
        return Math.round(top * getHeight() / H);
    }

    /** The screen column, in pixels, that subtitles must stay right of. */
    int subtitleLeft() {
        return panel ? Math.round((PANEL + 16) * getWidth() / W) : 0;
    }

    void hide() {
        removeCallbacks(timeout);
        if (visible) barTime = now();
        visible = false;
        changed.run();
        invalidate();
    }

    /** `from`: what gets the focus if the controls were not up already. */
    void show(boolean play, int from) {
        message = null;
        playing = play;
        if (!visible) {
            barTime = focusTime = now();
            visible = true;
            touched = false;
            focus = from;
            lastButton = from == SEEK ? PLAY : from;
            if (action != null) focus = lastButton = ACTION;
            changed.run();
        }
        refresh();
    }

    /** Play was pressed and the video is moving: out of the way, unless something else is done first. */
    void leave() {
        if (!visible || panel || sliding) return;
        removeCallbacks(timeout);
        postDelayed(timeout, 500);
    }

    void refresh() {
        removeCallbacks(timeout);
        if (visible && playing && !panel && !sliding) postDelayed(timeout, 6000);
        invalidate();
    }

    private boolean enabled(int button) {
        if (button == PREVIOUS) return series && previous;
        if (button == NEXT) return series && next;
        return button != ACTION || action != null;
    }

    /** Left and right loop around the buttons. */
    void navigate(int by) {
        int target = focus;
        do target = Math.floorMod(target + by, ACTION + 1); while (!enabled(target));
        setFocus(target);
    }

    void seekFocus(boolean seek) { setFocus(seek ? SEEK : enabled(lastButton) ? lastButton : PLAY); }

    private void setFocus(int target) {
        touched = true;
        focus = target;
        if (target != SEEK) lastButton = target;
        focusTime = now();
        refresh();
    }

    private static final class Choice {
        final Tracks.Group group;
        final int index;
        final String name, detail;
        final boolean selected;
        /** The setting an {@link #OPTIONS} row changes to its `index`th value; null on a track. */
        String setting;
        Choice(Tracks.Group group, int index, String name, String detail, boolean selected) {
            this.group = group;
            this.index = index;
            this.name = name;
            this.detail = detail;
            this.selected = selected;
        }
    }

    void tracks(Tracks tracks) {
        subtitles = "Off";
        audio = "Audio";
        for (Tracks.Group group : tracks.getGroups()) {
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSelected(i)) continue;
                if (group.getType() == C.TRACK_TYPE_TEXT) subtitles = language(group.getTrackFormat(i), i);
                if (group.getType() == C.TRACK_TYPE_AUDIO) audio = language(group.getTrackFormat(i), i);
            }
        }
        invalidate();
    }

    void closePicker() {
        panel = false;
        panelTime = now();
        changed.run();
        refresh();
    }

    /** Left and right go round the panel's tabs. */
    void turn(Player player, int by) {
        int tab = pickedType == C.TRACK_TYPE_TEXT ? 0 : pickedType == C.TRACK_TYPE_AUDIO ? 1 : 2;
        pick(player, TABS[Math.floorMod(tab + by, TABS.length)]);
    }

    private void options(String setting, String[] names) {
        for (int i = 0; i < names.length; i++) {
            Choice c = new Choice(null, i, names[i], "", false);
            c.setting = setting;
            choices.add(c);
        }
    }

    /** The setting and value under the cursor, or null on a track. */
    String[] option() {
        if (pickedType != OPTIONS) return null;
        Choice c = choices.get(at);
        String[] values = c.setting.equals("sub_size") ? PlayerPrefs.SIZES : PlayerPrefs.STYLES;
        return new String[] {c.setting, values[c.index]};
    }

    void pick(Player player, int type) {
        if (panel && pickedType == type) { closePicker(); return; }
        if (!panel) panelTime = now();
        panel = true;
        pickedType = type;
        choices.clear();
        at = 0;
        boolean off = player.getTrackSelectionParameters().disabledTrackTypes.contains(type);
        Tracks tracks = player.getCurrentTracks();
        if (type == OPTIONS) {
            options("sub_size", PlayerPrefs.SIZE_NAMES);
            options("sub_style", PlayerPrefs.STYLE_NAMES);
            at = prefs.size();
        }
        if (type == C.TRACK_TYPE_TEXT) choices.add(new Choice(null, 0, "Off", "", off || !tracks.isTypeSelected(type)));
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != type) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                Format f = group.getTrackFormat(i);
                boolean selected = !off && group.isTrackSelected(i);
                if (selected) at = choices.size();
                String name = language(f, choices.size());
                String detail = f.label == null || f.label.equalsIgnoreCase(name) ? "" : f.label;
                if (f.channelCount > 0) detail = join(detail, f.channelCount > 2 ? (f.channelCount - 1) + ".1" : f.channelCount + ".0");
                // Media3 turns text subtitles into its own cues and keeps the file's format in `codecs`.
                String mime = MimeTypes.APPLICATION_MEDIA3_CUES.equals(f.sampleMimeType) ? f.codecs : f.sampleMimeType;
                if (mime != null) detail = join(detail, codec(mime));
                choices.add(new Choice(group, i, name, detail, selected));
            }
        }
        scroll = scrollFrom = scrollTo = targetScroll();
        changed.run();
        refresh();
    }

    private float targetScroll() {
        float height = H - 52 - 76;
        return Math.max(0, Math.min(choices.size() * ROW - height, Math.min(at, choices.size() - 1) * ROW - (height - ROW) / 2));
    }

    void move(int by) {
        at = Math.max(0, Math.min(choices.size() - 1, at + by));
        scrollFrom = scroll;
        scrollTo = targetScroll();
        scrollTime = now();
        invalidate();
    }

    /**
     * Selects the track under the cursor and closes the panel. Returns what to remember:
     * {@link PlayerPrefs#OFF}, or language, a tab, and label; null when there was nothing to select.
     */
    String choose(Player player) {
        if (at >= choices.size()) return null;
        Choice c = choices.get(at);
        TrackSelectionParameters.Builder params = player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(pickedType, c.group == null).clearOverridesOfType(pickedType);
        String chosen = PlayerPrefs.OFF;
        if (c.group != null) {
            params.addOverride(new TrackSelectionOverride(c.group.getMediaTrackGroup(), c.index));
            Format f = c.group.getTrackFormat(c.index);
            chosen = (f.language == null ? "" : f.language) + "\t" + (f.label == null ? "" : f.label);
        }
        player.setTrackSelectionParameters(params.build());
        closePicker();
        return chosen;
    }

    private static String join(String a, String b) { return a.isEmpty() ? b : a + "  ·  " + b; }
    private static String language(Format f, int i) {
        if (f.language == null || "und".equals(f.language)) return f.label != null ? f.label : "Track " + (i + 1);
        String name = Locale.forLanguageTag(f.language).getDisplayLanguage(Locale.ENGLISH);
        return name.isEmpty() ? f.language : name;
    }

    private static String codec(String mime) {
        switch (mime) {
            case MimeTypes.AUDIO_AAC: return "AAC";
            case MimeTypes.AUDIO_AC3: return "Dolby Digital";
            case MimeTypes.AUDIO_E_AC3: case MimeTypes.AUDIO_E_AC3_JOC: return "Dolby Digital+";
            case MimeTypes.AUDIO_TRUEHD: return "TrueHD";
            case MimeTypes.APPLICATION_SUBRIP: return "SRT";
            case MimeTypes.TEXT_SSA: return "ASS";
            case MimeTypes.TEXT_VTT: case MimeTypes.APPLICATION_MP4VTT: return "VTT";
            case MimeTypes.APPLICATION_TX3G: return "MP4 text";
            default: return mime.substring(mime.indexOf('/') + 1).replace("vnd.", "").replace("x-", "").toUpperCase(Locale.ROOT);
        }
    }

    private static String clock(long ms) {
        long s = ms / 1000;
        return s < 3600 ? String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    private static long now() { return SystemClock.uptimeMillis(); }
    private float ease(long start, int duration) {
        float t = Math.min(1, (float) (now() - start) / duration);
        if (t < 1) postInvalidateOnAnimation();
        return 1 - (1 - t) * (1 - t);
    }

    @Override protected void onDraw(Canvas c) {
        c.scale(getWidth() / W, getHeight() / H);
        if (fingers && visible && !panel) {
            rect(c, MARGIN - 12, 20, 48, 48, 24, 0x66000000);
            chevron(c, MARGIN + 12, 44, WHITE);
            if (!cast.isEmpty()) {
                rect(c, W - MARGIN - 220, 22, 220, 44, 22, 0x99000000);
                label(c, "Watch on " + cast, W - MARGIN - 110, 35, 14, WHITE, Paint.Align.CENTER, 190);
            }
        }
        if (!panel) {
            float alpha = visible ? ease(barTime, 180) : 1 - ease(barTime, 140);
            if (alpha > 0) {
                c.save();
                c.translate(0, (1 - alpha) * 16);
                if (alpha < 1) c.saveLayerAlpha(0, H - 340, W, H, (int) (255 * alpha));
                drawBar(c);
                if (alpha < 1) c.restore();
                c.restore();
            }
            if (action != null && !visible) drawAction(c);
        }
        float slide = panel ? ease(panelTime, 220) : 1 - ease(panelTime, 160);
        if (slide > 0) {
            c.save();
            c.translate((slide - 1) * (PANEL + 30), 0);
            drawPanel(c);
            c.restore();
        }
        String say = waiting != null ? waiting : message != null ? message : failure;
        if (say != null) {
            String[] lines = say.split("\n");
            float tall = 32 + lines.length * 21, top = (H - tall) / 2;
            rect(c, W / 2 - 300, top, 600, tall, 12, 0xf0141419);
            for (int i = 0; i < lines.length; i++) label(c, lines[i], W / 2, top + 14 + i * 21, 16, WHITE, Paint.Align.CENTER, 560);
        }
    }

    private void drawBar(Canvas c) {
        shade(c, scrim, 0, H - 340, W, H);
        float y = BASE - 175, cy = BASE - 106, right = W - MARGIN, wide = W - 2 * MARGIN;
        if (!playing) pause(c, MARGIN + 9, y + 15, WHITE);
        label(c, title, playing ? MARGIN : MARGIN + 30, y, 24, WHITE, Paint.Align.LEFT, 900);
        label(c, episode, MARGIN, y + 31, 14, DIM, Paint.Align.LEFT, 900);
        label(c, times, right, y + 28, 16, WHITE, Paint.Align.RIGHT, 340);
        boolean seek = focus == SEEK;
        float h = seek ? 8 : 4;
        rect(c, MARGIN, cy - h / 2, wide, h, h / 2, 0x3dffffff);
        rect(c, MARGIN, cy - h / 2, wide * buffered, h, h / 2, 0x4dffffff);
        line(c, MARGIN, cy - h / 2, wide * fraction, h);
        circle(c, MARGIN + wide * fraction, cy, seek ? 11 : 6, WHITE);
        button(c, SUBS, MARGIN + 61, 122, 36, subtitles);
        button(c, AUDIO, MARGIN + 194, 124, 36, audio);
        button(c, SETTINGS, MARGIN + 284, 36, 36, "");
        if (series) button(c, PREVIOUS, middle() - 64, 42, 42, "");
        button(c, PLAY, middle(), 54, 54, "");
        if (series) button(c, NEXT, middle() + 64, 42, 42, "");
        if (action != null) button(c, ACTION, actionX(), 176, 36, action);
        if (action == null || !narrow()) label(c, minutes, right, BASE - 62, 14, WHITE, Paint.Align.RIGHT, 100);
    }

    private void button(Canvas c, int id, float x, float w, float h, String name) {
        c.save();
        c.translate(x, BASE - 53);
        boolean selected = id == focus && !fingers, enabled = enabled(id);
        if (selected) {
            float scale = 1 + .08f * ease(focusTime, 120);
            c.scale(scale, scale);
        }
        int ink = selected ? BG : enabled ? WHITE : 0x4dffffff;
        rect(c, -w / 2, -h / 2, w, h, h / 2, selected ? WHITE : enabled ? 0x1fffffff : 0x09ffffff);
        if (id == PLAY) {
            if (playing) pause(c, 0, 0, ink); else play(c, 1, 0, 10, ink);
        } else if (id == NEXT || id == PREVIOUS) {
            if (id == PREVIOUS) c.scale(-1, 1);
            play(c, -2, 0, 6, ink);
            rect(c, 5, -6, 2, 12, 1, ink);
        } else if (id == SETTINGS) {
            gear(c, 0, 0, ink);
        } else if (id == ACTION) {
            boolean countdown = upNext != null;
            label(c, countdown ? name + "  ·  " + seconds() : name, 0, -9, 13, ink, Paint.Align.CENTER, w - 20);
            if (countdown) line(c, -w / 2 + 18, h / 2 - 6, (w - 36) * remaining(), 2);
        } else {
            // Icon, choice and, with a D-pad, the arrow that opens it: centred in the pill together.
            float mark = id == SUBS ? 15 : 10, arrow = fingers ? 0 : 16, room = w - 24 - mark - 7 - arrow;
            paint.setTypeface(MEDIUM);
            paint.setTextSize(13);
            float words = Math.min(room, paint.measureText(name));
            float left = -(mark + 7 + words + arrow) / 2;
            if (id == SUBS) {
                rect(c, left, -6, mark, 12, 2, ink);
                label(c, "CC", left + mark / 2, -5, 8, selected ? WHITE : BG, Paint.Align.CENTER, mark);
            } else label(c, "♪", left + mark / 2, -11, 17, ink, Paint.Align.CENTER, 18);
            label(c, name, left + mark + 7 + words / 2, -9, 13, ink, Paint.Align.CENTER, room);
            if (!fingers) label(c, id == SUBS ? "▲" : "▼", -left - 4.5f, -6, 9, ink, Paint.Align.CENTER, 14);
        }
        c.restore();
    }

    private void chevron(Canvas c, float x, float y, int color) {
        triangle.rewind();
        triangle.moveTo(x + 3, y - 9);
        triangle.lineTo(x - 6, y);
        triangle.lineTo(x + 3, y + 9);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        c.drawPath(triangle, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void gear(Canvas c, float x, float y, int color) {
        for (int i = 0; i < 8; i++) {
            c.save();
            c.rotate(45 * i, x, y);
            rect(c, x - 2, y - 10, 4, 5, 1, color);
            c.restore();
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3.5f);
        circle(c, x, y, 5.5f, color);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Share of the countdown still to run. The bar moves about a pixel a redraw at 30 a second. */
    private float remaining() {
        if (counting) postInvalidateDelayed(32);
        long left = counting ? Math.max(0, countEnd - now()) : countLeft;
        return countTotal > 0 ? (float) left / countTotal : 0;
    }

    private String seconds() { return (int) Math.ceil(remaining() * countTotal / 1000) + " s"; }

    /** The button on its own, bottom right, while the controls are away: OK presses it. */
    private void drawAction(Canvas c) {
        float t = ease(actionTime, 200);
        float w = upNext != null ? 360 : 190, h = upNext != null ? 80 : 48;
        c.save();
        c.translate(W - MARGIN - w + (1 - t) * 24, BASE - 14 - h);
        if (t < 1) c.saveLayerAlpha(-10, -10, w + 10, h + 10, (int) (255 * t));
        rect(c, 0, 0, w, h, upNext != null ? 16 : h / 2, 0x3dffffff);
        rect(c, 1, 1, w - 2, h - 2, upNext != null ? 15 : h / 2 - 1, 0xf2141419);
        if (upNext == null) {
            label(c, action, 22, 14, 16, WHITE, Paint.Align.LEFT, w - 80);
            if (!fingers) {
                rect(c, w - 52, 11, 40, 26, 13, WHITE);
                label(c, "OK", w - 32, 16, 13, BG, Paint.Align.CENTER, 30);
            }
        } else {
            circle(c, 38, 36, 22, theme.accent);
            play(c, 39, 36, 8, theme.ink);
            label(c, upNext, 72, 11, 15, WHITE, Paint.Align.LEFT, w - 86);
            label(c, "Next in " + seconds(), 72, 34, 13, WHITE, Paint.Align.LEFT, 120);
            label(c, fingers ? "Back cancels" : "OK play  ·  Back cancel", w - 14, 34, 12.5f, DIM, Paint.Align.RIGHT, 180);
            rect(c, 72, 62, w - 90, 3, 1.5f, 0x3dffffff);
            line(c, 72, 62, (w - 90) * remaining(), 3);
        }
        if (t < 1) c.restore();
        c.restore();
    }

    private void drawPanel(Canvas c) {
        shade(c, edge, PANEL, 0, PANEL + 30, H);
        rect(c, 0, 0, PANEL, H, 0, 0xf5141419);
        boolean sub = pickedType == C.TRACK_TYPE_TEXT, sound = pickedType == C.TRACK_TYPE_AUDIO, set = pickedType == OPTIONS;
        rect(c, sub ? 16 : sound ? 113 : 192, 24, sub ? 94 : sound ? 76 : 40, 34, 17, theme.fill);
        label(c, "Subtitles", 63, 31, 15, sub ? WHITE : DIM, Paint.Align.CENTER, 90);
        label(c, "Audio", 151, 31, 15, sound ? WHITE : DIM, Paint.Align.CENTER, 74);
        gear(c, 212, 41, set ? WHITE : DIM);
        if (!fingers) label(c, "◀  ▶", PANEL - 20, 34, 11, DIM, Paint.Align.RIGHT, 55);
        label(c, fingers ? "Tap outside to close" : "OK  select      ·      Back  close", 30, H - 34, 12, FAINT, Paint.Align.LEFT, 280);
        float bottom = H - 52;
        c.save();
        c.clipRect(0, 68, PANEL, bottom);
        if (set) {
            label(c, "Subtitle size", 31, 76, 12.5f, FAINT, Paint.Align.LEFT, 270);
            label(c, "Subtitle style", 31, 100 + PlayerPrefs.SIZES.length * ROW + 10, 12.5f, FAINT, Paint.Align.LEFT, 270);
        }
        if (choices.isEmpty()) label(c, "No audio tracks", 30, 90, 15, DIM, Paint.Align.LEFT, 270);
        scroll = scrollFrom + (scrollTo - scrollFrom) * ease(scrollTime, 180);
        for (int i = 0; i < choices.size(); i++) {
            // Settings have a heading above each group.
            float y = (set ? i < PlayerPrefs.SIZES.length ? 100 : 132 : 76) + i * ROW - scroll;
            if (y > bottom) break;
            if (y < 12) continue;
            Choice choice = choices.get(i);
            if (i == at && !fingers) cursor(c, y);
            label(c, choice.name, 31, y + (choice.detail.isEmpty() ? 16 : 7), 15, WHITE, Paint.Align.LEFT, 244);
            label(c, choice.detail, 31, y + 28, 12.5f, FAINT, Paint.Align.LEFT, 244);
            boolean chosen = choice.setting == null ? choice.selected
                    : choice.index == (choice.setting.equals("sub_size") ? prefs.size() : prefs.style());
            if (chosen) circle(c, PANEL - 41, y + 26, 5, theme.accent);
        }
        c.restore();
    }

    /** Where a finger at (x, y), in drawing units, landed. */
    private int at(float x, float y) {
        if (panel) {
            if (x > PANEL) return NONE;
            if (y < 68) return TAB + (x < 111 ? 0 : x < 191 ? 1 : 2);
            boolean set = pickedType == OPTIONS;
            for (int i = 0; i < choices.size(); i++) {
                float top = (set ? i < PlayerPrefs.SIZES.length ? 100 : 132 : 76) + i * ROW - scroll;
                if (y >= top && y < top + ROW) return PANEL_ROW + i;
            }
            return PANEL_ROW + choices.size();
        }
        if (action != null && !visible) {
            float w = upNext != null ? 360 : 190, h = upNext != null ? 80 : 48;
            return x >= W - MARGIN - w && x <= W - MARGIN && y >= BASE - 14 - h && y <= BASE - 14 ? ACTION : NONE;
        }
        if (!visible) return NONE;
        if (x < MARGIN + 60 && y < 84) return CLOSE;
        if (!cast.isEmpty() && x >= W - MARGIN - 220 && y < 80) return CAST;
        if (Math.abs(y - (BASE - 53)) > 34) return NONE;
        if (Math.abs(x - (MARGIN + 61)) <= 63) return SUBS;
        if (Math.abs(x - (MARGIN + 194)) <= 64) return AUDIO;
        if (Math.abs(x - (MARGIN + 284)) <= 26) return SETTINGS;
        if (series && Math.abs(x - (middle() - 64)) <= 30) return enabled(PREVIOUS) ? PREVIOUS : NONE;
        if (Math.abs(x - middle()) <= 34) return PLAY;
        if (series && Math.abs(x - (middle() + 64)) <= 30) return enabled(NEXT) ? NEXT : NONE;
        if (action != null && Math.abs(x - actionX()) <= 90) return ACTION;
        return NONE;
    }

    /** The row a finger chose. False when there is none there. */
    boolean point(int row) {
        if (row < 0 || row >= choices.size()) return false;
        at = row;
        return true;
    }

    private float along(float x) {
        return Math.max(0, Math.min(1, (x - MARGIN) / (W - 2 * MARGIN)));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (touch == null) return false;
        float x = e.getX() * W / getWidth(), y = e.getY() * H / getHeight();
        float slop = ViewConfiguration.get(getContext()).getScaledTouchSlop() * H / getHeight();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = lastY = y;
                scrolling = false;
                sliding = visible && !panel && Math.abs(y - (BASE - 106)) < 30 && x > MARGIN - 24 && x < W - MARGIN + 24;
                refresh();
                break;
            case MotionEvent.ACTION_MOVE:
                if (panel && downX <= PANEL) {
                    scrolling |= Math.abs(y - downY) > slop;
                    if (scrolling) {
                        float most = Math.max(0, choices.size() * ROW + 56 - (H - 128));
                        scroll = scrollFrom = scrollTo = Math.max(0, Math.min(most, scroll - (y - lastY)));
                        invalidate();
                    }
                    lastY = y;
                }
                break;
            case MotionEvent.ACTION_UP:
                if (sliding) {
                    sliding = false;
                    touch.seek(along(x));
                } else if (!scrolling && Math.hypot(x - downX, y - downY) <= slop) {
                    touch.press(at(x, y), x / W);
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                sliding = false;
                refresh();
                return true;
            default:
                break;
        }
        if (sliding) {
            fraction = along(x);
            invalidate();
        }
        return true;
    }

    private void cursor(Canvas c, float y) {
        rect(c, 16, y, PANEL - 32, 52, 12, theme.accent);
        rect(c, 18, y + 2, PANEL - 36, 48, 10, theme.fill);
    }

    private void label(Canvas c, String value, float x, float y, float size, int color, Paint.Align align, float width) {
        if (value == null || value.isEmpty()) return;
        paint.setTypeface(size >= 20 ? Typeface.DEFAULT_BOLD : size >= 13 ? MEDIUM : Typeface.DEFAULT);
        paint.setTextSize(size);
        paint.setTextAlign(align);
        paint.setColor(color);
        if (paint.measureText(value) > width) value = TextUtils.ellipsize(value, paint, width, TextUtils.TruncateAt.END).toString();
        c.drawText(value, x, y + size, paint);
    }

    private void rect(Canvas c, float x, float y, float w, float h, float radius, int color) {
        paint.setColor(color);
        c.drawRoundRect(x, y, x + w, y + h, radius, radius, paint);
    }

    private void circle(Canvas c, float x, float y, float radius, int color) {
        paint.setColor(color);
        c.drawCircle(x, y, radius, paint);
    }

    private void shade(Canvas c, Shader shader, float x, float y, float right, float bottom) {
        paint.setColor(WHITE);
        paint.setShader(shader);
        c.drawRect(x, y, right, bottom, paint);
        paint.setShader(null);
    }

    private void line(Canvas c, float x, float y, float w, float h) {
        if (w <= 0) return;
        c.save();
        c.translate(x, y);
        c.scale(w, 1);
        shade(c, played, 0, 0, 1, h);
        c.restore();
    }

    private void pause(Canvas c, float x, float y, int color) {
        rect(c, x - 7, y - 9, 5, 18, 1, color);
        rect(c, x + 2, y - 9, 5, 18, 1, color);
    }

    private void play(Canvas c, float x, float y, float r, int color) {
        triangle.rewind();
        triangle.moveTo(x - .7f * r, y - r);
        triangle.lineTo(x + r, y);
        triangle.lineTo(x - .7f * r, y + r);
        triangle.close();
        paint.setColor(color);
        c.drawPath(triangle, paint);
    }
}
