// Written by `blood build --emit monkeyc`. Change the Blood source, not this file.
import Toybox.Lang;
import Toybox.Math;

(:typecheck(false))
module Gesture {

    //! Blood code reached a trap: a bug in it, or an argument it was not promised.
    class Trap extends Lang.Exception {
        function initialize(why as Lang.String) {
            Exception.initialize();
            mMessage = why;
        }
    }

    function b_trap(why, line) {
        throw new Trap("Blood trap: " + why + (line == 0 ? "" : ", line " + line));
    }

    function bump_feed(b as Lang.Array, now as Lang.Number, x as Lang.Number, y as Lang.Number, z as Lang.Number) as Lang.Boolean {
        b_arg(b instanceof Lang.Array && b.size() == 17, "bump_feed: b");
        b_arg(now instanceof Lang.Number, "bump_feed: now");
        b_arg(x instanceof Lang.Number, "bump_feed: x");
        b_arg(y instanceof Lang.Number, "bump_feed: y");
        b_arg(z instanceof Lang.Number, "bump_feed: z");
        return b_f0_bump_feed(b, now, x, y, z);
    }

    function bump_start() as Lang.Array {
        return b_f1_bump_start();
    }

    function b_f0_bump_feed(s0, s1, s2, s3, s4) {
        var r4 = b_f2_feed(s0, s1, s2, s3, s4);
        return r4;
    }

    function b_f1_bump_start() {
        var r0 = b_f3_start();
        return r0;
    }

    function b_f2_feed(s0, s1, s2, s3, s4) {
        var s7 = null;
        var s8 = null;
        if (!s0[0]) {
            s0[0] = true;
            s0[13] = s2;
            s0[14] = s2;
            b_f4_settle(s0, s1, s2, s3, s4);
            return false;
        } else {
            b_f5_rest(s0, s1, s2, s3, s4);
            var r22 = b_f6_swing(s0, s2);
            if (!r22) {
                return false;
            } else {
                do {
                    if ((s0[15] > 0)) {
                        if (((s1 - s0[16]) <= 350)) {
                            var r36 = s0[15];
                            var r37 = r36 + 1;
                            if (((r36 ^ r37) & (1 ^ r37)) < 0) { b_trap("integer_overflow", 66); }
                            s7 = r37;
                            break;
                        }
                    }
                    s7 = 1;
                } while (false);
                do {
                    s0[15] = s7;
                    s0[16] = s1;
                    if (!(s0[15] < 3)) {
                        if (s0[8]) {
                            if (!((s1 - s0[9]) > 2000)) {
                                s8 = false;
                                break;
                            }
                        }
                    }
                    s8 = true;
                } while (false);
                if (s8) {
                    return false;
                } else {
                    s0[15] = 0;
                    if (s0[10]) {
                        if (((s1 - s0[11]) < 2000)) {
                            return false;
                        }
                    }
                    s0[10] = true;
                    s0[11] = s1;
                    return true;
                }
            }
        }
    }

    function b_f3_start() {
        return [false, 0, 0, 0, 0, 0, 0, 0, false, 0, false, 0, 0, 0, 0, 0, 0];
    }

    function b_f4_settle(s0, s1, s2, s3, s4) {
        s0[1] = s2;
        s0[2] = s2;
        s0[3] = s3;
        s0[4] = s3;
        s0[5] = s4;
        s0[6] = s4;
        s0[7] = s1;
        return null;
    }

    function b_f5_rest(s0, s1, s2, s3, s4) {
        var s5 = null;
        var s8 = null;
        var s9 = null;
        var s10 = null;
        var s11 = null;
        var s12 = null;
        var s13 = null;
        var r0 = null;
        var r1 = null;
        var r4 = null;
        var r5 = null;
        var r8 = null;
        var r9 = null;
        var r12 = null;
        var r13 = null;
        var r16 = null;
        var r17 = null;
        var r20 = null;
        var r21 = null;
        r0 = s0[1];
        r1 = s2;
        if ((r1 < r0)) {
            s8 = r1;
        } else {
            s8 = r0;
        }
        s0[1] = s8;
        r4 = s0[2];
        r5 = s2;
        if ((r5 > r4)) {
            s9 = r5;
        } else {
            s9 = r4;
        }
        s0[2] = s9;
        r8 = s0[3];
        r9 = s3;
        if ((r9 < r8)) {
            s10 = r9;
        } else {
            s10 = r8;
        }
        s0[3] = s10;
        r12 = s0[4];
        r13 = s3;
        if ((r13 > r12)) {
            s11 = r13;
        } else {
            s11 = r12;
        }
        s0[4] = s11;
        r16 = s0[5];
        r17 = s4;
        if ((r17 < r16)) {
            s12 = r17;
        } else {
            s12 = r16;
        }
        s0[5] = s12;
        r20 = s0[6];
        r21 = s4;
        if ((r21 > r20)) {
            s13 = r21;
        } else {
            s13 = r20;
        }
        do {
            s0[6] = s13;
            var r24 = s0[2];
            var r25 = s0[1];
            var r26 = r24 - r25;
            if (((r24 ^ r25) & (r24 ^ r26)) < 0) { b_trap("integer_overflow", 94); }
            if (!(r26 > 300)) {
                var r29 = s0[4];
                var r30 = s0[3];
                var r31 = r29 - r30;
                if (((r29 ^ r30) & (r29 ^ r31)) < 0) { b_trap("integer_overflow", 94); }
                if (!(r31 > 300)) {
                    var r34 = s0[6];
                    var r35 = s0[5];
                    var r36 = r34 - r35;
                    if (((r34 ^ r35) & (r34 ^ r36)) < 0) { b_trap("integer_overflow", 94); }
                    if (!(r36 > 300)) {
                        s5 = false;
                        break;
                    }
                }
            }
            s5 = true;
        } while (false);
        if (s5) {
            b_f4_settle(s0, s1, s2, s3, s4);
        } else {
            if (((s1 - s0[7]) >= 200)) {
                s0[8] = true;
                s0[9] = s1;
                s0[12] = 0;
                s0[13] = s2;
                s0[14] = s2;
                s0[15] = 0;
            }
        }
        return null;
    }

    function b_f6_swing(s0, s1) {
        var s6 = null;
        var s7 = null;
        var r3 = null;
        var r4 = null;
        var r24 = null;
        var r25 = null;
        if ((s0[12] >= 0)) {
            r3 = s0[14];
            r4 = s1;
            if ((r4 > r3)) {
                s6 = r4;
            } else {
                s6 = r3;
            }
            s0[14] = s6;
            var r7 = s0[14];
            var r9 = r7 - s1;
            if (((r7 ^ s1) & (r7 ^ r9)) < 0) { b_trap("integer_overflow", 111); }
            if ((r9 >= 1300)) {
                s0[12] = (-1);
                s0[13] = s1;
                return true;
            }
        }
        if ((s0[12] <= 0)) {
            r24 = s0[13];
            r25 = s1;
            if ((r25 < r24)) {
                s7 = r25;
            } else {
                s7 = r24;
            }
            s0[13] = s7;
            var r29 = s0[13];
            var r30 = s1 - r29;
            if (((s1 ^ r29) & (s1 ^ r30)) < 0) { b_trap("integer_overflow", 115); }
            if ((r30 >= 1300)) {
                s0[12] = 1;
                s0[14] = s1;
                return true;
            }
        }
        return false;
    }

    function b_arg(ok, what) {
        if (!ok) { throw new Trap("wrong argument, " + what); }
    }
}
