import Toybox.Graphics;
import Toybox.Lang;
import Toybox.WatchUi;

//! What the last request did, how long it took, and how many were sent.
class RemoteView extends WatchUi.View {
    private var _remote as Remote;
    private var _listener as Listener;

    function initialize(remote as Remote, listener as Listener) {
        View.initialize();
        _remote = remote;
        _listener = listener;
    }

    function onShow() as Void {
        _listener.start();
    }

    //! Something is over the view, or it closes. A screen that only dims does not call this.
    function onHide() as Void {
        _listener.stop();
    }

    function onUpdate(dc as Dc) as Void {
        var width = dc.getWidth();
        var height = dc.getHeight();
        var middle = Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER;
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_BLACK);
        dc.clear();
        dc.drawText(width / 2, height * 0.13, Graphics.FONT_SMALL, _listener.name(), middle);
        dc.drawText(width / 2, height * 0.25, Graphics.FONT_XTINY,
            "Fist " + _remote.gestures[0] + "   Gun " + _remote.gestures[1] + "   Press " + _remote.presses, middle);
        var text = _remote.waiting ? "Waiting..." : (_remote.answer.length() > 0 ? _remote.answer : _listener.hint());
        var took = _remote.took;
        if (took != null) {
            dc.drawText(width / 2, height * 0.7, Graphics.FONT_MEDIUM, took + " ms", middle);
            dc.drawText(width / 2, height * 0.84, Graphics.FONT_XTINY, "phone and TV " + _remote.tookTv, middle);
        }
        new WatchUi.TextArea({
            :text => text,
            :color => Graphics.COLOR_WHITE,
            :font => [Graphics.FONT_MEDIUM, Graphics.FONT_SMALL, Graphics.FONT_TINY, Graphics.FONT_XTINY],
            :justification => middle,
            :locX => width * 0.1,
            :locY => height * 0.31,
            :width => width * 0.8,
            :height => height * 0.31
        }).draw(dc);
    }
}
