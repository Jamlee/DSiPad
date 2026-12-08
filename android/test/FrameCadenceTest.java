import com.jamlee.ds4ipad.core.FrameCadence;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether this tick sends a frame, decided without a phone.
 *
 * Two failures sit on either side of this rule, and both were seen on the bench: drop the
 * heartbeat and the card on the iPad disappears while the pad is merely idle; drop the gate and
 * the bus sends the same state sixty times a second.
 */
@DisplayName("手柄数据什么时候发出去")
@Epic("BDD · 模块（medium）")
@Feature("手柄数据的发送时机")
class FrameCadenceTest {

    @BeforeEach
    void labelTheEnd() {
        JvmSuite.label("安卓端（JVM，假通道）", getClass());
    }

    private static final String STILL = "0 0.000 0.000 0.000 0.000 0.000 0.000 0 0";

    @Test
    @DisplayName("按了键，马上发，不等那 200 毫秒")
    @Description("前提：上一帧是静置状态，16ms 前刚发过。期望：这一拍按键变了，立刻就发。"
            + "失败会怎样：按下去要等最多 200ms 才动，手感就是「延迟」，游戏里躲不开招。")
    void changeGoesOutAtOnce() {
        assertTrue(FrameCadence.due("1 0.000 0.000 0.000 0.000 0.000 0.000 0 0",
                STILL, 16, 0));
    }

    @Test
    @DisplayName("手柄没动、又没到 200 毫秒，就不重复发")
    @Description("前提：状态和上一帧一模一样，离上次发送 100ms。期望：不发。"
            + "失败会怎样：60Hz 的总线每秒发 60 个同内容包，Wi-Fi 上白白翻倍，抖动更大。")
    void unchangedFrameIsHeld() {
        assertFalse(FrameCadence.due(STILL, STILL, 100, 0));
    }

    @Test
    @DisplayName("手柄一直不动，每 200 毫秒发一次，让平板知道它还在")
    @Description("前提：状态没变，离上次发送正好 200ms。期望：发。"
            + "失败会怎样：iPad 靠「还有帧进来」判断手柄在不在，静置一会儿卡片就消失，看着像断了。")
    void heartbeatAtTwoHundredMs() {
        assertTrue(FrameCadence.due(STILL, STILL, 200, 0));
        assertTrue(FrameCadence.due(STILL, STILL, 5000, 4800));
    }

    @Test
    @DisplayName("离 200 毫秒还差 1 毫秒，仍然不发")
    @Description("前提：离上次发送 199ms。期望：不发；到 200ms 才发。"
            + "失败会怎样：边界写错成 > 或 >=，同一状态下发送频率会翻倍或减半，两处都不好查。")
    void boundaryIsTwoHundred() {
        assertFalse(FrameCadence.due(STILL, STILL, 199, 0));
        assertTrue(FrameCadence.due(STILL, STILL, 200, 0));
    }

    @Test
    @DisplayName("刚接上、一次都没发过时，先发一次当前状态")
    @Description("前提：lastState 是空串、lastSendMs 是 0。期望：第一帧发出去。"
            + "失败会怎样：手柄插着不动，iPad 上永远不长卡，用户以为没识别到。")
    void firstFrameAlwaysGoesOut() {
        assertTrue(FrameCadence.due(STILL, "", 1, 0));
    }

    @Test
    @DisplayName("还没有手柄数据时，这一次什么都不发，也不报错")
    @Description("前提：状态为 null（槽还没填）。期望：不发，也不抛异常。"
            + "失败会怎样：空指针打断总线线程，之后所有手柄一起失灵。")
    void nullStateIsNotSent() {
        assertFalse(FrameCadence.due(null, STILL, 200, 0));
    }
}




