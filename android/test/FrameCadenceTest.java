import com.jamlee.ds4ipad.core.FrameCadence;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test
    @DisplayName("静置时一次按键，立刻醒，不再等那一道闸门")
    @Description("前提：上一次因状态变化发出去还是很久以前，上一趟巡查刚跑过。期望：醒来时刻已经过去了，"
            + "也就是说这条按键马上发出。失败会怎样：闸门按「上一趟巡查」起算，单次按键要压到闸门之后，"
            + "而那趟巡查本可以没人按键也跑，手感就退回到固定节拍。")
    void lonePressGoesOutAtOnce() {
        long lastChange = 0;
        long lastPass = 1000;
        long pressAt = 1005;
        assertTrue(FrameCadence.waitUntil(lastChange, lastPass, true) <= pressAt);
    }

    @Test
    @DisplayName("摇杆一直在动，两次发送之间就隔一个采样")
    @Description("前提：刚因为状态变化发过一帧（1000ms），下一帧又要发。期望：等到 1004ms 才醒。"
            + "失败会怎样：采样率高的摇杆每个样本一包，一秒几百个同内容包，Wi-Fi 上白白占带宽、抖动更大；"
            + "反过来闸门开得太宽，快速摇杆时每个样本都要多等一格，转视角的手感就是从这里变钝的。")
    void burstWaitsForTheGap() {
        assertEquals(1004, FrameCadence.waitUntil(1000, 1000, true));
    }

    @Test
    @DisplayName("闸门不比一个手柄采样更宽")
    @Description("一只 250Hz 的手柄每 4ms 报一次。闸门宽过 4ms 就意味着快速摇杆时每个样本都要多等一格，"
            + "那是转视角时能感觉到的钝；这一条把那个上限钉住，免得下一次调参把它悄悄放宽。")
    void gapNeverSwallowsAWholeSample() {
        assertTrue(FrameCadence.MIN_GAP_MS <= 4,
                "闸门 " + FrameCadence.MIN_GAP_MS + "ms 超过一个 250Hz 采样间隔，快速摇杆会多等一格");
    }

    @Test
    @DisplayName("没有变化时，按巡查节拍醒，不按闸门")
    @Description("前提：没有待发的变化，上一趟巡查在 1000ms。期望：1150ms 醒，既不空转也不耽误 200ms 的补帧。"
            + "失败会怎样：照闸门宽度空转就是每秒几百次无用唤醒；醒得太晚就会吞掉一次补帧，"
            + "iPad 上卡片闪掉。")
    void idleWaitsForThePass() {
        assertEquals(1150, FrameCadence.waitUntil(1000, 1000, false));
    }
}




