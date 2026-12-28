package app.bloodstremio;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

/**
 * Fetches what the screens show and does what they ask: what to request and what answers mean is
 * Blood's business ({@code bloodstremio.core}). Home updates are cached as they arrive and replayed at the
 * next start. A request that fails keeps what was there.
 */
final class HomeLoader {
    private static final String TAG = "BloodstremioHome";
    private static final long STALE_NS = 30_000_000_000L;
    /** Title caches kept of each kind; every `meta-` file is read at start. */
    private static final int KEPT = 100;

    private final Session session;
    private final Activity screen;
    private final File cache;
    /** What the viewer asked for, never queued behind a slow addon's earlier request. */
    private final ExecutorService net = Executors.newCachedThreadPool();
    /** Search catalogs, four at a time as before: many at once was load nobody asked for. */
    private final ExecutorService searchNet = Executors.newFixedThreadPool(4);
    /** The hero's details, asked ahead: these may wait for each other. As many at a time as before. */
    private final ExecutorService hero = Executors.newFixedThreadPool(4);
    /** For {@code load} alone: a dead addon's catalogs must not make a title wait. */
    private final ExecutorService loads = Executors.newFixedThreadPool(4);
    private final ExecutorService refresher = Executors.newSingleThreadExecutor();
    private final ExecutorService finder = Executors.newSingleThreadExecutor();
    /** Account changes, never cut short: leaving the screen must not lose what the viewer chose. */
    private static final ExecutorService writer = Executors.newSingleThreadExecutor();
    /** Held over every write of an account's data and over clearing it, so a late answer cannot bring it back. */
    private static final Object DISK = new Object();
    /** Writes the cache in the order shown; a slow refresh must not keep a title's page from the player. */
    private static final ExecutorService disk = Executors.newSingleThreadExecutor();
    /** Counts account changes; only the UI thread adds to it. */
    private static volatile int account;
    /** UI thread only. */
    private boolean closed;
    /** The latest search asked for; an earlier one stops waiting. */
    private volatile int searches;
    // UI thread only.
    private boolean refreshing, stale;
    private long refreshedAt;

    HomeLoader(Session session) {
        this.session = session;
        this.screen = session.host.activity();
        this.cache = new File(screen.getFilesDir(), "home");
    }

    /** The last home, before the network is asked; UI thread, so it is in the first frame. */
    void showCached() {
        if (Account.key(screen) == null) {
            session.deliver(bytes("{\"signed_out\":true}"));
            return;
        }
        File[] files = cache.listFiles();
        if (files == null) return;
        // The plan first: rows take their places from it.
        replay(new File(cache, "plan"));
        for (File f : files) {
            String n = f.getName();
            if (!n.equals("plan") && !n.startsWith("title-") && !n.endsWith(".tmp")) replay(f);
        }
    }

    private void replay(File f) {
        try {
            session.deliver(Http.read(f));
        } catch (IOException ignored) {
            // Not cached yet.
        }
    }

    /** Refetches the account's home when it is older than half a minute, or at once with `now`. */
    void refresh(boolean now) {
        String key = Account.key(screen);
        if (key == null || closed) return;
        if (refreshing) {
            stale |= now; // what was fetched may miss a change made meanwhile
            return;
        }
        if (!now && refreshedAt != 0 && System.nanoTime() - refreshedAt < STALE_NS) return;
        refreshing = true;
        int of = account;
        refresher.execute(() -> {
            boolean ok = load(key, of);
            screen.runOnUiThread(() -> {
                refreshing = false;
                if (ok) refreshedAt = System.nanoTime();
                // With another refresh to follow (OK pressed again), this one does not end the loading.
                if (of == account && !stale) session.deliver(bytes("{\"offline\":" + !ok + "}"));
                boolean again = stale || of != account;
                stale = false;
                if (again) refresh(true);
            });
        });
    }

    /** A new key: nothing of the old account stays on disk. UI thread, with or without a screen. */
    static void forgetAccount(Context context) {
        synchronized (DISK) {
            account++;
            File[] files = new File(context.getFilesDir(), "home").listFiles();
            if (files != null) for (File f : files) f.delete();
            Stremio.forgetPlan(context);
            Options.set(context, "email", "");
            // A backup belongs to the account it was taken from.
            File backup = new File(context.getFilesDir(), "library-backup.json");
            if (backup.exists()) backup.renameTo(new File(context.getFilesDir(), "library-backup-" + System.currentTimeMillis() + ".json"));
        }
    }

    /** A new key: nothing of the old account stays on screen or on disk. */
    void accountChanged() {
        forgetAccount(screen);
        refreshedAt = 0;
        session.showSettings();
        session.deliver(bytes("{\"signed_out\":true}"));
        if (Account.key(screen) != null) session.deliver(bytes("{\"signed_out\":false}"));
        refresh(true);
    }

    void close() {
        closed = true;
        net.shutdownNow();
        searchNet.shutdownNow();
        hero.shutdownNow();
        loads.shutdownNow();
        refresher.shutdownNow();
        finder.shutdownNow();
    }

    private boolean load(String key, int of) {
        long start = System.nanoTime();
        try {
            Future<byte[]> addons = loads.submit(() -> Http.post(Stremio.API + "addonCollectionGet", new JSONObject()
                    .put("authKey", key).put("type", "AddonCollectionGet").put("update", true)));
            Future<byte[]> library = loads.submit(() -> Stremio.library(key));
            byte[] addonsReply = addons.get(), libraryReply = library.get();
            if (ended(addonsReply) || ended(libraryReply)) {
                screen.runOnUiThread(() -> {
                    if (of == account && !closed) session.signOut("Your sign-in ended. Sign in again.");
                });
                return false;
            }
            byte[] planned = Brain.digest(Brain.PLAN, addonsReply, libraryReply, null);
            if (planned == null) {
                Log.w(TAG, "account replies were not understood");
                return false;
            }
            Log.i(TAG, "account_ms=" + ms(start));
            JSONObject p = new JSONObject(Stremio.text(planned));
            synchronized (DISK) {
                if (of != account) return false;
                backUp(libraryReply);
                Stremio.setPlan(screen, planned);
                forget(p.getJSONArray("plan"));
            }
            signedInAs(key, of);
            keep("plan", bytes(new JSONObject().put("plan", p.getJSONArray("plan")).toString()), of);

            List<Future<?>> rows = new ArrayList<>();
            JSONArray catalogs = p.getJSONArray("catalogs");
            for (int i = 0; i < catalogs.length(); i++) {
                JSONObject c = catalogs.getJSONObject(i);
                String url = c.getString("url"), rowKey = c.getString("key"), title = c.getString("title");
                rows.add(loads.submit(() -> {
                    try {
                        byte[] row = Brain.digest(Brain.CATALOG, Http.get(url), Stremio.about("id", rowKey, "name", title),
                                bytes(Stremio.now()));
                        if (row != null) keep("row-" + Http.name(rowKey), row, of);
                        else Log.w(TAG, "catalog " + title + ": not understood");
                    } catch (IOException e) {
                        Log.w(TAG, "catalog " + title + ": " + e.getClass().getSimpleName());
                    }
                }));
            }
            byte[] continued = Brain.digest(Brain.CONTINUE, libraryReply, Stremio.joined(p.getJSONArray("last_videos"), loads),
                    bytes(Stremio.now()));
            if (continued != null) keep("continue", continued, of);
            byte[] shelf = Brain.digest(Brain.LIBRARY, libraryReply, null, null);
            if (shelf != null) keep("library", shelf, of);
            byte[] upcoming = Brain.digest(Brain.UPCOMING, libraryReply, Stremio.joined(p.getJSONArray("calendar"), loads),
                    bytes(Stremio.now()));
            if (upcoming != null) keep("upcoming", upcoming, of);
            for (Future<?> f : rows) f.get();
            Log.i(TAG, "fresh_ms=" + ms(start) + " catalogs=" + catalogs.length());
            return true;
        } catch (ExecutionException e) {
            Log.w(TAG, "refresh failed: " + e.getCause().getClass().getSimpleName());
        } catch (JSONException | IOException e) {
            Log.w(TAG, "refresh failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RejectedExecutionException e) {
            // Closed meanwhile.
        }
        return false;
    }

    /** Stremio's answer to a key it no longer knows: error code 1. */
    private static boolean ended(byte[] reply) {
        if (reply.length > 500) return false;
        try {
            JSONObject error = new JSONObject(Stremio.text(reply)).optJSONObject("error");
            return error != null && error.optInt("code") == 1;
        } catch (JSONException e) {
            return false;
        }
    }

    /** Fetched once, for the settings screen. */
    private void signedInAs(String key, int of) {
        if (!Options.get(screen, "email").isEmpty()) return;
        try {
            JSONObject about = new JSONObject().put("authKey", key).put("type", "GetUser");
            String email = new JSONObject(Stremio.text(Http.post(Stremio.API + "getUser", about)))
                    .getJSONObject("result").getString("email");
            synchronized (DISK) {
                if (of != account) return;
                Options.set(screen, "email", email);
            }
            screen.runOnUiThread(session::showSettings);
        } catch (IOException | JSONException e) {
            Log.w(TAG, "account name not fetched: " + e.getClass().getSimpleName());
        }
    }

    /** One copy of the library as it was before this app first wrote to it. */
    private void backUp(byte[] libraryReply) {
        File f = new File(screen.getFilesDir(), "library-backup.json");
        if (f.exists()) return;
        try {
            Http.write(f, libraryReply);
        } catch (IOException e) {
            Log.w(TAG, "library not backed up: " + e.getClass().getSimpleName());
        }
    }

    /** What a screen asked for (`bloodstremio.core.Effect`), from the UI thread. */
    void effect(JSONObject e) {
        if (closed) return;
        String kind = e.optString("kind"), id = e.optString("id"), video = e.optString("video");
        switch (e.optString("op")) {
            case "accent": Theme.setAccent(screen, id); break;
            case "check": session.updater.check(); break;
            case "signin": session.newCode(); break;
            case "signout": session.signOut(""); break;
            case "search": search(e.optString("label")); break;
            case "retry": refresh(true); break;
            case "update": session.updater.install(); break;
            case "set": Options.set(screen, id, e.optString("label")); break;
            case "meta": meta(kind, id); break;
            case "title": title(kind, id); break;
            case "sources":
                int of = account;
                boolean links = e.optString("label").equals("links");
                net.execute(() -> Stremio.sources(screen, kind, video, links, null, net, batch -> {
                    if (of == account) session.deliver(batch);
                }));
                break;
            case "play": play(e); break;
            case "open": open(e.optString("url")); break;
            case "write": change(kind, id, e.optString("label"), e.optString("poster"), video); break;
            default: session.host.effect(e);
        }
    }

    /** Asks once typing pauses. */
    private void search(String query) {
        int of = ++searches;
        if (query.trim().isEmpty()) return;
        screen.getWindow().getDecorView().postDelayed(() -> {
            if (of == searches && !finder.isShutdown()) finder.execute(() -> find(query, of));
        }, 400);
    }

    /** Catalogs four at a time, answered in the account's order. */
    private void find(String query, int of) {
        int failed = 0, asked = 0;
        boolean broken = false;
        try {
            byte[] plan = Stremio.plan(screen);
            if (plan == null) throw new IOException("no plan yet");
            JSONArray catalogs = new JSONObject(Stremio.text(plan)).optJSONArray("search");
            if (catalogs == null) catalogs = new JSONArray();
            String encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20");
            List<Future<byte[]>> replies = new ArrayList<>();
            for (int i = 0; i < catalogs.length(); i++) {
                String url = catalogs.getJSONObject(i).getString("url") + encoded + ".json";
                replies.add(searchNet.submit(() -> Http.get(url)));
            }
            asked = replies.size();
            for (int i = 0; i < asked; i++) {
                if (of != searches) return;
                JSONObject c = catalogs.getJSONObject(i);
                try {
                    byte[] found = Brain.digest(Brain.SEARCH, replies.get(i).get(), Stremio.about("id", c.getString("key"),
                            "name", c.getString("title"), "video", query), bytes(Stremio.now()));
                    if (found == null) failed++;
                    else if (of == searches) session.deliver(found);
                } catch (ExecutionException e) {
                    failed++;
                    Log.w(TAG, "search not answered: " + e.getCause().getClass().getSimpleName());
                }
            }
        } catch (JSONException | IOException e) {
            broken = true;
            Log.w(TAG, "search failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (RejectedExecutionException e) {
            return; // closed meanwhile
        }
        if (of != searches) return;
        session.deliver(Stremio.about("found", Stremio.object("query", query, "done", true,
                "failed", broken || asked > 0 && failed == asked)));
    }

    /** Fetches what the hero shows of a title. */
    private void meta(String kind, String id) {
        int of = account;
        hero.execute(() -> {
            byte[] card = Stremio.meta(screen, Brain.META_CARD, kind, id, "");
            if (card != null) keep("meta-" + Http.name(id), card, of);
        });
    }

    private final Map<String, Integer> asked = new ConcurrentHashMap<>();

    /** The title page (cached one first) and the account's state of it. */
    private void title(String kind, String id) {
        String key = Account.key(screen);
        if (key == null || closed) return;
        int of = account;
        // Asked again while still waiting (back from the player), an older answer must not come last.
        int turn = asked.merge(id, 1, Integer::sum);
        net.execute(() -> {
            File cached = titleFile(screen, id);
            byte[] shown = null;
            try {
                shown = Http.read(cached);
                session.deliver(shown);
            } catch (IOException ignored) {
                // First time.
            }
            JSONObject item;
            String video = "";
            long offset = 0;
            try {
                item = new JSONObject(Stremio.text(Stremio.library(key, id)));
                JSONArray result = item.getJSONArray("result");
                JSONObject state = result.length() > 0 ? result.getJSONObject(0).optJSONObject("state") : null;
                // Android's optString reads a JSON null as "null".
                if (state != null && !state.isNull("video_id")) video = state.optString("video_id");
                if (state != null) offset = state.optLong("timeOffset");
            } catch (IOException | JSONException e) {
                Log.w(TAG, "title state not fetched: " + e.getClass().getSimpleName());
                item = null;
                if (of == account && asked.get(id) == turn) session.deliver(Stremio.about("unread", id));
            }
            // A film, or an episode part-way through that the cached page lists: nothing a newer page
            // could say changes what plays, so it does not wait for one. A film's account state needs
            // no page at all.
            if (item != null && asked.get(id) == turn) {
                boolean film = kind.equals("movie");
                boolean early = shown != null && (film || offset > 0
                        && Stremio.text(shown).contains("\"" + video + "\""));
                if (film || early) mine(item, shown, id, kind, of);
            }
            byte[] fresh = Stremio.meta(screen, Brain.TITLE, kind, id, video);
            if (of != account || asked.get(id) != turn) return;
            if (fresh != null) keep(cached.getName(), fresh, of);
            byte[] page = fresh != null ? fresh : shown;
            if (page == null) {
                session.deliver(Stremio.about("unloaded", id));
                session.deliver(Stremio.about("unread", id));
            }
            if (page != null && item != null) mine(item, page, id, kind, of);
        });
    }

    private void mine(JSONObject item, byte[] page, String id, String kind, int of) {
        try {
            String[] chosen = Account.choice(screen, id);
            item.put("addon", chosen[0]).put("binge", chosen[1]);
            byte[] title = page;
            if (title == null) {
                // Enough of a title update for the account's state: a film has no episodes to list.
                title = Stremio.bytes(new JSONObject().put("title",
                        new JSONObject().put("card", new JSONObject().put("id", id).put("kind", kind))).toString());
            }
            byte[] mine = Brain.digest(Brain.MINE, title, bytes(item.toString()), bytes(Stremio.now()));
            if (of != account) return;
            if (mine != null) session.deliver(mine);
            else session.deliver(Stremio.about("unread", id));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Another service's page for a title, in its app when it has one. */
    private void open(String url) {
        // Checked in Blood too: an addon names this.
        if (!url.startsWith("https://")) return;
        try {
            screen.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(screen, "Nothing on this device opens that", Toast.LENGTH_LONG).show();
        }
    }

    private void play(JSONObject e) {
        Intent intent = new Intent(screen, PlayerActivity.class)
                .putExtra("url", e.optString("url"))
                .putExtra("title", e.optString("label"))
                .putExtra("id", e.optString("video"))
                .putExtra("meta", e.optString("id"))
                .putExtra("type", e.optString("kind"))
                .putExtra("position", e.optLong("position"))
                .putExtra("addon", e.optString("addon"))
                .putExtra("binge", e.optString("binge"));
        screen.startActivity(intent);
    }

    /**
     * A change the viewer chose (`bloodstremio.core.Effect` `write`), made on the account's current item,
     * then show what the account now holds.
     */
    private void change(String kind, String id, String name, String poster, String what) {
        String key = Account.key(screen);
        if (key == null) return;
        writer.execute(() -> {
            try {
                byte[] now = bytes(Stremio.now());
                byte[] item = Brain.digest(Brain.FIRST_ITEM, Stremio.library(key, id), null, null);
                boolean fresh = item == null;
                if (fresh && (what.equals("add") || what.startsWith("watched"))) {
                    // Saved for good, or the hidden entry that only carries the mark.
                    item = Brain.digest(Brain.NEW_ITEM, null, Stremio.about("id", id, "kind", kind, "name", name,
                            "poster", poster, "video", what.equals("add") ? "keep" : ""), now);
                }
                if (item == null) return;
                byte[] changed;
                switch (what) {
                    case "add": changed = fresh ? item : Brain.digest(Brain.ADD, item, null, now); break;
                    case "remove": changed = Brain.digest(Brain.REMOVE, item, null, now); break;
                    case "watched":
                    case "unwatched": changed = Brain.digest(Brain.MARK, item, bytes(what), now); break;
                    case "dismiss": changed = Brain.digest(Brain.DISMISS, item, bytes(""), now); break;
                    case "dismiss_new": changed = Brain.digest(Brain.DISMISS, item, bytes("seen"), now); break;
                    default: {
                        // "watched:<video>" or "unwatched:<video>": one episode, by the series' list.
                        int colon = what.indexOf(':');
                        if (colon < 0) return;
                        String video = what.substring(colon + 1);
                        byte[] page = Stremio.metaPreferred(screen, Brain.TITLE, kind, id, video);
                        if (page == null) return;
                        changed = Brain.digest(Brain.MARK_EPISODE, item,
                                bytes(what.substring(0, colon) + "\n" + video + "\n" + Stremio.text(page)), now);
                    }
                }
                if (changed != null) Stremio.put(key, changed);
            } catch (IOException e) {
                Log.w(TAG, "library not changed: " + e.getClass().getSimpleName());
            }
            screen.runOnUiThread(() -> {
                refresh(true);
                title(kind, id);
            });
        });
    }

    /** Shows an update and caches it, unless the account changed meanwhile. */
    private void keep(String name, byte[] update, int of) {
        screen.runOnUiThread(() -> {
            if (of != account || closed) return;
            session.deliver(update);
            disk.execute(() -> write(name, update, of));
        });
    }

    /** Where a title's page is cached: the player reads it too. */
    static File titleFile(Context context, String id) {
        return new File(context.getFilesDir(), "home/title-" + Http.name(id));
    }

    private void write(String name, byte[] data, int of) {
        synchronized (DISK) {
            if (of != account) return;
            try {
                Http.write(new File(cache, name), data);
            } catch (IOException e) {
                Log.w(TAG, "home not cached: " + e.getClass().getSimpleName());
            }
        }
    }

    /** Drops cached rows of catalogs the account no longer has, and the oldest title caches. */
    private void forget(JSONArray keys) throws JSONException {
        Set<String> wanted = new HashSet<>();
        for (int i = 0; i < keys.length(); i++) wanted.add("row-" + Http.name(keys.getString(i)));
        File[] files = cache.listFiles();
        if (files == null) return;
        for (File f : files) if (f.getName().startsWith("row-") && !wanted.contains(f.getName())) f.delete();
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        int metas = 0, titles = 0;
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith("meta-") && ++metas > KEPT || n.startsWith("title-") && ++titles > KEPT) f.delete();
        }
    }

    private static byte[] bytes(String s) {
        return Stremio.bytes(s);
    }

    private static long ms(long since) {
        return (System.nanoTime() - since) / 1_000_000;
    }
}
