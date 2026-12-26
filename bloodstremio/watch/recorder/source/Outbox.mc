import Toybox.Application;
import Toybox.Communications;
import Toybox.Lang;
import Toybox.Timer;
import Toybox.WatchUi;

//! What was recorded, kept on the watch until the computer has it: the app may be closed and the
//! phone away meanwhile. The way there is Garmin Connect, the phone, then `adb reverse`.
class Outbox {
    // `PORT` in receive.py.
    private const URL = "http://127.0.0.1:47402/motion";

    private var _first as Number;
    private var _next as Number;
    private var _sending as Boolean = false;
    private var _problem as Number = 0;
    private var _timer as Timer.Timer = new Timer.Timer();

    function initialize() {
        var first = Application.Storage.getValue("first");
        var next = Application.Storage.getValue("next");
        _first = first instanceof Number ? first : 0;
        _next = next instanceof Number ? next : 0;
        _timer.start(method(:send), 5000, true);
    }

    function put(part as Dictionary<Application.Storage.KeyType, Application.Storage.ValueType>) as Void {
        Application.Storage.setValue("part" + _next, part as Application.Storage.ValueType);
        _next++;
        Application.Storage.setValue("next", _next);
        send();
    }

    function send() as Void {
        if (_sending || _first == _next) {
            return;
        }
        var part = Application.Storage.getValue("part" + _first);
        if (!(part instanceof Dictionary)) {
            drop();
            return;
        }
        _sending = true;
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
        Application.Storage.setValue("first", _first);
    }

    function status() as String {
        if (_first == _next) {
            return "All on the computer";
        }
        return (_next - _first) + " to send" + (_problem == 0 ? "" : " (" + _problem + ")");
    }
}
