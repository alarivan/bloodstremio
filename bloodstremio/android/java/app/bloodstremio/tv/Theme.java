package app.bloodstremio.tv;

import android.content.Context;

/** The theme the viewer chose: the accent preset's name. Its colour comes from Blood. */
final class Theme {
    final int accent, bright, fill, ink;

    Theme(Context context) {
        byte[] palette = colors(accent(context));
        String[] values = Stremio.text(palette == null ? colors("blood") : palette).split(" ");
        accent = argb(values[0]);
        bright = argb(values[1]);
        fill = argb(values[2]);
        ink = argb(values[3]);
    }

    static String accent(Context context) {
        return context.getSharedPreferences("theme", Context.MODE_PRIVATE).getString("accent", "blood");
    }

    /** Remembers the preset; false when there is no such one. */
    static boolean setAccent(Context context, String name) {
        if (colors(name) == null) return false;
        context.getSharedPreferences("theme", Context.MODE_PRIVATE).edit().putString("accent", name).apply();
        return true;
    }

    private static byte[] colors(String name) {
        return Brain.digest(Brain.ACCENT, Stremio.bytes(name), null, null);
    }

    private static int argb(String rgba) {
        long v = Long.parseLong(rgba);
        return (int) (((v & 255) << 24) | (v >>> 8));
    }
}
