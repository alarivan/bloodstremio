import Toybox.Graphics;
import Toybox.Lang;
import Toybox.System;
import Toybox.Timer;
import Toybox.WatchUi;

//! The time, large in the middle; louder above it, quieter below, and play and pause under it, the two one
//! button. A faint pill is behind the control that acted last, red once the TV did it. Sizes are those of a
//! 416 pixel screen, scaled to this one.
class RemoteView extends WatchUi.View {
    private var _remote as Remote;
    private var _listener as Listener;
    private var _minute as Timer.Timer = new Timer.Timer();

    function initialize(remote as Remote, listener as Listener) {
        View.initialize();
        _remote = remote;
        _listener = listener;
    }

    function onShow() as Void {
        _listener.shown(true);
    }

    //! Something is over the view, or it closes. A screen that only dims does not call this.
    function onHide() as Void {
        _minute.stop();
        _listener.shown(false);
    }

    //! What a tap this far down the screen is on: louder (1), quieter (-1), or play and pause (0). The same
    //! whatever shows, so a tap on its way does not change its meaning when a message appears.
    function controlAt(y as Number) as Number {
        var u = System.getDeviceSettings().screenWidth / 416.0;
        if (y < 112 * u) {
            return 1;
        }
        return y > 318 * u ? -1 : 0;
    }

    function onUpdate(dc as Dc) as Void {
        var draw = new Draw(dc);
        var message = _remote.asking == null ? _remote.error : null;
        draw.words(150, Graphics.FONT_NUMBER_HOT, time());
        step(draw, 52, 1, message == null);
        step(draw, 364, -1, message == null);
        if (message == null) {
            button(draw);
        } else {
            new WatchUi.TextArea({
                :text => message,
                :color => Draw.WHITE,
                :font => [Graphics.FONT_XTINY],
                :justification => Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER,
                :locX => dc.getWidth() * 30 / 416,
                :locY => dc.getHeight() * 214 / 416,
                :width => dc.getWidth() * 356 / 416,
                :height => dc.getHeight() * 112 / 416
            }).draw(dc);
        }
        // Drawn again when the minute turns, and by nothing else that only watches the time.
        _minute.stop();
        _minute.start(method(:onMinute), (60 - System.getClockTime().sec) * 1000, false);
    }

    function onMinute() as Void {
        WatchUi.requestUpdate();
    }

    //! As the watch writes it: 24 or 12 hours, as it is set to.
    private function time() as String {
        var now = System.getClockTime();
        if (System.getDeviceSettings().is24Hour) {
            return now.hour.format("%02d") + ":" + now.min.format("%02d");
        }
        return ((now.hour + 11) % 12 + 1) + ":" + now.min.format("%02d");
    }

    //! Louder (1) or quieter (-1), with a dot for each step still waiting.
    private function step(draw as Draw, y as Number, way as Number, marked as Boolean) as Void {
        var waiting = _remote.steps * way > 0 ? _remote.steps.abs() : 0;
        var live = marked && _remote.live == way;
        if (live) {
            draw.pill(y, 120 + 17 * waiting, 64);
        }
        var x = 208 - (waiting > 0 ? waiting * 10 + 3 : 0);
        draw.color(live && _remote.asking == null ? Draw.RED : Draw.WHITE);
        if (way > 0) {
            draw.plus(x, y, 36);
        } else {
            draw.minus(x, y, 36);
        }
        draw.color(Draw.WHITE);
        draw.dots(x + 37, y, waiting, 4, 19);
    }

    //! Play and pause: what the phone last said the film does, both while it has not.
    private function button(draw as Draw) as Void {
        if (_remote.queued || "play-pause".equals(_remote.asking)) {
            draw.pill(262, 156, 92);
            draw.color(Draw.WHITE);
            draw.dots(180, 262, 3, 8, 28);
            return;
        }
        var playing = _remote.playing;
        var live = _remote.live == 0;
        if (live) {
            draw.pill(262, playing == null ? 180 : 156, 92);
        }
        draw.color(live && playing != null ? Draw.RED : Draw.WHITE);
        if (playing == null) {
            draw.play(182.4, 262, 54);
            draw.pause(240, 262, 47);
        } else if (playing) {
            draw.play(208, 262, 58);
        } else {
            draw.pause(208, 262, 58);
        }
    }
}
