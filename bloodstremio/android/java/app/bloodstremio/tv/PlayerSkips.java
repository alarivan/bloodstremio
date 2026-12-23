package app.bloodstremio.tv;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where one video's intro, recap and credits are: TheIntroDB and IntroDB for IMDb ids, AniSkip for
 * anime (Kitsu ids go through their MyAnimeList mapping). Looked up beside playback, never before it;
 * each answer counts as it arrives. Made and read on the main thread.
 */
final class PlayerSkips {
    static final int INTRO = 0, RECAP = 1, CREDITS = 2;
    private static final String TAG = "BloodstremioPlayer";
    private static final long TO_END = Long.MAX_VALUE;
    private static final int SOURCES = 3;
    private static final Pattern IMDB = Pattern.compile("(tt\\d+)(?::(\\d+):(\\d+))?");
    private static final Pattern ANIME = Pattern.compile("(kitsu|mal):(\\d+)(?::(\\d+))?");

    private final Handler main = new Handler(Looper.getMainLooper());
    // [source, best first][kind]; an end of 0 means no segment.
    private final long[][] start = new long[SOURCES][3], end = new long[SOURCES][3];
    private boolean episode;

    /** {@code intro:5-20,recap:25-40,credits:570-596} in seconds, instead of the sources. */
    void set(String spec) {
        for (String part : spec.split(",")) {
            Matcher m = Pattern.compile("(intro|recap|credits):(\\d+)-(\\d+)").matcher(part.trim());
            if (!m.matches()) {
                Log.w(TAG, "segment not understood: " + part);
                continue;
            }
            int kind = m.group(1).equals("intro") ? INTRO : m.group(1).equals("recap") ? RECAP : CREDITS;
            start[0][kind] = Long.parseLong(m.group(2)) * 1000;
            end[0][kind] = Long.parseLong(m.group(3)) * 1000;
        }
    }

    void fetch(String id, ExecutorService pool, Runnable arrived) {
        Matcher imdb = IMDB.matcher(id), anime = ANIME.matcher(id);
        if (imdb.matches()) {
            episode = imdb.group(2) != null;
            String of = "?imdb_id=" + imdb.group(1) + (episode ? "&season=" + imdb.group(2) + "&episode=" + imdb.group(3) : "");
            pool.execute(() -> theIntroDb("https://api.theintrodb.org/v3/media" + of, arrived));
            pool.execute(() -> introDb("https://api.introdb.app/segments" + of + (episode ? "" : "&is_movie=true"), arrived));
        } else if (anime.matches()) {
            episode = anime.group(3) != null;
            String number = episode ? anime.group(3) : "1", series = anime.group(2);
            boolean kitsu = anime.group(1).equals("kitsu");
            pool.execute(() -> aniSkip(kitsu, series, number, arrived));
        }
    }

    private void theIntroDb(String url, Runnable arrived) {
        JSONObject j = get(url);
        if (j == null) return;
        String[] keys = {"intro", "recap", "credits"};
        for (int kind = 0; kind < 3; kind++) {
            JSONArray list = j.optJSONArray(keys[kind]);
            JSONObject s = list == null ? null : list.optJSONObject(0);
            if (s == null) continue;
            // A missing start is the beginning; only credits may run to the end.
            long from = s.isNull("start_ms") ? 0 : s.optLong("start_ms", -1);
            long to = !s.isNull("end_ms") ? s.optLong("end_ms") : kind == CREDITS ? TO_END : 0;
            add(0, kind, from, to, arrived);
        }
    }

    private void introDb(String url, Runnable arrived) {
        JSONObject j = get(url);
        if (j == null) return;
        String[] keys = {"intro", "recap", "outro"};
        for (int kind = 0; kind < 3; kind++) {
            JSONObject s = j.optJSONObject(keys[kind]);
            if (s == null) continue;
            long from = (long) (s.optDouble("start_sec", -1) * 1000);
            long to = !s.isNull("end_sec") ? (long) (s.optDouble("end_sec", 0) * 1000) : kind == CREDITS ? TO_END : 0;
            add(1, kind, from, to, arrived);
        }
    }

    private void aniSkip(boolean kitsu, String series, String number, Runnable arrived) {
        String mal = series;
        if (kitsu) {
            JSONObject mapping = get("https://kitsu.io/api/edge/anime/" + series
                    + "/mappings?filter%5BexternalSite%5D=myanimelist%2Fanime");
            JSONArray data = mapping == null ? null : mapping.optJSONArray("data");
            JSONObject first = data == null ? null : data.optJSONObject(0);
            JSONObject attributes = first == null ? null : first.optJSONObject("attributes");
            mal = attributes == null ? "" : attributes.optString("externalId");
            if (!mal.matches("\\d+")) return;
        }
        JSONObject j = get("https://api.aniskip.com/v2/skip-times/" + mal + "/" + number
                + "?types=op&types=ed&types=recap&types=mixed-op&types=mixed-ed&episodeLength=0");
        JSONArray results = j == null ? null : j.optJSONArray("results");
        for (int i = 0; results != null && i < results.length(); i++) {
            JSONObject r = results.optJSONObject(i);
            JSONObject at = r == null ? null : r.optJSONObject("interval");
            if (at == null) continue;
            String type = r.optString("skipType");
            int kind = type.endsWith("op") ? INTRO : type.endsWith("ed") ? CREDITS : type.equals("recap") ? RECAP : -1;
            if (kind >= 0) add(2, kind, (long) (at.optDouble("startTime", -1) * 1000),
                    (long) (at.optDouble("endTime", 0) * 1000), arrived);
        }
    }

    /** null: no answer, or nothing known (the sources say 404). */
    private static JSONObject get(String url) {
        try {
            return new JSONObject(Stremio.text(Http.get(url)));
        } catch (IOException | JSONException e) {
            Log.i(TAG, "no skip times from " + url + ": " + e.getMessage());
            return null;
        }
    }

    private void add(int source, int kind, long from, long to, Runnable arrived) {
        if (from < 0 || to <= from) return;
        main.post(() -> {
            // A source's first segment of a kind is the one that counts.
            if (end[source][kind] != 0) return;
            Log.i(TAG, "skip source=" + source + " kind=" + kind + " " + from + "-" + (to == TO_END ? "end" : to));
            start[source][kind] = from;
            end[source][kind] = to;
            arrived.run();
        });
    }

    /** Wrong cuts give segments that cannot be: those are not used. */
    private boolean fits(int kind, long from, long to, long duration) {
        if (to == 0 || duration <= 0 || from >= duration) return false;
        if (kind == CREDITS) return from >= duration / 2 && !(episode && duration < 4_200_000 && duration - from > 600_000);
        return to <= duration + 30_000 && from < duration * 2 / 5 && to - from >= 3000 && to - from <= 420_000;
    }

    /** Which source speaks for this segment, or -1. Credits: the latest, so nothing is cut early. */
    private int source(int kind, long duration) {
        int best = -1;
        for (int s = 0; s < SOURCES; s++) {
            if (!fits(kind, start[s][kind], end[s][kind], duration)) continue;
            if (kind != CREDITS) return s;
            if (best < 0 || start[s][kind] > start[best][kind]) best = s;
        }
        return best;
    }

    /** Where the segment starts, or -1. */
    long start(int kind, long duration) {
        int s = source(kind, duration);
        return s < 0 ? -1 : start[s][kind];
    }

    long end(int kind, long duration) {
        int s = source(kind, duration);
        return s < 0 ? -1 : Math.min(end[s][kind], duration);
    }
}
