package app.bloodstremio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.IBinder;

import java.util.function.Consumer;

/**
 * The TV's Play and Pause on the lock screen, and its volume on the phone's buttons while it plays. A
 * media session and its notification, run as a service
 * so the app behind them is not frozen: {@link MainActivity} still does the talking to the TV. It is
 * a connected device's service, not media playback's, which Android ends after ten minutes paused.
 */
public final class LockControls extends Service {
    /** Who sends a press to the TV: `pause`, `resume`, `volume_up` or `volume_down`. */
    static Consumer<String> press;
    /** Told when Android stops the service itself. */
    static Runnable stopped;

    private static final String CHANNEL = "tv";

    /** The service once it is in the foreground, and whether it is still to be. All on the main thread. */
    private static LockControls running;
    private static boolean wanted;

    private MediaSession session;

    /** Makes the volume buttons the TV's: Android gives them to a remote session that is playing. */
    private final VolumeProvider tvVolume = new VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE, 2, 1) {
        @Override public void onAdjustVolume(int direction) {
            // 0 is a key let go.
            if (direction == AudioManager.ADJUST_RAISE) send("volume_up");
            else if (direction == AudioManager.ADJUST_LOWER) send("volume_down");
        }
    };

    /** The TV plays nothing: the buttons are the phone's again while the controls linger. */
    static void idle() {
        if (running == null) return;
        running.session.setPlaybackToLocal(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build());
        running.session.setPlaybackState(state(true));
    }

    private static PlaybackState state(boolean paused) {
        return new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE)
                .setState(paused ? PlaybackState.STATE_PAUSED : PlaybackState.STATE_PLAYING,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, paused ? 0 : 1)
                .build();
    }

    static void show(Context context, String title, String tv, boolean paused) {
        wanted = true;
        Intent now = new Intent(context, LockControls.class)
                .putExtra("title", title).putExtra("tv", tv).putExtra("paused", paused);
        // Only the first may start it: a later start from the background is refused once Android has
        // taken the service out of the foreground.
        if (running != null) context.getSystemService(NotificationManager.class).notify(1, running.notification(now));
        else context.startForegroundService(now);
    }

    static void hide() {
        wanted = false;
        // One still starting stops itself: stopping it before it is in the foreground is a crash.
        if (running != null) running.stopSelf();
        running = null;
    }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "TV controls", NotificationManager.IMPORTANCE_LOW));
        session = new MediaSession(this, "tv");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() {
                send("resume");
            }

            @Override public void onPause() {
                send("pause");
            }
        });
        session.setActive(true);
    }

    private static void send(String action) {
        if (press != null) press.accept(action);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Before Android 13 the notification's own button comes here; later the session's callback.
        String action = intent.getAction();
        if (action != null) {
            send(action);
            return START_NOT_STICKY;
        }
        startForeground(1, notification(intent), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        running = this;
        if (!wanted) hide();
        return START_NOT_STICKY;
    }

    private Notification notification(Intent intent) {
        String title = intent.getStringExtra("title");
        String on = "On " + intent.getStringExtra("tv");
        boolean paused = intent.getBooleanExtra("paused", false);
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, on).build());
        session.setPlaybackState(state(paused));
        session.setPlaybackToRemote(tvVolume);
        PendingIntent button = PendingIntent.getService(this, 0,
                new Intent(this, LockControls.class).setAction(paused ? "resume" : "pause"),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(on)
                .setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this,
                        paused ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause),
                        paused ? "Play" : "Pause", button).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0))
                .build();
    }

    @Override public void onDestroy() {
        // hide() lets go of the service first, so one still held here was stopped by Android.
        if (running == this) {
            running = null;
            getSystemService(NotificationManager.class).cancel(1);
            if (stopped != null) stopped.run();
        }
        session.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
