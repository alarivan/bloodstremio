package app.bloodstremio;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Newer releases of the app on GitHub, installed by Android's package installer. It asks the viewer
 * first, and takes only an APK signed with the key of the installed one.
 */
final class Updater {
    private static final String LATEST = "https://api.github.com/repos/alarivan/bloodstremio/releases/latest";

    private final Session session;
    private final Activity screen;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    // Touched only on `io`.
    private String apk;
    private long available;

    Updater(Session session) {
        this.session = session;
        this.screen = session.host.activity();
    }

    void check() {
        io.execute(() -> {
            try {
                find();
                say("");
            } catch (IOException | JSONException | NumberFormatException e) {
                Log.w("BloodstremioUpdate", "no release read: " + e.getClass().getSimpleName() + " " + e.getMessage());
                say("Could not check");
            }
        });
    }

    /** Installs the newer release, or looks for one when none is known. */
    void install() {
        io.execute(() -> {
            try {
                if (apk == null) {
                    say("Checking…");
                    find();
                    say("");
                    return;
                }
                say("Downloading…");
                byte[] data = Http.get(apk);
                PackageInstaller installer = screen.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(screen.getPackageName());
                int id = installer.createSession(params);
                try (PackageInstaller.Session install = installer.openSession(id)) {
                    try (OutputStream out = install.openWrite("update.apk", 0, data.length)) {
                        out.write(data);
                        install.fsync(out);
                    }
                    Intent result = new Intent(screen, UpdateReceiver.class);
                    install.commit(PendingIntent.getBroadcast(screen, id, result,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE).getIntentSender());
                }
                say("");
            } catch (IOException | JSONException | NumberFormatException | SecurityException e) {
                Log.w("BloodstremioUpdate", "not installed: " + e.getClass().getSimpleName() + " " + e.getMessage());
                say("Could not install");
            }
        });
    }

    void close() {
        io.shutdownNow();
    }

    private void find() throws IOException, JSONException {
        JSONObject release = new JSONObject(Stremio.text(Http.get(LATEST)));
        long version = Long.parseLong(release.getString("tag_name").substring(1));
        apk = null;
        available = 0;
        if (version <= installed()) return;
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!asset.getString("name").equals(session.host.asset())) continue;
            apk = asset.getString("browser_download_url");
            available = version;
        }
    }

    private long installed() {
        try {
            PackageInfo info = screen.getPackageManager().getPackageInfo(screen.getPackageName(), 0);
            return info.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    private void say(String status) {
        try {
            JSONObject release = new JSONObject().put("installed", installed()).put("available", available)
                    .put("status", status);
            session.deliver(Stremio.bytes(new JSONObject().put("release", release).toString()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
