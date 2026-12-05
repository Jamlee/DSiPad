package com.jamlee.ds4ipad.core;

/**
 * 同一次按键的重复投递过滤。
 *
 * 背景：同一次按下会从两条路各来一遍 —— 无障碍服务的 onKeyEvent 和窗口的
 * dispatchKeyEvent。两份都往下发，RetroArch 收到的就是 down/up/down/up 的
 * 抖动双击：菜单里"确定"点不开（选中瞬间又被取消），连招打两遍。
 *
 * 判据只能是 code+action+时间窗：不同 action 之间是真实的状态变化
 * （down 之后紧跟 up 必须放行），能去重的只有"同一个值又来一次"。
 */
public final class KeyDeduper {

    public static final long WINDOW_MS = 40;

    private long windowMs = WINDOW_MS;
    private int code = Integer.MIN_VALUE;
    private int act = Integer.MIN_VALUE;
    private long ms;
    private boolean seen;

    public void setWindow(long ms) { this.windowMs = ms; }

    public long window() { return windowMs; }

    /**
     * @param nowMs 单调时钟（android.os.SystemClock.elapsedRealtime）
     * @return true 表示这条是重复，调用方应丢弃
     */
    public boolean dup(int code, int act, long nowMs) {
        boolean same = seen
                && code == this.code
                && act == this.act
                /* nowMs 倒退（换时钟源、进程重建）时不能算重复，否则第一下就被吃掉 */
                && nowMs >= ms
                && nowMs - ms < windowMs;
        this.code = code;
        this.act = act;
        this.ms = nowMs;
        this.seen = true;
        return same;
    }

    public void reset() {
        seen = false;
        code = Integer.MIN_VALUE;
        act = Integer.MIN_VALUE;
        ms = 0;
    }
}
