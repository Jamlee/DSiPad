package com.jamlee.ds4ipad.core;

/**
 * 一帧手柄状态该不该在这一拍发出去。
 *
 * 两条规则，缺一条现场就出事：
 * - 状态变了立刻发（按键要跟手，等下一拍就是 16ms 的延迟）。
 * - 状态没变也要每 200ms 补一帧：iPad 靠「还有帧进来」判断这只手柄还在。少了补帧，
 *   静置一会儿手柄就从卡片上掉下去，看着像断了。
 *
 * 反过来，同一状态在 200ms 里发好几遍是纯浪费——总线是 60Hz 跑的，不设闸门就是每秒 60 个同内容包。
 */
public final class FrameCadence {

    /** 补帧间隔。 */
    public static final int BEAT_MS = 200;

    /**
     * Shortest gap between two change-driven passes: a burst of axis samples becomes at most 250
     * packets a second, not one per sample.
     *
     * <p>It is 4 ms because that is one sample of a pad that reports at 250 Hz. A wider gap does not
     * only cap the rate, it delays every sample of a fast sweep by up to its own width — which is the
     * camera turn a player calls sticky. A 4 ms gap can hold a sample back by at most one interval,
     * so nothing is lost for a second time.
     */
    public static final int MIN_GAP_MS = 4;

    /** Idle pass. FrameCadence.BEAT_MS is 200, so one beat is never missed: a pass that computes
        199 ms would swallow a whole beat, and 150 leaves the slack for that. */
    public static final int IDLE_WAIT_MS = 150;

    private FrameCadence() {
    }

    /**
     * When the bus should next look at the pads, as an absolute time.
     *
     * The gap is measured from the previous change-driven pass, not from the previous pass: a lone
     * press then goes out at once, and only a burst waits. Measured from the previous pass instead,
     * a housekeeping pass alone would hold every press back by up to {@link #MIN_GAP_MS}.
     *
     * @param lastChangeMs when the last change-driven pass started, 0 if none
     * @param lastPassMs   when the last pass started, change-driven or not
     * @param dirty        a change is waiting to be sent
     */
    public static long waitUntil(long lastChangeMs, long lastPassMs, boolean dirty) {
        return waitUntil(lastChangeMs, lastPassMs, dirty, false);
    }

    /**
     * The same wait, with a change that must not be thinned out at all.
     *
     * <p>The gap exists for a stick swept across its range, whose samples are many and whose arrival
     * rate nobody can see. A button is the opposite: it changes once, and the far end polls it once per
     * frame, so holding it back by the gap delays the press by up to {@link #MIN_GAP_MS} for no gain.
     * A player feels that on a dodge or a jump that lands one frame late.
     *
     * @param urgent a press, a release or a d-pad edge is waiting — send it on this pass
     */
    public static long waitUntil(long lastChangeMs, long lastPassMs, boolean dirty, boolean urgent) {
        if (dirty && urgent) return lastPassMs;   /* already due: no wait */
        return dirty ? lastChangeMs + MIN_GAP_MS : lastPassMs + IDLE_WAIT_MS;
    }

    /**
     * @param state      这一拍想发的状态串
     * @param lastState  上一次真的发出去的状态串，没发过是 ""
     * @param nowMs      当前时刻
     * @param lastSendMs 上一次真的发出去的时刻，没发过是 0
     */
    public static boolean due(String state, String lastState, long nowMs, long lastSendMs) {
        if (state == null) return false;
        if (!state.equals(lastState)) return true;
        return nowMs - lastSendMs >= BEAT_MS;
    }
}
