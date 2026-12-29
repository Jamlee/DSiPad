import com.jamlee.ds4ipad.core.Repeat;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 周期闸门：第一次放行，之后每隔 everyMs 才再放行一次。单元测试，规模 small。
 *
 * 时钟由调用方传入，闸门不读系统时钟，所以间隔、节流和回拨都能在桌面用固定时刻断言。
 */
@DisplayName("周期报到闸门")
@Epic("单元 · 纯计算（small）")
@Feature("心跳与报到")
class RepeatTest {

    @Test
    @DisplayName("第一次调用一定放行")
    @Description("前置：新建 5000ms 闸门。期望：t=0 第一次放行。"
            + "失败说明首条报到被节流挡掉，iPad 重启后设备表为空，手机一直不报到就没处换肤。")
    void firstCallIsDue() {
        Repeat gate = new Repeat(5000);
        assertTrue(gate.due(0), "第一次必须放行");
    }

    @Test
    @DisplayName("间隔内再次调用被节流")
    @Description("前置：t=0 已放行。期望：t=4999 不放行。"
            + "失败说明报到打成每帧一条，iPad 日志被刷满，真正的包反而容易丢。")
    void blockedInsideTheWindow() {
        Repeat gate = new Repeat(5000);
        gate.due(0);
        assertFalse(gate.due(4999), "5 秒内只能放一条");
    }

    @Test
    @DisplayName("距上次满间隔才再放行")
    @Description("前置：t=0 已放行。期望：t=5000 再次放行。"
            + "失败说明只报一次，iPad 中途重启就再也收不到报到，换肤从此静默失效。")
    void releasedAtTheInterval() {
        Repeat gate = new Repeat(5000);
        gate.due(0);
        assertTrue(gate.due(5000), "满 5 秒必须再放一条");
    }

    @Test
    @DisplayName("放行后新窗口从本次时刻算起")
    @Description("前置：t=0 与 t=5000 各放行一条。期望：同一时刻再调被节流，不连放。"
            + "失败说明窗口不随放行刷新，节流退化成每隔一次放一条。")
    void windowRestartsAfterRelease() {
        Repeat gate = new Repeat(5000);
        gate.due(0);
        gate.due(5000);
        assertFalse(gate.due(5000), "刚放行的同一拍不能再放");
    }

    @Test
    @DisplayName("时钟回拨到上次之前仍被节流")
    @Description("前置：t=0 已放行。期望：时刻回拨到 -100 仍不放行，差值为负必然小于间隔。"
            + "失败说明回拨被当成新窗口，闸门在乱序时钟下连发。")
    void backwardClockStaysBlocked() {
        Repeat gate = new Repeat(5000);
        gate.due(0);
        assertFalse(gate.due(-100), "回拨到上次之前不构成新窗口");
    }
}
