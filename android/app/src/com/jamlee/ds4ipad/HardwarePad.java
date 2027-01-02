package com.jamlee.ds4ipad;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * 实体手柄事件 → 协议状态。只做解析，不管发送（发送在 PadBus）。
 *
 * 事件有两个来源：
 *   1. Activity 窗口（App 在前台），零延迟；
 *   2. 无障碍服务（App 在后台），需要用户在系统设置里打开一次。
 * 两条路都往同一个 Slot 里写，值相同，谁收到都一样。
 */
public class HardwarePad {

    public interface OnMacro {
        /** 端口、连招槽位（0..3 = ✕○△□）、是否按住 R1 触发（镜像） */
        void macro(int port, int slot, boolean flip);
    }

    public static final int MAX = 4;

    public static class Slot {
        public boolean occupied;       /* 槽位是否被某支手柄占着：deviceId 可能是 -1，不能拿它判空 */
        public int deviceId;
        /** Which family the pad belongs to; a merged Joy-Con pair is one slot, family SWITCH_PRO. */
        public com.jamlee.ds4ipad.core.PadKind.Family family =
                com.jamlee.ds4ipad.core.PadKind.Family.OTHER;
        /** Second device of a merged pair (Joy-Con R inside a Joy-Con L slot), or -1. */
        public int peer = -1;
        /**
         * True while this slot is a merged Joy-Con pair.
         *
         * <p>{@link #family} cannot say it: a pair reads as SWITCH_PRO, the same as a real Pro
         * Controller, and only a pair is offered the choice of which right half it uses.
         */
        public boolean joyPair;
        /** Stable identity across reconnects, see {@link com.jamlee.ds4ipad.core.PadKey}. */
        public String key = "";
        public String name = "";
        /**
         * The mapping table this pad starts from, before the user saves one.
         *
         * <p>Part of the slot rather than of the family because a merged pair changes its family
         * (two halves become one whole pad) but keeps the layout Android gave each half — and that
         * layout is what decides whether the face buttons need exchanging.
         */
        public String defMap = com.jamlee.ds4ipad.core.KeyMap.IDENTITY;
        /**
         * True when this pad is read by the app's own BLE client instead of Android's input stack.
         *
         * <p>Such a pad has no device id from InputManager and no key events: its frames are
         * written into the slot directly, so the device-table sweep must not treat the slot as a
         * pad that has gone, and its default map is the identity — the BLE decoder already puts
         * the face buttons where the wire expects them.
         */
        public boolean ble;
        public int bits, hatX, hatY;
        /**
         * Physical L1/R1 held, as {@link com.jamlee.ds4ipad.core.Combo#L1} bits.
         *
         * <p>Kept apart from {@code bits} because a saved map rewrites that bitmap: the combo
         * modifier has to survive the map, or moving the shoulder elsewhere on the page turns
         * every combo on this pad off with nothing on screen to show it.
         */
        public int mod;
        public float lx, ly, rx, ry, l2, r2;
        /**
         * This pad's full-scale assist, see {@link com.jamlee.ds4ipad.core.StickFull}.
         *
         * <p>It carries learned state, so it belongs to one pad: the slot resets it when it changes
         * hands, otherwise a short stick's reach would be applied to whatever pads came next.
         */
        public final com.jamlee.ds4ipad.core.StickFull full =
                new com.jamlee.ds4ipad.core.StickFull();
        /* 触摸板：归一化到 0..1 的触点，单独一个设备报上来，写回同一槽 */
        public float tx, ty;
        public boolean touching;
        public long lastMs;
    }

    private static long lastStickLog = 0;

    /* 这台设备有没有 HAT 轴：按 deviceId 记一次，查 InputDevice 比每帧问更贵 */
    private static final java.util.HashMap<Integer, Boolean> hatDev = new java.util.HashMap<>();

    public static Slot create() { return new Slot(); }

    /**
     * 返回 true 表示这个键归手柄，不再往上层（虚拟手柄按钮）传。
     *
     * @param mapCsv 这位手柄的映射表（{@link com.jamlee.ds4ipad.core.KeyMap}，十二格逗号分隔）。
     *               按下和松开都走同一张表：只给按下做映射、松开照物理键码清位，会留下一个永远按着的键
     */
    public static boolean onKey(Slot s, KeyEvent e, int port, boolean comboOn, OnMacro cb, String mapCsv) {
        int code = e.getKeyCode();
        int bit = bitOf(code);
        int phys = bit;
        int hx = 0, hy = 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:    hy = -1; break;
            case KeyEvent.KEYCODE_DPAD_DOWN:  hy = 1;  break;
            case KeyEvent.KEYCODE_DPAD_LEFT:  hx = -1; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: hx = 1;  break;
            default: break;
        }
        if (bit < 0 && hx == 0 && hy == 0) return false;
        if (bit >= 0) bit = com.jamlee.ds4ipad.core.KeyMap.target(mapCsv, bit);

        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        /* 按住会持续来 ACTION_DOWN，repeatCount 递增；那是同一个按下，不是新的按下 */
        if (com.jamlee.ds4ipad.core.KeyRepeat.held(down, e.getRepeatCount())) return true;

        /* L1 / R1 arm a combo: hold one and press a face button to fire that slot, R1 firing to the
           right. Read from the physical button (phys) rather than from the mapped bitmap, so a saved
           map that moves the shoulder cannot disarm the combo. A face press inside the combo never
           reaches the wire — that is the point of the macro — so nothing else is written here. */
        if (phys == 4 || phys == 5) {
            int m = 1 << phys;
            s.mod = down ? (s.mod | m) : (s.mod & ~m);
        }
        if (com.jamlee.ds4ipad.core.Combo.fires(comboOn, s.mod, bit, down)) {
            if (cb != null) cb.macro(port, bit, com.jamlee.ds4ipad.core.Combo.flip(s.mod));
            return true;
        }

        if (bit >= 0) {
            if (down) s.bits |= (1 << bit);
            else s.bits &= ~(1 << bit);
        }
        if (hx != 0 || hy != 0) {
            if (down) {
                if (hx != 0) s.hatX = hx;
                if (hy != 0) s.hatY = hy;
            } else {
                if (hx != 0 && s.hatX == hx) s.hatX = 0;
                if (hy != 0 && s.hatY == hy) s.hatY = 0;
            }
        }
        s.lastMs = System.currentTimeMillis();
        if (PadBus.TRACE) android.util.Log.i("DSiPad", "slot " + System.identityHashCode(s)
                + " dev=" + s.deviceId
                + " code=" + code
                + (phys >= 0 && phys != bit ? " map=" + phys + "->" + bit : "")
                + " bits=0x" + Integer.toHexString(s.bits));
        return true;
    }

    /** 摇杆与扳机；同一批里的轴一次读全 */
    public static boolean onMotion(Slot s, MotionEvent e, float deadzone, boolean assist) {
        int src = e.getSource();
        if ((src & InputDevice.SOURCE_JOYSTICK) == 0
                && (src & InputDevice.SOURCE_GAMEPAD) == 0) return false;

        /* Which axis feeds which channel is decided per family and per device: a DS4 and an Xbox pad
           put the right stick and the triggers on opposite axes, and a single Joy-Con has one stick
           that belongs to one half only. A channel the device does not have is left alone, so the
           other half of a merged pair keeps the value it wrote. */
        int[] plan = planOf(e.getDeviceId());

        /* Analog passthrough: the stick value goes out as the device reports it, clamped to
           -1..1. The dead-zone band is a generic threshold around 0, not a per-handle rest baseline;
           values outside it pass through unchanged. The full-scale assist, when on, only lifts a pad
           that cannot reach its own edge and holds the rim so a contact flicker cannot drop a run;
           a healthy pad learns a reach of 1.0, which leaves mid-travel untouched. */
        float rawLX = 0f, rawLY = 0f;
        if (plan[com.jamlee.ds4ipad.core.PadAxes.LX] != com.jamlee.ds4ipad.core.PadAxes.NONE) {
            rawLX = axis(e, me(plan[com.jamlee.ds4ipad.core.PadAxes.LX]));
            s.lx = stick(s, com.jamlee.ds4ipad.core.StickFull.LX, rawLX, deadzone, assist);
        }
        if (plan[com.jamlee.ds4ipad.core.PadAxes.LY] != com.jamlee.ds4ipad.core.PadAxes.NONE) {
            rawLY = axis(e, me(plan[com.jamlee.ds4ipad.core.PadAxes.LY]));
            s.ly = stick(s, com.jamlee.ds4ipad.core.StickFull.LY, rawLY, deadzone, assist);
        }
        if (plan[com.jamlee.ds4ipad.core.PadAxes.RX_C] != com.jamlee.ds4ipad.core.PadAxes.NONE) {
            s.rx = stick(s, com.jamlee.ds4ipad.core.StickFull.RX,
                    axis(e, me(plan[com.jamlee.ds4ipad.core.PadAxes.RX_C])), deadzone, assist);
        }
        if (plan[com.jamlee.ds4ipad.core.PadAxes.RY_C] != com.jamlee.ds4ipad.core.PadAxes.NONE) {
            s.ry = stick(s, com.jamlee.ds4ipad.core.StickFull.RY,
                    axis(e, me(plan[com.jamlee.ds4ipad.core.PadAxes.RY_C])), deadzone, assist);
        }

        /* 静止时摇杆芯会漂，漂过头就会被判成"一直往左"。这里每秒留一条原始读数，
           手上不碰摇杆还能看到 -0.3 之类的值，就知道是硬件漂还是映射错 */
        if (Math.abs(rawLX) > 0.08f || Math.abs(rawLY) > 0.08f) {
            long t = android.os.SystemClock.elapsedRealtime();
            if (t - lastStickLog > 1000) {
                lastStickLog = t;
                android.util.Log.i("DSiPad", "L raw x=" + rawLX + " y=" + rawLY
                        + " -> " + s.lx + "," + s.ly);
            }
        }

        /* 十字键也可能走 HAT 轴（有些手柄不报 KEYCODE_DPAD_*）。
           这一路必须连 0 一起写：早先只写非零值，松手时轴回 0 但没人清，
           十字就一直亮着、游戏里也一直按着。
           没有 HAT 轴的手柄（只发 DPAD 键码）不碰这两个值，免得把按键写的状态冲掉 */
        if (hasHat(e.getDeviceId())) {
            float hx = axis(e, MotionEvent.AXIS_HAT_X);
            float hy = axis(e, MotionEvent.AXIS_HAT_Y);
            s.hatX = hx > 0.5f ? 1 : (hx < -0.5f ? -1 : 0);
            s.hatY = hy > 0.5f ? 1 : (hy < -0.5f ? -1 : 0);
        }

        if (plan[com.jamlee.ds4ipad.core.PadAxes.L2] != com.jamlee.ds4ipad.core.PadAxes.NONE) {
            s.l2 = clamp01(axis(e, me(plan[com.jamlee.ds4ipad.core.PadAxes.L2])));
        }
        if (plan[com.jamlee.ds4ipad.core.PadAxes.R2] != com.jamlee.ds4ipad.core.PadAxes.NONE) {
            s.r2 = clamp01(axis(e, me(plan[com.jamlee.ds4ipad.core.PadAxes.R2])));
        }

        s.lastMs = System.currentTimeMillis();
        return true;
    }

    /** Channel axis identity ({@code PadAxes.*}) to the framework's MotionEvent constant. */
    private static int me(int axis) {
        switch (axis) {
            case com.jamlee.ds4ipad.core.PadAxes.X: return MotionEvent.AXIS_X;
            case com.jamlee.ds4ipad.core.PadAxes.Y: return MotionEvent.AXIS_Y;
            case com.jamlee.ds4ipad.core.PadAxes.Z: return MotionEvent.AXIS_Z;
            case com.jamlee.ds4ipad.core.PadAxes.RX: return MotionEvent.AXIS_RX;
            case com.jamlee.ds4ipad.core.PadAxes.RY: return MotionEvent.AXIS_RY;
            case com.jamlee.ds4ipad.core.PadAxes.RZ: return MotionEvent.AXIS_RZ;
            case com.jamlee.ds4ipad.core.PadAxes.LT: return MotionEvent.AXIS_LTRIGGER;
            case com.jamlee.ds4ipad.core.PadAxes.RT: return MotionEvent.AXIS_RTRIGGER;
            default: return MotionEvent.AXIS_X;
        }
    }

    /* ---------------- 设备描述 ---------------- */

    private static final java.util.HashMap<Integer, com.jamlee.ds4ipad.core.PadShape> shapes =
            new java.util.HashMap<>();
    private static final java.util.HashMap<Integer, int[]> plans = new java.util.HashMap<>();

    /**
     * What this device declares, in a form the pure layer can read. Cached per device id: the
     * ranges never change while the device is attached, and this is read on every stick frame.
     */
    public static com.jamlee.ds4ipad.core.PadShape shapeOf(int deviceId) {
        com.jamlee.ds4ipad.core.PadShape cached = shapes.get(deviceId);
        if (cached != null) return cached;
        com.jamlee.ds4ipad.core.PadShape s = com.jamlee.ds4ipad.core.PadShape.of("", 0, 0, 0);
        try {
            InputDevice d = InputDevice.getDevice(deviceId);
            if (d != null) {
                s.name = d.getName() == null ? "" : d.getName();
                s.vendor = d.getVendorId();
                s.product = d.getProductId();
                s.sources = d.getSources();
                for (InputDevice.MotionRange mr : d.getMotionRanges()) {
                    switch (mr.getAxis()) {
                        case MotionEvent.AXIS_X:
                            s.axisX = true;
                            s.xMin = mr.getMin();
                            s.xMax = mr.getMax();
                            break;
                        case MotionEvent.AXIS_Y: s.axisY = true; break;
                        case MotionEvent.AXIS_Z: s.axisZ = true; break;
                        case MotionEvent.AXIS_RX: s.axisRx = true; break;
                        case MotionEvent.AXIS_RY: s.axisRy = true; break;
                        case MotionEvent.AXIS_RZ: s.axisRz = true; break;
                        case MotionEvent.AXIS_HAT_X:
                        case MotionEvent.AXIS_HAT_Y: s.hat = true; break;
                        case MotionEvent.AXIS_LTRIGGER: s.lTrigger = true; break;
                        case MotionEvent.AXIS_RTRIGGER: s.rTrigger = true; break;
                        default: break;
                    }
                }
            }
        } catch (Throwable ignored) { }
        shapes.put(deviceId, s);
        return s;
    }

    /** The six channel assignments for this device, in {@code PadAxes.LX..R2} order. */
    public static int[] planOf(int deviceId) {
        int[] cached = plans.get(deviceId);
        if (cached != null) return cached;
        com.jamlee.ds4ipad.core.PadShape s = shapeOf(deviceId);
        int[] p = com.jamlee.ds4ipad.core.PadAxes.plan(
                com.jamlee.ds4ipad.core.PadKind.family(s), s);
        plans.put(deviceId, p);
        return p;
    }

    /** Android hands the same id to the next device that plugs in; nothing cached may outlive it. */
    public static void forget(int deviceId) {
        shapes.remove(deviceId);
        plans.remove(deviceId);
        hatDev.remove(deviceId);
    }

    /** DS4 的触摸板会作为一个独立输入设备出现（Wireless Controller Touchpad），
        它不是手柄，不能被分配端口，否则 iPad 上会多出一路假的 P */
    public static boolean isTouchpad(int deviceId) {
        try {
            InputDevice d = InputDevice.getDevice(deviceId);
            if (d == null) return false;
            if ((d.getSources() & InputDevice.SOURCE_TOUCHPAD) != 0) return true;
            String n = d.getName();
            return n != null && n.toLowerCase().contains("touchpad");
        } catch (Exception ignored) {
            return false;
        }
    }

    public static String nameOf(int deviceId) {
        try {
            InputDevice d = InputDevice.getDevice(deviceId);
            return d == null ? "" : d.getName();
        } catch (Exception ignored) {
            return "";
        }
    }

    /* ---------------- 内部 ---------------- */

    private static boolean hasHat(int deviceId) {
        Boolean c = hatDev.get(deviceId);
        if (c != null) return c;
        boolean ok = false;
        try {
            InputDevice d = InputDevice.getDevice(deviceId);
            if (d != null) {
                ok = d.getMotionRange(MotionEvent.AXIS_HAT_X) != null
                        && d.getMotionRange(MotionEvent.AXIS_HAT_Y) != null;
            }
        } catch (Throwable ignored) { }
        hatDev.put(deviceId, ok);
        return ok;
    }

    private static float axis(MotionEvent e, int code) {
        try { return e.getAxisValue(code); } catch (Exception ignored) { return 0f; }
    }

    private static float clamp01(float v) {
        return com.jamlee.ds4ipad.core.Stick8.clamp01(v);
    }

    private static float dz(float v, float band) {
        return com.jamlee.ds4ipad.core.StickMath.deadzone(v, band);
    }

    /**
     * One stick channel: clamp, then the band, then the full-scale assist when it is on.
     *
     * <p>The order matters. The band has to see the number the device reported, or a resting sample
     * would be lifted out of the band by the gain and walk the character; the assist has to see what
     * is left, which is what the host would otherwise have received.
     */
    private static float stick(Slot s, int channel, float raw, float band, boolean assist) {
        float v = dz(com.jamlee.ds4ipad.core.StickMath.clampUnit(raw), band);
        return assist ? s.full.apply(channel, v) : v;
    }

    private static int bitOf(int code) {
        return com.jamlee.ds4ipad.core.KeyBits.bitOf(code);
    }
}

