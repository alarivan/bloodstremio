package app.bloodstremio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a restart, listens again when a phone is paired. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) RemoteService.sync(context);
    }
}
