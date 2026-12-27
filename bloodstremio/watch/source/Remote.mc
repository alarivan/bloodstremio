import Toybox.Application;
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
    // Volume steps that may still follow, so many swipes do not run on for long.
    private const MOST_STEPS = 5;
    // A bump and a tap on play and pause (or START) this close together are one wish, not two commands.
    // The volume is a wish of its own: nothing holds it back, and it holds nothing back.
    private const TAP_AFTER_BUMP_MS = 1500;
    private const BUMP_AFTER_TOUCH_MS = 2000;

    //! The request on its way, or null.
    var asking as String? = null;
    //! What the phone last confirmed: true while the film plays. Null before that and after an error.
    var playing as Boolean? = null;
    //! The control that acted last: play and pause (0), louder (1) or quieter (-1).
    var live as Number = 0;
    //! Why the last one did nothing, or null.
    var error as String? = null;
    //! Volume steps still to ask for, up or (below zero) down.
    var steps as Number = 0;

    //! A play or pause not sent yet: a volume step is on its way.
    var queued as Boolean = false;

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

    //! Plays or pauses. Asked again before the first has its answer it would undo it, so that does nothing.
    private function playPause(byBump as Boolean) as Void {
        if (queued || "play-pause".equals(asking)) {
            return;
        }
        queued = true;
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
        if (asking == null) {
            if (queued) {
                queued = false;
                send("play-pause");
            } else if (steps != 0) {
                var up = steps > 0;
                steps += up ? -1 : 1;
                send(up ? "volume-up" : "volume-down");
            }
        }
        WatchUi.requestUpdate();
    }

    private function send(what as String) as Void {
        asking = what;
        live = "volume-up".equals(what) ? 1 : ("volume-down".equals(what) ? -1 : 0);
        error = null;
        _sent++;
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
        if (code == 200 && data instanceof Dictionary) {
            var text = data["text"] as String;
            if (data["ok"] == true) {
                if ("Playing".equals(text)) {
                    playing = true;
                } else if ("Paused".equals(text)) {
                    playing = false;
                }
            } else {
                refused(text);
                if (!"play-pause".equals(asking)) {
                    steps = 0;
                } else if (_byBump) {
                    _bumpedAt = null;
                }
            }
            finish();
        } else if (code == Communications.BLE_CONNECTION_UNAVAILABLE) {
            fail("Phone not connected");
        } else if (code == 403) {
            fail("Update Bloodstremio on the phone");
        } else {
            fail("No answer from Bloodstremio on the phone (" + code + ")");
        }
    }

    function onLimit() as Void {
        fail("No answer from Bloodstremio on the phone");
        Communications.cancelAllRequests();
    }

    //! The phone did not get to it, so what waits behind it would come too late.
    private function fail(text as String) as Void {
        if (_byBump && (queued || "play-pause".equals(asking))) {
            _bumpedAt = null;
        }
        steps = 0;
        queued = false;
        refused(text);
        finish();
    }

    private function refused(text as String) as Void {
        error = text;
        playing = null;
    }

    private function finish() as Void {
        _timer.stop();
        asking = null;
        next();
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
