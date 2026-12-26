import Toybox.Application;
import Toybox.Lang;
import Toybox.WatchUi;

//! Bloodstremio on the watch: asks the phone to play or pause the TV, and shows what came of it.
//! Everything else is decided on the phone, in Blood.
class WatchApp extends Application.AppBase {
    function initialize() {
        AppBase.initialize();
    }

    function getInitialView() as [Views] or [Views, InputDelegates] {
        var remote = new Remote();
        return [new RemoteView(remote), new RemoteDelegate(remote)];
    }
}

//! The watch's action button, or a tap on the screen.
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
}
