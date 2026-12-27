import Toybox.Application;
import Toybox.Lang;
import Toybox.Sensor;
import Toybox.System;
import Toybox.Timer;

//! The fist bump. While it is on and the remote's screen shows, the wrist's motion goes to the detector,
//! which is Blood (../gesture/, written into Gesture.mc). Otherwise no sensor and no timer run.
class Listener {
    //! The setting, kept on the watch; off until he turns it on.
    var on as Boolean;

    private var _remote as Remote;
    private var _timer as Timer.Timer = new Timer.Timer();
    private var _bump as Array = Gesture.bump_start();
    private var _shown as Boolean = false;
    private var _active as Boolean = true;
    private var _running as Boolean = false;

    function initialize(remote as Remote) {
        _remote = remote;
        var kept = Application.Storage.getValue("fist");
        on = kept instanceof Boolean && kept;
    }

    function toggle() as Void {
        on = !on;
        Application.Storage.setValue("fist", on);
        apply();
    }

    //! Whether the remote's screen is the one in front.
    function shown(is as Boolean) as Void {
        _shown = is;
        apply();
    }

    //! Whether the system shows the app at all; only newer watches ever say it does not.
    function active(is as Boolean) as Void {
        _active = is;
        apply();
    }

    //! A listener's batches come once a second at best. While one runs the newest reading is renewed
    //! every 52 ms, so that is asked for, and the batches are let go.
    private function apply() as Void {
        var run = on && _shown && _active;
        if (run == _running) {
            return;
        }
        _running = run;
        if (run) {
            // Nothing from before counts.
            _bump = Gesture.bump_start();
            Sensor.registerSensorDataListener(method(:onBatch), { :period => 1, :accelerometer => { :enabled => true, :sampleRate => 25 } });
            _timer.start(method(:onReading), 50, true);
        } else {
            _timer.stop();
            Sensor.unregisterSensorDataListener();
        }
    }

    function onBatch(data as SensorData) as Void {
    }

    function onReading() as Void {
        var accel = Sensor.getInfo().accel;
        if (accel == null) {
            return;
        }
        try {
            if (Gesture.bump_feed(_bump, System.getTimer(), accel[0], accel[1], accel[2])) {
                _remote.bump();
            }
        } catch (e instanceof Gesture.Trap) {
            _bump = Gesture.bump_start();
        }
    }
}
