package app.bloodstremio.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.util.TypedValue;

import androidx.media3.common.C;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.SubtitleView;

import java.util.Arrays;

/** What the player remembers: how subtitles look, and each show's audio and subtitle choice. */
final class PlayerPrefs {
    static final String OFF = "off";
    static final String[] SIZES = {"small", "medium", "large", "xlarge"};
    static final String[] SIZE_NAMES = {"Small", "Medium", "Large", "Extra large"};
    static final String[] STYLES = {"outline", "shadow", "box"};
    static final String[] STYLE_NAMES = {"Outline", "Drop shadow", "Box"};
    /** Text height as a share of a 1080-line screen. */
    private static final float[] SIZE_SHARE = {.042f, .055f, .068f, .083f};

    private final SharedPreferences saved;
    private final int screenHeight;

    PlayerPrefs(Context context) {
        saved = context.getSharedPreferences("player", Context.MODE_PRIVATE);
        screenHeight = context.getResources().getDisplayMetrics().heightPixels;
    }

    int size() { return index(SIZES, "sub_size", 1); }
    int style() { return index(STYLES, "sub_style", 0); }

    private int index(String[] values, String key, int otherwise) {
        int i = Arrays.asList(values).indexOf(saved.getString(key, ""));
        return i < 0 ? otherwise : i;
    }

    /** False when `value` is none of the sizes. */
    boolean setSize(String value) { return set(SIZES, "sub_size", value); }
    boolean setStyle(String value) { return set(STYLES, "sub_style", value); }

    private boolean set(String[] values, String key, String value) {
        if (!Arrays.asList(values).contains(value)) return false;
        saved.edit().putString(key, value).apply();
        return true;
    }

    /** null: nothing chosen; {@link #OFF}; or language, a tab, and the track's label. */
    String track(int type, String show) { return saved.getString(key(type, show), null); }

    void setTrack(int type, String show, String value) {
        if (!show.isEmpty()) saved.edit().putString(key(type, show), value).apply();
    }

    private static String key(int type, String show) { return (type == C.TRACK_TYPE_TEXT ? "sub." : "audio.") + show; }

    /** The meta id, or for a video played without one, its id without the episode. */
    static String show(String meta, String video) {
        if (!meta.isEmpty()) return meta;
        if (video.startsWith("tt")) return video.split(":", 2)[0];
        if (video.startsWith("kitsu:") || video.startsWith("mal:")) {
            String[] part = video.split(":");
            return part.length > 1 ? part[0] + ":" + part[1] : video;
        }
        return video.replaceFirst(":\\d+:\\d+$", "");
    }

    void style(SubtitleView view) {
        boolean box = style() == 2;
        view.setStyle(new CaptionStyleCompat(Color.WHITE, box ? 0xcc000000 : Color.TRANSPARENT, Color.TRANSPARENT,
                box ? CaptionStyleCompat.EDGE_TYPE_NONE
                        : style() == 1 ? CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW : CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK, null));
        // Pixels, so text keeps its size when the area moves out of the controls' way.
        view.setFixedTextSize(TypedValue.COMPLEX_UNIT_PX, SIZE_SHARE[size()] * screenHeight);
        view.setApplyEmbeddedFontSizes(false);
        view.setBottomPaddingFraction(.05f);
    }
}
