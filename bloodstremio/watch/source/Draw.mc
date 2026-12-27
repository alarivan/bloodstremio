import Toybox.Graphics;
import Toybox.Lang;

//! The icons, drawn: given as on a 416 pixel screen, by the middle of each and how large it is.
class Draw {
    static const RED = 0xDC1F3A;
    static const WHITE = 0xF5F5F7;
    static const FAINT = 0x222226;
    //! A switch that is off: lighter than `FAINT`, so that it shows on the pill.
    static const OFF = 0x55555A;

    private var _dc as Dc;
    private var _u as Float;

    //! Clears the screen.
    function initialize(dc as Dc) {
        _dc = dc;
        _u = dc.getWidth() / 416.0;
        dc.setColor(WHITE, Graphics.COLOR_BLACK);
        dc.clear();
        if (dc has :setAntiAlias) {
            dc.setAntiAlias(true);
        }
    }

    function color(c as Number) as Void {
        _dc.setColor(c, Graphics.COLOR_TRANSPARENT);
    }

    function bar(x as Numeric, y as Numeric, w as Numeric, h as Numeric, r as Numeric) as Void {
        _dc.fillRoundedRectangle((x - w / 2.0) * _u, (y - h / 2.0) * _u, w * _u, h * _u, r * _u);
    }

    function circle(x as Numeric, y as Numeric, r as Numeric) as Void {
        _dc.fillCircle(x * _u, y * _u, r * _u);
    }

    //! A faint pill in the middle of the screen's width.
    function pill(y as Numeric, w as Numeric, h as Numeric) as Void {
        color(FAINT);
        bar(208, y, w, h, h / 2.0);
    }

    function dots(x as Numeric, y as Numeric, n as Number, r as Numeric, gap as Numeric) as Void {
        for (var i = 0; i < n; i++) {
            circle(x + i * gap, y, r);
        }
    }

    //! With round corners.
    function play(x as Numeric, y as Numeric, s as Numeric) as Void {
        var r = s * 0.07;
        var h = s / 2.0 - r;
        var w = h * 1.72;
        var points = [[x - w * 0.42, y - h], [x + w * 0.58, y], [x - w * 0.42, y + h]];
        var scaled = [] as Array<Graphics.Point2D>;
        for (var i = 0; i < 3; i++) {
            scaled.add([points[i][0] * _u, points[i][1] * _u]);
        }
        _dc.fillPolygon(scaled);
        _dc.setPenWidth((2 * r * _u).toNumber());
        for (var i = 0; i < 3; i++) {
            var next = scaled[(i + 1) % 3];
            _dc.drawLine(scaled[i][0], scaled[i][1], next[0], next[1]);
            circle(points[i][0], points[i][1], r);
        }
    }

    function pause(x as Numeric, y as Numeric, s as Numeric) as Void {
        bar(x - s * 0.22, y, s * 0.25, s * 0.94, s * 0.07);
        bar(x + s * 0.22, y, s * 0.25, s * 0.94, s * 0.07);
    }

    function plus(x as Numeric, y as Numeric, s as Numeric) as Void {
        minus(x, y, s);
        bar(x, y, s * 0.14, s, s * 0.07);
    }

    function minus(x as Numeric, y as Numeric, s as Numeric) as Void {
        bar(x, y, s, s * 0.14, s * 0.07);
    }

    //! Pointing left, with round ends.
    function chevron(x as Numeric, y as Numeric, s as Numeric) as Void {
        var left = x - s * 0.22;
        var right = x + s * 0.22;
        var half = s / 2.0;
        _dc.setPenWidth((s / 6.0 * _u).toNumber());
        _dc.drawLine(left * _u, y * _u, right * _u, (y - half) * _u);
        _dc.drawLine(left * _u, y * _u, right * _u, (y + half) * _u);
        circle(left, y, s / 12.0);
        circle(right, y - half, s / 12.0);
        circle(right, y + half, s / 12.0);
    }

    function words(x as Numeric, y as Numeric, font as Graphics.FontDefinition, text as String) as Void {
        _dc.drawText(x * _u, y * _u, font, text, Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
    }

    //! As `words`, but beginning at `x`.
    function label(x as Numeric, y as Numeric, font as Graphics.FontDefinition, text as String) as Void {
        _dc.drawText(x * _u, y * _u, font, text, Graphics.TEXT_JUSTIFY_LEFT | Graphics.TEXT_JUSTIFY_VCENTER);
    }
}
