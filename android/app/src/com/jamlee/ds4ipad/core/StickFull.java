package com.jamlee.ds4ipad.core;

/**
 * Lift a stick that cannot reach its own edge, and hold the edge once it is there.
 *
 * <p>A worn pad reports its full push as 0.86 of the axis, and the phone sends that number
 * faithfully; a game whose run threshold sits near full keeps the character walking. This class
 * learns the reach the pad actually has, per channel and per side, and scales it so that reach
 * becomes 1.0, so a short stick and a healthy one arrive at the host looking the same.
 *
 * <p>The two sides of one axis are measured apart, because a potentiometer wears in the direction
 * it is used and the two ends of travel are never the same number: a stick that gives 0.86 pushing
 * forward often gives 0.97 backwards. One shared number would take the larger of the two and leave
 * the run side still short, which is the half that matters — a player runs forward far more than
 * backwards, so a forward push is where the measurement has to hold.
 *
 * <p>Nothing is lifted until the pad has shown it can push past {@link #MIN_REACH}: a stick nobody
 * has taken near its edge yet is passed through as it is, and a healthy pad that reaches 1.0 lands
 * on a gain of exactly 1.0, so mid-travel samples pass through untouched; only the rim hold applies
 * at the top of travel. The reach is a running maximum inside one pad's session and is never
 * forgotten, so a pad is measured once and then left alone.
 *
 * <p>The hold is what keeps a run alive: a pad whose contact flickers at the end of its travel
 * reports 1.0, 0.83, 1.0 in three frames, and that middle frame drops the run for as long as the
 * host takes to see the next one. Past {@link #HOLD_ON} the side stays at 1.0 until it falls back
 * under {@link #HOLD_OFF}, which is not a distance a thumb can feel. Held is per side as well:
 * holding a forward push must not freeze the pull back as full.
 */
public final class StickFull {

    /** Channel ids, in the slot's lx, ly, rx, ry order. */
    public static final int LX = 0, LY = 1, RX = 2, RY = 3;

    private static final int CHANNELS = 4;

    /** One bucket per channel per side of travel: index is {@code channel * 2 + (negative ? 1 : 0)}. */
    private static final int SIDES = CHANNELS * 2;

    /**
     * Evidence gate and gain floor: until a pad has pushed past this, its samples pass through
     * untouched, and past it the gain never exceeds 1/0.75 = 1.33.
     */
    public static final float MIN_REACH = 0.75f;

    /** Enter the hold at this fraction of the learned reach. */
    public static final float HOLD_ON = 0.97f;

    /** Leave the hold once the sample falls below this fraction. */
    public static final float HOLD_OFF = 0.88f;

    private final float[] reach = new float[SIDES];
    private final boolean[] held = new boolean[SIDES];

    /** Forget the learned reach: another pad, or this one back on another slot, starts over. */
    public void reset() {
        for (int i = 0; i < SIDES; i++) {
            reach[i] = 0f;
            held[i] = false;
        }
    }

    /** Learned reach of one channel, 0 until the pad has been pushed on it; the larger side wins. */
    public float reach(int channel) {
        if (channel < 0 || channel >= CHANNELS) return 0f;
        float pos = reach[channel * 2], neg = reach[channel * 2 + 1];
        return pos > neg ? pos : neg;
    }

    /** Learned reach of one side: {@code negative} picks the pull side, else the push side. */
    public float reach(int channel, boolean negative) {
        if (channel < 0 || channel >= CHANNELS) return 0f;
        return reach[channel * 2 + (negative ? 1 : 0)];
    }

    /** True while either side of this channel is held at full because it reached the rim. */
    public boolean heldAtFull(int channel) {
        if (channel < 0 || channel >= CHANNELS) return false;
        return held[channel * 2] || held[channel * 2 + 1];
    }

    /**
     * One sample in, one sample out; both in -1..1, sign kept.
     *
     * @param channel {@link #LX}, {@link #LY}, {@link #RX} or {@link #RY}
     */
    public float apply(int channel, float v) {
        if (channel < 0 || channel >= CHANNELS) return v;
        boolean negative = v < 0f;
        int b = channel * 2 + (negative ? 1 : 0);
        float a = Math.abs(v);
        if (Float.isNaN(a)) return 0f;
        if (a > 1f) a = 1f;
        if (a > reach[b]) reach[b] = a;
        if (reach[b] < MIN_REACH) return v;
        float out = a / reach[b];
        if (out > 1f) out = 1f;
        if (held[b]) {
            if (out < HOLD_OFF) held[b] = false;
            else out = 1f;
        }
        if (out >= HOLD_ON) {
            held[b] = true;
            out = 1f;
        }
        return negative ? -out : out;
    }
}
