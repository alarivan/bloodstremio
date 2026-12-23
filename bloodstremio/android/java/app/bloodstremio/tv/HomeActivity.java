package app.bloodstremio.tv;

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
public final class HomeActivity extends NativeActivity {
    /** The screen that shows the account, for {@link AccountReceiver}. UI thread only. */
    static HomeActivity current;

    private final Handler main = new Handler(Looper.getMainLooper());
    private HomeLoader loader;
    private Images images;
    private Updater updater;
    private SignIn signIn;

    private native void nativeUpdate(byte[] update);
    private native void nativeImage(byte[] url, Bitmap bitmap);

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved); // loads libbloodstremio.so, which registers the screen's natives
        Brain.digest(Brain.FIRST_ITEM, new byte[0], null, null); // and `Brain`'s, through JNI_OnLoad
        current = this;
        float dp = getResources().getDisplayMetrics().density;
        images = new Images(this, dp);
        loader = new HomeLoader(this);
        updater = new Updater(this);
        updater.check();
        signIn = new SignIn(this);
        showAccent();
        showSettings(); // before the cached rows, so hidden ones never appear
        loader.showCached();
        intent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        intent(intent);
    }

    private void showAccent() {
        try {
            deliver(Stremio.bytes(new JSONObject().put("accent", Theme.accent(this)).toString()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    void showSettings() {
        try {
            deliver(Stremio.bytes(new JSONObject().put("settings", Options.json(this)).toString()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * An agent's intents: `open` a title (with `type`, and `video` for an episode), a `screen`
     * (library with `sort` and `type`, search with `query`, or settings), the `accent` preset, or `set` as `name=value`
     * ({@link Options#set}).
     */
    private void intent(Intent intent) {
        try {
            String accent = intent.getStringExtra("accent");
            if (accent != null) {
                if (Theme.setAccent(this, accent)) showAccent();
                else Log.w("BloodstremioHome", "no accent preset of that name");
            }
            String set = intent.getStringExtra("set");
            if (set != null) {
                String[] pair = set.split("=", 2);
                if (pair.length == 2 && Options.set(this, pair[0], pair[1])) showSettings();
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

    @Override protected void onResume() {
        super.onResume();
        loader.refresh(false); // what was watched elsewhere since we were last on screen
        signIn.start();
    }

    @Override protected void onPause() {
        signIn.stop();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (current == this) current = null;
        loader.close();
        images.close();
        updater.close();
        signIn.close();
        super.onDestroy();
    }

    Updater updater() {
        return updater;
    }

    void accountChanged() {
        loader.accountChanged();
        if (Account.key(this) == null) signIn.start();
        else signIn.stop();
    }

    void newCode() {
        signIn.renew("");
    }

    /** Forgets the account on this TV; {@code why} shows above the next sign-in code. */
    void signOut(String why) {
        Account.setKey(this, null);
        signIn.renew(why);
        accountChanged();
    }

    /** Playback wrote to the account: refetch what the screens show of it. */
    void accountMoved() {
        deliver(Stremio.bytes("{\"resumed\":true}"));
        loader.refresh(true);
    }

    /** A home update, from any thread. */
    void deliver(byte[] update) {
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
    private void effect(byte[] json) {
        try {
            loader.effect(new JSONObject(Stremio.text(json)));
        } catch (JSONException e) {
            Log.w("BloodstremioHome", "effect not understood");
        }
    }
}
