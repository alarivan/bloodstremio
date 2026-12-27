import Toybox.Application;
import Toybox.Lang;
import Toybox.Sensor;
import Toybox.System;
import Toybox.Timer;
import Toybox.WatchUi;

//! Hands the wrist's motion to the detector, which is Blood (gesture/, `Gesture` once translated).
class Listener {
    // `movement_start` in gesture/exports.blood goes by the place.
    private const NAMES = ["Fist bump", "Finger gun"] as Array<String>;
    private const HINTS = ["Bump three times", "Point and snap"] as Array<String>;

    var movement as Number = 0;

    private var _remote as Remote;
    private var _timer as Timer.Timer = new Timer.Timer();
    private var _detector as Array;
    private var _heardAt as Number;
    private var _silent as Boolean = false;
    private var _on as Boolean = false;

    function initialize(remote as Remote) {
        _remote = remote;
        var kept = Application.Storage.getValue("movement");
        if (kept instanceof Number) {
            movement = kept;
        }
        _detector = Gesture.movement_start(movement);
        _heardAt = System.getTimer();
    }

    //! A listener's batches come once a second at best. While one runs the newest reading is renewed
    //! every 52 ms, so that is asked for, and the batches are let go.
    function start() as Void {
        if (_on) {
            return;
        }
        _on = true;
        _detector = Gesture.movement_start(movement);
        _heardAt = System.getTimer();
        Sensor.registerSensorDataListener(method(:onBatch), { :period => 1, :accelerometer => { :enabled => true, :sampleRate => 25 } });
        _timer.start(method(:onReading), 50, true);
    }

    function stop() as Void {
        _on = false;
        _timer.stop();
        Sensor.unregisterSensorDataListener();
    }

    function onBatch(data as SensorData) as Void {
    }

    function onReading() as Void {
        var now = System.getTimer();
        var accel = Sensor.getInfo().accel;
        if (accel != null) {
            try {
                if (Gesture.movement_feed(_detector, now, accel[0], accel[1], accel[2])) {
                    _remote.gesture(movement);
                }
                _heardAt = now;
            } catch (e instanceof Gesture.Trap) {
                _detector = Gesture.movement_start(movement);
            }
        }
        var silent = now - _heardAt > 5000;
        if (silent != _silent) {
            _silent = silent;
            if (silent) {
                _remote.clear();
            }
            WatchUi.requestUpdate();
        }
    }

    function next() as Void {
        movement = (movement + 1) % NAMES.size();
        Application.Storage.setValue("movement", movement);
        _detector = Gesture.movement_start(movement);
        _remote.clear();
        WatchUi.requestUpdate();
    }

    function name() as String {
        return NAMES[movement];
    }

    function hint() as String {
        return _silent ? "No motion comes from the watch" : HINTS[movement];
    }
}
