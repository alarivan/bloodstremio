package app.bloodstremio;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One playback's place in the account, with Stremio's cadence: the item is fetched fresh, edited by
 * {@code account/} on each report and sent on pause, on exit and every few minutes. An item that
 * could not be fetched is never written. Also knows the next episode. Calls queue on one thread.
 */
final class Progress {
    private static final String TAG = "BloodstremioPlayer";

    /** A neighbouring episode of the one playing, once known. */
    static final class Episode {
        final String video, tag, label;

        Episode(String video, String tag, String label) {
            this.video = video;
            this.tag = tag;
            this.label = label;
        }
    }

    /** One thread for every playback: the last episode's closing write lands before the next one reads. */
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Context context;
    private final String key, meta, type, video;
    volatile Episode next, previous;
    volatile Episode current;
    // Touched only on `io`.
    private byte[] item, title;
    private boolean first = true, dirty;

    Progress(Context context, String type, String meta, String video, String label) {
        this.context = context.getApplicationContext();
        this.key = Account.key(context);
        this.type = type;
        this.meta = meta;
        this.video = video;
        io.execute(() -> load(label));
    }

    private void load(String label) {
        title = Stremio.meta(context, Brain.TITLE, type, meta, video);
        if (title != null) current = episode(video);
        next = neighbour(Brain.NEXT_VIDEO);
        previous = neighbour(Brain.PREVIOUS_VIDEO);
        if (key == null) return;
        try {
            byte[] reply = Stremio.library(key, meta);
            item = Brain.digest(Brain.FIRST_ITEM, reply, null, null);
            if (item == null) {
                // Not in the account yet: the temporary entry Stremio makes for something played.
                String name = label, poster = "";
                if (title != null) {
                    JSONObject card = new JSONObject(Stremio.text(title)).getJSONObject("title").getJSONObject("card");
                    name = card.optString("name", label);
                    poster = card.optString("poster");
                }
                item = Brain.digest(Brain.NEW_ITEM, null, Stremio.about("id", meta, "kind", type, "name", name,
                        "poster", poster, "video", ""), Stremio.bytes(Stremio.now()));
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "progress will not be saved: " + e.getClass().getSimpleName());
        }
    }

    private Episode neighbour(int op) {
        if (title == null) return null;
        byte[] id = Brain.digest(op, title, Stremio.bytes(video), null);
        if (id == null) return null;
        return episode(Stremio.text(id));
    }

    private Episode episode(String wanted) {
        try {
            JSONArray videos = new JSONObject(Stremio.text(title)).getJSONObject("title").getJSONArray("videos");
            for (int i = 0; i < videos.length(); i++) {
                JSONObject v = videos.getJSONObject(i);
                if (!v.getString("id").equals(wanted)) continue;
                String tag = "S" + v.optInt("season") + "E" + v.optInt("number");
                String name = v.optString("name");
                return new Episode(wanted, tag, name.isEmpty() ? tag : tag + " · " + name);
            }
        } catch (JSONException e) {
            Log.w(TAG, "episodes not understood");
        }
        return null;
    }

    /** `jumped`: the position moved by a seek, not by watching. */
    void report(long position, long duration, boolean jumped) {
        io.execute(() -> apply(position, duration, jumped));
    }

    private void apply(long position, long duration, boolean jumped) {
        if (item == null || duration <= 0) return;
        try {
            JSONObject report = new JSONObject().put("video", video).put("position", Math.max(0, position))
                    .put("duration", duration).put("jumped", jumped || first);
            byte[] edit = Stremio.bytes(report + "\n" + (title == null ? "{}" : Stremio.text(title)));
            byte[] changed = Brain.digest(Brain.PROGRESS, item, edit, Stremio.bytes(Stremio.now()));
            if (changed != null) {
                item = changed;
                first = false;
                dirty = true;
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sends what changed; a failed write is retried by the next one. */
    void push() {
        io.execute(this::send);
    }

    private void send() {
        if (dirty && item != null && Stremio.put(key, item)) dirty = false;
    }

    /** Playback closed. */
    void close(long position, long duration) {
        io.execute(() -> {
            apply(position, duration, false);
            // A video that never played says nothing about where the viewer is.
            if (item != null && !first) {
                Episode n = next;
                byte[] changed = Brain.digest(Brain.STOPPED, item, Stremio.bytes(n == null ? "" : n.video),
                        Stremio.bytes(Stremio.now()));
                if (changed != null) {
                    item = changed;
                    dirty = true;
                }
            }
            send();
            // The screen behind came back before this write: show what the account holds now.
            new Handler(Looper.getMainLooper()).post(() -> {
                if (Session.current != null) Session.current.accountMoved();
            });
        });
    }
}
