package app.bloodstremio;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The phone's screen: blocks the brain draws, stacked in a page, a sheet and the TV's controls above
 * the tabs, and a text field with a microphone. What it shows and does is decided in Blood; the
 * account, sources and player are the TV app's own classes.
 */
public final class MainActivity extends Activity implements Host, TvLink.Listener, AgentClient.Listener, Voice.Listener {
    private static final String TAG = "BloodstremioPhone";
    /** A permission request's code, beside {@link Voice#MICROPHONE}. */
    private static final int NOTIFY = 21;

    private final Handler main = new Handler(Looper.getMainLooper());
    private long app;
    private Session session;
    private TvLink link;
    /** The player's "Watch on TV": what it was playing (JSON), or "cancel", "closed" or "left". */
    private final Consumer<String> askTv = playing -> {
        if (!playing.startsWith("{")) {
            event("handoff_" + playing);
            return;
        }
        link.fresh();
        event("handoff", "line", playing);
    };
    private AgentClient agent;
    private Pictures pictures;
    private ScrollView scroll;
    private LinearLayout page;
    private PaneView sheet, dock, bar;
    private LinearLayout inputRow;
    private EditText field;
    private Voice voice;
    /** The field's button: a microphone while there is nothing to send. */
    private View send;
    private String hint = "";
    /** The page's blocks by id, so a row keeps where it was scrolled to. */
    private final Map<String, View> blocks = new HashMap<>();
    private String screen = "";
    private boolean back;
    private boolean volume;
    /** What the TV plays while this phone is its remote; empty when it is not. */
    private String tvTitle = "";
    private boolean tvPaused;
    /** The screen locked over the app: the TV's controls are on the lock screen. */
    private boolean locked;
    /** The screen was already off when the app paused: a lock, not leaving the app and then pressing power. */
    private boolean screenOff;
    /** When the TV stopped playing, while locked. */
    private long quiet;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            event("tick", "status", WatchService.blocked ? "blocked" : "");
            // A moment's nothing (the next episode, a lost reply) keeps the controls.
            if (locked && quiet != 0 && SystemClock.uptimeMillis() - quiet > 10_000) unlock();
            else main.postDelayed(this, 1000);
        }
    };

    /** The player waits over this screen for the TV to show its video. */
    private boolean following;
    private final Runnable follow = () -> {
        following = false;
        event("follow");
    };

    /** Unlocking into another app resumes nothing here, and the controls are for the lock screen only. */
    private final BroadcastReceiver unlocked = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            unlock();
        }
    };

    private void unlock() {
        if (!locked) return;
        locked = false;
        LockControls.press = null;
        LockControls.stopped = null;
        unregisterReceiver(unlocked);
        LockControls.hide();
        main.removeCallbacks(tick);
        link.pause();
    }

    /** Puts what the TV is doing on the lock screen. */
    private void onLockScreen() {
        if (tvTitle.isEmpty()) {
            if (quiet == 0) quiet = SystemClock.uptimeMillis();
            LockControls.idle();
            return;
        }
        quiet = 0;
        LockControls.show(this, tvTitle, PlayerActivity.castTo, tvPaused);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        float dp = getResources().getDisplayMetrics().density;
        app = Core.open();
        link = new TvLink(this, this);
        agent = new AgentClient(this, this, main::post);
        voice = new Voice(this, this);
        voice.refresh();
        pictures = new Pictures();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0E0E0E);
        // Somewhere for focus to go when the keyboard is put away.
        root.setFocusableInTouchMode(true);
        root.setDefaultFocusHighlightEnabled(false);
        scroll = new ScrollView(this);
        scroll.setDefaultFocusHighlightEnabled(false);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(page);
        // Blocks draw only what is in sight: draw again when that changes.
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> redraw(page));
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> scroll.post(() -> redraw(page)));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        sheet = pane();
        root.addView(sheet, new LinearLayout.LayoutParams(-1, -2));
        dock = pane();
        root.addView(dock, new LinearLayout.LayoutParams(-1, -2));
        inputRow = inputRow(dp);
        inputRow.setVisibility(View.GONE);
        root.addView(inputRow, new LinearLayout.LayoutParams(-1, -2));
        bar = pane();
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            }
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        setContentView(root);

        float width = getResources().getDisplayMetrics().widthPixels / dp;
        event("start", "width", width, "text", name(), "saved", preferences().getString("tv", ""),
                "line", agent.setup(), "status", agent.hasKey() ? "key" : "", "now", now(),
                "garmin", WatchService.hasGarmin(this), "muted", muted());
        PlayerActivity.cast = askTv;
        session = new Session(this);
        session.start();
        open(getIntent());
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        event("width", "width", now.screenWidthDp);
    }

    private PaneView pane() {
        return new PaneView(this, pictures, (type, block, x, y) -> {
            putKeyboardAway();
            event(type, "block", block, "x", x, "y", y);
        });
    }

    private void putKeyboardAway() {
        if (!field.hasFocus()) return;
        ((View) inputRow.getParent()).requestFocus();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(), 0);
    }

    private static void redraw(ViewGroup views) {
        for (int i = 0; i < views.getChildCount(); i++) {
            View v = views.getChildAt(i);
            v.invalidate();
            if (v instanceof ViewGroup) redraw((ViewGroup) v);
        }
    }

    /** The page's blocks, in order; views are reused by block id. */
    private void show(JSONArray all, float screenWidth) throws JSONException {
        Set<String> kept = new HashSet<>();
        List<View> order = new ArrayList<>(all.length());
        for (int i = 0; i < all.length(); i++) {
            JSONObject block = all.getJSONObject(i);
            String id = block.getString("id");
            boolean wide = block.optDouble("width", 0) > screenWidth;
            View view = blocks.get(id);
            if (view == null || wide != view instanceof HorizontalScrollView) {
                PaneView pane = pane();
                if (wide) {
                    HorizontalScrollView row = new HorizontalScrollView(this);
                    row.setHorizontalScrollBarEnabled(false);
                    row.addView(pane);
                    row.setOnScrollChangeListener((v, x, y, oldX, oldY) -> pane.invalidate());
                    view = row;
                } else view = pane;
                blocks.put(id, view);
            }
            ((PaneView) (wide ? ((HorizontalScrollView) view).getChildAt(0) : view)).set(block);
            kept.add(id);
            order.add(view);
        }
        blocks.keySet().retainAll(kept);
        boolean same = order.size() == page.getChildCount();
        for (int i = 0; same && i < order.size(); i++) same = page.getChildAt(i) == order.get(i);
        if (same) return;
        page.removeAllViews();
        for (View view : order) page.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    /** The text field, with the send or microphone button inside it. */
    private LinearLayout inputRow(float dp) {
        LinearLayout row = new LinearLayout(this);
        int side = Math.round(12 * dp), edge = Math.round(8 * dp);
        row.setPadding(side, edge, side, edge);
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable round = new GradientDrawable();
        round.setColor(0xFF1C1C22);
        round.setCornerRadius(26 * dp);
        box.setBackground(round);
        box.setPadding(Math.round(18 * dp), Math.round(4 * dp), Math.round(4 * dp), Math.round(4 * dp));
        row.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        field = new EditText(this);
        field.setHintTextColor(0xFF94949E);
        field.setTextColor(0xFFF5F5F7);
        field.setTextSize(16);
        field.setSingleLine();
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(EditorInfo.IME_ACTION_SEND);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(200)});
        field.setBackground(null);
        field.setPadding(0, 0, Math.round(8 * dp), 0);
        box.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
        // Filled once there is something to send, or while listening, with a ring as loud as the voice.
        send = new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(Canvas canvas) {
                float x = getWidth() / 2f, y = getHeight() / 2f;
                String what = shown();
                boolean listening = what.equals("stop");
                boolean filled = listening || (what.equals("send") && typed());
                if (listening) {
                    paint.setColor(0x40DC1F3A);
                    canvas.drawCircle(x, y, (18 + 4 * voice.level()) * dp, paint);
                }
                paint.setColor(filled ? 0xFFDC1F3A : 0x14FFFFFF);
                canvas.drawCircle(x, y, (listening ? 18 : 20) * dp, paint);
                paint.setColor(filled ? 0xFFFFFFFF : what.equals("mic") ? 0xFFF5F5F7 : 0xFF94949E);
                PaneView.icon(canvas, paint, what, x, y, (listening ? 16 : 20) * dp);
            }
        };
        box.addView(send, new LinearLayout.LayoutParams(Math.round(44 * dp), Math.round(44 * dp)));
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                button();
            }
        });
        send.setOnClickListener(v -> {
            if (!shown().equals("send")) {
                putKeyboardAway();
                voice.toggle();
            } else submit();
        });
        // Touching the field means typing instead.
        field.setOnFocusChangeListener((v, focused) -> {
            if (focused) stopVoice();
        });
        field.setOnEditorActionListener((v, action, key) -> {
            submit();
            return true;
        });
        button();
        return row;
    }

    private boolean typed() {
        return field.getText().toString().trim().length() > 0;
    }

    /** What the button in the field is: `stop` while listening, `mic` while empty and able to listen. */
    private String shown() {
        return voice.listening() ? "stop" : !typed() && voice.available() ? "mic" : "send";
    }

    /** Redraws the field's button and says what a tap on it does. */
    private void button() {
        String what = shown();
        send.setContentDescription(what.equals("stop") ? "Stop listening" : what.equals("mic") ? "Speak" : "Send");
        send.invalidate();
    }

    /** Drops what was being said. */
    private void stopVoice() {
        if (!voice.listening()) return;
        voice.cancel();
        field.setText("");
    }

    @Override public void hearing(String words) {
        field.setText(words);
        field.setSelection(field.length());
    }

    @Override public void heard(String words) {
        hearing(words);
        // More than the field takes is cut off by it: left there to be checked, not sent in part.
        if (words.length() <= 200) submit();
    }

    @Override public void changed() {
        button();
        String shownHint = voice.listening() ? "Listening…" : hint;
        if (!shownHint.contentEquals(field.getHint() == null ? "" : field.getHint())) field.setHint(shownHint);
    }

    @Override public void problem(String why) {
        field.setText("");
        Toast.makeText(this, why, Toast.LENGTH_LONG).show();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == Voice.HEX_REQUEST) voice.result(result, data);
    }

    private void submit() {
        String text = field.getText().toString().trim();
        if (text.isEmpty()) return;
        field.setText("");
        putKeyboardAway();
        event("submit", "text", text, "now", now());
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        // An interrupted request comes back empty: nothing was refused.
        if (code == NOTIFY) {
            WatchService.sync(this);
            garmin();
        }
        if (code == Voice.MICROPHONE && results.length > 0) voice.permission(results[0] == PackageManager.PERMISSION_GRANTED);
    }

    /** Whether there may be a watch, and whether its notification would be seen. */
    private void garmin() {
        event("garmin", "garmin", WatchService.hasGarmin(this), "muted", muted());
    }

    /** Android shows nothing of the watch's service: the app's notifications, or that kind, are off. */
    private boolean muted() {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        NotificationChannel watch = notifications.getNotificationChannel("watch");
        return !notifications.areNotificationsEnabled()
                || watch != null && watch.getImportance() == NotificationManager.IMPORTANCE_NONE;
    }

    /** The local date, time and weekday, for "yesterday" and "tonight". */
    private static String now() {
        return ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm xxx", Locale.ROOT));
    }

    /** The phone's model name, in the characters the TV accepts. */
    private static String name() {
        String model = Build.MODEL.replaceAll("[^A-Za-z0-9 ._-]", " ").trim();
        return model.isEmpty() ? "Phone" : model.substring(0, Math.min(40, model.length()));
    }

    private SharedPreferences preferences() {
        return getSharedPreferences("remote", MODE_PRIVATE);
    }

    private void open(Intent intent) {
        if (intent == null) return;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            event("link", "url", intent.getData().toString());
            intent.setData(null);
        }
        // The player found no source for the next episode: its title, to choose one.
        byte[] asked = Session.pending;
        Session.pending = null;
        if (asked != null) {
            PlayerActivity.superseded();
            event("update", "line", Stremio.text(asked));
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        open(intent);
    }

    @Override protected void onStop() {
        super.onStop();
        // Only a lock: switching to another app is not one, and leaves no notification.
        if (locked || tvTitle.isEmpty() || !screenOff || isFinishing()) return;
        locked = true;
        LockControls.press = action -> event("control", "line", action);
        LockControls.stopped = this::unlock;
        registerReceiver(unlocked, new IntentFilter(Intent.ACTION_USER_PRESENT));
        onLockScreen();
        main.post(tick);
    }

    @Override protected void onResume() {
        unlock();
        super.onResume();
        session.resume();
        voice.refresh();
        button();
        // A reply that came in after the screen left says nothing about the TV now.
        event("hidden");
        // Either may have changed since the app was last in front.
        garmin();
        // The open title may have been watched elsewhere since.
        event("update", "line", "{\"resumed\":true}");
        main.post(tick);
        WatchService.sync(this);
    }

    @Override protected void onPause() {
        screenOff = !getSystemService(PowerManager.class).isInteractive();
        stopVoice();
        main.removeCallbacks(tick);
        event("hidden");
        link.pause();
        session.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        unlock();
        // A newer screen may have taken the player's button over.
        if (PlayerActivity.cast == askTv) PlayerActivity.cast = null;
        event("closing");
        main.removeCallbacks(follow);
        voice.cancel();
        agent.close();
        link.close();
        pictures.close();
        session.close();
        Core.close(app);
        app = 0;
        super.onDestroy();
    }

    @Override public Activity activity() {
        return this;
    }

    @Override public String asset() {
        return "bloodstremio-phone.apk";
    }

    @Override public void deliver(byte[] update) {
        main.post(() -> event("update", "line", new String(update, StandardCharsets.UTF_8)));
    }

    @Override public void effect(JSONObject e) {
        Log.w(TAG, "unknown effect");
    }

    /** Tells the brain what happened: the event's type, then its fields' names and values. */
    private void event(String type, Object... pairs) {
        // A callback can still come in after the screen is gone.
        if (app == 0) return;
        Object[] fields = new Object[pairs.length + 6];
        fields[0] = "t";
        fields[1] = type;
        fields[2] = "ms";
        fields[3] = SystemClock.elapsedRealtime();
        fields[4] = "up";
        fields[5] = SystemClock.uptimeMillis();
        System.arraycopy(pairs, 0, fields, 6, pairs.length);
        byte[] out = Core.step(app, Stremio.about(fields));
        if (out == null) return;
        try {
            JSONObject frame = new JSONObject(new String(out, StandardCharsets.UTF_8));
            if (!screen.equals(frame.getString("screen"))) {
                screen = frame.getString("screen");
                blocks.clear();
                scroll.scrollTo(0, 0);
            }
            show(frame.getJSONArray("blocks"), getResources().getDisplayMetrics().widthPixels
                    / getResources().getDisplayMetrics().density);
            sheet.set(frame.getJSONObject("sheet"));
            dock.set(frame.getJSONObject("dock"));
            bar.set(frame.getJSONObject("bar"));
            boolean input = frame.getBoolean("input");
            if (!input) stopVoice();
            inputRow.setVisibility(input ? View.VISIBLE : View.GONE);
            hint = frame.getString("hint");
            if (!voice.listening()) field.setHint(hint);
            PlayerActivity.castTo = frame.getString("cast");
            back = frame.getBoolean("back");
            volume = frame.getBoolean("volume");
            String playing = frame.getString("tv_title");
            boolean paused = frame.getBoolean("tv_paused");
            boolean changed = !playing.equals(tvTitle) || paused != tvPaused;
            tvTitle = playing;
            tvPaused = paused;
            if (locked && changed) onLockScreen();
            if (!following && frame.getBoolean("awaiting")) {
                following = true;
                main.postDelayed(follow, 1000);
            }
            JSONArray effects = frame.getJSONArray("effects");
            for (int i = 0; i < effects.length(); i++) perform(effects.getJSONObject(i));
        } catch (JSONException bad) {
            Log.w(TAG, "frame not understood");
        }
    }

    private void perform(JSONObject e) throws JSONException {
        switch (e.getString("op")) {
            case "loader": session.loader.effect(new JSONObject(e.getString("text"))); break;
            case "browse": browse(e.getString("text")); break;
            case "target": link.target(e.getString("host"), e.getInt("port"), e.getString("fingerprint")); break;
            case "send": link.send(e.getString("line")); break;
            case "find": link.find(); break;
            case "save":
                preferences().edit().putString("tv", e.getString("text")).apply();
                WatchService.sync(this);
                break;
            case "ask_notify":
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, NOTIFY);
                break;
            case "choose": {
                String[] source = e.getString("text").split("\n", 2);
                Account.choose(this, e.getString("line"), source[0], source[1]);
                break;
            }
            case "allow_notify":
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                break;
            case "handed": PlayerActivity.answered(e.getString("line"), e.getString("text")); break;
            case "scan": scan(); break;
            case "agent_http": agent.post(e.getString("host"), e.getString("text"), e.getLong("port")); break;
            case "save_agent": agent.setSetup(e.getString("text")); break;
            case "agent_key": askKey(); break;
            case "forget_key": agent.setKey(""); break;
            case "ask_text": askText(e.getString("line"), e.getString("text")); break;
            default: Log.w(TAG, "unknown effect");
        }
    }

    /** Stremio's sign-in page, and nothing else. */
    private void browse(String url) {
        if (!url.startsWith("https://link.stremio.com/")) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "no browser");
        }
    }

    private void scan() {
        GmsBarcodeScannerOptions options = new GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE).build();
        GmsBarcodeScanning.getClient(this, options).startScan()
                .addOnSuccessListener(code -> event("link", "url", String.valueOf(code.getRawValue())))
                .addOnFailureListener(e -> {
                    // Often Play services are still fetching the scanner, the first time it is asked for.
                    Log.w(TAG, "scanner: " + e.getClass().getSimpleName());
                    Toast.makeText(this, "The scanner isn't ready. Try again in a moment.", Toast.LENGTH_LONG).show();
                });
    }

    /** The model service's key: typed or pasted here, kept by {@link AgentClient}, never shown. */
    private void askKey() {
        EditText key = dialogField("Paste the API key", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        AlertDialog.Builder dialog = dialog("API key", key)
                .setPositiveButton("Save", (d, which) -> {
                    String text = key.getText().toString().trim();
                    if (!text.isEmpty()) agent.setKey(text);
                    event("agent_key", "status", agent.hasKey() ? "key" : "");
                })
                .setNegativeButton("Cancel", (d, which) -> event("agent_key", "status", agent.hasKey() ? "key" : ""))
                .setOnCancelListener(d -> event("agent_key", "status", agent.hasKey() ? "key" : ""));
        if (agent.hasKey()) dialog.setNeutralButton("Remove", (d, which) -> {
            agent.setKey("");
            event("agent_key", "status", "");
        });
        dialog.show();
    }

    private void askText(String which, String now) {
        boolean url = which.equals("url");
        EditText text = dialogField(url ? "Empty for Google Gemini" : "Model name",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        text.setText(now);
        // Typing replaces what is there.
        text.setSelectAllOnFocus(true);
        text.requestFocus();
        dialog(url ? "Model service address" : "Model", text)
                .setPositiveButton("Save", (d, w) -> event("typed", "block", which, "text", text.getText().toString()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private EditText dialogField(String hint, int type) {
        EditText text = new EditText(this);
        text.setHint(hint);
        text.setSingleLine();
        text.setInputType(type);
        return text;
    }

    private AlertDialog.Builder dialog(String title, EditText text) {
        int side = Math.round(20 * getResources().getDisplayMetrics().density);
        FrameLayout inset = new FrameLayout(this);
        inset.setPadding(side, 0, side, 0);
        inset.addView(text);
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title).setView(inset);
    }

    /** While the TV plays, the volume buttons are its volume, not the phone's. */
    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (volume && (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            event("control", "line", key == KeyEvent.KEYCODE_VOLUME_UP ? "volume_up" : "volume_down");
            return true;
        }
        return super.onKeyDown(key, event);
    }

    @Override public boolean onKeyUp(int key, KeyEvent event) {
        return volume && (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN) || super.onKeyUp(key, event);
    }

    @SuppressWarnings("deprecation") // The manifest keeps this rather than the predictive callback.
    @Override public void onBackPressed() {
        if (voice.listening()) stopVoice();
        else if (back) event("back");
        else super.onBackPressed();
    }

    @Override public void line(String reply) {
        event("reply", "line", reply);
    }

    @Override public void lost(String line, boolean sent) {
        event("lost", "line", line, "status", sent ? "sent" : "");
    }

    @Override public void found(String host, int port) {
        event("found", "host", host, "port", port);
    }

    @Override public void answered(long round, int status, String body) {
        event("agent", "port", round, "status", String.valueOf(status), "text", body);
    }
}
