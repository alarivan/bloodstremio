package app.bloodstremio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Lets a Garmin watch play and pause the TV and change its volume: answers what Garmin Connect, on this phone, asks for the
 * watch at an address only this phone can reach. Blood ({@code watch.blood}) reads the requests and
 * decides; it has its own link to the TV, so the app's screen may be gone. Runs only while the
 * setting is on and a TV is paired.
 */
public final class WatchService extends Service implements TvLink.Listener {
    private static final String TAG = "BloodstremioWatch", GARMIN_CONNECT = "com.garmin.android.apps.connectmobile";
    /** {@code WATCH_PORT} and {@code WATCH_LIMIT} in Blood; the watch app has the port too. */
    private static final int PORT = 47401, LIMIT_MS = 8_000;
    private static final int MAX_HEAD = 4096, READ_MS = 3_000;

    /** Another app has the port. UI thread. */
    static boolean blocked;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor readers = new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    /** Requests not yet answered, by the number Blood knows them by. UI thread. */
    private final Map<Long, Socket> asking = new HashMap<>();
    private long connections;
    private long watch;
    private TvLink link;
    private PowerManager.WakeLock awake;
    private ServerSocket server;
    private boolean opening;
    /** Requests taken and not yet closed: the phone stays awake for them. Guarded by {@link #awake}. */
    private int open;

    static boolean hasGarmin(Context context) {
        try {
            context.getPackageManager().getPackageInfo(GARMIN_CONNECT, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("remote", MODE_PRIVATE);
    }

    private static boolean wanted(Context context) {
        try {
            JSONObject saved = new JSONObject(preferences(context).getString("tv", "{}"));
            return saved.optBoolean("watch") && !saved.optString("token").isEmpty() && hasGarmin(context);
        } catch (JSONException e) {
            return false;
        }
    }

    /** Starts or stops the service to match what is saved; turned off, the watch is forgotten too. */
    static void sync(Context context) {
        Intent service = new Intent(context, WatchService.class);
        if (wanted(context)) {
            try {
                context.startForegroundService(service);
            } catch (RuntimeException e) {
                Log.w(TAG, "not started: " + e.getClass().getSimpleName());
            }
            return;
        }
        if (preferences(context).contains("watch")) preferences(context).edit().remove("watch").apply();
        context.stopService(service);
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("watch", "Garmin watch", NotificationManager.IMPORTANCE_LOW));
        watch = Core.watchOpen();
        link = new TvLink(this, this);
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bloodstremio:watch");
        awake.setReferenceCounted(false);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(2, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (IllegalStateException e) {
            // Android restarted the service after ending it, and does not let it back from here.
            Log.w(TAG, "not in the foreground: " + e.getClass().getSimpleName());
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!wanted(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // Tried again whenever the app is opened, if the port was taken.
        if (server == null && !opening) {
            opening = true;
            new Thread(this::listen, "watch-accept").start();
        }
        return START_STICKY;
    }

    private Notification notification() {
        return new Notification.Builder(this, "watch")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(blocked ? "Your Garmin watch can't reach Bloodstremio" : "Your Garmin watch can control the TV")
                .setContentText(blocked ? "Another app on this phone uses port " + PORT + ". Close it, then open Bloodstremio."
                        : "Turn it off in Bloodstremio's Settings")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build();
    }

    /** The port is ours, or not ({@code null}). UI thread. */
    private void listening(ServerSocket s) {
        opening = false;
        if (watch == 0) {
            if (s != null) close(s);
            return;
        }
        server = s;
        if (blocked == (s == null)) return;
        blocked = s == null;
        getSystemService(NotificationManager.class).notify(2, notification());
    }

    /** Takes requests until the service ends. */
    private void listen() {
        try (ServerSocket s = new ServerSocket()) {
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), PORT));
            main.post(() -> listening(s));
            while (true) {
                Socket socket = s.accept();
                // The phone may be asleep but for what Garmin Connect is doing.
                synchronized (awake) {
                    open++;
                    awake.acquire(READ_MS + LIMIT_MS + 2_000);
                }
                try {
                    readers.execute(() -> read(socket));
                } catch (RejectedExecutionException busy) {
                    end(socket);
                }
            }
        } catch (IOException e) {
            Log.i(TAG, "not listening: " + e.getMessage());
            main.post(() -> listening(null));
        }
    }

    /** A request up to its blank line; it has no body. */
    private void read(Socket socket) {
        long until = SystemClock.elapsedRealtime() + READ_MS;
        try {
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int end = 0, b;
            while (end < 4) {
                // For all of it, however slowly it trickles in.
                long left = until - SystemClock.elapsedRealtime();
                if (left <= 0) throw new IOException("too slow");
                socket.setSoTimeout((int) left);
                if ((b = in.read()) == -1 || head.size() == MAX_HEAD) throw new IOException("not a request");
                head.write(b);
                end = b == (end % 2 == 0 ? '\r' : '\n') ? end + 1 : b == '\r' ? 1 : 0;
            }
            String text = head.toString(StandardCharsets.ISO_8859_1.name()).trim();
            main.post(() -> asked(socket, text));
        } catch (IOException e) {
            end(socket);
        }
    }

    /** Done with a request; the last one lets the phone sleep. */
    private void end(Socket socket) {
        close(socket);
        synchronized (awake) {
            if (--open == 0) awake.release();
        }
    }

    private void asked(Socket socket, String head) {
        if (watch == 0) {
            end(socket);
            return;
        }
        long number = ++connections;
        asking.put(number, socket);
        SharedPreferences kept = preferences(this);
        event("asked", "conn", number, "line", head, "saved", kept.getString("tv", ""), "key", kept.getString("watch", ""),
                "clock", System.currentTimeMillis() / 1000);
        if (asking.containsKey(number)) main.postDelayed(() -> event("late", "conn", number), LIMIT_MS);
    }

    @Override public void line(String reply) {
        event("reply", "line", reply);
    }

    @Override public void lost(String line, boolean sent) {
        event("lost");
    }

    @Override public void found(String host, int port) {
        event("found", "host", host, "port", port);
    }

    private void event(String type, Object... pairs) {
        if (watch == 0) return;
        Object[] fields = new Object[pairs.length + 4];
        fields[0] = "t";
        fields[1] = type;
        fields[2] = "ms";
        fields[3] = SystemClock.elapsedRealtime();
        System.arraycopy(pairs, 0, fields, 4, pairs.length);
        byte[] out = Core.watchStep(watch, Stremio.about(fields));
        if (out == null) return;
        try {
            JSONArray effects = new JSONArray(new String(out, StandardCharsets.UTF_8));
            for (int i = 0; i < effects.length(); i++) perform(effects.getJSONObject(i));
        } catch (JSONException bad) {
            Log.w(TAG, "effects not understood");
        }
    }

    private void perform(JSONObject e) throws JSONException {
        switch (e.getString("op")) {
            case "target": link.target(e.getString("host"), e.getInt("port"), e.getString("fingerprint")); break;
            case "send": link.send(e.getString("line")); break;
            case "find": link.find(); break;
            case "keep": preferences(this).edit().putString("watch", e.getString("text")).apply(); break;
            case "answer": answer(asking.remove(e.getLong("port")), e.getString("text")); break;
            default: Log.w(TAG, "unknown effect");
        }
    }

    private void answer(Socket socket, String text) {
        if (socket == null) return;
        writer.execute(() -> {
            try {
                socket.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                Log.i(TAG, "gone before its answer");
            }
            end(socket);
        });
    }

    private static void close(java.io.Closeable c) {
        try {
            c.close();
        } catch (IOException ignored) {
            // Gone already.
        }
    }

    @Override public void onDestroy() {
        if (server != null) close(server);
        for (Socket socket : asking.values()) end(socket);
        asking.clear();
        readers.shutdown();
        writer.shutdown();
        link.close();
        Core.watchClose(watch);
        watch = 0;
        blocked = false;
        super.onDestroy();
    }
}
