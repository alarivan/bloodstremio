package app.bloodstremio;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

/**
 * One playback's place in the account, with Stremio's cadence: the item is fetched, edited by
 * {@code account/} on each report and sent on pause, on exit and every few minutes, onto the item
 * as the account has it then. An item that could not be fetched is never written. Also knows the
 * next episode. Calls queue on one thread.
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
    /** Meta addons are waited for off `io`: a slow one must not hold up the account's writes. */
    private static final ExecutorService metas = Executors.newCachedThreadPool();
    private final Context context;
    private final String key, meta, type, video, label;
    volatile Episode next, previous;
    volatile Episode current;
    private volatile byte[] title;
    /** The page the addons give now; set before any account write needs it. */
    private final Future<byte[]> page;
    /** The addon order's own page for writes; watched marks are stored by its episode list. */
    private final Future<byte[]> preferred;
    /** The preferred page, once waited for: touched only on `io`. */
    private byte[] wrote;
    // Touched only on `io`.
    private byte[] item;
    /** The item as the account last had it from this playback's reads and writes. */
    private byte[] confirmed;
    private boolean first = true, dirty;
    /** `timesWatched` as the account last had it: more in {@code item} is a mark earned since. */
    private long sentTimes;
    /** The `timesWatched` of a write whose reply never came, else -1. */
    private long unsure = -1;
    /** The position last applied: the same one again changes nothing. */
    private long applied = -1;

    Progress(Context context, String type, String meta, String video, String label) {
        this.context = context.getApplicationContext();
        this.key = Account.key(context);
        this.type = type;
        this.meta = meta;
        this.video = video;
        this.label = label;
        // One set of requests answers both.
        FutureTask<Stremio.Asked> asked = new FutureTask<>(() ->
                Stremio.ask(context, Brain.TITLE, type, meta, video));
        FutureTask<byte[]> asking = new FutureTask<>(() -> {
            byte[] fresh = asked.get().quickest();
            if (fresh != null) io.execute(() -> take(fresh));
            return fresh;
        });
        page = asking;
        FutureTask<byte[]> writing = new FutureTask<>(() -> asked.get().inOrder());
        preferred = writing;
        // The cached page is read before the account item, which may be new and need its name.
        io.execute(() -> {
            try {
                take(Http.read(HomeLoader.titleFile(context, meta)));
            } catch (IOException ignored) {
                // Not cached.
            }
            fetch();
        });
        metas.execute(asked);
        metas.execute(asking);
        metas.execute(writing);
    }

    /** The page writes go by; null when the addons gave none, so a cached page stands in. */
    private byte[] writePage() {
        if (wrote != null) return wrote;
        byte[] fresh = null;
        try {
            fresh = preferred.get();
        } catch (ExecutionException e) {
            Log.w(TAG, "preferred title not fetched: " + e.getCause().getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        wrote = fresh;
        return fresh;
    }

    /** For a new library item: its name and poster come from the page, waited for here. */
    private void await() {
        byte[] fresh = null;
        try {
            fresh = page.get();
        } catch (ExecutionException e) {
            Log.w(TAG, "title not fetched: " + e.getCause().getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (fresh != null) take(fresh);
    }

    private void take(byte[] read) {
        Episode at = episode(read, video);
        if (at == null && current != null) return;
        title = read;
        current = at;
        next = neighbour(Brain.NEXT_VIDEO);
        previous = neighbour(Brain.PREVIOUS_VIDEO);
    }

    /** The account's item as it is now; null when it has none. */
    private byte[] latest() throws IOException {
        return Brain.digest(Brain.FIRST_ITEM, Stremio.library(key, meta), null, null);
    }

    /** Gets the item progress is written into, unless it is here already. */
    private void fetch() {
        if (item != null || key == null) return;
        try {
            byte[] found = latest();
            if (found == null) {
                // Not in the account yet: the temporary entry Stremio makes for something played.
                if (title == null) await();
                String name = label, poster = "";
                byte[] shown = title;
                if (shown != null) {
                    JSONObject card = new JSONObject(Stremio.text(shown)).getJSONObject("title").getJSONObject("card");
                    name = card.optString("name", label);
                    poster = card.optString("poster");
                }
                found = Brain.digest(Brain.NEW_ITEM, null, Stremio.about("id", meta, "kind", type, "name", name,
                        "poster", poster, "video", ""), Stremio.bytes(Stremio.now()));
            }
            sentTimes = timesWatched(found);
            item = confirmed = found;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "library item not fetched: " + e.getClass().getSimpleName());
        }
    }

    private static long timesWatched(byte[] item) throws JSONException {
        return new JSONObject(Stremio.text(item)).getJSONObject("state").optLong("timesWatched");
    }

    private static String state(byte[] item) {
        try {
            return new JSONObject(Stremio.text(item)).getJSONObject("state").toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The page there is now: saving the place waits for no addon. */
    private String titleUpdate() {
        return update(title);
    }

    /**
     * The page a watched mark goes by, waited for: its positions are the preferred addon's. One that
     * does not list the episode (that addon failed for it) gives way to the page that does.
     */
    private String markUpdate() {
        byte[] page = writePage();
        return update(page == null || current != null && episode(page, video) == null ? title : page);
    }

    private static String update(byte[] page) {
        return page == null ? "{}" : Stremio.text(page);
    }

    /** The item after a close, by that page's episode list; null when it cannot say what follows. */
    private byte[] stopped(String page) {
        return Brain.digest(Brain.STOPPED, item, Stremio.bytes(video + "\n" + page), Stremio.bytes(Stremio.now()));
    }

    private Episode neighbour(int op) {
        if (title == null) return null;
        byte[] id = Brain.digest(op, title, Stremio.bytes(video), Stremio.bytes(Stremio.now()));
        if (id == null) return null;
        return episode(title, Stremio.text(id));
    }

    private static Episode episode(byte[] page, String wanted) {
        try {
            JSONArray videos = new JSONObject(Stremio.text(page)).getJSONObject("title").getJSONArray("videos");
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
        // A player left paused must not write its old place over what was watched elsewhere since.
        // The player's own count shifts by a few milliseconds as it stops.
        if (item == null || duration <= 0 || (!jumped && applied >= 0 && Math.abs(position - applied) < 500)) return;
        try {
            JSONObject report = new JSONObject().put("video", video).put("position", Math.max(0, position))
                    .put("duration", duration).put("jumped", jumped || first);
            byte[] now = Stremio.bytes(Stremio.now());
            byte[] changed = Brain.digest(Brain.PROGRESS, item, Stremio.bytes(report + "\n" + titleUpdate()), now);
            // This report earns a watched mark: written again with the list it belongs in.
            if (changed != null && timesWatched(changed) > timesWatched(item)) {
                changed = Brain.digest(Brain.PROGRESS, item, Stremio.bytes(report + "\n" + markUpdate()), now);
            }
            if (changed != null) {
                item = changed;
                applied = position;
                first = false;
                dirty = true;
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sends what changed; a failed write is retried by the next one. */
    void push() {
        io.execute(() -> {
            fetch();
            send();
        });
    }

    /** Writes what changed onto the item as the account has it now; false when that is still to do. */
    private boolean send() {
        if (!dirty) return true;
        try {
            byte[] latest = latest();
            byte[] out = item;
            // That write did arrive: its watched mark must not be added again.
            if (latest != null && unsure >= 0 && timesWatched(latest) >= unsure) sentTimes = timesWatched(item);
            if (latest != null) {
                String played = new JSONObject().put("video", video).put("times", sentTimes) + "\n"
                        + (timesWatched(item) > sentTimes ? markUpdate() : titleUpdate()) + "\n" + Stremio.text(item);
                out = Brain.digest(Brain.CARRY, latest, Stremio.bytes(played), Stremio.bytes(Stremio.now()));
            }
            if (out == null) return false;
            unsure = latest != null && timesWatched(out) > timesWatched(latest) ? timesWatched(out) : -1;
            if (!Stremio.put(key, out)) return false;
            unsure = -1;
            sentTimes = timesWatched(out);
            item = confirmed = out;
            dirty = false;
            return true;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "progress not sent: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Whether the account has the viewer neither where this playback last saw it nor where it is about
     * to put it (a write whose reply was lost): someone watched on since. Unknown, after three tries,
     * counts as moved.
     */
    private boolean movedElsewhere() {
        for (int tries = 1; ; tries++) {
            try {
                byte[] latest = latest();
                return latest != null && Brain.digest(Brain.MOVED, latest, confirmed, null) != null
                        && Brain.digest(Brain.MOVED, latest, item, null) != null;
            } catch (IOException e) {
                Log.w(TAG, "account not read at close: " + e.getClass().getSimpleName());
                if (tries == 3) return true;
                SystemClock.sleep(2000L * tries);
            }
        }
    }

    /** Playback closed. */
    void close(long position, long duration) {
        io.execute(() -> {
            // Nothing comes after this to make up for a failed request, so each is tried three times.
            fetch();
            for (int tries = 1; item == null && key != null && tries < 3; tries++) {
                SystemClock.sleep(2000L * tries);
                fetch();
            }
            apply(position, duration, false);
            // A video that never played says nothing about where the viewer is.
            if (item != null && !first) {
                byte[] changed = stopped(titleUpdate());
                // Past the credits of an episode (moved, or the page there is cannot say): what follows
                // comes from the page the marks go by. A film has nothing after it to wait for.
                if (!(type.equals("movie") || video.equals(meta))
                        && (changed == null || !state(changed).equals(state(item)))) {
                    changed = stopped(markUpdate());
                }
                // Only a finish moves the state; the write's own time alone is nothing to send. A player
                // left paused past the credits must not finish over what was watched elsewhere since.
                if (changed != null && !state(changed).equals(state(item)) && !movedElsewhere()) {
                    item = changed;
                    dirty = true;
                }
            }
            for (int tries = 1; !send() && tries < 3; tries++) SystemClock.sleep(2000L * tries);
            // The screen behind came back before this write: show what the account holds now.
            new Handler(Looper.getMainLooper()).post(() -> {
                if (Session.current != null) Session.current.accountMoved();
            });
        });
    }
}
