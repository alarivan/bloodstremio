package app.bloodstremio;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.Handler;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.util.ArrayList;

/**
 * Speaking instead of typing: through Hex when it is installed and answers other apps' speech
 * requests (its own sheet and model), else Android's on-device recognizer (Android 12 and newer).
 * Both turn the sound into text on the phone. The methods are for the UI thread.
 */
final class Voice implements RecognitionListener {
    interface Listener {
        /** The words so far. */
        void hearing(String words);

        /** The finished request. */
        void heard(String words);

        /** Listening started or ended, or the voice got louder: draw again. */
        void changed();

        void problem(String why);
    }

    /** Request codes for the activity's results. */
    static final int HEX_REQUEST = 1, MICROPHONE = 2;
    private static final String TAG = "BloodstremioVoice";
    private static final String HEX = "ly.anoma.hex";

    private final Activity activity;
    private final Listener listener;
    private SpeechRecognizer recognizer;
    private String hex;
    private boolean onDevice, listening;
    private float level;

    Voice(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    /** Looks again for what can listen: Hex may have been installed or switched on meanwhile. */
    void refresh() {
        hex = null;
        for (ResolveInfo app : activity.getPackageManager().queryIntentActivities(request(), 0)) {
            String name = app.activityInfo.packageName;
            // Its preview build installs beside it under a longer name, which anyone can claim:
            // the exact name wins.
            if (name.equals(HEX)) {
                hex = name;
                break;
            }
            if (name.startsWith(HEX + ".")) hex = name;
        }
        onDevice = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(activity);
    }

    boolean available() {
        return hex != null || onDevice;
    }

    boolean listening() {
        return listening;
    }

    /** How loud the voice is, 0 to 1. */
    float level() {
        return level;
    }

    /** Starts listening, or ends the sentence being spoken. */
    void toggle() {
        if (listening) {
            recognizer.stopListening();
            return;
        }
        if (hex != null) {
            try {
                activity.startActivityForResult(request().setPackage(hex), HEX_REQUEST);
                return;
            } catch (ActivityNotFoundException e) {
                Log.w(TAG, "Hex is gone");
                refresh();
            }
        }
        if (!onDevice) return;
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, MICROPHONE);
            return;
        }
        listen();
    }

    private static Intent request() {
        return new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
    }

    private void listen() {
        if (Build.VERSION.SDK_INT < 31) return;
        cancel();
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(activity);
        recognizer.setRecognitionListener(this);
        recognizer.startListening(request().putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true));
        listening = true;
        listener.changed();
    }

    /** Stops without a result. */
    void cancel() {
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
        if (!listening) return;
        listening = false;
        level = 0;
        listener.changed();
    }

    /** What Hex's sheet came back with. */
    void result(int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null) return;
        String words = first(data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS));
        if (!words.isEmpty()) listener.heard(words);
    }

    void permission(boolean granted) {
        if (granted) listen();
        else listener.problem("To speak a request, allow the microphone for Bloodstremio in Android's settings.");
    }

    private static String first(ArrayList<String> all) {
        return all == null || all.isEmpty() || all.get(0) == null ? "" : all.get(0).trim();
    }

    @Override public void onPartialResults(Bundle partial) {
        String words = first(partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION));
        if (listening && !words.isEmpty()) listener.hearing(words);
    }

    @Override public void onResults(Bundle results) {
        String words = first(results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION));
        cancel();
        if (words.isEmpty()) listener.problem("Didn't catch that.");
        else listener.heard(words);
    }

    @Override public void onError(int error) {
        Log.i(TAG, "speech error " + error);
        String why;
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                why = "Didn't catch that.";
                break;
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
                // Often only the language's model is missing, whichever of the two is said.
                why = "Offline speech for your language isn't on this phone. Add it in Android's speech settings.";
                if (Build.VERSION.SDK_INT >= 33 && recognizer != null) {
                    recognizer.triggerModelDownload(request());
                    // Destroying now drops the request before it is sent.
                    new Handler(Looper.getMainLooper()).postDelayed(recognizer::destroy, 2000);
                    recognizer = null;
                    why = "Offline speech for your language isn't on this phone yet. Android has been asked to get it.";
                }
                break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                why = "Android's speech service isn't allowed to use the microphone.";
                break;
            default:
                why = "Couldn't listen (speech error " + error + ").";
        }
        cancel();
        listener.problem(why);
    }

    @Override public void onRmsChanged(float db) {
        // The service reports roughly -2 (quiet) to 10 (loud).
        level = Math.max(0, Math.min(1, (db + 2) / 12));
        listener.changed();
    }

    @Override public void onReadyForSpeech(Bundle params) {}

    @Override public void onBeginningOfSpeech() {}

    @Override public void onBufferReceived(byte[] buffer) {}

    @Override public void onEndOfSpeech() {}

    @Override public void onEvent(int type, Bundle params) {}
}
