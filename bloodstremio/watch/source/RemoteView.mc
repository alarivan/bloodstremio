import Toybox.Graphics;
import Toybox.Lang;
import Toybox.System;
import Toybox.WatchUi;

//! Louder, play and pause, quieter, one above the other, each where it is tapped. A faint pill
//! is behind the one that acted last, red once the TV did it. Sizes are those of a 416 pixel screen, scaled
//! to this one.
class RemoteView extends WatchUi.View {
    private var _remote as Remote;
    private var _listener as Listener;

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
        _listener.shown(false);
    }

    //! What a tap this far down the screen is on: louder (1), quieter (-1), or play and pause (0). Where
    //! a message shows, only the signs themselves change the volume.
    function controlAt(y as Number) as Number {
        var message = _remote.error != null && _remote.asking == null;
        var u = System.getDeviceSettings().screenWidth / 416.0;
        if (y < (message ? 96 : 150) * u) {
            return 1;
        }
        return y > (message ? 316 : 266) * u ? -1 : 0;
    }

    function onUpdate(dc as Dc) as Void {
        var draw = new Draw(dc);
        var error = _remote.error;
        if (error != null && _remote.asking == null) {
            failed(draw, dc, error);
            return;
        }
        step(draw, 84, 1);
        middle(draw);
        step(draw, 332, -1);
    }

    //! Louder (1) or quieter (-1), with a dot for each step still waiting.
    private function step(draw as Draw, y as Number, way as Number) as Void {
        var waiting = _remote.steps * way > 0 ? _remote.steps.abs() : 0;
        var live = _remote.live == way;
        if (live) {
            draw.pill(y, 124 + 26 * waiting, 80);
        }
        var x = 208 - (waiting > 0 ? waiting * 10 + 4 : 0);
        draw.color(live && _remote.asking == null ? Draw.RED : Draw.WHITE);
        if (way > 0) {
            draw.plus(x, y, 40);
        } else {
            draw.minus(x, y, 40);
        }
        draw.color(Draw.WHITE);
        draw.dots(x + 42, y, waiting, 5, 20);
    }

    //! What the phone last said the film does; both while it has not.
    private function middle(draw as Draw) as Void {
        if (_remote.queued || "play-pause".equals(_remote.asking)) {
            draw.pill(208, 170, 116);
            draw.color(Draw.WHITE);
            draw.dots(184, 208, 3, 6, 24);
            return;
        }
        var playing = _remote.playing;
        var live = _remote.live == 0;
        if (live) {
            draw.pill(208, playing == null ? 190 : 170, 116);
        }
        draw.color(live && playing != null ? Draw.RED : Draw.WHITE);
        if (playing == null) {
            draw.play(181.6, 208, 60.7);
            draw.pause(242.3, 208, 52.8);
        } else if (playing) {
            draw.play(208, 208, 66);
        } else {
            draw.pause(208, 208, 66);
        }
    }

    private function failed(draw as Draw, dc as Dc, error as String) as Void {
        draw.color(Draw.WHITE);
        draw.plus(208, 56, 36);
        draw.tv(208, 138, 92);
        draw.minus(208, 360, 36);
        new WatchUi.TextArea({
            :text => error,
            :color => Draw.WHITE,
            :font => [Graphics.FONT_TINY, Graphics.FONT_XTINY],
            :justification => Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER,
            :locX => dc.getWidth() * 0.1,
            :locY => dc.getHeight() * 0.45,
            :width => dc.getWidth() * 0.8,
            :height => dc.getHeight() * 0.29
        }).draw(dc);
    }
}
