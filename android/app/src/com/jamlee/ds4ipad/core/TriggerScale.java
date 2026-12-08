package com.jamlee.ds4ipad.core;

/** Trigger bar scale: 0..100, and whether a new sample is worth a repaint. */
public final class TriggerScale {

    /** Samples closer than this are treated as the same reading. */
    public static final float STEP = 0.5f;

    private TriggerScale() {}

    public static float clampPercent(float v) {
        return Math.max(0f, Math.min(100f, v));
    }

    /** True when the bar has to be redrawn: the sample moved at least one step. */
    public static boolean moved(float from, float to) {
        return Math.abs(to - from) >= STEP;
    }
}
