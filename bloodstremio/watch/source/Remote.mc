import Toybox.Application;
import Toybox.Attention;
import Toybox.Communications;
import Toybox.Cryptography;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;
import Toybox.Timer;
import Toybox.WatchUi;

//! One request at a time to the phone app, which Garmin Connect reaches for the watch. What is asked
//! meanwhile follows.
class Remote {
    // `WATCH_PORT` in phone/core/watch.blood; the names are there too.
    private const URL = "http://127.0.0.1:47401/";
    // `WATCH_GIVES_UP` there: longer than a request can still be acted on.
    private const LIMIT_MS = 20000;
    // How long what went wrong stays in the button's place.
    private const SHOWN_MS = 4000;
    private const LOOK_MS = 3000;
    // Volume steps that may still follow, so many swipes do not run on for long.
    private const MOST_STEPS = 5;
    // A bump and a tap on play and pause (or START) this close together are one wish, not two commands.
    // The volume is a wish of its own: nothing holds it back, and it holds nothing back.
    private const TAP_AFTER_BUMP_MS = 1500;
    private const BUMP_AFTER_TOUCH_MS = 2000;

    //! The request on its way, or null.
    var asking as String? = null;
    //! What the film does, as last heard from the phone: true while it plays. Null while that is not known.
    var playing as Boolean? = null;
    //! The control that acted last: play and pause (0), louder (1), quieter (-1), or the TV's OK or Back (2),
    //! which nothing marks.
    var live as Number = 0;
    //! The TV did what that control asked.
    var done as Boolean = false;
    //! Why the last one did nothing, for a few seconds, or null.
    var error as String? = null;
    //! Volume steps still to ask for, up or (below zero) down.
    var steps as Number = 0;
    //! The setting, kept on the watch; on until he turns it off. Off, the watch app never vibrates.
    var vibrates as Boolean;

    //! The tap not sent yet, another request being on its way: "play-pause", "ok" or "back".
    var queued as String? = null;

    // The play or pause waiting or on its way is a bump's: if it comes to nothing, a tap need not wait.
    private var _byBump as Boolean = false;
    private var _touchedAt as Number? = null;
    private var _bumpedAt as Number? = null;
    private var _sent as Number = 0;
    private var _timer as Timer.Timer = new Timer.Timer();
    private var _key as String;

    function initialize() {
        var kept = Application.Storage.getValue("key");
        if (kept instanceof String) {
            _key = kept;
        } else {
            _key = makeKey();
            Application.Storage.setValue("key", _key);
        }
        var vibrate = Application.Storage.getValue("vibrate");
        vibrates = !(vibrate instanceof Boolean) || vibrate;
    }

    function toggleVibration() as Void {
        vibrates = !vibrates;
        Application.Storage.setValue("vibrate", vibrates);
    }

    //! The phone listens only to the watch app that came first with a key like this.
    private function makeKey() as String {
        var bytes = Cryptography.randomBytes(16);
        var out = "";
        for (var i = 0; i < bytes.size(); i++) {
            out += bytes[i].format("%02x");
        }
        return out;
    }

    //! A tap or START.
    function press() as Void {
        var now = System.getTimer();
        var bumped = _bumpedAt;
        if (bumped != null && now - bumped < TAP_AFTER_BUMP_MS) {
            return;
        }
        _touchedAt = now;
        playPause(false);
    }

    //! A fist bump: what a tap does.
    function bump() as Void {
        var now = System.getTimer();
        var touched = _touchedAt;
        if (touched != null && now - touched < BUMP_AFTER_TOUCH_MS) {
            return;
        }
        playPause(true);
    }

    //! Asks what the film does, which changes nothing. Nothing is said if there is no answer, and a
    //! command does not wait for it.
    function look() as Void {
        if (asking == null) {
            error = null;
            request("state");
        }
    }

    //! The TV remote's OK ("ok") or Back ("back").
    function key(what as String) as Void {
        if (!busy()) {
            queued = what;
            next();
        }
    }

    //! A play or pause, OK or Back is waiting or on its way: what the TV shows is about to change, and another
    //! of these would act on a screen not seen yet (a second OK would confirm what the first asks about).
    private function busy() as Boolean {
        return queued != null || "play-pause".equals(asking) || "ok".equals(asking) || "back".equals(asking);
    }

    //! Plays or pauses. Asked again before the first has its answer it would undo it, so that does nothing.
    private function playPause(byBump as Boolean) as Void {
        if (busy()) {
            return;
        }
        queued = "play-pause";
        _byBump = byBump;
        if (byBump) {
            _bumpedAt = System.getTimer();
        }
        next();
    }

    //! One step louder (1) or quieter (-1).
    function turn(way as Number) as Void {
        if (steps * way < MOST_STEPS) {
            steps += way;
        }
        next();
    }

    private function next() as Void {
        if (asking == null || "state".equals(asking)) {
            var tap = queued;
            if (tap != null) {
                queued = null;
                send(tap);
            } else if (steps != 0) {
                var up = steps > 0;
                steps += up ? -1 : 1;
                send(up ? "volume-up" : "volume-down");
            }
        }
        WatchUi.requestUpdate();
    }

    private function send(what as String) as Void {
        live = "volume-up".equals(what) ? 1 : ("volume-down".equals(what) ? -1 : ("play-pause".equals(what) ? 0 : 2));
        done = false;
        error = null;
        request(what);
    }

    private function request(what as String) as Void {
        asking = what;
        _sent++;
        // It may be waiting to clear a message or to look again.
        _timer.stop();
        _timer.start(method(:onLimit), LIMIT_MS, false);
        Communications.makeWebRequest(
            URL + what,
            { "id" => Time.now().value() + "-" + _sent },
            {
                :method => Communications.HTTP_REQUEST_METHOD_GET,
                :headers => { "Bloodstremio" => _key },
                :responseType => Communications.HTTP_RESPONSE_CONTENT_TYPE_JSON
            },
            (new Request(self, _sent)).method(:onAnswer)
        );
    }

    //! `number` is the request's: one given up on may still be answered, or say it was cancelled, later.
    function onAnswer(number as Number, code as Number, data as Dictionary or String or Null) as Void {
        if (asking == null || number != _sent) {
            return;
        }
        var answered = code == 200 && data instanceof Dictionary;
        if (answered) {
            learn(data as Dictionary);
        }
        if ("state".equals(asking)) {
            finish();
        } else if (answered) {
            var ok = (data as Dictionary)["ok"] == true;
            var pressed = "ok".equals(asking) || "back".equals(asking);
            if (ok) {
                done = true;
                buzz(true);
            } else {
                refused((data as Dictionary)["text"] as String);
                if ("play-pause".equals(asking)) {
                    if (_byBump) {
                        _bumpedAt = null;
                    }
                } else if (!pressed) {
                    steps = 0;
                }
            }
            finish();
            // What OK or Back starts or closes may not be done when the TV answers: looked at again in a moment.
            if (ok && pressed && asking == null) {
                _timer.start(method(:look), LOOK_MS, false);
            }
        } else if (code == Communications.BLE_CONNECTION_UNAVAILABLE) {
            fail("Connect your phone");
        } else if (code == 403) {
            fail("Update Bloodstremio on the phone");
        } else {
            fail("Open Bloodstremio on your phone");
        }
    }

    //! What the answer says the film does. An answer may teach nothing, and then what showed still holds;
    //! the phone app of version 18 says it only in what it did.
    private function learn(data as Dictionary) as Void {
        var film = data["film"] as String?;
        if (film == null) {
            var text = data["text"] as String;
            if (data["ok"] != true) {
                playing = null;
            } else if ("Playing".equals(text)) {
                playing = true;
            } else if ("Paused".equals(text)) {
                playing = false;
            }
        } else if ("playing".equals(film)) {
            playing = true;
        } else if ("paused".equals(film)) {
            playing = false;
        } else if ("unknown".equals(film)) {
            playing = null;
        }
    }

    function onLimit() as Void {
        if ("state".equals(asking)) {
            finish();
        } else {
            fail("Open Bloodstremio on your phone");
        }
        Communications.cancelAllRequests();
    }

    //! The phone did not get to it, so what waits behind it would come too late.
    private function fail(text as String) as Void {
        if (_byBump && ("play-pause".equals(queued) || "play-pause".equals(asking))) {
            _bumpedAt = null;
        }
        steps = 0;
        queued = null;
        playing = null;
        refused(text);
        finish();
    }

    //! Nothing is marked as done, so that nothing looks as if it had worked.
    private function refused(text as String) as Void {
        error = text;
        live = 0;
        buzz(false);
    }

    //! One short buzz when the TV did it, two long ones when it did not.
    private function buzz(confirmed as Boolean) as Void {
        if (!vibrates || !(Attention has :vibrate)) {
            return;
        }
        if (confirmed) {
            Attention.vibrate([new Attention.VibeProfile(60, 80)]);
        } else {
            var long = new Attention.VibeProfile(100, 220);
            Attention.vibrate([long, new Attention.VibeProfile(0, 150), long]);
        }
    }

    private function finish() as Void {
        _timer.stop();
        asking = null;
        next();
        // The one timer: while nothing is on its way it takes what went wrong off the screen.
        if (asking == null && error != null) {
            _timer.start(method(:onShown), SHOWN_MS, false);
        }
    }

    function onShown() as Void {
        error = null;
        WatchUi.requestUpdate();
    }
}

//! Knows which request an answer is to. Garmin's own `:context` is left out when a request is cancelled.
class Request {
    private var _remote as Remote;
    private var _number as Number;

    function initialize(remote as Remote, number as Number) {
        _remote = remote;
        _number = number;
    }

    function onAnswer(code as Number, data as Dictionary or String or Null) as Void {
        _remote.onAnswer(_number, code, data);
    }
}
