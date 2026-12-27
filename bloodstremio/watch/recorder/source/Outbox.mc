import Toybox.Application;
import Toybox.Communications;
import Toybox.Lang;
import Toybox.System;
import Toybox.Timer;
import Toybox.WatchUi;

//! What was recorded, kept on the watch until the computer has it: the app may be closed and the
//! phone away meanwhile. The way there is Garmin Connect, the phone, then `adb reverse`.
class Outbox {
    // `PORT` in receive.py.
    private const URL = "http://127.0.0.1:47402/motion";

    // Garmin Connect may never answer a request.
    private const LIMIT_MS = 20000;

    private var _first as Number;
    private var _next as Number;
    private var _sending as Boolean = false;
    private var _sentAt as Number = 0;
    private var _problem as Number = 0;
    private var _timer as Timer.Timer = new Timer.Timer();

    function initialize() {
        var first = Application.Storage.getValue("first");
        var next = Application.Storage.getValue("next");
        _first = first instanceof Number ? first : 0;
        _next = next instanceof Number ? next : 0;
        _timer.start(method(:send), 5000, true);
    }

    //! False when the watch has no room for it.
    function put(part as Dictionary<Application.Storage.KeyType, Application.Storage.ValueType>) as Boolean {
        if (!save("part" + _next, part as Application.Storage.ValueType) || !save("next", _next + 1)) {
            return false;
        }
        _next++;
        send();
        return true;
    }

    function save(key as String, value as Application.Storage.ValueType) as Boolean {
        try {
            Application.Storage.setValue(key, value);
            return true;
        } catch (e) {
            return false;
        }
    }

    function send() as Void {
        if (_sending && System.getTimer() - _sentAt > LIMIT_MS) {
            // Calls onSent, on the spot.
            _sending = false;
            Communications.cancelAllRequests();
            _problem = Communications.NETWORK_REQUEST_TIMED_OUT;
            WatchUi.requestUpdate();
        }
        if (_sending || _first == _next) {
            return;
        }
        var part = Application.Storage.getValue("part" + _first);
        if (!(part instanceof Dictionary)) {
            drop();
            return;
        }
        _sending = true;
        _sentAt = System.getTimer();
        Communications.makeWebRequest(
            URL,
            part as Dictionary<Object, Object>,
            {
                :method => Communications.HTTP_REQUEST_METHOD_POST,
                :headers => { "Content-Type" => Communications.REQUEST_CONTENT_TYPE_JSON },
                :responseType => Communications.HTTP_RESPONSE_CONTENT_TYPE_JSON
            },
            method(:onSent)
        );
    }

    function onSent(code as Number, data as Dictionary or String or Null) as Void {
        // One given up on.
        if (!_sending) {
            return;
        }
        _sending = false;
        _problem = code == 200 ? 0 : code;
        if (code == 200) {
            drop();
            send();
        }
        WatchUi.requestUpdate();
    }

    private function drop() as Void {
        Application.Storage.deleteValue("part" + _first);
        _first++;
        save("first", _first);
    }

    function status() as String {
        if (_first == _next) {
            return "All on the computer";
        }
        return (_next - _first) + " to send" + (_problem == 0 ? "" : " (" + _problem + ")");
    }
}
