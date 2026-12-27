import Toybox.Application;
import Toybox.Lang;
import Toybox.WatchUi;

//! Bloodstremio on the watch: asks the phone to play or pause the TV or to change its volume, and shows
//! what came of it. Everything else is decided on the phone, in Blood.
class WatchApp extends Application.AppBase {
    private var _listener as Listener?;

    function initialize() {
        AppBase.initialize();
    }

    function getInitialView() as [Views] or [Views, InputDelegates] {
        var remote = new Remote();
        var listener = new Listener(remote);
        _listener = listener;
        return [new RemoteView(remote, listener), new RemoteDelegate(remote, listener)];
    }

    //! Newer watches (not the Forerunner 265) say when the system hides the whole app; on every watch
    //! the remote's view says when it is shown.
    function onActive(state as Dictionary?) as Void {
        var listener = _listener;
        if (listener != null) {
            listener.active(true);
        }
    }

    function onInactive(state as Dictionary?) as Void {
        var listener = _listener;
        if (listener != null) {
            listener.active(false);
        }
    }

    function onStop(state as Dictionary?) as Void {
        var listener = _listener;
        if (listener != null) {
            listener.shown(false);
        }
    }
}

//! A tap or the action button plays and pauses; a swipe up or the UP button is louder, down is quieter.
//! A swipe up is Garmin's "next page", as the DOWN button is, so those two are told apart here.
//! Holding UP opens the setting.
class RemoteDelegate extends WatchUi.BehaviorDelegate {
    private var _remote as Remote;
    private var _listener as Listener;

    function initialize(remote as Remote, listener as Listener) {
        BehaviorDelegate.initialize();
        _remote = remote;
        _listener = listener;
    }

    function onMenu() as Boolean {
        WatchUi.pushView(new SettingsView(_listener), new SettingsDelegate(_listener), WatchUi.SLIDE_UP);
        return true;
    }

    function onSelect() as Boolean {
        _remote.press();
        return true;
    }

    function onSwipe(event as SwipeEvent) as Boolean {
        var way = event.getDirection();
        return turn(way == WatchUi.SWIPE_UP, way == WatchUi.SWIPE_DOWN);
    }

    function onKey(event as KeyEvent) as Boolean {
        var key = event.getKey();
        return turn(key == WatchUi.KEY_UP, key == WatchUi.KEY_DOWN);
    }

    private function turn(up as Boolean, down as Boolean) as Boolean {
        if (!up && !down) {
            return false;
        }
        _remote.turn(up ? 1 : -1);
        return true;
    }
}
