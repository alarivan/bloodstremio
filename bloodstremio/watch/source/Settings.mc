import Toybox.Graphics;
import Toybox.Lang;
import Toybox.System;
import Toybox.WatchUi;

//! The two settings, on holding UP: the fist bump above, the vibration below. UP and DOWN choose one and
//! START switches it; a tap switches the one in that half of the screen; BACK leaves.
class SettingsView extends WatchUi.View {
    //! The chosen one, marked by a pill: the fist bump (0) or the vibration (1).
    var row as Number = 0;

    private var _remote as Remote;
    private var _listener as Listener;

    function initialize(remote as Remote, listener as Listener) {
        View.initialize();
        _remote = remote;
        _listener = listener;
    }

    function choose(which as Number) as Void {
        row = which;
        WatchUi.requestUpdate();
    }

    //! Chooses it and switches it.
    function flip(which as Number) as Void {
        if (which == 0) {
            _listener.toggle();
        } else {
            _remote.toggleVibration();
        }
        choose(which);
    }

    function onUpdate(dc as Dc) as Void {
        var draw = new Draw(dc);
        draw.pill(row == 0 ? 144 : 272, 344, 116);
        line(draw, 144, "Fist bump", _listener.on);
        line(draw, 272, "Vibration", _remote.vibrates);
    }

    private function line(draw as Draw, y as Number, name as String, on as Boolean) as Void {
        draw.color(Draw.WHITE);
        draw.label(60, y, Graphics.FONT_SMALL, name);
        draw.color(on ? Draw.RED : Draw.OFF);
        draw.bar(316, y, 100, 56, 28);
        draw.color(Draw.WHITE);
        draw.circle(on ? 338 : 294, y, 22);
    }
}

//! `onSelect` is left alone, as on the remote, so that a tap comes with its place.
class SettingsDelegate extends WatchUi.BehaviorDelegate {
    private var _view as SettingsView;

    function initialize(view as SettingsView) {
        BehaviorDelegate.initialize();
        _view = view;
    }

    function onTap(event as ClickEvent) as Boolean {
        _view.flip(event.getCoordinates()[1] < System.getDeviceSettings().screenHeight / 2 ? 0 : 1);
        return true;
    }

    function onKey(event as KeyEvent) as Boolean {
        var key = event.getKey();
        if (key == WatchUi.KEY_ENTER) {
            _view.flip(_view.row);
        } else if (key == WatchUi.KEY_UP) {
            _view.choose(0);
        } else if (key == WatchUi.KEY_DOWN) {
            _view.choose(1);
        } else {
            return false;
        }
        return true;
    }
}
