package app.bloodstremio;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * What a paired phone may ask: play a title, control what is playing, and press OK and Back in this app.
 * Every line is checked by Blood ({@code bloodstremio.remote.check}) and, but for pairing, carries a token
 * the TV knows. Requests name titles by id only; nothing here takes a URL or reads the library. Settings
 * are those of playback and looks. OK does whatever it does to what is selected, as the TV's remote would.
 */
final class RemoteCommands {
    private static final String TAG = "BloodstremioRemote";

    /** A request the TV understood and cannot do; the message is shown on the phone. */
    private static final class Cannot extends Exception {
        Cannot(String why) {
            super(why);
        }
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());

    RemoteCommands(Context context) {
        this.context = context;
    }

    /** Blood's check of a request line, at this moment: an OK or Back grows too old. */
    private static JSONObject check(byte[] line) throws JSONException {
        byte[] checked = Brain.digest(Brain.REMOTE, line, null, Stremio.bytes(Long.toString(SystemClock.elapsedRealtime())));
        return checked == null ? new JSONObject().put("invalid", "not a request") : new JSONObject(Stremio.text(checked));
    }

    JSONObject answer(byte[] line) throws JSONException {
        JSONObject r = check(line);
        if (r.has("invalid")) return refuse(0, r.getString("invalid"));
        long id = r.getLong("id");
        String cmd = r.getString("cmd");
        if (cmd.equals("pair")) {
            String token = Phones.pair(context, r.getString("secret"), r.getString("name"));
            if (token == null) return refuse(id, "That code is no longer valid. Show a new one on the TV.");
            return ok(id).put("token", token);
        }
        if (!Phones.knows(context, r.getString("token"))) return refuse(id, "not paired");
        try {
            JSONObject data = run(cmd, r, line);
            return ok(id).put("data", data);
        } catch (Cannot e) {
            return new JSONObject().put("id", id).put("ok", false).put("error", e.getMessage());
        }
    }

    private static JSONObject ok(long id) throws JSONException {
        return new JSONObject().put("id", id).put("ok", true);
    }

    private static JSONObject refuse(long id, String why) throws JSONException {
        return new JSONObject().put("id", id).put("ok", false).put("error", why).put("close", true);
    }

    private JSONObject run(String cmd, JSONObject r, byte[] line) throws JSONException, Cannot {
        switch (cmd) {
            case "status": return status();
            case "play":
                show(new JSONObject().put("open", new JSONObject().put("id", r.getString("title"))
                        .put("kind", r.getString("kind")).put("video", r.getString("video")).put("play", true)
                        .put("addon", r.getString("addon")).put("binge", r.getString("binge"))
                        .put("position", r.getLong("seconds") * 1000)));
                break;
            case "control": return control(r.getString("action"), r.getLong("seconds"), "", line);
            case "show":
                show(new JSONObject().put("open", new JSONObject().put("id", r.getString("title"))
                        .put("kind", r.getString("kind")).put("video", r.getString("video"))));
                break;
            case "screen":
                show(new JSONObject().put("screen", r.getString("action")).put("query", r.getString("name")));
                break;
            case "set": set(r.getString("action"), r.getString("name")); break;
            case "subtitles": control("sub_lang", 0, r.getString("language"), line); break;
            case "audio": control("audio_lang", 0, r.getString("language"), line); break;
            default: throw new Cannot("unknown command");
        }
        return new JSONObject();
    }

    /** A playback or look setting; the values each takes are checked by {@link Options} and {@link Theme}. */
    private void set(String name, String value) throws Cannot {
        boolean done = onMain(() -> {
            HomeActivity home = HomeActivity.current;
            if (name.equals("accent")) {
                if (!Theme.setAccent(context, value)) return false;
                if (home != null) home.settingsMoved();
                return true;
            }
            if (!Options.set(context, name, value)) return false;
            if (home != null) home.settingsMoved();
            return true;
        });
        if (!done) throw new Cannot("The TV has no such value.");
    }

    private void key() throws Cannot {
        if (Account.key(context) == null) throw new Cannot("Sign in on the TV first.");
    }

    private boolean awake() {
        return context.getSystemService(PowerManager.class).isInteractive();
    }

    /** Brings the app up showing {@code update}. */
    private void show(JSONObject update) throws Cannot {
        key();
        if (!awake()) throw new Cannot("Turn the TV on first.");
        boolean blocked = onMain(() -> {
            if (hidden()) return true;
            Session.pending = Stremio.bytes(update.toString());
            context.startActivity(new Intent(context, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return false;
        });
        if (blocked) throw new Cannot("Open Bloodstremio on the TV first.");
    }

    /** Whether the app may not bring anything forward: Android 10 and later need it on screen. UI thread. */
    private static boolean hidden() {
        return Build.VERSION.SDK_INT >= 29
                && (HomeActivity.current == null || !HomeActivity.current.started)
                && (PlayerActivity.current == null || !PlayerActivity.current.started);
    }

    /**
     * The TV's volume, whatever is on screen; the TV shows its own bar. A step past either end says
     * {@code limit}: nothing got louder or quieter.
     */
    private JSONObject volume(int change) throws JSONException, Cannot {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio.isVolumeFixed()) throw new Cannot("This TV's volume can only be changed on the sound system.");
        int now = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        boolean end = change == AudioManager.ADJUST_RAISE && now == audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                || change == AudioManager.ADJUST_LOWER && now == audio.getStreamMinVolume(AudioManager.STREAM_MUSIC);
        boolean limit = end && stepSetsVolume(audio);
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, change, AudioManager.FLAG_SHOW_UI);
        return limit ? new JSONObject().put("limit", true) : new JSONObject();
    }

    /**
     * Whether the step Android keeps is what sets how loud it is. From Android 10 on, over HDMI it may be
     * the other device that sets it (CEC), and the step then stays at one end whatever is heard.
     */
    private static boolean stepSetsVolume(AudioManager audio) {
        if (Build.VERSION.SDK_INT < 29) return true;
        // Where the film's sound goes; before Android 13, everywhere it could.
        List<AudioDeviceInfo> outputs = Build.VERSION.SDK_INT >= 33
                ? audio.getAudioDevicesForAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                : Arrays.asList(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS));
        for (AudioDeviceInfo output : outputs) {
            int type = output.getType();
            if (type == AudioDeviceInfo.TYPE_HDMI || type == AudioDeviceInfo.TYPE_HDMI_ARC
                    || type == AudioDeviceInfo.TYPE_HDMI_EARC) return false;
        }
        return true;
    }

    /**
     * Presses a key of the TV remote on this app's own screen, and answers with the status after it. The key
     * goes into the window's own input path, as one from a keyboard on the screen would: it can reach no
     * other app. Injecting it as the system's would need a permission from Android 14 on.
     */
    private JSONObject press(int key, byte[] line) throws JSONException, Cannot {
        if (!awake()) throw new Cannot("Turn the TV on first.");
        boolean pressed = onMain(() -> {
            // A busy screen may have kept this waiting.
            if (check(line).has("invalid")) throw new Cannot("too late");
            Activity screen = focused(PlayerActivity.current) ? PlayerActivity.current
                    : focused(HomeActivity.current) ? HomeActivity.current : null;
            if (screen == null) return false;
            InputMethodManager keys = screen.getSystemService(InputMethodManager.class);
            View window = screen.getWindow().getDecorView();
            long now = SystemClock.uptimeMillis();
            keys.dispatchKeyEventFromInputMethod(window, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0));
            keys.dispatchKeyEventFromInputMethod(window, new KeyEvent(now, now, KeyEvent.ACTION_UP, key, 0));
            return true;
        });
        if (!pressed) throw new Cannot("Open Bloodstremio on the TV first.");
        try {
            return status();
        } catch (Cannot busy) {
            // The key is pressed: saying it was not would get it pressed twice.
            return new JSONObject();
        }
    }

    /** Whether this screen is the one in front, with nothing of another app over it. */
    private static boolean focused(Activity screen) {
        return screen != null && screen.hasWindowFocus();
    }

    private JSONObject control(String action, long seconds, String value, byte[] line) throws JSONException, Cannot {
        switch (action) {
            case "volume_up": return volume(AudioManager.ADJUST_RAISE);
            case "volume_down": return volume(AudioManager.ADJUST_LOWER);
            case "mute": return volume(AudioManager.ADJUST_TOGGLE_MUTE);
            case "unmute": return volume(AudioManager.ADJUST_UNMUTE);
            case "ok": return press(KeyEvent.KEYCODE_DPAD_CENTER, line);
            case "back": return press(KeyEvent.KEYCODE_BACK, line);
        }
        String cmd = action.equals("seek") ? "seekby" : action;
        boolean starts = cmd.equals("resume") || cmd.equals("next") || cmd.equals("previous");
        String refused = onMain(() -> {
            PlayerActivity player = PlayerActivity.current;
            if (player == null) return "Nothing is playing.";
            if (starts && hidden()) return "Open Bloodstremio on the TV first.";
            if (!player.control(cmd, seconds * 1000, value)) return "The TV has no such value.";
            return "";
        });
        if (!refused.isEmpty()) throw new Cannot(refused);
        return new JSONObject();
    }

    private JSONObject status() throws Cannot {
        JSONObject out = onMain(() -> {
            JSONObject o = new JSONObject();
            PlayerActivity player = PlayerActivity.current;
            // Back has closed it, though it is not destroyed yet.
            if (player != null && !player.isFinishing()) o.put("playing", player.playing());
            return o;
        });
        try {
            return out.put("awake", awake()).put("at", SystemClock.elapsedRealtime());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs on the UI thread, where the screen and the player live, and waits for it. */
    private <T> T onMain(Callable<T> work) throws Cannot {
        FutureTask<T> task = new FutureTask<>(work);
        main.post(task);
        try {
            return task.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            // Work given up on must not run later, when the screen is free again.
            task.cancel(false);
            Log.w(TAG, "screen: " + e.getClass().getSimpleName());
            throw new Cannot("The TV is busy.");
        } catch (InterruptedException e) {
            task.cancel(false);
            Thread.currentThread().interrupt();
            throw new Cannot("The TV is busy.");
        }
    }
}
