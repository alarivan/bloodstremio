package app.bloodstremio;

import org.json.JSONException;
import org.json.JSONObject;

/** What the screen and the player share while the app runs: the account's loader, sign-in and updates. */
final class Session {
    /** UI thread only. */
    static Session current;
    /** A screen update asked for from elsewhere (a paired phone, the player), until the screen takes it. UI thread only. */
    static byte[] pending;

    final Host host;
    final HomeLoader loader;
    final SignIn signIn;
    final Updater updater;

    Session(Host host) {
        this.host = host;
        this.loader = new HomeLoader(this);
        this.signIn = new SignIn(this);
        this.updater = new Updater(this);
        current = this;
    }

    /** What the last run left, before the network is asked: in the first frame. */
    void start() {
        updater.check();
        showAccent();
        showSettings(); // before the cached rows, so hidden ones never appear
        loader.showCached();
    }

    void resume() {
        current = this;
        loader.refresh(false); // what was watched elsewhere since we were last on screen
        signIn.start();
    }

    void pause() {
        signIn.stop();
    }

    void close() {
        if (current == this) current = null;
        loader.close();
        updater.close();
        signIn.close();
    }

    void deliver(byte[] update) {
        host.deliver(update);
    }

    void showSettings() {
        try {
            deliver(Stremio.bytes(new JSONObject().put("settings", Options.json(host.activity())).toString()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    void showAccent() {
        try {
            deliver(Stremio.bytes(new JSONObject().put("accent", Theme.accent(host.activity())).toString()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    void accountChanged() {
        loader.accountChanged();
        if (Account.key(host.activity()) == null) signIn.start();
        else signIn.stop();
    }

    void newCode() {
        signIn.renew("");
    }

    /** Forgets the account on this device; {@code why} shows above the next sign-in code. */
    void signOut(String why) {
        Account.setKey(host.activity(), null);
        signIn.renew(why);
        accountChanged();
    }

    /** Playback wrote to the account: refetch what the screens show of it. */
    void accountMoved() {
        deliver(Stremio.bytes("{\"resumed\":true}"));
        loader.refresh(true);
    }
}
