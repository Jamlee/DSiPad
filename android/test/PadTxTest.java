import com.jamlee.ds4ipad.core.FrameCadence;
import com.jamlee.ds4ipad.core.PadTx;
import com.jamlee.ds4ipad.core.SlotPort;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 一拍里这只手柄到底要发哪几条报文。单元测试，规模 small。
 *
 * <p>这是把 oracle 从「界面看着对」挪到「出站那几条字」的一层：换位号、P空、静置补帧、第一次发，
 * 全部在这里给出**有序的报文列表**，断言的是列表本身——条数、内容、先后。
 *
 * <p>两个真实缺陷就死在这张列表上：换位号时旧位号的 {@code GONE} 没发（iPad 上留一只永不离线的
 * 幽灵），以及 P空 挡不住帧。以前这两条只能靠插着 iPad 看卡片颜色，卡片是绿的照样错。
 */
@DisplayName("一拍要发什么")
@Epic("单元 · 纯计算（small）")
@Feature("出站报文")
class PadTxTest {

    private static final String IDLE = "0 0.000 0.000 0.000 0.000 0.000 0.000 0 0";
    private static final String PRESSED = "1 0.000 0.000 0.000 0.000 0.000 0.000 0 0";

    /** 位号 0..3，P空 是 -1，还没发过是 -1。 */
    private static List<String> tick(int lastWire, int port, String state, String lastState,
                                     long now, long lastSend, long seq) {
        return PadTx.tick(lastWire, port, state, lastState, now, lastSend, seq);
    }

    @Test
    @DisplayName("状态变了一拍就一条，内容就是这一拍的状态")
    @Description("上一拍是空手、这一拍按了 ✕。期望列表正好一条，且就是这一拍拼出来的那行。"
            + "失败会怎样：多一条就是重复注入，游戏里按一下算两下；少一条就是按了没反应。")
    void changedStateSendsExactlyOneFrame() {
        assertEquals(List.of("DS4P 0 7 1 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K"),
                tick(0, 0, PRESSED, IDLE, 1000, 900, 7));
    }

    @Test
    @DisplayName("状态没变、还没到补帧点，一条都不发")
    @Description("同一状态在 " + FrameCadence.BEAT_MS + " 毫秒内重复问，期望空列表——总线是 60Hz 跑的，"
            + "不设闸门就是每秒六十个同内容包。失败会怎样：白耗电、白占带宽，还会让丢包统计失真。")
    void unchangedAndEarlySendsNothing() {
        assertEquals(List.of(), tick(0, 0, IDLE, IDLE, 1000, 1000 - FrameCadence.BEAT_MS + 1, 7));
    }

    @Test
    @DisplayName("状态没变、满补帧间隔，也要发一条")
    @Description("静置不动满 200ms：期望正好一条。iPad 靠「还有帧进来」判断这只手柄还在，"
            + "少了这条，手放着不动一会儿卡片就掉下去。失败会怎样：静置即掉线。")
    void unchangedAndDueSendsBeat() {
        assertEquals(List.of("DS4P 0 7 0 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K"),
                tick(0, 0, IDLE, IDLE, 1000, 1000 - FrameCadence.BEAT_MS, 7));
    }

    @Test
    @DisplayName("换位号：先放旧位号，再从新位号发")
    @Description("这一路原来从 P1 发，用户改成 P3。期望列表两条，且第一条是 GONE 1、第二条是 DS4P 2。"
            + "失败会怎样：这就是用户报的「实体手柄从 P3 改到 P1，原来屏幕手柄占的 P1 没更新」——"
            + "旧位号不收，iPad 上就多一只永不离线的假手柄；顺序反了，新帧会被旧位号的复建盖回去。")
    void portMoveReleasesOldSlotFirst() {
        assertEquals(List.of("GONE 0", "DS4P 2 9 1 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K"),
                tick(0, 2, PRESSED, IDLE, 1000, 900, 9));
    }

    @Test
    @DisplayName("P空：把旧位号放掉，但一条帧都不发")
    @Description("这一位置空（卡片上写 P空）。期望列表只有一条 GONE，没有任何 DS4P。"
            + "失败会怎样：界面上写着「不用这一路」，iPad 上那只假手柄还在，游戏里按键照旧生效。")
    void mutedSendsOnlyGone() {
        assertEquals(List.of("GONE 1"), tick(1, SlotPort.MUTED, IDLE, IDLE, 1000, 0, 3));
    }

    @Test
    @DisplayName("第一次发没有旧位号可放")
    @Description("新插上的手柄还没从任何位号发过。期望列表里没有任何 GONE——放一个从没建过的位号，"
            + "iPad 那边会收到一条无主的删除。失败会怎样：第一次接上手柄就多发一条垃圾包。")
    void firstTickHasNoGone() {
        assertEquals(List.of("DS4P 0 4 1 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K"),
                tick(-1, 0, PRESSED, "", 1000, 0, 4));
    }
}