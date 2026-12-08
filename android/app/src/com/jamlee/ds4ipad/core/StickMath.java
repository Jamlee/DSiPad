package com.jamlee.ds4ipad.core;

/**
 * Stick maths for the pad's stick meter: clamp a sample to -1..1 and decide
 * whether it sits inside the dead zone.
 *
 * The drawing needs the same two decisions, so they live here instead of in
 * the view, where a test would need a phone to look at.
 */
public final class StickMath {

    private StickMath() {}

    public static float clampUnit(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    /** True at exactly {@code deadZone}: the stick has to leave the circle to count. */
    public static boolean insideDeadZone(float x, float y, float deadZone) {
        return (float) Math.hypot(x, y) <= deadZone;
    }
}
