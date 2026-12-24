package app.bloodstremio;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * The smarter mode's request to its model service, and the key for it, kept in app-private storage.
 * What is sent and what the answer means is Blood's business; neither is logged.
 */
final class AgentClient {
    interface Listener {
        /** The HTTP status (0 when the service was not reached) and body of request {@code round}. */
        void answered(long round, int status, String body);
    }

    private static final String TAG = "BloodstremioAgent";
    private static final int MAX_REPLY = 1 << 20;

    private final SharedPreferences preferences;
    private final Listener listener;
    private final Executor main;
    private final ExecutorService net = Executors.newCachedThreadPool();

    AgentClient(Context context, Listener listener, Executor main) {
        this.preferences = context.getSharedPreferences("agent", Context.MODE_PRIVATE);
        this.listener = listener;
        this.main = main;
    }

    boolean hasKey() {
        return !preferences.getString("key", "").isEmpty();
    }

    void setKey(String key) {
        preferences.edit().putString("key", key).apply();
    }

    String setup() {
        return preferences.getString("setup", "");
    }

    void setSetup(String setup) {
        preferences.edit().putString("setup", setup).apply();
    }

    void post(String url, String body, long round) {
        String key = preferences.getString("key", "");
        // A late answer may still ask after the screen has closed.
        if (net.isShutdown()) return;
        net.execute(() -> {
            int status = 0;
            String reply = "";
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                // A redirect could carry the key to another host.
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(10_000);
                c.setReadTimeout(60_000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setRequestProperty("Authorization", "Bearer " + key);
                c.setRequestProperty("User-Agent", "bloodstremio");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
                status = c.getResponseCode();
                InputStream in = status == 200 ? c.getInputStream() : c.getErrorStream();
                if (in != null) {
                    try (InputStream closed = in) {
                        ByteArrayOutputStream all = new ByteArrayOutputStream();
                        byte[] buf = new byte[16 * 1024];
                        for (int n; all.size() < MAX_REPLY && (n = closed.read(buf)) > 0;) all.write(buf, 0, n);
                        reply = new String(all.toByteArray(), StandardCharsets.UTF_8);
                    }
                }
            } catch (IOException | IllegalArgumentException e) {
                Log.w(TAG, "model service: " + e.getClass().getSimpleName());
                status = 0;
            }
            int got = status;
            String text = reply;
            // Not after close: the screen is gone, and a follow-up request would be refused.
            main.execute(() -> {
                if (!net.isShutdown()) listener.answered(round, got, text);
            });
        });
    }

    void close() {
        net.shutdownNow();
    }
}
