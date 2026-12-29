package com.jamlee.ds4ipad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jamlee.ds4ipad.core.PadBook;
import com.jamlee.ds4ipad.core.PadFrame;
import com.jamlee.ds4ipad.core.PortMove;
import com.jamlee.ds4ipad.core.SlotPort;
import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 记账只在报文落地之后推进。
 *
 * <p>这些用例守的是一个只在真机上才看得见、而且看不出来的故障：换位号时那句 {@code GONE} 被
 * 网络丢掉（socket 断、Wi-Fi 抖动、{@code Transport.send} 返回 false 的任意一天），旧位号在 iPad
 * 上那只假手柄就永远活着——后面另一个手柄占了同一个位号，输入被它接住，表现是「两张卡并成一张、
 * 按键串味」。以前 {@code PadBus} 在 {@code udp.send} 之前就把 {@code lastWire} 推到位，丢掉一次
 * 就再也不会重发；{@code s.key} / {@code s.lastSendMs} 也照样推进，于是这一帧以后只靠补帧碰运气。
 *
 * <p>每条用例只在 {@link PadBook} 的公开入口上断言：这一拍要发的报文序列，以及「投递成功与否」
 * 之后下一拍还发什么。失败时会看到具体的报文串。
 */
@DisplayName("出站记账：只有真的发出去才算数")
@Epic("单元 · 纯计算（small）")
@Feature("出站报文")
class PadBookTest {

    private static final String S = "-0.5 0.25 0 0 0 0 0 0 3ff";

    /** 把一本书推到「从 P3（0 起 2）发过一帧、时间戳 1000」的状态。 */
    private static PadBook fromP3() {
        PadBook b = new PadBook();
        String frame = PadFrame.packet(2, 1, S);
        b.accept(frame, true, 2, S, 1000);
        return b;
    }

    @Test
    @DisplayName("换位的 GONE 丢了一次，下一拍仍然先发它")
    @Description("前提：这只手柄已经从 P3 发过一帧，这一拍换到 P1，那句 GONE 3 被 Transport 丢掉。"
            + "期望：下一拍的第一条仍然是 GONE 3，直到它真的送到。"
            + "失败意味着旧位号在 iPad 上永远不退场——之后另一个手柄占 P3，输入会被那只幽灵接住。")
    void goneLostIsRetried() {
        PadBook b = fromP3();
        List<String> first = b.plan(0, S, 1200, 2);
        assertEquals(PadFrame.gone(2), first.get(0), "换位这一拍要先放旧位号");

        b.accept(PadFrame.gone(2), false, 0, S, 1200);   /* 丢了 */
        b.accept(PadFrame.packet(0, 2, S), true, 0, S, 1200);

        List<String> second = b.plan(0, S, 1400, 3);
        assertEquals(PadFrame.gone(2), second.get(0),
                "旧位号没放掉，下一拍必须重发 GONE 2；今天这一条是红的：PadBus 在发送前就推进了 lastWire");
    }

    @Test
    @DisplayName("GONE 送到了就不再重发")
    @Description("前提：换位那一拍的 GONE 已经送达。期望：下一拍不再出现 GONE，只补帧。失败意味着每次补帧都在放同一个位号，iPad 上那只手柄会周期性地被断开。")
    void goneDeliveredIsNotRepeated() {
        PadBook b = fromP3();
        b.plan(0, S, 1200, 2);
        b.accept(PadFrame.gone(2), true, 0, S, 1200);
        b.accept(PadFrame.packet(0, 2, S), true, 0, S, 1200);

        for (String msg : b.plan(0, S, 1400, 3)) {
            assertTrue(!msg.startsWith("GONE"), "已经送达的 GONE 不该再出现在下一拍：" + msg);
        }
    }

    @Test
    @DisplayName("帧没送到：位号与状态正文都不能算数，下一拍还得补")
    @Description("前提：第一帧就没有交出去（Transport 返回 false）。期望：位号仍是「没发过」，状态正文也没被记下，补帧点一到还要再发一次。失败意味着手机以为发过了，iPad 收不到，卡片一直是上一拍的样子。")
    void frameNotDeliveredIsNotBooked() {
        PadBook b = new PadBook();
        b.accept(PadFrame.packet(2, 1, S), false, 2, S, 1000);   /* 第一帧就丢了 */

        assertEquals(PortMove.NONE, b.wire(), "这一帧没出去，位号不能算已经发过");
        assertEquals("", b.sentState(), "状态正文没送达就不能记成「上次发的就是这个」");

        List<String> next = b.plan(2, S, 1200, 2);
        assertTrue(!next.isEmpty(), "补帧点到了就要再发一次，不能因为「记过账」而跳过去：" + next);
        assertTrue(next.get(0).startsWith(PadFrame.TOK), "该发的是一条状态帧：" + next.get(0));
    }

    @Test
    @DisplayName("第一次发：没有旧位号，所以没有 GONE")
    @Description("前提：这只手柄一次都没发过。期望：第一拍只有一帧，没有 GONE，也没有欠着的债。失败意味着全新的一路会被凭空放掉一个位号。")
    void firstSendHasNoGone() {
        PadBook b = new PadBook();
        List<String> plan = b.plan(2, S, 1000, 1);
        assertEquals(1, plan.size(), "第一拍只有一帧");
        assertEquals(PadFrame.packet(2, 1, S), plan.get(0));
        assertEquals(PortMove.NONE, b.pendingGone(), "没有旧位号，也就没有待放的 GONE");
    }

    @Test
    @DisplayName("P空：只放旧位号，一条帧都不发；放不掉就一直放")
    @Description("前提：从 P3 发过帧，这一拍把这一路设成 P空。期望：只发 GONE 3，一条帧都不发；没送出去就一直发。失败意味着 P空 挡不住帧，或者旧位号永远留在对面。")
    void mutedSendsOnlyGone() {
        PadBook b = fromP3();
        List<String> plan = b.plan(SlotPort.MUTED, S, 1200, 2);
        assertEquals(1, plan.size(), "P空 这一拍只该有 GONE");
        assertEquals(PadFrame.gone(2), plan.get(0));

        b.accept(PadFrame.gone(2), false, SlotPort.MUTED, S, 1200);
        List<String> again = b.plan(SlotPort.MUTED, S, 1400, 3);
        assertEquals(PadFrame.gone(2), again.get(0), "没放掉就还要放，否则 iPad 上那张卡永远在");
    }

    @Test
    @DisplayName("GONE 成功后位号归零，从 P空 回到 P3 不该再放一次 GONE")
    @Description("前提：P空 那一拍 GONE 3 送到了。期望：位号归零，之后重新占 P3 时不该先发 GONE。失败意味着还回去的位号再占时被自己放掉，iPad 上刚建好的卡立刻消失。")
    void wireClearsAfterGone() {
        PadBook b = fromP3();
        b.accept(PadFrame.gone(2), true, SlotPort.MUTED, S, 1200);
        assertEquals(PortMove.NONE, b.wire(), "GONE 送达就代表位号已经还回去了");

        List<String> back = b.plan(2, S, 1400, 3);
        assertEquals(PadFrame.packet(2, 3, S), back.get(0), "还回去的位号再占，不该先发 GONE");
    }

    @Test
    @DisplayName("放弃的位号没放掉：下一拍补发；但同一位号自己又要用，就别再放")
    @Description("前提：关屏幕手柄时那句 GONE 没发出去（界面线程直接 send 失败）。期望：记在账上，下一拍补发；但同一个位号自己马上要发帧时不能发 GONE。失败意味着「关了屏幕手柄，iPad 上那张卡还在」，而卡片颜色是绿的。")
    void abandonedGoneIsRetriedUnlessReused() {
        PadBook b = fromP3();
        b.abandon(2);
        assertEquals(2, b.pendingGone(), "关屏幕手柄那句 GONE 没出去，要记下来");

        List<String> retry = b.plan(0, S, 1300, 3);
        assertEquals(PadFrame.gone(2), retry.get(0), "下一拍第一条是补发那句 GONE");

        PadBook again = fromP3();
        again.abandon(2);
        List<String> reuse = again.plan(2, S, 1300, 3);
        assertEquals(PadFrame.packet(2, 3, S), reuse.get(0),
                "同一个位号自己马上要用，发 GONE 等于把自己放掉");
    }

    @Test
    @DisplayName("重置清掉已送达的位号与正文，但还没放掉的旧位号留下")
    @Description("前提：从 P3 发过帧，又有一句 GONE 3 没送出去。重置之后换新手柄。期望：已送达位号与"
            + "状态正文清空，pendingGone 仍是 3，下一拍第一条还是补发 GONE 3。失败意味着重置把旧位号的债"
            + "一起抹掉，iPad 那边那张假手柄一直留在场上。")
    void resetKeepsTheStillOwedGone() {
        PadBook b = fromP3();
        b.abandon(2);
        b.reset();

        assertEquals(PortMove.NONE, b.wire(), "重置后已送达位号不该带进新手柄");
        assertEquals("", b.sentState(), "重置后状态正文不该残留");
        assertEquals(2, b.pendingGone(), "还没放掉的旧位号是欠对面的债，重置不能清掉");

        List<String> next = b.plan(0, S, 1300, 3);
        assertEquals(PadFrame.gone(2), next.get(0), "下一拍仍先补发那句没送出去的 GONE");
    }

    @Test
    @DisplayName("放弃一个负号位号：不算欠债，不记进 pendingGone")
    @Description("前提：调用方把 -1 这种占位下标传给 abandon。期望：pendingGone 保持 NONE，不写成一个"
            + "非法位号。失败说明负号位号被当成真手柄位号记账，下一拍会补发一条位号错乱的 GONE。")
    void abandonIgnoresNegativePort() {
        PadBook b = new PadBook();
        b.abandon(-1);
        assertEquals(PortMove.NONE, b.pendingGone(), "负号位号不该被记成待放的 GONE");
    }
}
