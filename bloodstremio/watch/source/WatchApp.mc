import Toybox.Application;
import Toybox.Lang;
import Toybox.WatchUi;

//! Bloodstremio on the watch: asks the phone to play or pause the TV or to change its volume, and shows
//! what came of it. Everything else is decided on the phone, in Blood.
class WatchApp extends Application.AppBase {
    function initialize() {
        AppBase.initialize();
    }

    function getInitialView() as [Views] or [Views, InputDelegates] {
        var remote = new Remote();
        return [new RemoteView(remote), new RemoteDelegate(remote)];
    }
}

//! A tap or the action button plays and pauses; a swipe up or the UP button is louder, down is quieter.
//! A swipe up is Garmin's "next page", as the DOWN button is, so those two are told apart here.
class RemoteDelegate extends WatchUi.BehaviorDelegate {
    private var _remote as Remote;

    function initialize(remote as Remote) {
        BehaviorDelegate.initialize();
        _remote = remote;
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
