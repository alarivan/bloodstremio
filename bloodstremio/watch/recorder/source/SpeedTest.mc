import Toybox.Application;
import Toybox.Lang;
import Toybox.Sensor;
import Toybox.System;
import Toybox.Time;
import Toybox.Timer;
import Toybox.WatchUi;

//! How often motion can be had: each way for a few seconds. A period the watch does not take may end
//! the app, which no code can catch: the step is written down first, and the next start goes on after it.
class SpeedTest {
    private const STEP_MS = 4000;
    //! Seconds between batches; the last two ask for the newest reading 20 times a second instead,
    //! with no listener and with one.
    private const PERIODS = [1, 0.5, 0.25, 0.1, 0] as Array<Numeric>;
    private const STEPS = 7;

    private var _recorder as Recorder;
    private var _timer as Timer.Timer = new Timer.Timer();
    private var _poll as Timer.Timer = new Timer.Timer();
    private var _step as Number = 0;
    private var _results as String = "";

    private var _calls as Number = 0;
    private var _samples as Number = 0;
    private var _firstAt as Number = 0;
    private var _lastAt as Number = 0;
    private var _last as Array<Number>? = null;

    function initialize(recorder as Recorder) {
        _recorder = recorder;
    }

    function text() as String {
        if (_recorder.recording) {
            return "Testing " + (_step + 1) + " of " + STEPS + "\nkeep moving\nyour wrist";
        }
        if (unfinished()) {
            return "Not finished.\nSTART goes on";
        }
        return _results.length() > 0 ? "Done, thank you" : "Speed test,\n30 seconds.\nSTART begins";
    }

    //! The app ended in the middle of it.
    function unfinished() as Boolean {
        return Application.Storage.getValue("trying") != null || Application.Storage.getValue("again") != null;
    }

    //! The app is being closed, which is nothing the step did: it is done again. What there is goes out.
    function interrupt() as Void {
        _recorder.outbox.save("again", _step);
        Application.Storage.deleteValue("trying");
        quiet();
        send();
    }

    function start() as Void {
        var trying = Application.Storage.getValue("trying");
        var again = Application.Storage.getValue("again");
        var results = Application.Storage.getValue("results");
        _results = results instanceof String ? results : "";
        _step = again instanceof Number ? again : 0;
        Application.Storage.deleteValue("again");
        if (trying instanceof Number) {
            note(trying, "ends the app");
            _step = trying + 1;
        }
        _timer.start(method(:onStep), STEP_MS, true);
        run();
    }

    private function name(step as Number) as String {
        return step < PERIODS.size() ? PERIODS[step].format("%.2f") + " s" : (step == PERIODS.size() ? "asking" : "asking+");
    }

    private function note(step as Number, what as String) as Void {
        _results += name(step) + ": " + what + "; ";
        _recorder.outbox.save("results", _results);
    }

    private function run() as Void {
        if (_step >= STEPS) {
            finish();
            return;
        }
        _calls = 0;
        _samples = 0;
        _last = null;
        _recorder.outbox.save("trying", _step);
        if (_step >= PERIODS.size()) {
            _poll.start(method(:onPoll), 50, true);
        }
        if (_step == PERIODS.size()) {
            return;
        }
        try {
            Sensor.registerSensorDataListener(method(:onMotion), {
                :period => (_step < PERIODS.size() ? PERIODS[_step] : 1) as Number,
                :accelerometer => { :enabled => true, :sampleRate => 25 }
            });
        } catch (e) {
            note(_step, "refused");
            _calls = -1;
        }
    }

    function onMotion(data as SensorData) as Void {
        var accel = data.accelerometerData;
        if (_step < PERIODS.size() && accel != null) {
            count(accel.x.size());
        }
    }

    function onPoll() as Void {
        var now = Sensor.getInfo().accel;
        var last = _last;
        if (now == null || (last != null && now[0] == last[0] && now[1] == last[1] && now[2] == last[2])) {
            return;
        }
        _last = now;
        count(1);
    }

    private function count(samples as Number) as Void {
        _lastAt = System.getTimer();
        if (_calls == 0) {
            _firstAt = _lastAt;
        }
        _calls++;
        _samples += samples;
    }

    //! The step's time is over: what came, and the milliseconds from one to the next.
    function onStep() as Void {
        quiet();
        if (_calls > 1) {
            note(_step, ((_lastAt - _firstAt) / (_calls - 1)) + " ms, " + (_samples / _calls) + " each");
        } else if (_calls >= 0) {
            note(_step, "nothing");
        }
        _step++;
        run();
        WatchUi.requestUpdate();
    }

    private function quiet() as Void {
        _poll.stop();
        Sensor.unregisterSensorDataListener();
    }

    private function send() as Void {
        _recorder.outbox.put({ "kind" => "speed", "take" => Time.now().value(), "results" => _results });
    }

    private function finish() as Void {
        _timer.stop();
        quiet();
        send();
        Application.Storage.deleteValue("trying");
        Application.Storage.deleteValue("results");
        _recorder.stop();
    }
}
