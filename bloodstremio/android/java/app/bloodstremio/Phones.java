package app.bloodstremio;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * Paired phones and the open pairing, if any. Only a SHA-256 of each phone's token is kept. Pairing
 * is open while the TV shows its code: the secret works once, for five minutes, and five wrong ones
 * close it.
 */
final class Phones {
    private static final int MOST = 8, TRIES = 5;
    private static final long OPEN_MS = 5 * 60_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    // Guarded by the class.
    private static String secret;
    private static long until;
    private static int wrong;
    /** The QR code's text while pairing is open and the server listens. */
    private static String url = "";

    private Phones() {}

    private static SharedPreferences saved(Context context) {
        return context.getSharedPreferences("remote", Context.MODE_PRIVATE);
    }

    private static JSONArray list(Context context) {
        try {
            return new JSONArray(saved(context).getString("phones", "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    static synchronized boolean any(Context context) {
        return list(context).length() > 0;
    }

    static synchronized boolean pairing() {
        return secret != null && System.nanoTime() < until;
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable expiry;

    static void openPairing(Context context) {
        Context app = context.getApplicationContext();
        if (expiry != null) MAIN.removeCallbacks(expiry);
        expiry = () -> {
            if (Phones.pairing()) return;
            synchronized (Phones.class) {
                if (secret == null) return;
                secret = null;
                url = "";
            }
            publish(app, "The code expired.");
            RemoteService.sync(app);
        };
        MAIN.postDelayed(expiry, OPEN_MS + 1000);
        synchronized (Phones.class) {
            secret = random(18);
            until = System.nanoTime() + OPEN_MS * 1_000_000;
            wrong = 0;
            url = "";
        }
        publish(context, "");
        RemoteService.sync(context);
    }

    static void closePairing(Context context) {
        synchronized (Phones.class) {
            secret = null;
            url = "";
        }
        publish(context, "");
        RemoteService.sync(context);
    }

    /** The server listens: put its address and the secret in the code on screen. */
    static void listening(Context context, String host, int port, String fingerprint) {
        synchronized (Phones.class) {
            if (!pairing()) return;
            byte[] text = host == null ? null : Brain.digest(Brain.PAIRING_URL, null, Stremio.about("host", host, "port", port,
                    "fingerprint", fingerprint, "secret", secret, "name", name()), null);
            url = text == null ? "" : Stremio.text(text);
        }
        publish(context, host == null ? "Connect the TV to your home network first." : "");
    }

    /** The token for a phone that knows the secret on screen; null otherwise. */
    static String pair(Context context, String given, String phone) {
        String token = null;
        boolean spent = false;
        synchronized (Phones.class) {
            if (!pairing()) return null;
            if (!MessageDigest.isEqual(Stremio.bytes(secret), Stremio.bytes(given))) {
                if (++wrong < TRIES) return null;
                spent = true;
            } else {
                token = random(32);
                try {
                    JSONArray phones = list(context);
                    while (phones.length() >= MOST) phones.remove(0);
                    phones.put(new JSONObject().put("name", phone).put("hash", hash(token)));
                    saved(context).edit().putString("phones", phones.toString()).commit();
                } catch (JSONException e) {
                    throw new IllegalStateException(e);
                }
            }
            secret = null;
            url = "";
        }
        publish(context, spent ? "Too many wrong tries. Show a new code." : phone + " is paired.", !spent);
        // With no phone paired, the port closes now.
        if (spent) RemoteService.sync(context);
        return token;
    }

    static synchronized boolean knows(Context context, String token) {
        byte[] given = Stremio.bytes(hash(token));
        JSONArray phones = list(context);
        boolean known = false;
        for (int i = 0; i < phones.length(); i++) {
            JSONObject phone = phones.optJSONObject(i);
            // Every entry is compared, so the time taken says nothing about which matched.
            if (phone != null) known |= MessageDigest.isEqual(given, Stremio.bytes(phone.optString("hash")));
        }
        return known;
    }

    static void removeAll(Context context) {
        synchronized (Phones.class) {
            saved(context).edit().remove("phones").commit();
        }
        publish(context, "All phones removed.");
        RemoteService.sync(context);
    }

    /** The screen's state of the phones (`bloodstremio.core.Phones`); {@code paired}: one has just done so. */
    static synchronized byte[] update(Context context, String note, boolean paired) {
        try {
            JSONArray names = new JSONArray(), phones = list(context);
            for (int i = 0; i < phones.length(); i++) names.put(phones.getJSONObject(i).optString("name"));
            return Stremio.bytes(new JSONObject().put("phones",
                    new JSONObject().put("url", url).put("names", names).put("note", note).put("paired", paired)).toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void publish(Context context, String note) {
        publish(context, note, false);
    }

    private static void publish(Context context, String note, boolean paired) {
        HomeActivity screen = HomeActivity.current;
        if (screen != null) screen.deliver(update(context, note, paired));
    }

    /** What the phone calls this TV: the model, in the characters a pairing code allows. */
    static String name() {
        String model = android.os.Build.MODEL.replaceAll("[^A-Za-z0-9 ._-]", " ").trim();
        return model.isEmpty() ? "TV" : model.substring(0, Math.min(40, model.length()));
    }

    private static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return base64(b);
    }

    static String base64(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String hash(String token) {
        try {
            return base64(MessageDigest.getInstance("SHA-256").digest(Stremio.bytes(token)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
