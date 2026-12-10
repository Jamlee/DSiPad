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
        public String name = "";
        public int bits, hatX, hatY;
        public float lx, ly, rx, ry, l2, r2;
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

        /* L1 当组合键：按住 L1 再按面键 = 打那一格连招，面键本身不发给游戏。
           连招总开关关掉时，整条拦截跳过，面键和肩键都原样进位图 */
        if (comboOn && bit >= 0 && bit <= 3 && down && (s.bits & (1 << 4)) != 0) {
            if (cb != null) cb.macro(port, bit, (s.bits & (1 << 5)) != 0);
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
        android.util.Log.i("DSiPad", "slot " + System.identityHashCode(s) + " dev=" + s.deviceId
                + " code=" + code
                + (phys >= 0 && phys != bit ? " map=" + phys + "->" + bit : "")
                + " bits=0x" + Integer.toHexString(s.bits));
        return true;
    }

    /** 摇杆与扳机；同一批里的轴一次读全 */
    public static boolean onMotion(Slot s, MotionEvent e) {
        int src = e.getSource();
        if ((src & InputDevice.SOURCE_JOYSTICK) == 0
                && (src & InputDevice.SOURCE_GAMEPAD) == 0) return false;

        float[] dir = new float[2];
        int dev = e.getDeviceId();
        float rawLX = axis(e, MotionEvent.AXIS_X), rawLY = axis(e, MotionEvent.AXIS_Y);
        stick8(dev, MotionEvent.AXIS_X, MotionEvent.AXIS_Y, rawLX, rawLY, dir);
        s.lx = dir[0];
        s.ly = dir[1];
        /* Right stick reports RX/RZ on most pads, Z/RZ on others; Z is a fallback for X only. */
        float rawRX = axis(e, MotionEvent.AXIS_RX);
        if (rawRX == 0f) rawRX = axis(e, MotionEvent.AXIS_Z);
        float rawRY = axis(e, MotionEvent.AXIS_RZ);
        stick8(dev, MotionEvent.AXIS_RX, MotionEvent.AXIS_RZ, rawRX, rawRY, dir);
        s.rx = dir[0];
        s.ry = dir[1];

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

        float lt = axis(e, MotionEvent.AXIS_LTRIGGER);
        if (lt <= 0) lt = axis(e, MotionEvent.AXIS_BRAKE);
        float rt = axis(e, MotionEvent.AXIS_RTRIGGER);
        if (rt <= 0) rt = axis(e, MotionEvent.AXIS_GAS);
        s.l2 = clamp01(lt);
        s.r2 = clamp01(rt);

        s.lastMs = System.currentTimeMillis();
        return true;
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

    private static int bitOf(int code) {
        return com.jamlee.ds4ipad.core.KeyBits.bitOf(code);
    }

    /** 和 PadView / 中继同一套：8 向按夹角分，斜向两轴都给满。实现见 core/Stick8 */
    private static void stick8(int deviceId, int axX, int axY, float x, float y, float[] out) {
        com.jamlee.ds4ipad.core.Stick8.map(x, y, flat(deviceId, axX), flat(deviceId, axY), out);
    }

    /**
     * The neutral band this axis declares for itself (absolute, normalised).
     *
     * <p>A 0..255 stick rests at 128, which normalises to +0.0039 rather than 0; without filtering
     * that step a pad at rest reads as "pushed down-right". {@code flat} is the jitter range the
     * device declares, not a dead zone invented here; a device declaring 0 is padded by one raw
     * step in {@link com.jamlee.ds4ipad.core.Stick8#neutral(float)}.
     */
    private static float flat(int deviceId, int axis) {
        try {
            android.view.InputDevice d = android.view.InputDevice.getDevice(deviceId);
            if (d != null) {
                android.view.InputDevice.MotionRange mr = d.getMotionRange(axis);
                if (mr != null) return com.jamlee.ds4ipad.core.Stick8.neutral(mr.getFlat());
            }
        } catch (Throwable ignored) { }
        return com.jamlee.ds4ipad.core.Stick8.neutral(0f);
    }
}

