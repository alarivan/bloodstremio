package app.bloodstremio;

import android.app.Activity;
import android.app.NativeActivity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * The app's screen: drawn natively (Blood and GLES). Java only fetches, decodes and caches, and
 * hands the results over on the UI thread.
 */
public final class HomeActivity extends NativeActivity implements Host {
    /** The screen that shows the account, for {@link AccountReceiver}. UI thread only. */
    static HomeActivity current;
    /** Whether the screen is visible: only then may it bring itself or the player forward. */
    boolean started;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Session session;
    private Images images;

    private native void nativeUpdate(byte[] update);
    private native void nativeImage(byte[] url, Bitmap bitmap);

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved); // loads libbloodstremio.so, which registers the screen's natives
        Brain.digest(Brain.FIRST_ITEM, new byte[0], null, null); // and `Brain`'s, through JNI_OnLoad
        current = this;
        float dp = getResources().getDisplayMetrics().density;
        images = new Images(this, dp);
        session = new Session(this);
        session.start();
        deliver(Phones.update(this, "", false));
        RemoteService.sync(this);
        intent(getIntent());
        takePending();
    }

    /** Shows what {@link Session#pending} holds. */
    void takePending() {
        byte[] asked = Session.pending;
        if (asked == null) return;
        Session.pending = null;
        PlayerActivity.superseded();
        deliver(asked);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        intent(intent);
        takePending();
    }

    /**
     * An agent's intents: `open` a title (with `type`, and `video` for an episode), a `screen`
     * (library with `sort` and `type`, search with `query`, or settings), the `accent` preset, or `set` as `name=value`
     * ({@link Options#set}). Taken only through the {@code Control} alias, which needs DUMP: the launcher
     * entry is open to every app.
     */
    private void intent(Intent intent) {
        if (!intent.getComponent().getClassName().equals("app.bloodstremio.Control")) return;
        try {
            String accent = intent.getStringExtra("accent");
            if (accent != null) {
                if (Theme.setAccent(this, accent)) session.showAccent();
                else Log.w("BloodstremioHome", "no accent preset of that name");
            }
            String set = intent.getStringExtra("set");
            if (set != null) {
                String[] pair = set.split("=", 2);
                if (pair.length == 2 && Options.set(this, pair[0], pair[1])) session.showSettings();
                else Log.w("BloodstremioHome", "no such setting or value");
            }
            String open = intent.getStringExtra("open"), shown = intent.getStringExtra("screen");
            if (open != null) {
                String type = intent.getStringExtra("type"), video = intent.getStringExtra("video");
                deliver(Stremio.bytes(new JSONObject().put("open", new JSONObject().put("id", open)
                        .put("kind", type == null ? "" : type).put("video", video == null ? "" : video)).toString()));
            } else if (shown != null) {
                String sort = intent.getStringExtra("sort"), type = intent.getStringExtra("type");
                deliver(Stremio.bytes(new JSONObject().put("screen", shown).put("sort", sort == null ? "" : sort)
                        .put("kind", type == null ? "" : type)
                        .put("query", intent.getStringExtra("query") == null ? "" : intent.getStringExtra("query")).toString()));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
    }

    @Override protected void onStop() {
        started = false;
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        session.resume();
    }

    @Override protected void onPause() {
        session.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (current == this) current = null;
        session.close();
        images.close();
        super.onDestroy();
    }

    void accountChanged() {
        session.accountChanged();
    }

    /** A setting was changed from outside the screen. */
    void settingsMoved() {
        session.showAccent();
        session.showSettings();
    }

    @Override public Activity activity() {
        return this;
    }

    @Override public String asset() {
        return "bloodstremio.apk";
    }

    @Override public void effect(JSONObject e) {
        switch (e.optString("op")) {
            case "pairing_open": Phones.openPairing(this); break;
            case "pairing_close": Phones.closePairing(this); break;
            case "unpair": Phones.removeAll(this); break;
            default: Log.w("BloodstremioHome", "unknown effect");
        }
    }

    /** A home update, from any thread. */
    @Override public void deliver(byte[] update) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!isDestroyed()) nativeUpdate(update);
        } else {
            main.post(() -> deliver(update));
        }
    }

    /** A decoded image (null when it failed), from any thread. */
    void deliverImage(byte[] url, Bitmap bitmap) {
        main.post(() -> {
            if (!isDestroyed()) nativeImage(url, bitmap);
            if (bitmap != null) bitmap.recycle(); // the renderer has its own copy
        });
    }

    // Called from native on the UI thread.
    @SuppressWarnings("unused")
    private void wantImages(byte[][] urls, boolean[] wide) {
        images.want(urls, wide);
    }

    @SuppressWarnings("unused")
    private void nativeEffect(byte[] json) {
        try {
            JSONObject asked = new JSONObject(Stremio.text(json));
            // After the key event that asked: an update sent from inside it waits for another to push it.
            main.post(() -> session.loader.effect(asked));
        } catch (JSONException e) {
            Log.w("BloodstremioHome", "effect not understood");
        }
    }
}
