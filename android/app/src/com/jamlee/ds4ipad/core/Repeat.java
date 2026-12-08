package com.jamlee.ds4ipad.core;

/**
 * 「每隔一会儿再来一次」的闸门：第一次一定放行，之后每 {@code everyMs} 放行一次。
 *
 * 手机上有两件事靠它：每 5 秒的 HELLO 报到（iPad 重启后设备表是空的，不报到就没人给它发皮肤），
 * 和每 5 秒补一次的名字与稳定 ID（iPad 那头卡片没名字就会显示成「未接」）。
 *
 * 时间由调用方传进来，不读系统时钟：读时钟的代码没法在用例里跨越 5 秒。
 */
public final class Repeat {

    private final long everyMs;
    private long lastMs;
    private boolean fired;

    public Repeat(long everyMs) {
        this.everyMs = everyMs;
    }

    /**
     * @param nowMs 当前时刻
     * @return 这一拍该不该做
     */
    public boolean due(long nowMs) {
        if (fired && nowMs - lastMs < everyMs) return false;
        fired = true;
        lastMs = nowMs;
        return true;
    }
}
