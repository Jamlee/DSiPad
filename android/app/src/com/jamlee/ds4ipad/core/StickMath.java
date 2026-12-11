package com.jamlee.ds4ipad.core;

/**
 * Clamp a stick sample to -1..1 before it is drawn.
 *
 * The dead-zone question is not asked here. Whether a sample becomes a direction is decided once,
 * by {@link Stick8}, and both the wire and the mapping screen read that answer — a second, looser
 * threshold for the picture only ever disagreed with what the phone sent.
 */
public final class StickMath {

    private StickMath() {}

    public static float clampUnit(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    /**
     * Zero an axis sample that sits inside a fixed band around the origin.
     *
     * The band is a generic threshold around 0, not a per-handle rest baseline: it does not learn
     * this pad's idle position, so a different controller gets the same treatment. Values outside
     * the band pass through unchanged; travel is not rescaled here.
     *
     * @param band dead-zone radius in the -1..1 axis range; 0 disables the dead-zone
     */
    public static float deadzone(float v, float band) {
        if (band <= 0f) return v;
        return Math.abs(v) <= band ? 0f : v;
    }
}
