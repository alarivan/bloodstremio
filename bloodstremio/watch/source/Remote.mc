import Toybox.Application;
import Toybox.Communications;
import Toybox.Cryptography;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;
import Toybox.Timer;
import Toybox.WatchUi;

//! One request at a time to the phone app, which Garmin Connect reaches for the watch.
class Remote {
    // `WATCH_PORT` in phone/core/watch.blood.
    private const URL = "http://127.0.0.1:47401/play-pause";
    // Longer than the phone gives the TV (`WATCH_LIMIT`), so its own answer comes first.
    private const LIMIT_MS = 15000;

    var presses as Number = 0;
    //! Gestures sent since the app opened: more than he made are false ones.
    var gestures as Number = 0;
    var waiting as Boolean = false;
    var answer as String = "Press to play or pause";
    //! The last one, from sending to its answer, and how much of that was the phone and the TV.
    var took as Number? = null;
    var tookTv as Number? = null;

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

    function press() as Void {
        if (send()) {
            presses++;
        }
    }

    //! Where the detector's "send" comes in. False while the last one has no answer yet.
    function gesture() as Void {
        if (send()) {
            gestures++;
        }
    }

    private function send() as Boolean {
        if (waiting) {
            return false;
        }
        waiting = true;
        took = null;
        tookTv = null;
        answer = "";
        _sent++;
        _sentAt = System.getTimer();
        _timer.start(method(:onLimit), LIMIT_MS, false);
        Communications.makeWebRequest(
            URL,
            { "id" => Time.now().value() + "-" + _sent },
            {
                :method => Communications.HTTP_REQUEST_METHOD_GET,
                :headers => { "Bloodstremio" => _key },
                :responseType => Communications.HTTP_RESPONSE_CONTENT_TYPE_JSON
            },
            method(:onAnswer)
        );
        WatchUi.requestUpdate();
        return true;
    }

    function onAnswer(code as Number, data as Dictionary or String or Null) as Void {
        if (!waiting) {
            return;
        }
        if (code == 200 && data instanceof Dictionary) {
            took = System.getTimer() - _sentAt;
            tookTv = data["ms"] as Number?;
            finish(data["text"] as String);
        } else if (code == Communications.BLE_CONNECTION_UNAVAILABLE) {
            finish("Phone not connected");
        } else {
            finish("No answer from Bloodstremio on the phone (" + code + ")");
        }
    }

    function onLimit() as Void {
        Communications.cancelAllRequests();
        finish("No answer from Bloodstremio on the phone");
    }

    private function finish(text as String) as Void {
        _timer.stop();
        waiting = false;
        answer = text;
        WatchUi.requestUpdate();
    }
}
