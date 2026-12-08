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

    private FrameCadence() {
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
