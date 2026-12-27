import Toybox.Graphics;
import Toybox.Lang;
import Toybox.WatchUi;

//! The one setting, on holding UP: the fist bump, on or off. Tap or START switches it; BACK leaves.
class SettingsView extends WatchUi.View {
    private var _listener as Listener;

    function initialize(listener as Listener) {
        View.initialize();
        _listener = listener;
    }

    function onUpdate(dc as Dc) as Void {
        var draw = new Draw(dc);
        var on = _listener.on;
        draw.words(208, 114, Graphics.FONT_SMALL, "Fist bump");
        draw.color(on ? Draw.RED : Draw.FAINT);
        draw.bar(208, 208, 156, 84, 42);
        draw.color(Draw.WHITE);
        draw.circle(on ? 244 : 172, 208, 32);
        draw.words(208, 304, Graphics.FONT_SMALL, on ? "On" : "Off");
    }
}

class SettingsDelegate extends WatchUi.BehaviorDelegate {
    private var _listener as Listener;

    function initialize(listener as Listener) {
        BehaviorDelegate.initialize();
        _listener = listener;
    }

    function onSelect() as Boolean {
        _listener.toggle();
        WatchUi.requestUpdate();
        return true;
    }
}
