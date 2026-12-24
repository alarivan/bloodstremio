package app.bloodstremio;

import android.app.Activity;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Signs the TV in with a code approved on a phone, through the link service Stremio's TV apps use.
 * The screen shows the code ({@code bloodstremio.core.SignIn}); nothing is asked while it is not
 * on screen. The key that arrives is the phone's session, so signing out here only forgets it.
 */
final class SignIn {
    private static final String LINK = "https://link.stremio.com/api/v2/";
    private static final long CODE_MS = 10 * 60_000;

    private final Session session;
    private final Activity screen;
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> polling; // UI thread only.
    // Touched only on `io`.
    private String code = "", note = "";
    private long made;

    SignIn(Session session) {
        this.session = session;
        this.screen = session.host.activity();
    }

    /** Shows a code and waits for it; nothing when signed in already. UI thread, as is {@link #stop}. */
    void start() {
        if (polling == null && Account.key(screen) == null) {
            polling = io.scheduleWithFixedDelay(this::step, 0, 3, TimeUnit.SECONDS);
        }
    }

    void stop() {
        if (polling != null) polling.cancel(false);
        polling = null;
    }

    void close() {
        io.shutdownNow();
    }

    /** A new code, saying {@code why} above it. */
    void renew(String why) {
        if (io.isShutdown()) return;
        io.execute(() -> {
            note = why;
            code = "";
            step();
        });
    }

    private void step() {
        try {
            if (code.isEmpty() || System.currentTimeMillis() - made > CODE_MS) {
                JSONObject r = ask("create?type=Create").getJSONObject("result");
                code = r.getString("code");
                made = System.currentTimeMillis();
                show(code, r.getString("link").replace("https://", ""), r.getString("qrcode"), note);
                return;
            }
            JSONObject r = ask("read?type=Read&code=" + code).optJSONObject("result");
            String key = r == null ? "" : r.optString("authKey");
            if (!key.isEmpty()) screen.runOnUiThread(() -> signedIn(key));
        } catch (IOException | JSONException e) {
            Log.w("BloodstremioHome", "sign-in: " + e.getClass().getSimpleName());
            if (code.isEmpty()) show("", "", "", "Can't reach Stremio. Check the TV's internet.");
        }
    }

    private void signedIn(String key) {
        // The screen may have closed while the key travelled.
        if (io.isShutdown() || Account.key(screen) != null) return;
        Account.setKey(screen, key);
        io.execute(() -> {
            code = "";
            note = "";
        });
        session.accountChanged();
    }

    private static JSONObject ask(String what) throws IOException, JSONException {
        return new JSONObject(Stremio.text(Http.get(LINK + what)));
    }

    private void show(String code, String link, String qr, String note) {
        try {
            session.deliver(Stremio.bytes(new JSONObject().put("signin", new JSONObject().put("code", code)
                    .put("link", link).put("qr", qr).put("note", note)).toString()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
