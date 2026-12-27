import Toybox.Graphics;
import Toybox.Lang;
import Toybox.WatchUi;

//! What the last request did and how long it took, between the two ways to swipe.
class RemoteView extends WatchUi.View {
    private var _remote as Remote;

    function initialize(remote as Remote) {
        View.initialize();
        _remote = remote;
    }

    function onUpdate(dc as Dc) as Void {
        var width = dc.getWidth();
        var height = dc.getHeight();
        var middle = Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER;
        dc.setColor(Graphics.COLOR_LT_GRAY, Graphics.COLOR_BLACK);
        dc.clear();
        dc.drawText(width / 2, height * 0.12, Graphics.FONT_XTINY, "Swipe up: louder", middle);
        dc.drawText(width / 2, height * 0.88, Graphics.FONT_XTINY, "Down: quieter", middle);
        var under = "";
        var took = _remote.took;
        if (_remote.steps != 0) {
            under = _remote.steps.abs() + " more";
        } else if (took != null) {
            under = took + " ms";
        }
        dc.drawText(width / 2, height * 0.72, Graphics.FONT_XTINY, under, middle);
        new WatchUi.TextArea({
            :text => said(),
            :color => Graphics.COLOR_WHITE,
            :font => [Graphics.FONT_LARGE, Graphics.FONT_MEDIUM, Graphics.FONT_SMALL, Graphics.FONT_TINY, Graphics.FONT_XTINY],
            :justification => middle,
            :locX => width * 0.08,
            :locY => height * 0.28,
            :width => width * 0.84,
            :height => height * 0.36
        }).draw(dc);
    }

    private function said() as String {
        var asking = _remote.asking;
        if (asking == null) {
            return _remote.answer.length() > 0 ? _remote.answer : "Tap to play or pause";
        }
        return asking.equals("volume-up") ? "Louder..." : (asking.equals("volume-down") ? "Quieter..." : "Waiting...");
    }
}
