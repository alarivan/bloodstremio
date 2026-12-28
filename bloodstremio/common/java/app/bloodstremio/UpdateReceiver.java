package app.bloodstremio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;

/** The package installer's answers to {@link Updater}. Not exported: only our own intent reaches it. */
public final class UpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent ask = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (ask != null) context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Log.w("BloodstremioUpdate", "install ended with " + status + " " + message);
            // Aborted is the viewer saying no, except when Android's verifier blocked it.
            boolean cancelled = status == PackageInstaller.STATUS_FAILURE_ABORTED
                    && (message == null || !message.startsWith("INSTALL_FAILED_VERIFICATION"));
            if (!cancelled && Session.current != null) {
                Session.current.updater.failed();
            }
        }
    }
}
