package app.bloodstremio;

import android.app.Activity;

import org.json.JSONObject;

/** The screen that shows the account: the TV's or the phone's. */
interface Host {
    Activity activity();

    /** An update for the screens ({@code bloodstremio.core.Update} as JSON), from any thread. */
    void deliver(byte[] update);

    /** An effect only this device knows. */
    void effect(JSONObject effect);

    /** This device's app among a release's files. */
    String asset();
}
