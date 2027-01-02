package com.jamlee.ds4ipad.core;

/**
 * Lift a stick that cannot reach its own edge, and hold the edge once it is there.
 *
 * <p>A worn pad reports its full push as 0.86 of the axis, and the phone sends that number
 * faithfully; a game whose run threshold sits near full keeps the character walking. This class
 * learns the reach the pad actually has, per channel, and scales it so that reach becomes 1.0, so a
 * short stick and a healthy one arrive at the host looking the same.
 *
 * <p>Nothing is lifted until the pad has shown it can push past {@link #MIN_REACH}: a stick nobody
 * has taken near its edge yet is passed through as it is, and a healthy pad that reaches 1.0 lands
 * on a gain of exactly 1.0, so mid-travel samples pass through untouched; only the rim hold applies
 * at the top of travel. The reach is a running maximum inside one pad's session and is never
 * forgotten, so a pad is measured once and then left alone.
 *
 * <p>The hold is what keeps a run alive: a pad whose contact flickers at the end of its travel
 * reports 1.0, 0.83, 1.0 in three frames, and that middle frame drops the run for as long as the
 * host takes to see the next one. Past {@link #HOLD_ON} the channel stays at 1.0 until it falls back
 * under {@link #HOLD_OFF}, which is not a distance a thumb can feel.
 */
public final class StickFull {

    /** Channel ids, in the slot's lx, ly, rx, ry order. */
    public static final int LX = 0, LY = 1, RX = 2, RY = 3;

    private static final int CHANNELS = 4;

    /**
     * Evidence gate and gain floor: until a pad has pushed past this, its samples pass through
     * untouched, and past it the gain never exceeds 1/0.75 = 1.33.
     */
    public static final float MIN_REACH = 0.75f;

    /** Enter the hold at this fraction of the learned reach. */
    public static final float HOLD_ON = 0.97f;

    /** Leave the hold once the sample falls below this fraction. */
    public static final float HOLD_OFF = 0.88f;

    private final float[] reach = new float[CHANNELS];
    private final boolean[] held = new boolean[CHANNELS];

    /** Forget the learned reach: another pad, or this one back on another slot, starts over. */
    public void reset() {
        for (int i = 0; i < CHANNELS; i++) {
            reach[i] = 0f;
            held[i] = false;
        }
    }

    /** Learned reach of one channel, 0 until the pad has been pushed on it. */
    public float reach(int channel) {
        return channel >= 0 && channel < CHANNELS ? reach[channel] : 0f;
    }

    /** True while this channel is held at full because it reached the rim. */
    public boolean heldAtFull(int channel) {
        return channel >= 0 && channel < CHANNELS && held[channel];
    }

    /**
     * One sample in, one sample out; both in -1..1, sign kept.
     *
     * @param channel {@link #LX}, {@link #LY}, {@link #RX} or {@link #RY}
     */
    public float apply(int channel, float v) {
        if (channel < 0 || channel >= CHANNELS) return v;
        float a = Math.abs(v);
        if (Float.isNaN(a)) return 0f;
        if (a > 1f) a = 1f;
        if (a > reach[channel]) reach[channel] = a;
        if (reach[channel] < MIN_REACH) return v;
        float out = a / reach[channel];
        if (out > 1f) out = 1f;
        if (held[channel]) {
            if (out < HOLD_OFF) held[channel] = false;
            else out = 1f;
        }
        if (out >= HOLD_ON) {
            held[channel] = true;
            out = 1f;
        }
        return v < 0f ? -out : out;
    }
}
