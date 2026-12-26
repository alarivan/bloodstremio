import Toybox.Graphics;
import Toybox.Lang;
import Toybox.WatchUi;

//! What the last request did, how long it took, and how many were sent.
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
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_BLACK);
        dc.clear();
        dc.drawText(width / 2, height * 0.18, Graphics.FONT_XTINY,
            "Gestures " + _remote.gestures + "   Presses " + _remote.presses, middle);
        var took = _remote.took;
        if (took != null) {
            dc.drawText(width / 2, height * 0.7, Graphics.FONT_MEDIUM, took + " ms", middle);
            dc.drawText(width / 2, height * 0.84, Graphics.FONT_XTINY, "phone and TV " + _remote.tookTv, middle);
        }
        new WatchUi.TextArea({
            :text => _remote.waiting ? "Waiting..." : _remote.answer,
            :color => Graphics.COLOR_WHITE,
            :font => [Graphics.FONT_MEDIUM, Graphics.FONT_SMALL, Graphics.FONT_TINY, Graphics.FONT_XTINY],
            :justification => middle,
            :locX => width * 0.1,
            :locY => height * 0.26,
            :width => width * 0.8,
            :height => height * 0.36
        }).draw(dc);
    }
}
