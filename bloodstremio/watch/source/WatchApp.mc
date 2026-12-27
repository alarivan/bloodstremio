import Toybox.Application;
import Toybox.Lang;
import Toybox.WatchUi;

//! Bloodstremio on the watch: asks the phone to play or pause the TV, and shows what came of it.
//! Everything else is decided on the phone, in Blood.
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

    //! Newer watches (not the Forerunner 265) say so when the system hides the whole app or brings it back;
    //! on every watch RemoteView starts and stops the listener with the view.
    function onActive(state as Dictionary?) as Void {
        var listener = _listener;
        if (listener != null) {
            listener.start();
        }
    }

    function onInactive(state as Dictionary?) as Void {
        onStop(state);
    }

    function onStop(state as Dictionary?) as Void {
        var listener = _listener;
        if (listener != null) {
            listener.stop();
        }
    }
}

//! The watch's action button, or a tap on the screen; UP and DOWN change the movement listened for.
class RemoteDelegate extends WatchUi.BehaviorDelegate {
    private var _remote as Remote;
    private var _listener as Listener;

    function initialize(remote as Remote, listener as Listener) {
        BehaviorDelegate.initialize();
        _remote = remote;
        _listener = listener;
    }

    function onNextPage() as Boolean {
        _listener.next();
        return true;
    }

    function onPreviousPage() as Boolean {
        _listener.next();
        return true;
    }

    function onSelect() as Boolean {
        _remote.press();
        return true;
    }
}
