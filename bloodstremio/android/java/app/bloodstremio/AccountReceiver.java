package app.bloodstremio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Signs the TV in from the computer ({@code bloodstremio tv-link}); the manifest lets only DUMP holders
 * (adb shell) send it. Result code 1 says the key was stored.
 */
public final class AccountReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String key = intent.getStringExtra("authKey");
        if (key == null || key.isEmpty()) return;
        boolean changed = !key.equals(Account.key(context));
        Account.setKey(context, key);
        setResultCode(1);
        if (!changed) return;
        if (HomeActivity.current != null) HomeActivity.current.accountChanged();
        // No screen to do it: clear the last account's cache before the next launch replays it.
        else HomeLoader.forgetAccount(context);
    }
}
