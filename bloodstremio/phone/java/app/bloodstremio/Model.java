package app.bloodstremio;

import android.os.Handler;
import android.util.Log;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.genai.common.DownloadCallback;
import com.google.mlkit.genai.common.FeatureStatus;
import com.google.mlkit.genai.common.GenAiException;
import com.google.mlkit.genai.prompt.Generation;
import com.google.mlkit.genai.prompt.GenerationConfig;
import com.google.mlkit.genai.prompt.ModelConfig;
import com.google.mlkit.genai.prompt.ModelPreference;
import com.google.mlkit.genai.prompt.ModelReleaseStage;
import com.google.mlkit.genai.prompt.java.GenerativeModelFutures;

import java.util.concurrent.ExecutionException;

/**
 * The phone's own Gemini Nano. It only turns a sentence into text; what the text may do is decided
 * by the brain. The released model first, else the developer-preview one.
 */
final class Model {
    interface Listener {
        /** `ready`, `download`, `loading` or `missing`. */
        void status(String status);

        /** The model's answer to question {@code round}, or null when it gave none. */
        void said(long round, String answer);
    }

    private static final String TAG = "BloodstremioRemote";

    private final Listener listener;
    private final Handler main;
    private GenerativeModelFutures model;
    private boolean closed;

    Model(Listener listener, Handler main) {
        this.listener = listener;
        this.main = main;
    }

    void check() {
        check(false);
    }

    private void check(boolean preview) {
        try {
            if (preview) {
                ModelConfig.Builder which = new ModelConfig.Builder();
                which.setReleaseStage(ModelReleaseStage.PREVIEW);
                which.setPreference(ModelPreference.FAST);
                GenerationConfig.Builder config = new GenerationConfig.Builder();
                config.setModelConfig(which.build());
                model = GenerativeModelFutures.from(Generation.INSTANCE.getClient(config.build()));
            } else {
                model = GenerativeModelFutures.from(Generation.INSTANCE.getClient());
            }
            look(preview);
        } catch (RuntimeException e) {
            Log.i(TAG, "model: " + e.getClass().getSimpleName());
            missing(preview);
        }
    }

    private void look(boolean preview) {
        then(model.checkStatus(), status -> {
            if (status != null && status == FeatureStatus.AVAILABLE) listener.status("ready");
            else if (status != null && status == FeatureStatus.DOWNLOADABLE) listener.status("download");
            else if (status != null && status == FeatureStatus.DOWNLOADING) {
                listener.status("loading");
                // A download begun in an earlier run tells nobody here when it ends.
                main.postDelayed(() -> {
                    if (!closed) look(preview);
                }, 5_000);
            } else missing(preview);
        });
    }

    void close() {
        closed = true;
    }

    private void missing(boolean preview) {
        if (!preview) {
            check(true);
            return;
        }
        model = null;
        listener.status("missing");
    }

    void download() {
        if (model == null) return;
        listener.status("loading");
        model.download(new DownloadCallback() {
            @Override public void onDownloadCompleted() {
                main.post(() -> listener.status("ready"));
            }

            @Override public void onDownloadFailed(GenAiException e) {
                main.post(() -> listener.status("download"));
            }
        });
    }

    void ask(String prompt, long round) {
        if (model == null) {
            listener.said(round, null);
            return;
        }
        then(model.generateContent(prompt), response -> listener.said(round,
                response == null || response.getCandidates().isEmpty() ? null : response.getCandidates().get(0).getText()));
    }

    private interface Done<T> {
        void with(T value);
    }

    private <T> void then(ListenableFuture<T> future, Done<T> done) {
        future.addListener(() -> {
            T value = null;
            try {
                value = future.get();
            } catch (ExecutionException e) {
                Log.i(TAG, "model: " + e.getCause().getClass().getSimpleName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                Log.i(TAG, "model: " + e.getClass().getSimpleName());
            }
            done.with(value);
        }, main::post);
    }
}
