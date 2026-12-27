import Toybox.Graphics;
import Toybox.Lang;
import Toybox.System;
import Toybox.Timer;
import Toybox.WatchUi;

//! The time, large in the middle; louder above it, quieter below, and play and pause under it, the two one
//! button, showing what the film does; beside it, small, the TV's Back and OK. A faint pill is behind play and
//! pause, and behind louder or quieter when it acted last; its sign turns red once the TV did it. Sizes are
//! those of a 416 pixel screen, scaled to this one.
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
        _remote.look();
    }

    //! Something is over the view, or it closes. A screen that only dims does not call this.
    function onHide() as Void {
        _minute.stop();
        _listener.shown(false);
    }

    //! What a tap here is on: :louder, :quieter, :play (and pause), :back or :ok, each point on one only. The
    //! same whatever shows, so a tap on its way does not change its meaning when a message appears.
    function controlAt(x as Number, y as Number) as Symbol {
        var u = System.getDeviceSettings().screenWidth / 416.0;
        if (y < 112 * u) {
            return :louder;
        }
        if (y > 318 * u) {
            return :quieter;
        }
        if (y >= 220 * u) {
            if (x < 120 * u) {
                return :back;
            }
            if (x > 296 * u) {
                return :ok;
            }
        }
        return :play;
    }

    function onUpdate(dc as Dc) as Void {
        var draw = new Draw(dc);
        var message = _remote.error;
        draw.words(208, 150, Graphics.FONT_NUMBER_HOT, time());
        step(draw, 52, 1, message == null);
        step(draw, 364, -1, message == null);
        if (message == null) {
            button(draw);
            draw.color(Draw.WHITE);
            // Three dots stand for the key while it is on its way; no other OK or Back is taken then.
            if (sent("back")) {
                draw.dots(58, 262, 3, 4.5, 14);
            } else {
                draw.chevron(72, 262, 36);
            }
            if (sent("ok")) {
                draw.dots(330, 262, 3, 4.5, 14);
            } else {
                draw.words(344, 262, Graphics.FONT_SMALL, "OK");
            }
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
        draw.color(live && _remote.done ? Draw.RED : Draw.WHITE);
        if (way > 0) {
            draw.plus(x, y, 36);
        } else {
            draw.minus(x, y, 36);
        }
        draw.color(Draw.WHITE);
        draw.dots(x + 37, y, waiting, 4, 19);
    }

    private function sent(what as String) as Boolean {
        return what.equals(_remote.asking) || what.equals(_remote.queued);
    }

    //! Play and pause: what the phone last said the film does, both while it has not.
    private function button(draw as Draw) as Void {
        if ("play-pause".equals(_remote.queued) || "play-pause".equals(_remote.asking)) {
            draw.pill(262, 156, 92);
            draw.color(Draw.WHITE);
            draw.dots(180, 262, 3, 8, 28);
            return;
        }
        var playing = _remote.playing;
        draw.pill(262, playing == null ? 176 : 156, 92);
        draw.color(_remote.live == 0 && _remote.done && playing != null ? Draw.RED : Draw.WHITE);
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
