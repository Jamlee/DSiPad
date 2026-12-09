package com.jamlee.ds4ipad.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 一拍里这只手柄要发出去的全部报文，按顺序。
 *
 * <p>以前这段判断长在 {@code PadBus.send} 里，只有插着手柄、iPad 在线、总线线程跑起来才走得到，
 * 而它恰是两个真实缺陷的现场：换位号时旧位号的 {@code GONE} 没发出去（iPad 上留一只永不离线的
 * 幽灵），P空 也挡不住帧。断言只能在「卡片是什么颜色」那一层做，卡片是绿的照样错。
 *
 * <p>现在是纯函数：给它上一次真的送达的位号、上一次没送达的 {@code GONE}、这一次的位号、状态串和
 * 两个时刻，它给出这一拍的报文列表。空列表就是「这一拍什么都不发」。记账那一半在
 * {@link PadBook}：这里只说该发什么，不管发没发出去。
 */
public final class PadTx {

    private PadTx() {
    }

    /**
     * @param lastWire    上一次真的送达的位号（0 起，{@link PortMove#NONE} = 还没送过）
     * @param pendingGone 上一次没送达、这一拍要补发的 {@code GONE} 位号（{@link PortMove#NONE} = 没有）
     * @param port        这一次要发的位号（0 起，{@link SlotPort#MUTED} = P空）
     * @param state       这一拍的状态正文，见 {@link PadState#of}
     * @param lastState   上一次真的送出去的状态正文，没送过是 {@code ""}
     * @param nowMs       这一拍的时刻
     * @param lastSendMs  上一次真的送出去的时刻，没送过是 0
     * @param seq         这一帧的序号
     * @return 报文列表，可能为空；顺序就是发送顺序
     */
    public static List<String> tick(int lastWire, int pendingGone, int port, String state,
                                    String lastState, long nowMs, long lastSendMs, long seq) {
        List<String> out = new ArrayList<>(2);
        /* 上一个位号那句 GONE 没送到：这一拍第一条还是它。不补发，对面那只假手柄就永远活着，
           后面别再占同一个位号，否则输入被它接住。 */
        if (pendingGone != PortMove.NONE) out.add(PadFrame.gone(pendingGone));
        /* 换位或置空时先把旧位号放掉。这一步与「这一拍要不要发帧」无关：状态没变也可能换了位号，
           漏掉它，旧位号在对面就永远不走。 */
        int gone = PortMove.release(lastWire, port);
        if (gone != PortMove.NONE && gone != pendingGone) out.add(PadFrame.gone(gone));
        if (port == SlotPort.MUTED) return out;
        if (!FrameCadence.due(state, lastState, nowMs, lastSendMs)) return out;
        out.add(PadFrame.packet(port, seq, state));
        return out;
    }

    /** 没有欠着的 {@code GONE} 时的那一版，方便只关心一拍的调用方与用例。 */
    public static List<String> tick(int lastWire, int port, String state, String lastState,
                                    long nowMs, long lastSendMs, long seq) {
        return tick(lastWire, PortMove.NONE, port, state, lastState, nowMs, lastSendMs, seq);
    }
}