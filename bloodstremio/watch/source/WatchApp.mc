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
        var view = new RemoteView(remote, listener);
        return [view, new RemoteDelegate(remote, view, listener)];
    }

    //! Newer watches (not the Forerunner 265) say when the system hides the whole app; on every watch
    //! the remote's view says when it is shown.
    function onActive(state as Dictionary?) as Void {
        var listener = _listener;
        if (listener != null) {
            listener.active(true);
        }
        WatchUi.requestUpdate();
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

//! A tap in the middle or the action button plays and pauses; a tap on plus, a swipe up or the UP button
//! is louder; minus, down is quieter; a tap on the chevron or on OK is the TV's Back or OK. The watch's own
//! BACK button leaves the app. Holding UP opens the settings. A swipe up is Garmin's "next page", as
//! the DOWN button is, so those two are told apart here; `onSelect` is left alone, so that a tap comes
//! with its place.
class RemoteDelegate extends WatchUi.BehaviorDelegate {
    private var _remote as Remote;
    private var _view as RemoteView;
    private var _listener as Listener;

    function initialize(remote as Remote, view as RemoteView, listener as Listener) {
        BehaviorDelegate.initialize();
        _remote = remote;
        _view = view;
        _listener = listener;
    }

    function onMenu() as Boolean {
        var settings = new SettingsView(_remote, _listener);
        WatchUi.pushView(settings, new SettingsDelegate(settings), WatchUi.SLIDE_UP);
        return true;
    }

    function onTap(event as ClickEvent) as Boolean {
        var at = event.getCoordinates();
        var what = _view.controlAt(at[0], at[1]);
        if (what == :play) {
            _remote.press();
        } else if (what == :louder || what == :quieter) {
            _remote.turn(what == :louder ? 1 : -1);
        } else {
            _remote.key(what == :back ? "back" : "ok");
        }
        return true;
    }

    function onSwipe(event as SwipeEvent) as Boolean {
        var way = event.getDirection();
        return turn(way == WatchUi.SWIPE_UP, way == WatchUi.SWIPE_DOWN);
    }

    function onKey(event as KeyEvent) as Boolean {
        var key = event.getKey();
        if (key == WatchUi.KEY_ENTER) {
            _remote.press();
            return true;
        }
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
