package app.bloodstremio.tv;

import android.content.Context;

/** The Stremio session key, in app-private storage. */
final class Account {
    private Account() {}

    static String key(Context context) {
        return context.getSharedPreferences("account", Context.MODE_PRIVATE).getString("authKey", null);
    }

    static void setKey(Context context, String key) {
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit().putString("authKey", key).commit();
    }

    /** The addon and release last played on this TV for a title: {addon, binge}, empty when none. */
    static String[] choice(Context context, String meta) {
        String[] parts = context.getSharedPreferences("choices", Context.MODE_PRIVATE).getString(meta, "\n").split("\n", -1);
        return new String[] {parts[0], parts.length > 1 ? parts[1] : ""};
    }

    static void choose(Context context, String meta, String addon, String binge) {
        context.getSharedPreferences("choices", Context.MODE_PRIVATE).edit().putString(meta, addon + "\n" + binge).apply();
    }
}
