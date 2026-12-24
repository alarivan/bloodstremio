package app.bloodstremio;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** What the settings screen keeps (`bloodstremio.core.Settings`), read by the screen and the player. */
final class Options {
    private static SharedPreferences saved(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static String get(Context context, String name) {
        return saved(context).getString(name, name.equals("autoplay") ? "on" : name.equals("skip") ? "button"
                : name.equals("audio") || name.equals("subtitles") ? "en"
                : name.equals("links") || name.equals("torrents") ? "off" : "");
    }

    /**
     * False when there is no such setting or value. `hidden` is every hidden Home row's key, a line
     * each; `hide` and `show` change one.
     */
    static boolean set(Context context, String name, String value) {
        String allowed;
        switch (name) {
            case "autoplay": case "links": allowed = "on|off"; break;
            case "torrents": allowed = "off|vpn|on"; break;
            case "skip": allowed = "button|auto|off"; break;
            case "audio": allowed = "original|[a-z]{2,3}"; break;
            case "subtitles": allowed = "off|[a-z]{2,3}"; break;
            case "hidden": case "hide": case "show": case "email": allowed = "(?s).*"; break;
            default: return false;
        }
        if (!value.matches(allowed)) return false;
        boolean same = get(context, name).equals(value);
        if (name.equals("hide") || name.equals("show")) {
            List<String> hidden = hidden(context);
            hidden.remove(value);
            if (name.equals("hide")) hidden.add(value);
            name = "hidden";
            value = String.join("\n", hidden);
        }
        saved(context).edit().putString(name, value).apply();
        if (name.equals("torrents")) {
            tell(context, name, value);
            // Off, or VPN only from now on, holds also for the one playing: it was not opened that way.
            if (!same && !value.equals("on") && PlayerActivity.current != null) PlayerActivity.current.torrentsOff();
        }
        return true;
    }

    /** `bloodstremio` on a computer reads this over adb, to list the sources the TV does. */
    private static void tell(Context context, String name, String value) {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) return;
        try {
            Files.write(new File(dir, name).toPath(), value.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w("BloodstremioOptions", name + " not written: " + e.getClass().getSimpleName());
        }
    }

    private static List<String> hidden(Context context) {
        String all = get(context, "hidden");
        return new ArrayList<>(all.isEmpty() ? Arrays.asList() : Arrays.asList(all.split("\n")));
    }

    static JSONObject json(Context context) {
        return Stremio.object("hidden", new JSONArray(hidden(context)), "autoplay", get(context, "autoplay"),
                "skip", get(context, "skip"), "audio", get(context, "audio"), "subtitles", get(context, "subtitles"),
                "links", get(context, "links"), "torrents", get(context, "torrents"), "email", get(context, "email"));
    }
}
