package app.bloodstremio;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.Util;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioCapabilities;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Plays one video, an https address or a {@code torrent:} link. Driven by the remote, and from a computer by {@code am start} extras and
 * the {@code app.bloodstremio.tv.CONTROL} broadcast. {@code player.json} reports what it is doing:
 * {@code adb shell cat /sdcard/Android/data/app.bloodstremio.tv/files/player.json}.
 *
 * <p>Extras: {@code url}, {@code title}, {@code id} (the video), {@code position}; with {@code meta} and
 * {@code type} progress goes to the account and a series gets its next episode, played from the source
 * matching {@code addon} and {@code binge}.
 *
 * <p>Settings, as extras or as {@code cmd} with {@code --es value}: {@code sub_size}
 * small|medium|large|xlarge, {@code sub_style} outline|shadow|box, {@code sub_lang} off|auto|language,
 * {@code audio_lang} auto|language. The last two are remembered for this show. Other commands:
 * pause, resume, stop, seekby ({@code --el ms}), next, previous, skip.
 *
 * <p>Remote with the controls away: OK presses the skip or next button if there is one, else pauses
 * and brings the controls; left/right seek; up subtitles, down audio. With the controls up the arrows
 * stay in them (up from the seek bar and down from the buttons close them). Back cancels the next
 * episode's countdown, then closes the panel or controls, then leaves.
 */
public final class PlayerActivity extends Activity implements Player.Listener {
    private static final String TAG = "BloodstremioPlayer";
    private static final String CONTROL = "app.bloodstremio.tv.CONTROL";
    private static final long COUNTDOWN_MS = 10_000;
    /** Where the countdown starts when nobody knows where the credits do. */
    private static final long NEAR_END_MS = 15_000;
    /** How long a switch waits for its source's addon before the title screen offers the others. */
    private static final long FIND_MS = 8_000;
    /** How old an answer asked ahead may be before it is asked again. */
    private static final long AHEAD_MS = 20 * 60_000;

    /** The phone's paired TV, offered in the player; empty without one. UI thread. */
    static String castTo = "";
    /** Takes what the player is showing to the phone's screen, which answers with {@link #answered}. UI thread. */
    static Consumer<String> cast;
    /**
     * "Watch on TV" waits for the TV's answer, and nothing plays here meanwhile. Outlives the player, which
     * Android may destroy and make again. Another video opened ends the wait: the answer is not for it.
     */
    private static boolean asking;
    /**
     * What the player says about "Watch on TV": while it waits, and after a wait that ended unsure until
     * Play. Stays over torrent status and controls, and across a remade player.
     */
    private static String waitingNote = "";
    private boolean askedPlaying;
    /** The TV was asked and has not said no: loading does not start the video, in a remade player either. */
    private boolean held;
    /** A seek made while held, which the account has not heard of. */
    private boolean sought;
    /** The next episode's source, asked for while this one plays; and the one a switch waits on. */
    private Lookup ahead, wanted;
    /** Forward or back: the switch that leaving the app interrupted, else null. */
    private Boolean interrupted;
    private boolean switchingForward;
    /** This video has shown its first frame. */
    private boolean pictured;
    /** The screens behind have been told where this player was when it closed. */
    private boolean told, closing;
    private long tapped;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ExoPlayer player;
    /** Downloads what a `torrent:` url names; null for any other url, and while stopped. */
    private Torrent torrent;
    /** The message on screen says why the torrent has nothing to show yet. */
    private boolean stalling;
    private PlayerView view;
    private PlayerOverlay overlay;
    private String id = "", title = "", url = "", meta = "", type = "", addon = "", binge = "";
    private String error;
    boolean started;
    private Progress progress;
    private int sinceReport, sincePush, sinceWrite;
    private boolean switching;
    private PlayerPrefs prefs;
    private PlayerSkips skips;
    /** Where OK skips to inside an intro or recap, else -1. */
    private long skipTo = -1;
    private boolean counting, cancelled;
    /** The settings' say: whether the next episode starts by itself, and what skipping does. */
    private boolean autoplay, offering;
    private String skipping;
    /** Segment kinds already skipped by themselves, so going back to one stays. */
    private int skipped;
    /** The countdown: time left while frozen, and when it fires while running (else 0). */
    private long countLeft, countEnd;
    /** The remembered tracks are still to be picked out of this video's. */
    private boolean restore;
    private final Runnable countdownDone = () -> {
        countEnd = 0;
        counting = false;
        playEpisode(true);
    };
    private final Runnable giveUp = () -> {
        if (switching && !isFinishing()) choose(wanted);
    };
    private final ExecutorService net = Executors.newCachedThreadPool();

    /** Once a second: the bar, the next-episode offer, and now and then the account. */
    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            if (++sinceWrite >= 5) {
                sinceWrite = 0;
                writeState();
            }
            if (player.isPlaying()) {
                if (++sinceReport >= 30) {
                    sinceReport = 0;
                    report(false);
                }
                if (++sincePush >= 180) {
                    sincePush = 0;
                    push();
                }
            }
            tick();
            main.postDelayed(this, 1000);
        }
    };

    /** The player on screen, for a paired phone. UI thread only. */
    static PlayerActivity current;

    private final BroadcastReceiver control = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            control(String.valueOf(intent.getStringExtra("cmd")), intent.getLongExtra("ms", 0), text(intent, "value"));
        }
    };

    /** What `adb` and a paired phone ask of the player; false for a command or value it has not. UI thread. */
    boolean control(String cmd, long ms, String value) {
        leaving = false;
        Log.i(TAG, "control " + cmd + " " + ms);
        // Behind another screen there is no surface: what starts a video comes back to the front first.
        if (!started && (cmd.equals("resume") || cmd.equals("next") || cmd.equals("previous"))) {
            startActivity(new Intent(PlayerActivity.this, PlayerActivity.class));
        }
        switch (cmd) {
            case "pause": player.pause(); break;
            case "resume": leaving = !player.isPlaying(); player.play(); break;
            case "stop": finish(); break;
            case "seekby": seekTo(player.getCurrentPosition() + ms); break;
            case "next": playEpisode(true); break;
            case "previous": playEpisode(false); break;
            case "skip": if (skipTo >= 0) act(); break;
            default:
                boolean known = setting(cmd, value);
                if (!known) Log.w(TAG, "unknown cmd or value " + cmd);
                chooseTracks();
                return known;
        }
        return true;
    }

    /** What is playing, for a phone (`bloodstremio.remote.Playing`). UI thread. */
    JSONObject playing() throws JSONException {
        long duration = player.getDuration(), position = player.getCurrentPosition();
        return new JSONObject().put("id", id).put("title", title)
                .put("position", Math.max(0, duration == C.TIME_UNSET ? position : Math.min(position, duration)))
                .put("duration", duration == C.TIME_UNSET ? 0 : duration)
                .put("paused", !player.getPlayWhenReady())
                .put("action", counting || offering ? "next" : skipTo >= 0 ? "skip" : "")
                .put("meta", meta).put("addon", addon).put("binge", binge).put("account", Account.tag(this))
                .put("shown", started).put("rendered", pictured);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        current = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // Redirects from a debrid link may cross http/https.
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true);
        // No tunneling: the MTK decoder fails mid-stream in that mode.
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override protected AudioSink buildAudioSink(Context context, boolean floatOutput, boolean trackParams) {
                return new DefaultAudioSink.Builder().setAudioCapabilities(audioCapabilities())
                        .setEnableFloatOutput(floatOutput).setEnableAudioTrackPlaybackParams(trackParams).build();
            }
        };
        player = new ExoPlayer.Builder(this, renderers.setEnableDecoderFallback(true))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http)))
                .setSeekBackIncrementMs(10_000)
                .setSeekForwardIncrementMs(10_000)
                .build();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        // A file's "default" subtitle flag must not switch on another language's subtitles (some
        // releases mark Turkish as default).
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT).build());
        player.addListener(this);

        view = new PlayerView(this);
        view.setPlayer(player);
        view.setUseController(false);
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        view.setBackgroundColor(Color.BLACK);
        prefs = new PlayerPrefs(this);
        SubtitleView subtitles = view.getSubtitleView();
        prefs.style(subtitles);
        overlay = new PlayerOverlay(this, prefs);
        overlay.changed = () -> {
            placeSubtitles();
            updateCountdown();
        };
        // The video's shape moves the subtitle area; wait for that layout to end.
        subtitles.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> v.post(this::placeSubtitles));

        FrameLayout root = new FrameLayout(this);
        root.addView(view);
        root.addView(overlay);
        setContentView(root);
        if (PlayerOverlay.touched(this)) touchScreen();

        // Only adb and the system hold DUMP.
        // Exported for `adb` (the DUMP holder); Android 14 insists it is said.
        registerReceiver(control, new IntentFilter(CONTROL), Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED);
        // Restored after Android ended the process: what was playing then, not what it was started with.
        Bundle was = saved == null ? null : saved.getBundle("playing");
        if (was == null) {
            asking = false;
            waitingNote = "";
        } else {
            held = was.getBoolean("held");
            // Still here unless Android ended the process.
            if (waitingNote.isEmpty()) waitingNote = was.getString("note", "");
        }
        load(was == null ? getIntent() : new Intent().putExtras(was));
    }

    /** A phone: the whole screen, and fingers for the remote's buttons. */
    private void touchScreen() {
        overlay.cast = castTo;
        overlay.touch = new PlayerOverlay.Touch() {
            @Override public void press(int what, float across) {
                tap(what, across);
            }

            @Override public void seek(float fraction) {
                leaving = false;
                if (duration() > 0) seekTo((long) (fraction * duration()));
                // The finger stopped the timer; nothing to seek in yet must not leave it stopped.
                else overlay.refresh();
            }
        };
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController bars = getWindow().getDecorView().getWindowInsetsController();
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsets.Type.systemBars());
        }
    }

    private void tap(int what, float across) {
        leaving = false;
        if (overlay.picking()) {
            int[] tabs = {C.TRACK_TYPE_TEXT, C.TRACK_TYPE_AUDIO, PlayerOverlay.OPTIONS};
            if (what >= PlayerOverlay.PANEL_ROW) {
                if (overlay.point(what - PlayerOverlay.PANEL_ROW)) select();
            } else if (what >= PlayerOverlay.TAB) {
                if (tabs[what - PlayerOverlay.TAB] != overlay.pickedType()) overlay.pick(player, tabs[what - PlayerOverlay.TAB]);
            } else overlay.closePicker();
            return;
        }
        if (what == PlayerOverlay.NONE) {
            // A second tap on a side skips ten seconds; one tap shows or hides the controls.
            long now = SystemClock.uptimeMillis();
            boolean twice = now - tapped < 350 && (across < .35f || across > .65f);
            tapped = now;
            if (twice) seekTo(player.getCurrentPosition() + (across < .5f ? -10_000 : 10_000));
            else if (overlay.controls()) overlay.hide();
            else {
                overlay.show(player.getPlayWhenReady(), PlayerOverlay.PLAY);
                tick();
            }
            return;
        }
        if (what == PlayerOverlay.CLOSE) finish();
        else if (what == PlayerOverlay.CAST) watchOnTv();
        else {
            overlay.refresh();
            button(what);
        }
    }

    private void watchOnTv() {
        if (asking) return;
        if (cast == null) {
            Toast.makeText(this, "Open Bloodstremio again to watch on the TV.", Toast.LENGTH_LONG).show();
            return;
        }
        String now;
        try {
            now = new JSONObject().put("meta", meta).put("kind", type).put("video", id)
                    .put("addon", addon).put("binge", binge).put("position", player.getCurrentPosition()).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        // Where it is handed over from: nothing more of it is saved until it is watched here again.
        report(false);
        push();
        asking = true;
        held = true;
        askedPlaying = player.getPlayWhenReady();
        // An episode still being looked up must not start over the question.
        if (switching) {
            switching = false;
            overlay.message(null);
        }
        player.pause();
        // Stays up: the TV takes a moment to show the video, and this one stays paused until it does.
        waitingNote = "Asking " + castTo + "…";
        overlay.waiting(waitingNote);
        cast.accept(now);
    }

    /**
     * News for the waiting player. `mode`: "waiting" after 20 s without the film, "unsure" to stay
     * paused with the reason, else the TV refused it or cannot be reached and playing goes on here.
     * UI thread.
     */
    static void answered(String why, String mode) {
        if (!asking) return;
        if (mode.equals("waiting")) {
            waitingNote = why;
            if (current != null && !current.isFinishing()) current.overlay.waiting(why);
            return;
        }
        asking = false;
        boolean unsure = mode.equals("unsure");
        waitingNote = unsure ? why : "";
        // Left, or showing another video since: the app's screen says what came of it. Destroyed
        // meanwhile, the player comes back paused.
        if (current != null && !current.isFinishing()) current.handed(why, unsure);
    }

    private void handed(String why, boolean unsure) {
        // Unsure, it stays on the picture: the toast is gone by the time a viewer who left comes back.
        overlay.waiting(unsure ? why : null);
        overlay.message(null);
        if (why.isEmpty()) {
            finish();
            return;
        }
        Toast.makeText(this, why, Toast.LENGTH_LONG).show();
        if (unsure) return;
        release();
        if (!started) return;
        // A torrent that could not start before the question: tried again, as coming back does.
        if (refused != null) load(refused);
        else if (!askedPlaying) return;
        // It ran out while the next episode was being looked up: that is taken up again.
        else if (player.getPlaybackState() == Player.STATE_ENDED) onPlaybackStateChanged(Player.STATE_ENDED);
        else player.play();
    }

    /** Play here, chosen by the viewer: stop waiting and tell the phone not to watch the TV for it. */
    private void playHere() {
        cancelWait();
        release();
        if (refused != null) load(refused);
        else if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekTo(0);
            player.play();
        } else {
            player.play();
        }
        flash();
    }

    private void cancelWait() {
        asking = false;
        waitingNote = "";
        overlay.waiting(null);
        if (cast != null) cast.accept("cancel");
    }

    /** The player is closing with the TV still asked: the request stands, and no screen waits for it. */
    private void leaveWait() {
        asking = false;
        waitingNote = "";
        if (cast != null) cast.accept("closed");
    }

    /** One of the controls, by OK or a tap. */
    private void button(int which) {
        switch (which) {
            case PlayerOverlay.PREVIOUS: playEpisode(false); break;
            case PlayerOverlay.NEXT: playEpisode(true); break;
            case PlayerOverlay.SUBS: overlay.pick(player, C.TRACK_TYPE_TEXT); break;
            case PlayerOverlay.AUDIO: overlay.pick(player, C.TRACK_TYPE_AUDIO); break;
            case PlayerOverlay.SETTINGS: overlay.pick(player, PlayerOverlay.OPTIONS); break;
            case PlayerOverlay.ACTION: act(); break;
            default: toggle();
        }
    }

    /** The panel's row under the cursor: a setting, or a track to play and remember. */
    private void select() {
        String[] option = overlay.option();
        if (option != null) {
            setting(option[0], option[1]);
            return;
        }
        int kind = overlay.pickedType();
        String chosen = overlay.choose(player);
        if (chosen != null) prefs.setTrack(kind, PlayerPrefs.show(meta, id), chosen);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra("url")) {
            setIntent(intent);
            if (asking) cancelWait();
            // Closed while still held, if it is: a film handed to the TV leaves no place behind.
            closeProgress();
            asking = held = false;
            waitingNote = "";
            load(intent);
        }
    }

    /** A torrent that could not start: tried again, progress and all, when the screen comes back. */
    private Intent refused;
    /** Play was asked for: the controls leave once the video moves. */
    private boolean leaving;

    private void load(Intent intent) {
        refused = null;
        leaving = true;
        closeProgress();
        closeTorrent();
        url = text(intent, "url");
        title = text(intent, "title");
        id = text(intent, "id");
        meta = text(intent, "meta");
        type = text(intent, "type");
        addon = text(intent, "addon");
        binge = text(intent, "binge");
        error = null;
        switching = stalling = sought = false;
        pictured = false;
        ahead = wanted = null;
        interrupted = null;
        main.removeCallbacks(giveUp);
        main.removeCallbacks(countdownDone);
        counting = cancelled = offering = false;
        skipped = 0;
        autoplay = !Options.get(this, "autoplay").equals("off");
        skipping = Options.get(this, "skip");
        countEnd = 0;
        skipTo = -1;
        skips = new PlayerSkips();
        overlay.reset(title, type.equals("series"));
        if (asking || !waitingNote.isEmpty()) {
            overlay.waiting(waitingNote.isEmpty() ? "Asking " + castTo + "…" : waitingNote);
        }
        if (url.isEmpty()) {
            error = "no url";
            writeState();
            finish();
            return;
        }
        for (String name : new String[] {"sub_size", "sub_style", "sub_lang", "audio_lang"}) {
            if (intent.hasExtra(name) && !setting(name, text(intent, name))) Log.w(TAG, "bad " + name);
        }
        if (!open(intent.getLongExtra("position", 0))) {
            // Nothing of the video before this one may play on.
            player.clearMediaItems();
            refused = intent;
            return;
        }
        chooseTracks();
        player.prepare();
        if (!held) player.play();
        if (!meta.isEmpty() && !type.isEmpty()) {
            progress = new Progress(this, type, meta, id, title);
            if (!binge.isEmpty()) Account.choose(this, meta, addon, binge);
        }
        sinceReport = sincePush = 0;
        PlayerSkips wanted = skips;
        skips.fetch(id, net, () -> {
            if (wanted == skips) tick();
        });
        flash();
        writeState();
    }

    /** Gives the player `url` from `position`; false, having said why, when it is a torrent that cannot start. */
    private boolean open(long position) {
        if (!url.startsWith("torrent:")) {
            player.setMediaItem(MediaItem.fromUri(url), position);
            return true;
        }
        // Checked here too: `adb` can hand the player any link.
        String refused = Torrent.refusal(this);
        if (refused == null) torrent = Torrent.open(this, url);
        if (torrent == null) {
            player.stop();
            error = refused != null ? refused : "bad torrent link";
            fail(refused != null ? refused : "This torrent link can't be read.");
            writeState();
            return false;
        }
        // Finding peers can take far longer than a web server takes to send its first bytes.
        player.setMediaSource(new DefaultMediaSourceFactory(new DefaultHttpDataSource.Factory().setReadTimeoutMs(60_000))
                .createMediaSource(MediaItem.fromUri(torrent.url())), position);
        return true;
    }

    /** Ends the download and deletes what it fetched. The position and duration stay readable. */
    /** Torrents were turned off: one that is playing ends. UI thread. */
    void torrentsOff() {
        if (torrent == null) return;
        closeTorrent();
        finish();
    }

    private void closeTorrent() {
        if (torrent == null) return;
        // Stopped first, so the player does not report the vanished address as an error.
        player.stop();
        torrent.close();
        torrent = null;
    }

    private long duration() {
        long d = player.getDuration();
        return d == C.TIME_UNSET ? 0 : d;
    }

    // The account hears nothing of a film held for the TV: its place here is old, and the TV's is newer.
    private void report(boolean jumped) {
        // Without a length the report would be dropped, and a seek it should carry with it.
        if (progress == null || held || duration() <= 0) return;
        progress.report(player.getCurrentPosition(), duration(), jumped || sought);
        sought = false;
    }

    private void push() {
        if (progress != null && !held) progress.push();
    }

    /**
     * Watched here again: the same film is no longer held. A seek made meanwhile is reported as one, or
     * the next report would count the jump as time watched, or keep the later place.
     */
    private void release() {
        held = false;
        if (sought) report(false);
    }

    private void closeProgress() {
        if (sought) report(false);
        if (progress != null && !held) progress.close(player.getCurrentPosition(), duration());
        progress = null;
    }

    private void tick() {
        long duration = duration(), position = player.getCurrentPosition();
        Progress.Episode nextEpisode = progress == null ? null : progress.next;
        String nextName = nextEpisode == null ? null : nextEpisode.label;
        boolean due = false;
        if (nextName != null && duration > 0 && !switching && !cancelled) {
            long credits = skips.start(PlayerSkips.CREDITS, duration);
            long from = credits >= 0 ? credits : duration - NEAR_END_MS;
            due = from > 0 && position >= from;
        }
        offering = due && !autoplay;
        if ((due && autoplay) != counting) {
            main.removeCallbacks(countdownDone);
            counting = due && autoplay;
            countLeft = COUNTDOWN_MS;
            countEnd = 0;
        }
        skipTo = -1;
        String label = !due ? null : autoplay ? "Play next" : "Next episode";
        for (int kind = PlayerSkips.INTRO; !due && !skipping.equals("off") && kind <= PlayerSkips.RECAP; kind++) {
            long from = skips.start(kind, duration), to = skips.end(kind, duration);
            if (from >= 0 && position >= from && position < to - 1000) {
                if (skipping.equals("auto") && (skipped & 1 << kind) == 0 && player.isPlaying()) {
                    skipped |= 1 << kind;
                    main.post(() -> player.seekTo(to));
                    break;
                }
                label = kind == PlayerSkips.INTRO ? "Skip intro" : "Skip recap";
                skipTo = to;
                break;
            }
        }
        overlay.action(label, counting ? nextName : null);
        updateCountdown();
        overlay.position(player, duration, progress != null && progress.previous != null,
                nextName != null, progress == null || progress.current == null ? null : progress.current.label);
        if (torrent != null && torrent.lost()) {
            closeTorrent();
            stalling = false;
            error = Torrent.VPN_LOST;
            fail(error);
            writeState();
        }
        // Asked while this episode plays, so that the switch does not wait.
        if (!switching && nextEpisode != null && player.isPlaying()
                && (ahead == null || !ahead.fresh(nextEpisode))) {
            ahead = new Lookup(nextEpisode);
        }
        // Other messages (an error, "Finding…") keep the screen.
        if (error == null && !switching && !asking) {
            boolean waiting = torrent != null && player.getPlaybackState() == Player.STATE_BUFFERING;
            if (waiting) overlay.message(torrent.status());
            else if (stalling) overlay.message(null);
            stalling = waiting;
        }
    }

    /** Runs only while the video does and no panel is being read. */
    private void updateCountdown() {
        if (!counting) return;
        boolean run = player.isPlaying() && !overlay.picking();
        long now = SystemClock.uptimeMillis();
        if (run && countEnd == 0) {
            countEnd = now + countLeft;
            main.postDelayed(countdownDone, countLeft);
        } else if (!run && countEnd != 0) {
            countLeft = Math.max(0, countEnd - now);
            countEnd = 0;
            main.removeCallbacks(countdownDone);
        }
        overlay.countdown(countEnd != 0 ? countEnd - now : countLeft, COUNTDOWN_MS, run);
    }

    /** The skip or next button. */
    private void act() {
        if (counting || offering) playEpisode(true);
        else if (skipTo >= 0) player.seekTo(skipTo);
    }

    private void cancelNext() {
        cancelled = true;
        tick();
    }

    /**
     * The same release of another episode, as this one's addon answers. Only that addon can have it,
     * so no other is asked or waited for.
     */
    private final class Lookup {
        final Progress.Episode episode;
        private final long asked = SystemClock.elapsedRealtime();
        /** Where the release is, once offered. */
        String url;
        /** Answers still to come. */
        int owed;

        Lookup(Progress.Episode episode) {
            this.episode = episode;
            if (binge.isEmpty()) return;
            String wantAddon = addon, wantBinge = binge;
            owed = Stremio.sources(PlayerActivity.this, type, episode.video, false, wantAddon, net,
                    batch -> main.post(() -> take(batch, wantAddon, wantBinge)));
        }

        private void take(byte[] batch, String wantAddon, String wantBinge) {
            owed--;
            try {
                JSONArray list = batch == null ? null
                        : new JSONObject(Stremio.text(batch)).getJSONObject("sources").optJSONArray("list");
                for (int i = 0; url == null && list != null && i < list.length(); i++) {
                    JSONObject source = list.getJSONObject(i);
                    if (source.optString("addon").equals(wantAddon) && source.optString("binge").equals(wantBinge)) {
                        url = source.getString("url");
                    }
                }
            } catch (JSONException e) {
                Log.w(TAG, "sources not understood");
            }
            if (switching && wanted == this && !isFinishing()) advance();
        }

        /** Whether this still answers for {@code of}. */
        boolean fresh(Progress.Episode of) {
            return episode.video.equals(of.video) && SystemClock.elapsedRealtime() - asked < AHEAD_MS;
        }
    }

    /** The next or previous episode from the same release; without it, the title screen's sources. */
    private void playEpisode(boolean forward) {
        if (switching || asking) return;
        Progress.Episode next = progress == null ? null : forward ? progress.next : progress.previous;
        if (next == null) return;
        switching = true;
        switchingForward = forward;
        // Asked again unless its answer found the link, or it is still on its way.
        wanted = ahead != null && ahead.fresh(next) && (ahead.url != null || ahead.owed > 0)
                ? ahead : new Lookup(next);
        tick();
        // The viewer has moved on from a wait that ended unsure: its note would cover this.
        waitingNote = "";
        overlay.waiting(null);
        overlay.message("Finding " + next.tag + "…");
        main.removeCallbacks(giveUp);
        main.postDelayed(giveUp, FIND_MS);
        advance();
    }

    /** Plays what the switch waits for, or gives up on it once its addon has nothing more to say. */
    private void advance() {
        if (wanted.url != null) {
            String label = title.replaceAll(" S\\d+E\\d+$", "") + " " + wanted.episode.tag;
            // Asked for here, so it starts; the episode before is closed while still held, if it was.
            closeProgress();
            held = false;
            load(new Intent().putExtra("url", wanted.url).putExtra("title", label)
                    .putExtra("id", wanted.episode.video).putExtra("meta", meta).putExtra("type", type)
                    .putExtra("addon", addon).putExtra("binge", binge));
        } else if (wanted.owed == 0) choose(wanted);
    }

    /** The release is not to be had: the viewer chooses, on the title screen. */
    private void choose(Lookup lookup) {
        switching = false;
        main.removeCallbacks(giveUp);
        if (isFinishing()) return;
        Session.pending = Stremio.about("open", Stremio.object("id", meta, "kind", type, "video", lookup.episode.video));
        startActivity(getPackageManager().getLaunchIntentForPackage(getPackageName()));
        finish();
    }

    /**
     * Dolby and DTS go to the sound hardware undecoded: this TV's HAL takes them for its speakers,
     * which Media3 only detects over HDMI, and its MediaCodec decoders for them fail to start.
     */
    @SuppressWarnings("deprecation")
    private static AudioCapabilities audioCapabilities() {
        int[] supported = new int[] {AudioFormat.ENCODING_PCM_16BIT, 0, 0, 0, 0};
        int n = 1;
        for (int encoding : new int[] {AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_E_AC3,
                AudioFormat.ENCODING_DTS, AudioFormat.ENCODING_DTS_HD}) {
            if (AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, encoding) > 0) supported[n++] = encoding;
        }
        return new AudioCapabilities(Arrays.copyOf(supported, n), 8);
    }

    private static String text(Intent intent, String key) {
        String value = intent.getStringExtra(key);
        return value == null ? "" : value;
    }

    private void seekTo(long ms) {
        long duration = duration();
        if (duration > 0) ms = Math.min(ms, duration);
        player.seekTo(Math.max(0, ms));
        flash();
    }

    // --- settings ---

    /** False for a name or value that is not one. */
    private boolean setting(String name, String value) {
        switch (name) {
            case "sub_size":
            case "sub_style":
                if (!(name.equals("sub_size") ? prefs.setSize(value) : prefs.setStyle(value))) return false;
                prefs.style(view.getSubtitleView());
                overlay.invalidate();
                return true;
            case "sub_lang":
            case "audio_lang":
                int kind = name.equals("sub_lang") ? C.TRACK_TYPE_TEXT : C.TRACK_TYPE_AUDIO;
                boolean off = value.equals(PlayerPrefs.OFF);
                // Only subtitles can be off; "off" would otherwise pass for a language code.
                if (off ? kind != C.TRACK_TYPE_TEXT : !value.matches("auto|[a-zA-Z]{2,3}(-[a-zA-Z0-9]+)*")) return false;
                prefs.setTrack(kind, PlayerPrefs.show(meta, id), off ? PlayerPrefs.OFF
                        : value.equals("auto") ? null : Util.normalizeLanguageCode(value) + "\t");
                return true;
            default:
                return false;
        }
    }

    /** This show's remembered audio and subtitles, or Stremio's default, English. */
    private void chooseTracks() {
        String show = PlayerPrefs.show(meta, id);
        String text = prefs.track(C.TRACK_TYPE_TEXT, show), audio = prefs.track(C.TRACK_TYPE_AUDIO, show);
        // What this show remembers, else the settings' languages.
        String written = Options.get(this, "subtitles"), spoken = Options.get(this, "audio");
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverrides()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, PlayerPrefs.OFF.equals(text == null ? written : text))
                .setPreferredTextLanguages(languages(text, written))
                .setPreferredAudioLanguages(languages(audio, spoken))
                .build());
        restore = true;
        restoreTracks(player.getCurrentTracks());
    }

    /** The remembered language, then the settings' own; "original" and "off" prefer none. */
    private static String[] languages(String remembered, String otherwise) {
        String language = remembered == null || remembered.equals(PlayerPrefs.OFF) ? ""
                : remembered.substring(0, remembered.indexOf('\t'));
        List<String> out = new ArrayList<>(2);
        if (!language.isEmpty()) out.add(language);
        if (!otherwise.equals("original") && !otherwise.equals(PlayerPrefs.OFF)) out.add(otherwise);
        return out.toArray(new String[0]);
    }

    /** The preference picks a language; this picks the same track among several of it. */
    private void restoreTracks(Tracks tracks) {
        if (!restore || tracks.getGroups().isEmpty()) return;
        restore = false;
        String show = PlayerPrefs.show(meta, id);
        TrackSelectionParameters.Builder params = player.getTrackSelectionParameters().buildUpon();
        for (int kind : new int[] {C.TRACK_TYPE_TEXT, C.TRACK_TYPE_AUDIO}) {
            String remembered = prefs.track(kind, show);
            if (remembered == null || remembered.equals(PlayerPrefs.OFF)) continue;
            search:
            for (Tracks.Group group : tracks.getGroups()) {
                if (group.getType() != kind) continue;
                for (int i = 0; i < group.length; i++) {
                    Format f = group.getTrackFormat(i);
                    if (!group.isTrackSupported(i) || !remembered.equals((f.language == null ? "" : f.language)
                            + "\t" + (f.label == null ? "" : f.label))) continue;
                    params.addOverride(new TrackSelectionOverride(group.getMediaTrackGroup(), i));
                    break search;
                }
            }
        }
        player.setTrackSelectionParameters(params.build());
    }

    /** Keeps subtitles clear of the controls, the button and the panel. */
    private void placeSubtitles() {
        SubtitleView subtitles = view.getSubtitleView();
        int[] at = new int[2];
        subtitles.getLocationInWindow(at);
        int bottom = Math.max(0, at[1] + subtitles.getHeight() - overlay.subtitleBottom());
        int left = Math.max(0, overlay.subtitleLeft() - at[0]);
        if (bottom != subtitles.getPaddingBottom() || left != subtitles.getPaddingLeft()) {
            subtitles.setPadding(left, 0, 0, bottom);
        }
    }

    // --- remote ---

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && event.getRepeatCount() == 0;
        // The viewer is using the controls: they stay, unless this press asks to play.
        if (first) leaving = false;
        switch (key) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (first) toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (first && asking) {
                    playHere();
                } else if (first) {
                    // Already asked to play but still loading: no change of state would ask again.
                    leaving = !player.isPlaying();
                    player.play();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (first) player.pause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                if (first) finish();
                return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (first) playEpisode(true);
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (first) playEpisode(false);
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (down) step(event, key == KeyEvent.KEYCODE_MEDIA_REWIND ? -1 : 1);
                return true;
            case KeyEvent.KEYCODE_CAPTIONS:
                if (first) overlay.pick(player, C.TRACK_TYPE_TEXT);
                return true;
            case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK:
                if (first) overlay.pick(player, C.TRACK_TYPE_AUDIO);
                return true;
        }
        boolean select = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        // An open panel takes the D-pad.
        if (overlay.picking()) {
            if (key == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP) overlay.closePicker();
                return true;
            }
            // Up and down repeat while held, to get through long lists; the rest act once a press.
            if (down && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN)) {
                overlay.move(key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
            } else if (first) {
                if (key == KeyEvent.KEYCODE_DPAD_LEFT) overlay.turn(player, -1);
                else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) overlay.turn(player, 1);
                else if (select) select();
            }
            return true;
        }
        boolean shown = overlay.controls();
        // OK held a moment on Play must not restart the timer its own press set short.
        if (down && shown && (first || key != KeyEvent.KEYCODE_DPAD_CENTER && key != KeyEvent.KEYCODE_ENTER)) overlay.refresh();
        switch (key) {
            case KeyEvent.KEYCODE_BACK:
                if (!counting && !shown) return super.dispatchKeyEvent(event);
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    if (counting) cancelNext();
                    else overlay.hide();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (first) {
                    if (!shown) overlay.pick(player, C.TRACK_TYPE_TEXT);
                    else if (overlay.focus() == PlayerOverlay.SEEK) overlay.hide();
                    else overlay.seekFocus(true);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (first) {
                    if (!shown) {
                        overlay.show(player.getPlayWhenReady(), PlayerOverlay.PLAY);
                        tick();
                    } else if (overlay.focus() == PlayerOverlay.SEEK) overlay.seekFocus(false);
                    else overlay.hide();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) {
                    int by = key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
                    if (shown && overlay.focus() != PlayerOverlay.SEEK) overlay.navigate(by);
                    else {
                        step(event, by);
                        // Seeking from the bare picture leaves the arrows on the seek bar.
                        overlay.seekFocus(true);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (!first) return true;
                // Pressed twice to start a video, the second OK arrives here before the picture: it
                // is not a pause. One the arrows led to is meant. While waiting for the TV, the
                // first OK is the viewer asking to play here.
                if (!pictured && !overlay.steered() && !asking) return true;
                if (!shown) {
                    if (!asking && (counting || offering || skipTo >= 0)) act();
                    else {
                        overlay.show(player.getPlayWhenReady(), PlayerOverlay.PLAY);
                        toggle();
                    }
                    return true;
                }
                button(overlay.focus());
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    /** A press moves 10 s; holding moves 30 s every fifth key repeat (about four times a second). */
    private void step(KeyEvent event, int direction) {
        int repeat = event.getRepeatCount();
        if (repeat == 0) seekTo(player.getCurrentPosition() + direction * 10_000L);
        else if (repeat % 5 == 0) seekTo(player.getCurrentPosition() + direction * 30_000L);
    }

    private void toggle() {
        if (switching) return;
        if (asking) {
            playHere();
            return;
        }
        if (player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED) player.pause();
        else if (player.getPlaybackState() == Player.STATE_ENDED) { player.seekTo(0); player.play(); }
        else player.play();
        flash();
    }

    /** The controls, for a few seconds (they stay while paused). */
    private void flash() {
        overlay.show(player.getPlayWhenReady(), PlayerOverlay.SEEK);
        tick();
    }

    // --- state ---

    @Override public void onRenderedFirstFrame() {
        pictured = true;
    }

    @Override public void onIsPlayingChanged(boolean playing) {
        if (playing && leaving) {
            leaving = false;
            // After the press that asked has finished: it restarts the controls' own timer.
            main.post(overlay::leave);
        }
        updateCountdown();
        writeState();
    }

    @Override public void onPlaybackStateChanged(int state) {
        writeState();
        // The first report once the duration is known, so Continue Watching has it at once.
        if (state == Player.STATE_READY) {
            report(false);
            tick();
        }
        // Ended while the next episode, already asked for, is still being looked up: wait for it.
        if (state == Player.STATE_ENDED && !switching && !asking) {
            if (autoplay && !cancelled && progress != null && progress.next != null) playEpisode(true);
            else finish();
        }
    }

    @Override public void onPlayWhenReadyChanged(boolean play, int reason) {
        // Whatever asked to play: the TV may be about to.
        if (play && asking) {
            player.pause();
            return;
        }
        if (play) {
            release();
            waitingNote = "";
            overlay.waiting(null);
        }
        writeState();
        leaving = play;
        if (started) flash();
        if (!play) {
            report(false);
            push();
        }
    }

    @Override public void onPositionDiscontinuity(Player.PositionInfo from, Player.PositionInfo to, int reason) {
        writeState();
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            sought |= held;
            report(true);
            tick();
        }
    }

    @Override public void onPlayerError(PlaybackException e) {
        Throwable cause = e;
        while (cause.getCause() != null) cause = cause.getCause();
        error = e.getErrorCodeName() + ": " + cause.getMessage();
        Log.e(TAG, error, e);
        // The engine's own reason (no space, no video in it), which it answers the player with.
        String why = torrent != null && (torrent.lost() || e.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
                ? torrent.status() : plainly(e.errorCode, torrent != null);
        // Nothing more is downloaded or shared behind an error.
        stalling = false;
        closeTorrent();
        fail(why);
        writeState();
    }

    /** Why this video will not play, kept on screen; a switch under way keeps its note above it. */
    private void fail(String why) {
        overlay.fail(title + "\n" + why + "\nPress Back to pick another source.");
        if (!switching) overlay.message(null);
    }

    /** What went wrong, for someone who does not read error codes (they are in the log). */
    private static String plainly(int code, boolean torrent) {
        // A torrent's reading errors are its peers', not this address's or the internet's.
        if (torrent && code / 1000 == 2) return "No data from this torrent. One with more seeders may work.";
        if (code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) {
            return "Couldn't reach this source. Check the TV's internet.";
        }
        // Media3 groups its codes by thousands: 2 reading, 3 and 4 understanding, 5 sound.
        switch (code / 1000) {
            case 2: return "This source is no longer available.";
            case 3:
            case 4: return "This TV can't play this video.";
            case 5: return "This TV can't play this sound.";
            default: return "Playback failed.";
        }
    }

    /** A track the TV cannot decode plays as silence or black; say so instead. */
    @Override public void onTracksChanged(Tracks tracks) {
        overlay.tracks(tracks);
        restoreTracks(tracks);
        for (Tracks.Group group : tracks.getGroups()) {
            Format format = group.getTrackFormat(0);
            Log.i(TAG, "track type=" + group.getType() + " " + format.sampleMimeType + " " + format.codecs
                    + " " + format.width + "x" + format.height + " lang=" + format.language
                    + " supported=" + group.isSupported() + " selected=" + group.isSelected());
        }
        String missing = null;
        if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO)) missing = "video";
        else if (tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) missing = "audio";
        if (missing != null) {
            for (Tracks.Group group : tracks.getGroups()) {
                if (group.getType() == (missing.equals("video") ? C.TRACK_TYPE_VIDEO : C.TRACK_TYPE_AUDIO)) {
                    error = "unsupported " + missing + " " + group.getTrackFormat(0).sampleMimeType;
                }
            }
            // A track warning does not stop the picture: it is not the permanent failure message.
            overlay.message(title + "\nThis TV cannot play the " + missing + " format");
            writeState();
        }
    }

    private void writeState() {
        // The app's external directory, which adb reads without the app being debuggable.
        File dir = getExternalFilesDir(null);
        if (dir == null) return;
        JSONObject state = new JSONObject();
        try {
            long duration = player.getDuration();
            long position = player.getCurrentPosition();
            state.put("id", id).put("title", title)
                    .put("position", duration == C.TIME_UNSET ? position : Math.min(position, duration))
                    .put("duration", duration == C.TIME_UNSET ? 0 : duration)
                    .put("playing", player.isPlaying())
                    .put("ended", player.getPlaybackState() == Player.STATE_ENDED)
                    .put("error", error == null ? JSONObject.NULL : error);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        File tmp = new File(dir, "player.json.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(state.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "state not written", e);
            return;
        }
        // Readers see the old file or the new one, never half of either.
        if (!tmp.renameTo(new File(dir, "player.json"))) Log.w(TAG, "state not renamed");
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        main.post(heartbeat);
        if (refused != null) {
            // Not while the TV is asked: its answer takes this up.
            if (!asking) load(refused);
        } else if (torrent == null && url.startsWith("torrent:")) {
            // Stopping closed the torrent: the same one again, from where it was.
            error = null;
            overlay.fail(null);
            overlay.message(null);
            if (open(player.getCurrentPosition())) {
                chooseTracks();
                player.prepare();
            }
        }
        if (interrupted != null) {
            boolean forward = interrupted;
            interrupted = null;
            playEpisode(forward);
        }
    }

    /** The screen behind shows what was watched last, not what the player was opened with. */
    @Override protected void onPause() {
        super.onPause();
        if (isFinishing() && asking) leaveWait();
        reportPlayed();
    }

    /** Another title or episode is being opened: this player's place is not to be reported. */
    static void superseded() {
        if (current != null) current.told = true;
    }

    /** Also called as the player is destroyed: opening the app's icon closes a player left with Home. */
    private void reportPlayed() {
        // Not over a title the player is about to open itself.
        if (told || !(isFinishing() || closing)) return;
        if (meta.isEmpty() || Session.current == null) return;
        // Home has already taken another open, or is about to: this player's place is older news.
        if (Session.pending != null) { told = true; return; }
        told = true;
        Session.current.deliver(Stremio.about("played", Stremio.object("id", meta, "video", id,
                "position", Math.max(0, player.getCurrentPosition()), "duration", duration())));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        Bundle now = new Bundle();
        now.putString("url", url);
        now.putString("title", title);
        now.putString("id", id);
        now.putString("meta", meta);
        now.putString("type", type);
        now.putString("addon", addon);
        now.putString("binge", binge);
        now.putBoolean("held", held);
        now.putString("note", waitingNote);
        now.putLong("position", refused != null ? refused.getLongExtra("position", 0) : player.getCurrentPosition());
        out.putBundle("playing", now);
    }

    @Override protected void onStop() {
        started = false;
        main.removeCallbacks(heartbeat);
        // An episode still being looked up must not start unseen: coming back takes it up.
        if (switching) {
            switching = false;
            interrupted = switchingForward;
            main.removeCallbacks(giveUp);
            overlay.message(null);
        }
        player.pause();
        writeState();
        // Home may be all the viewer presses: what was watched must be saved now.
        report(false);
        push();
        // Nothing is uploaded or kept while the video is off screen.
        closeTorrent();
        // Home, or the screen off: no wait outlives the player's time on screen. The answer comes at once,
        // as "unsure".
        if (asking && !isChangingConfigurations() && cast != null) cast.accept("left");
        super.onStop();
    }

    @Override protected void onDestroy() {
        closing = true;
        reportPlayed();
        closeProgress();
        net.shutdown();
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(control);
        if (current == this) current = null;
        player.removeListener(this);
        closeTorrent();
        player.release();
        super.onDestroy();
    }
}
