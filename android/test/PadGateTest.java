import com.jamlee.ds4ipad.core.PadGate;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 一条手柄事件能不能进槽：要是手柄，而且没被卡片上的「关闭」收走。单元测试，规模 small。
 *
 * 守的是「关掉的手柄不能再操作游戏」：关闭不是拔线，设备还连着，内核还照送按键，
 * 少了这一道，按键一来槽就重建出来，iPad 上照旧能玩。
 */
@DisplayName("关闭的手柄不再进槽")
@Epic("单元 · 纯计算（small）")
@Feature("关闭手柄")
class PadGateTest {

    @Test
    @DisplayName("在用手柄：事件进槽")
    @Description("前置：这是一支手柄，也没被关闭。期望：放行。失败说明正常手柄的按键进不去，游戏里什么都不响应。")
    void openPadPasses() {
        assertTrue(PadGate.allow(true, false));
    }

    @Test
    @DisplayName("关闭过的手柄：事件一律丢掉")
    @Description("前置：卡片上点过「关闭」，设备还连着。期望：不放行。"
            + "失败说明关闭只是把卡片收起来，手柄照样能操作游戏——这就是这一条要挡的毛病。")
    void closedPadIsDropped() {
        assertFalse(PadGate.allow(true, true));
    }

    @Test
    @DisplayName("形状不像手柄的设备：不进槽")
    @Description("前置：OPPO 把耳机键、触摸屏也标成 GAMEPAD 源。期望：不放行。"
            + "失败说明屏幕触摸会被当成摇杆，游戏里没碰也会自己走。")
    void nonPadIsDropped() {
        assertFalse(PadGate.allow(false, false));
    }

    @Test
    @DisplayName("既不像手柄又被关过：仍然丢掉")
    @Description("前置：两个条件都不成立。期望：不放行，不能因为「反正已经关了」反过来放行。")
    void bothFalseIsDropped() {
        assertFalse(PadGate.allow(false, true));
    }
}
