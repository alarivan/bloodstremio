import Toybox.Application;
import Toybox.Attention;
import Toybox.Lang;
import Toybox.Sensor;
import Toybox.StringUtil;
import Toybox.System;
import Toybox.Time;
import Toybox.Timer;
import Toybox.WatchUi;

typedef Axis as Array<Number> or Array<Float>;

//! What START does now, and the recording itself.
class Recorder {
    enum { MOVEMENT, ORDINARY, SPEED }

    private const RATE = 25;
    //! Batches sent as one part.
    private const PART = 5;
    private const TIMES = 10;
    private const CUE_MS = 4000;

    var recording as Boolean = false;
    var outbox as Outbox = new Outbox();

    private var _mode as Number = MOVEMENT;
    private var _speed as SpeedTest;
    private var _timer as Timer.Timer = new Timer.Timer();
    private var _done as String = "";

    // The take: when it began names it.
    private var _take as Number = 0;
    private var _began as Number = 0;
    private var _part as Number = 0;
    private var _cue as Number = 0;
    private var _gyro as Boolean = false;

    // The part being filled.
    private var _batches as Number = 0;
    private var _times as String = "";
    private var _counts as String = "";
    private var _cues as String = "";
    private var _accel as ByteArray = []b;
    private var _turn as ByteArray = []b;

    function initialize() {
        _speed = new SpeedTest(self);
        if (_speed.unfinished()) {
            _mode = SPEED;
        }
        outbox.put({
            "kind" => "hello",
            "take" => Time.now().value(),
            "accel_max" => Sensor.getMaxSampleRateForSensorType(:accelerometer),
            "gyro_max" => Sensor.getMaxSampleRateForSensorType(:gyroscope)
        });
    }

    function title() as String {
        if (recording) {
            return "START to stop";
        }
        return "Part " + (_mode + 1) + " of 3";
    }

    function text() as String {
        if (recording && _mode != SPEED && _part == 0 && _batches == 0 && System.getTimer() - _began > 6000) {
            return "No motion comes from the watch";
        }
        if (recording && _mode == MOVEMENT) {
            return _cue == 0 ? "Wait for the buzz" : _cue + " of " + TIMES;
        }
        if (recording && _mode == ORDINARY) {
            var seconds = (System.getTimer() - _began) / 1000;
            return "Recording\n" + (seconds / 60) + ":" + (seconds % 60).format("%02d");
        }
        if (_mode == SPEED) {
            return _speed.text();
        }
        if (_done.length() > 0) {
            return _done;
        }
        return _mode == MOVEMENT ? "Your movement,\nonce at each buzz.\nSTART begins" : "Ordinary things.\nSTART begins";
    }

    function turn(by as Number) as Void {
        if (recording) {
            return;
        }
        _mode = (_mode + by + 3) % 3;
        _done = "";
        WatchUi.requestUpdate();
    }

    function toggle() as Void {
        if (recording) {
            stop();
            return;
        }
        recording = true;
        _done = "";
        if (_mode == SPEED) {
            _speed.start();
        } else {
            begin();
        }
        WatchUi.requestUpdate();
    }

    private function begin() as Void {
        _take = Time.now().value();
        _began = System.getTimer();
        _part = 0;
        _cue = 0;
        empty();
        listen();
        _timer.start(method(:onCue), _mode == MOVEMENT ? CUE_MS : 1000, true);
    }

    //! With the gyroscope where the watch gives both, else without.
    private function listen() as Void {
        var accelerometer = { :enabled => true, :sampleRate => RATE };
        _gyro = true;
        try {
            Sensor.registerSensorDataListener(method(:onMotion),
                { :period => 1, :accelerometer => accelerometer, :gyroscope => { :enabled => true, :sampleRate => RATE } });
        } catch (e) {
            _gyro = false;
            Sensor.registerSensorDataListener(method(:onMotion), { :period => 1, :accelerometer => accelerometer });
        }
    }

    function onCue() as Void {
        if (_mode == MOVEMENT) {
            if (_cue == TIMES) {
                stop();
                return;
            }
            _cue++;
            _cues += System.getTimer() + " ";
            Attention.vibrate([new Attention.VibeProfile(75, 150)]);
        }
        WatchUi.requestUpdate();
    }

    function onMotion(data as SensorData) as Void {
        if (!recording) {
            return;
        }
        var accel = data.accelerometerData;
        var turn = data.gyroscopeData;
        _times += System.getTimer() + " ";
        _counts += (accel == null ? 0 : accel.x.size()) + " ";
        if (accel != null) {
            pack(_accel, accel.x, accel.y, accel.z, 1);
        }
        // Degrees a second, kept to a tenth.
        if (turn != null) {
            pack(_turn, turn.x, turn.y, turn.z, 10);
        }
        _batches++;
        if (_batches == PART) {
            keep();
        }
    }

    //! x, y and z of each sample as 16-bit numbers, low byte first.
    private function pack(to as ByteArray, x as Axis, y as Axis, z as Axis, scale as Number) as Void {
        var axes = [x, y, z] as Array<Axis>;
        for (var i = 0; i < x.size(); i++) {
            for (var axis = 0; axis < 3; axis++) {
                var n = (axes[axis][i] * scale).toNumber();
                n = n > 32767 ? 32767 : (n < -32768 ? -32768 : n);
                to.add(n & 0xff);
                to.add((n >> 8) & 0xff);
            }
        }
    }

    private function keep() as Void {
        outbox.put({
            "kind" => _mode == MOVEMENT ? "movement" : "ordinary",
            "take" => _take,
            "part" => _part,
            "began" => _began,
            "gyro" => _gyro,
            "times" => _times,
            "counts" => _counts,
            "cues" => _cues,
            "accel" => text64(_accel),
            "turn" => text64(_turn)
        });
        _part++;
        empty();
    }

    private function text64(bytes as ByteArray) as String {
        if (bytes.size() == 0) {
            return "";
        }
        return StringUtil.convertEncodedString(bytes, {
            :fromRepresentation => StringUtil.REPRESENTATION_BYTE_ARRAY,
            :toRepresentation => StringUtil.REPRESENTATION_STRING_BASE64
        }) as String;
    }

    private function empty() as Void {
        _batches = 0;
        _times = "";
        _counts = "";
        _cues = "";
        _accel = []b;
        _turn = []b;
    }

    function stop() as Void {
        if (!recording) {
            return;
        }
        recording = false;
        if (_mode == SPEED) {
            _speed.stop();
        } else {
            _timer.stop();
            Sensor.unregisterSensorDataListener();
            keep();
            _done = "Done.\nSTART: another\nDOWN: next part";
        }
        WatchUi.requestUpdate();
    }
}
