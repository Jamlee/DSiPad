import com.jamlee.ds4ipad.core.PadDismiss;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 按键一来，配置页就让开。单元测试，规模 small。
 *
 * 守的是「映射页一直压在最前面，一按键就得先退出来」：退得太早，页面还没看清就没了；
 * 退得太晚，等于没这个行为。长按的重复事件与刚打开那一下都不算。
 */
@DisplayName("按键盘让开配置页")
@Epic("单元 · 纯计算（small）")
@Feature("配置页自动退出")
class PadDismissTest {

    private static final long OPEN = 10_000L;

    @Test
    @DisplayName("过了保护期的一次按下就退出")
    @Description("前置：页面开了 2 秒，按下手柄 A。期望：退出。失败说明映射页压着不放，玩家得自己按返回键才能看板。")
    void closesOnAPress() {
        assertTrue(PadDismiss.onPress(OPEN, OPEN + 2_000, true, false));
    }

    @Test
    @DisplayName("刚打开那几百毫秒内不退出")
    @Description("前置：页面开了 200 毫秒，摇杆还歪着、按键事件跟着到了。期望：不退出。"
            + "失败说明页面一出现就被自己的手柄事件关掉，映射页根本点不开。")
    void keepsTheGraceWindow() {
        assertFalse(PadDismiss.onPress(OPEN, OPEN + 200, true, false));
    }

    @Test
    @DisplayName("长按的重复事件不退出")
    @Description("前置：按住一个键不放，系统每 50 毫秒补一条 repeat。期望：不算新的按下。"
            + "失败说明按住不放会被当成一直按、页面反复关闭。")
    void ignoresRepeats() {
        assertFalse(PadDismiss.onPress(OPEN, OPEN + 5_000, true, true));
    }

    @Test
    @DisplayName("抬手不退出")
    @Description("前置：按键松开。期望：不退出。失败说明松手才关页，玩家会看到页面在自己的手指抬起时才消失。")
    void ignoresRelease() {
        assertFalse(PadDismiss.onPress(OPEN, OPEN + 5_000, false, false));
    }

    @Test
    @DisplayName("保护期的边界是含等的")
    @Description("前置：正好过了 600 毫秒。期望：退出。失败说明边界上差一毫秒就永远不关，等于保护期没有尽头。")
    void boundaryIsInclusive() {
        assertTrue(PadDismiss.onPress(OPEN, OPEN + PadDismiss.GRACE_MS, true, false));
    }
}