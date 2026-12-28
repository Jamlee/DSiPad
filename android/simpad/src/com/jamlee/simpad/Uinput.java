package com.jamlee.simpad;

import java.io.IOException;

/**
 * One kernel input device, driven from Java.
 *
 * <p>An "attach" here is a real device appearing in {@code /dev/input} — the same kind of object a
 * Bluetooth pad produces — so anything reading a gamepad picks it up without knowing this app
 * exists. That is the whole point: a test can drive buttons as the system sees them, not through a
 * private channel that the production code has to be taught about.
 */
public final class Uinput {

    static {
        System.loadLibrary("simpad");
    }

    private static native int create(String name, String phys, int bus, int vendor, int product,
                                     int version, int[] keys, int[] axes, int[] axisMin,
                                     int[] axisMax);

    private static native void emit(int fd, int type, int code, int value);

    private static native void sync(int fd);

    private static native void destroy(int fd);

    private Uinput() { }

    /** A created device. Close it to make it disappear again. */
    public static final class Device {
        private final int fd;
        private int lx, ly, rx, ry, lt, rt, hatX, hatY;

        public final PadProfile.Kind kind;

        private Device(int fd, PadProfile.Kind kind) {
            this.fd = fd;
            this.kind = kind;
        }

        /**
         * @param slot zero-based slot number. It becomes the device's {@code phys}, and therefore
         *             its Android "location": four pads of the same model differ by nothing else,
         *             and without this the framework treats them as one device — four slots, two
         *             cards on screen.
         */
        public static Device create(PadProfile.Kind kind, int slot) throws IOException {
            int fd = Uinput.create(kind.deviceName, "simpad/slot" + (slot + 1), 0x03 /* BUS_USB */,
                    kind.vendor, kind.product, 0x0100,
                    PadProfile.keyCodes(kind), PadProfile.axisCodes(kind),
                    PadProfile.axisMin(kind), PadProfile.axisMax(kind));
            if (fd < 0) throw new IOException(reason(-fd));
            return new Device(fd, kind);
        }

        /**
         * Turn a failed open into the thing a person has to fix. The two causes are different
         * switches and only one of them is about the file.
         */
        private static String reason(int errno) {
            if (errno == 13 /* EACCES */) {
                return "打不开 /dev/uinput：权限不足（先跑 test/avd_prep.py 给它权限并放开 SELinux）";
            }
            if (errno == 2 /* ENOENT */) {
                return "没有 /dev/uinput：这台机器或这个内核没编 uinput";
            }
            if (errno == 16 /* EBUSY */) {
                return "/dev/uinput 被占用";
            }
            return "创建手柄失败，errno=" + errno;
        }

        public void key(int code, boolean down) {
            emit(fd, PadProfile.EV_KEY, code, down ? 1 : 0);
            sync(fd);
        }

        public void stick(int lx, int ly, int rx, int ry) {
            this.lx = lx; this.ly = ly; this.rx = rx; this.ry = ry;
            /* A half pad has one stick pair; emitting the pair it never declared would put a value
               on an axis the device does not have. */
            if (kind.absLx != PadProfile.NONE) emit(fd, PadProfile.EV_ABS, kind.absLx, lx);
            if (kind.absLy != PadProfile.NONE) emit(fd, PadProfile.EV_ABS, kind.absLy, ly);
            if (kind.absRx != PadProfile.NONE) emit(fd, PadProfile.EV_ABS, kind.absRx, rx);
            if (kind.absRy != PadProfile.NONE) emit(fd, PadProfile.EV_ABS, kind.absRy, ry);
            sync(fd);
        }

        public void trigger(boolean right, int value) {
            if (right) this.rt = value; else this.lt = value;
            int code = right ? kind.absRt : kind.absLt;
            if (code == PadProfile.NONE) return;    /* ZL/ZR on a Switch pad are keys, not axes */
            emit(fd, PadProfile.EV_ABS, code, value);
            sync(fd);
        }

        /** D-pad, in the form Android reads as four discrete keys: -1/0/1 per axis. */
        public void hat(int x, int y) {
            this.hatX = x; this.hatY = y;
            if (kind.hat) {
                emit(fd, PadProfile.EV_ABS, PadProfile.ABS_HAT0X, x);
                emit(fd, PadProfile.EV_ABS, PadProfile.ABS_HAT0Y, y);
                sync(fd);
                return;
            }
            /* Switch pads report the d-pad as four buttons, not as a hat axis: the kernel sends BTN_DPAD_*
               and Android answers with KEYCODE_DPAD_*. Writing ABS_HAT0X/Y on such a device would be a
               value no reader asks for, and the corner would look dead. The numbers are evdev's own
               (KEY_UP 103, KEY_DOWN 108, KEY_LEFT 105, KEY_RIGHT 106), not Android's key codes. */
            key(PadProfile.KEY_UP, y < 0);
            key(PadProfile.KEY_DOWN, y > 0);
            key(PadProfile.KEY_LEFT, x < 0);
            key(PadProfile.KEY_RIGHT, x > 0);
        }

        public void reset() {
            for (int code : PadProfile.keyCodes(kind)) emit(fd, PadProfile.EV_KEY, code, 0);
            stick(0, 0, 0, 0);
            trigger(false, 0);
            trigger(true, 0);
            hat(0, 0);
            sync(fd);
        }

        /** Where this device currently stands, for the UI and for a test to read back. */
        public String snapshot() {
            return "lx=" + lx + " ly=" + ly + " rx=" + rx + " ry=" + ry
                    + " lt=" + lt + " rt=" + rt + " hat=" + hatX + "," + hatY;
        }

        /**
         * A half's one stick, named for the player it belongs to.
         *
         * <p>A Joy-Con half carries its stick on its own first pair whichever hand it is, so a pair
         * shows the right stick on the left half's axes unless it is renamed here — and then the row
         * reads as two sticks that both look like the left one.
         */
        public String stickAsRight() {
            boolean first = kind.absLx != PadProfile.NONE;
            return "rx=" + (first ? lx : rx) + " ry=" + (first ? ly : ry);
        }

        public void close() {
            destroy(fd);
        }
    }
}