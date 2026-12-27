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
    // `WATCH_GIVES_UP` there: longer than a request can still be acted on.
    private const LIMIT_MS = 20000;

    var presses as Number = 0;
    //! Sent by each movement since the app opened: more than were made are false ones.
    var gestures as Array<Number> = [0, 0] as Array<Number>;
    var waiting as Boolean = false;
    var answer as String = "";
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

    //! Forgets the last answer, so the screen says how the movement goes.
    function clear() as Void {
        answer = "";
        took = null;
    }

    function press() as Void {
        if (send()) {
            presses++;
        }
    }

    function gesture(movement as Number) as Void {
        if (send()) {
            gestures[movement]++;
        }
    }

    //! False while the last one has no answer yet.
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
