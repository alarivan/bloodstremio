package app.bloodstremio;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Requests to the account and its addons, shared by the screen and the player: what to ask and what
 * answers mean is Blood's business. All methods block; URLs and the account key are never logged.
 */
final class Stremio {
    private static final String TAG = "BloodstremioHome";
    static final String API = "https://api.strem.io/api/";

    private static volatile byte[] plan;
    /** Meta addons are asked here: a dead one holds a thread until it times out, and nothing else. */
    private static final ExecutorService asking = Executors.newCachedThreadPool();
    /** How long an earlier meta addon still has once a later one has answered, with and without the video. */
    private static final long GRACE_NS = 1_000_000_000L, OTHER_NS = 4_000_000_000L;

    private Stremio() {}

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    static String now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }

    /** An object of name, value pairs. */
    static JSONObject object(Object... pairs) {
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
            return o;
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /** A JSON parameter for an op, or an update for the screen. */
    static byte[] about(Object... pairs) {
        return bytes(object(pairs).toString());
    }

    // The account's addons and what they serve, from the last refresh: it holds addon URLs, so it
    // stays in app-private storage.
    static synchronized byte[] plan(Context context) {
        byte[] p = plan;
        if (p == null) {
            try {
                p = plan = Http.read(new File(context.getFilesDir(), "plan"));
            } catch (IOException ignored) {
                // Not refreshed yet.
            }
        }
        return p;
    }

    static synchronized void setPlan(Context context, byte[] p) {
        plan = p;
        try {
            Http.write(new File(context.getFilesDir(), "plan"), p);
        } catch (IOException e) {
            Log.w(TAG, "plan not saved: " + e.getClass().getSimpleName());
        }
    }

    static synchronized void forgetPlan(Context context) {
        plan = null;
        new File(context.getFilesDir(), "plan").delete();
    }

    private static JSONObject auth(String key) throws JSONException {
        return new JSONObject().put("authKey", key).put("collection", "libraryItem");
    }

    /** The library items with these ids, or all of them. */
    static byte[] library(String key, String... ids) throws IOException {
        try {
            JSONArray list = new JSONArray();
            for (String id : ids) list.put(id);
            byte[] reply = Http.post(API + "datastoreGet", auth(key).put("ids", list).put("all", ids.length == 0));
            // Stremio answers errors as success. Writes start from a single item: taking an error for
            // "no such item" would replace it with a blank one.
            if (ids.length > 0 && new JSONObject(text(reply)).optJSONArray("result") == null) {
                throw new IOException("library item not fetched");
            }
            return reply;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sends one changed item; false when the account did not take it. */
    static boolean put(String key, byte[] item) {
        byte[] body = Brain.digest(Brain.PUT_BODY, item, bytes(key), null);
        if (body == null) return false;
        try {
            byte[] reply = Http.post(API + "datastorePut", new JSONObject(text(body)));
            boolean ok = new JSONObject(text(reply)).getJSONObject("result").optBoolean("success");
            if (!ok) Log.w(TAG, "account did not accept a change");
            return ok;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "account write failed: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /** The account's meta addons in installed order, each with its type addresses in the order tried. */
    private static JSONArray metaGroups(Context context, String kind, String id) throws JSONException {
        byte[] p = plan(context);
        if (p == null) return null;
        byte[] urls = Brain.digest(Brain.META_URLS, p, about("kind", kind, "id", id), null);
        return urls == null ? null : new JSONArray(text(urls));
    }

    /**
     * A title's record through the account's meta addons: op META_CARD or TITLE; null when none
     * knows it. One addon's other types are asked only when its own type gave no page; addons are
     * asked together, and a slow one is not waited for long once another has answered. Addons
     * number episodes differently, so one listing {@code video} wins over one that does not.
     */
    static byte[] meta(Context context, int op, String kind, String id, String video) {
        // The focused poster's card is asked as v20 did: stop at the first answer, one request usual.
        if (op == Brain.META_CARD) return metaPreferred(context, op, kind, id, "");
        try {
            return ask(context, op, kind, id, video).quickest();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** One title's record, asked of every meta addon once: both the quickest answer and the addon order's. */
    static final class Asked {
        private final String video;
        private final byte[][] answers;
        private final List<Future<Integer>> addons = new ArrayList<>();
        private final CompletionService<Integer> done = new ExecutorCompletionService<>(asking);

        private Asked(int op, JSONArray groups, String id, String video) {
            this.video = video;
            answers = new byte[groups.length()][];
            for (int i = 0; i < answers.length; i++) {
                int at = i;
                JSONArray group = groups.optJSONArray(i);
                addons.add(done.submit(() -> {
                    answers[at] = group == null ? null : ofAddon(op, group, id);
                    return at;
                }));
            }
        }

        /** The first answer worth having, as {@link #meta} describes. Once. */
        byte[] quickest() throws InterruptedException {
            boolean[] in = new boolean[answers.length];
            long until = 0;
            for (int left = answers.length; left > 0; left--) {
                Future<Integer> next = until == 0 ? done.take() : done.poll(until - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (next == null) break;
                try {
                    in[next.get()] = true;
                } catch (ExecutionException e) {
                    Log.w(TAG, "meta not understood: " + e.getCause().getClass().getSimpleName());
                }
                boolean waiting = false;
                for (int i = 0; i < answers.length; i++) {
                    if (!in[i]) waiting = true;
                    else if (answers[i] != null) {
                        boolean lists = lists(answers[i], video);
                        if (lists && !waiting) return answers[i];
                        long by = System.nanoTime() + (lists ? GRACE_NS : OTHER_NS);
                        if (until == 0 || by - until < 0) until = by;
                    }
                }
            }
            byte[] first = null;
            for (int i = 0; i < answers.length; i++) {
                if (!in[i] || answers[i] == null) continue;
                if (lists(answers[i], video)) return answers[i];
                if (first == null) first = answers[i];
            }
            return first;
        }

        /**
         * The answer in the account's addon order, waited for as v20 did: for anything that writes
         * watched marks, whose positions in the episode list must come from the preferred addon.
         */
        byte[] inOrder() throws InterruptedException {
            byte[] first = null;
            for (int i = 0; i < answers.length; i++) {
                try {
                    addons.get(i).get();
                } catch (ExecutionException e) {
                    continue;
                }
                if (answers[i] == null) continue;
                if (lists(answers[i], video)) return answers[i];
                if (first == null) first = answers[i];
            }
            return first;
        }
    }

    /** Sends the requests; with no account plan there are none and both answers are null. */
    static Asked ask(Context context, int op, String kind, String id, String video) {
        JSONArray groups = null;
        try {
            groups = metaGroups(context, kind, id);
        } catch (JSONException e) {
            Log.w(TAG, "meta urls not understood");
        }
        return new Asked(op, groups == null ? new JSONArray() : groups, id, video);
    }

    /** The same record asked one addon at a time, stopping at the first that will do. */
    static byte[] metaPreferred(Context context, int op, String kind, String id, String video) {
        try {
            JSONArray groups = metaGroups(context, kind, id);
            if (groups == null) return null;
            byte[] first = null;
            for (int i = 0; i < groups.length(); i++) {
                byte[] answer = ofAddon(op, groups.getJSONArray(i), id);
                if (answer == null) continue;
                if (lists(answer, video)) return answer;
                if (first == null) first = answer;
            }
            return first;
        } catch (JSONException e) {
            Log.w(TAG, "meta urls not understood");
            return null;
        }
    }

    /**
     * One addon's record, or null: its own type first, its other types only after an empty answer or
     * a 404. A slow or failing request is not repeated under another type, which may be another title.
     */
    private static byte[] ofAddon(int op, JSONArray group, String id) throws JSONException {
        for (int j = 0; j < group.length(); j++) {
            try {
                byte[] answer = Brain.digest(op, Http.get(group.getString(j)), about("id", id), bytes(now()));
                if (answer != null) return answer;
            } catch (IOException e) {
                if (!Http.missing(e)) break;
            }
        }
        return null;
    }

    private static boolean lists(byte[] answer, String video) {
        return video.isEmpty() || text(answer).contains("\"" + video + "\"");
    }

    /** The replies to `urls`, fetched together, as one JSON array; a failed one is left out. */
    static byte[] joined(JSONArray urls, ExecutorService net) throws JSONException, IOException, InterruptedException {
        List<Future<byte[]>> replies = new ArrayList<>();
        for (int i = 0; i < urls.length(); i++) {
            String url = urls.getString(i);
            replies.add(net.submit(() -> Http.get(url)));
        }
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write('[');
        for (Future<byte[]> f : replies) {
            try {
                byte[] reply = f.get();
                // An empty body, an error page or text after the object would make the whole array unreadable.
                byte[] object = bytes(new JSONObject(text(reply)).toString());
                if (all.size() > 1) all.write(',');
                all.write(object);
            } catch (ExecutionException e) {
                Log.w(TAG, "episodes not fetched: " + e.getCause().getClass().getSimpleName());
            } catch (JSONException | StackOverflowError | OutOfMemoryError e) {
                // The parser is recursive: an addon can nest deep enough to end the app.
                Log.w(TAG, "episodes not understood");
            }
        }
        all.write(']');
        return all.toByteArray();
    }

    /**
     * Asks every stream addon at once, or with {@code only} those of that id; each answer goes to
     * `to` as an update, failed ones empty. Returns how many were asked.
     */
    static int sources(Context context, String kind, String video, boolean links, String only, ExecutorService pool,
            Consumer<byte[]> to) {
        int asked = 0;
        byte[] p = plan(context);
        byte[] found = p == null ? null : Brain.digest(Brain.STREAM_ADDONS, p, about("kind", kind, "video", video), null);
        try {
            JSONArray addons = found == null ? new JSONArray() : new JSONArray(text(found));
            int total = addons.length();
            if (total == 0) {
                if (only == null) to.accept(bytes(new JSONObject().put("sources",
                        new JSONObject().put("video", video).put("rank", 0).put("total", 0)).toString()));
                return 0;
            }
            for (int i = 0; i < total; i++) {
                JSONObject a = addons.getJSONObject(i);
                if (only != null && !only.equals(a.optString("id"))) continue;
                byte[] which = about("addon", a.optString("id"), "name", a.optString("name"), "video", video,
                        "rank", i, "total", total, "links", links || Options.get(context, "links").equals("on"),
                        "torrents", !Options.get(context, "torrents").equals("off"));
                String url = a.getString("base");
                pool.execute(() -> {
                    byte[] batch = null;
                    try {
                        batch = Brain.digest(Brain.SOURCES, Http.get(url), which, null);
                    } catch (IOException e) {
                        Log.w(TAG, "an addon did not answer: " + e.getClass().getSimpleName());
                    }
                    to.accept(batch != null ? batch : Brain.digest(Brain.SOURCES, bytes("{}"), which, null));
                });
                asked++;
            }
        } catch (JSONException e) {
            Log.w(TAG, "stream addons not understood");
        } catch (RejectedExecutionException e) {
            // The caller closed meanwhile.
        }
        return asked;
    }
}
