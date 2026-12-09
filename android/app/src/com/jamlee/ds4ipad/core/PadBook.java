package com.jamlee.ds4ipad.core;

import java.util.List;

/**
 * 一只手柄的出站记账：只有报文真的交出去了，位号、状态、时间戳才往前走。
 *
 * <p>{@link PadTx} 说了「这一拍该发哪几条」，但它不知道发没发出去。以前这段记账长在
 * {@code PadBus.send} 里，语句顺序是「先推 {@code lastWire}、再 send、send 的返回值不要」，
 * 于是一次 {@code Transport.send} 返回 false 就永久丢掉一句 {@code GONE}：旧位号在 iPad 上那只
 * 假手柄留在那里，之后另一只手柄占同位号，输入被幽灵接住——卡片还是绿的，按键是串的。
 *
 * <p>所以记账搬到这里，跟规则同层，是纯类：{@link #plan} 给报文，{@link #accept} 收结果。
 * 调用方只负责「发一条、报一条结果」，没有别的选择。
 */
public final class PadBook {

    private int wire = PortMove.NONE;
    private int pendingGone = PortMove.NONE;
    private String sent = "";
    private long sentAt;

    /** 上一次真的送达的位号（0 起）；没发过或已放掉是 {@link PortMove#NONE}。 */
    public int wire() {
        return wire;
    }

    /** 还没送达的 {@code GONE} 位号；下一拍会先重发它。 */
    public int pendingGone() {
        return pendingGone;
    }

    /** 上一次真的送达的状态正文；没发过是空串。 */
    public String sentState() {
        return sent;
    }

    /**
     * 这一路从头开始：手柄拔了、换了，位号、状态、时间戳都不该带进下一只手柄。
     *
     * <p>{@code pendingGone} 保留：还没放掉的旧位号是属于 iPad 那边的债，不会因为换手柄就消失。
     */
    public void reset() {
        wire = PortMove.NONE;
        sent = "";
        sentAt = 0;
    }

    /**
     * 这一拍要发的报文，顺序即发送顺序：先补上一次没送达的 {@code GONE}，再放这一拍换位要放的
     * 旧位号，最后（该补帧时）才是状态帧。空列表就是这一拍什么都不发。
     */
    public List<String> plan(int port, String state, long nowMs, long seq) {
        int owed = pendingGone;
        if (owed == port) {
            /* 同一个位号又要自己用了：那句 GONE 已经没意义，发出去反而是让自己被放掉 */
            pendingGone = PortMove.NONE;
            owed = PortMove.NONE;
        }
        return PadTx.tick(wire, owed, port, state, sent, nowMs, sentAt, seq);
    }

    /**
     * 主动放弃一个位号但那一句没发出去：记下来，下一拍第一条补发。
     *
     * <p>「关屏幕手柄」「位号被接手」走的是界面线程的一条独立线程，不经过 {@link #plan}，失败了
     * 以前连一行日志都没有，iPad 上那张卡就永远留在那里。
     */
    public void abandon(int port) {
        if (port >= 0) pendingGone = port;
    }

    /**
     * 报告一条报文的下场。
     *
     * @param msg       刚发的那条，必须是 {@link #plan} 里的一条
     * @param delivered {@link Transport#send} 的返回值
     * @param port      这一拍的位号（0 起，P空 是 {@link SlotPort#MUTED}）
     * @param state     这一拍的状态正文
     * @param nowMs     这一拍的时刻
     */
    public void accept(String msg, boolean delivered, int port, String state, long nowMs) {
        if (msg.startsWith(Proto.TOK_GONE)) {
            int p = parsePort(msg);
            if (!delivered) {
                /* 没放掉就记着，下一拍第一条还是它 */
                pendingGone = p;
                return;
            }
            if (pendingGone == p) pendingGone = PortMove.NONE;
            /* 位号真的还回去了，从 P空 再占同一个位号时不该先说 GONE */
            if (wire == p) wire = PortMove.NONE;
            return;
        }
        if (!delivered) return;
        wire = port;
        sent = state;
        sentAt = nowMs;
    }

    /** {@code GONE 3} → 3。解析不出就当作没发生，返回 {@link PortMove#NONE}。 */
    private static int parsePort(String msg) {
        try {
            return Integer.parseInt(msg.substring(Proto.TOK_GONE.length()).trim());
        } catch (RuntimeException e) {
            return PortMove.NONE;
        }
    }
}