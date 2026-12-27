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

    //! The request on its way, or null.
    var asking as String? = null;
    var answer as String = "";
    //! Milliseconds from sending the last one to its answer.
    var took as Number? = null;
    //! Volume steps still to ask for, up or (below zero) down.
    var steps as Number = 0;

    private var _press as Boolean = false;
    private var _sentAt as Number = 0;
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

    //! Plays or pauses. A second press before the first has its answer would undo it, so it does nothing.
    function press() as Void {
        if ("play-pause".equals(asking)) {
            return;
        }
        _press = true;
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
            if (_press) {
                _press = false;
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
        took = null;
        _sent++;
        _sentAt = System.getTimer();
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
            took = System.getTimer() - _sentAt;
            if (data["ok"] != true && !"play-pause".equals(asking)) {
                steps = 0;
            }
            finish(data["text"] as String);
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
        steps = 0;
        _press = false;
        finish(text);
    }

    private function finish(text as String) as Void {
        _timer.stop();
        asking = null;
        answer = text;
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
