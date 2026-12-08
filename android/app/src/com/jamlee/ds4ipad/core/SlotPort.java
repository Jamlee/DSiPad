package com.jamlee.ds4ipad.core;

/**
 * 手柄帧该从哪个位号发出去。
 *
 * 卡片上写的 P1 / P3 / P空 就是要发出去的位号。总线里的槽号只表示「现在插在哪个格子」，
 * 用户改过位号之后它不能再当位号用：以前发包直接拿槽号当位号，于是点完 P3 界面变了、
 * 包还从 P1 出去，iPad 那头看到的就是「切换没反应」。静音同理，只在界面上写了 P空，
 * 发送路径一次都没查过，包照发。
 */
public final class SlotPort {

    /** 这一位一条包都不该发 */
    public static final int MUTED = -1;

    private SlotPort() {
    }

    /**
     * @param live  总线槽号 0..3
     * @param own   用户指定位号 1..4；0 = 这路还没指过，跟着槽号走
     * @param muted 这一位是不是 P空
     * @return 0 起的位号；{@link #MUTED} 表示不发
     */
    public static int wire(int live, int own, boolean muted) {
        if (muted) return MUTED;
        return own >= 1 ? own - 1 : live;
    }

    /**
     * 卡片上该写哪个位号，1..4。界面和发送必须问同一个函数：卡片写 P3、包里却是 P1，
     * 用户点完看到的是「位号换了」，iPad 那头什么也没发生。
     *
     * @param live 总线槽号 0..3
     * @param own  用户指定位号 1..4；0 = 跟着槽号走
     */
    public static int card(int live, int own) {
        return own >= 1 ? own : live + 1;
    }
}