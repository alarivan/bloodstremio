import Toybox.Application;
import Toybox.Graphics;
import Toybox.Lang;
import Toybox.WatchUi;

//! Records the wrist's motion, to set the gesture detector by: the movement done ten times, and
//! ordinary things. Also finds how often this watch can hand motion over. `../receive.py` on a
//! computer collects it. Not part of Bloodstremio on the watch.
class RecorderApp extends Application.AppBase {
    private var _recorder as Recorder?;

    function initialize() {
        AppBase.initialize();
    }

    function getInitialView() as [Views] or [Views, InputDelegates] {
        var recorder = new Recorder();
        _recorder = recorder;
        return [new RecorderView(recorder), new RecorderDelegate(recorder)];
    }

    function onStop(state as Dictionary?) as Void {
        var recorder = _recorder;
        if (recorder != null) {
            recorder.close();
        }
    }
}

//! Buttons only: a sleeve on the screen must not end a recording.
class RecorderDelegate extends WatchUi.BehaviorDelegate {
    private var _recorder as Recorder;

    function initialize(recorder as Recorder) {
        BehaviorDelegate.initialize();
        _recorder = recorder;
    }

    function onKey(event as KeyEvent) as Boolean {
        var key = event.getKey();
        if (key == WatchUi.KEY_ENTER) {
            _recorder.toggle();
        } else if (key == WatchUi.KEY_DOWN) {
            _recorder.turn(1);
        } else if (key == WatchUi.KEY_UP) {
            _recorder.turn(-1);
        } else {
            return false;
        }
        return true;
    }

    //! While recording nothing leaves the app; START ends the recording first.
    function onBack() as Boolean {
        return _recorder.recording;
    }
}

class RecorderView extends WatchUi.View {
    private var _recorder as Recorder;

    function initialize(recorder as Recorder) {
        View.initialize();
        _recorder = recorder;
    }

    function onUpdate(dc as Dc) as Void {
        var width = dc.getWidth();
        var height = dc.getHeight();
        var middle = Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER;
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_BLACK);
        dc.clear();
        dc.drawText(width / 2, height * 0.15, Graphics.FONT_XTINY, _recorder.title(), middle);
        new WatchUi.TextArea({
            :text => _recorder.text(),
            :color => _recorder.trouble() ? Graphics.COLOR_YELLOW : (_recorder.recording ? Graphics.COLOR_GREEN : Graphics.COLOR_WHITE),
            :font => [Graphics.FONT_LARGE, Graphics.FONT_MEDIUM, Graphics.FONT_SMALL, Graphics.FONT_TINY, Graphics.FONT_XTINY],
            :justification => middle,
            :locX => width * 0.1,
            :locY => height * 0.22,
            :width => width * 0.8,
            :height => height * 0.52
        }).draw(dc);
        if (!_recorder.recording) {
            dc.drawText(width / 2, height * 0.83, Graphics.FONT_XTINY, _recorder.outbox.status(), middle);
        }
    }
}
