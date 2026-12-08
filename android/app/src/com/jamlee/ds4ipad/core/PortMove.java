package com.jamlee.ds4ipad.core;

/**
 * 换位之后要放开哪个旧位号。
 *
 * iPad 那边每见到一个新位号就建一只假手柄，旧位号不会自己消失（P1 尤其常驻），
 * 所以「把这一路挪到 P3」必须补一句「P1 不要了」，否则 iPad 上留一只永远不走的幽灵。
 * 第一次发包没有旧位号可放；位号没变也不放。
 */
public final class PortMove {

    /** 不用放 */
    public static final int NONE = -1;

    private PortMove() {
    }

    /**
     * @param last 上一次从哪个位号发（0 起，{@link #NONE} = 还没发过）
     * @param now  这一次从哪个位号发（0 起，{@link SlotPort#MUTED} = 这一位置空）
     * @return 要放掉的位号；{@link #NONE} 表示什么都不用说
     */
    public static int release(int last, int now) {
        if (last < 0) return NONE;
        return last == now ? NONE : last;
    }
}