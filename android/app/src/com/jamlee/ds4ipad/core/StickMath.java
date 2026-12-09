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
}
