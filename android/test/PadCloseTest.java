import com.jamlee.ds4ipad.core.PadClose;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 关闭一只槽时认哪一只手柄。单元测试，规模 small。
 *
 * 两只同型号手柄名字一模一样，只有稳定 id 分得开：认名字就会关错人。
 * 名字那条路只留给只给名字的老调用点。
 */
@DisplayName("关闭时认哪只槽")
@Epic("单元 · 纯计算（small）")
@Feature("关闭手柄")
class PadCloseTest {

    private static final String KEY = "K:Wireless Controller#hw:ec9ba3eb";
    private static final String NAME = "Wireless Controller";

    @Test
    @DisplayName("稳定 id 命中：就是这一只")
    @Description("前置：槽里记着稳定 id。期望：命中。失败说明关闭找不到那只手柄，槽留着、iPad 上照样能玩。")
    void stableIdMatches() {
        assertTrue(PadClose.matches(KEY, KEY, NAME));
    }

    @Test
    @DisplayName("两只同型号手柄：id 只命中自己那一只")
    @Description("前置：两只都叫 Wireless Controller，id 不同。期望：拿第一只的 id 去关，第二只不命中。"
            + "失败说明会关错手柄。")
    void sameNameDifferentIdIsNotMatched() {
        assertFalse(PadClose.matches(KEY, "K:Wireless Controller#hw:1111aaaa", NAME));
    }

    @Test
    @DisplayName("只给名字的老调用点：按名字兜底")
    @Description("前置：调用点只给了显示名，没给 id。期望：命中。失败说明老路径关掉之后槽还在。")
    void nameAloneMatches() {
        assertTrue(PadClose.matches(NAME, KEY, NAME));
    }

    @Test
    @DisplayName("空 id 谁也不认")
    @Description("前置：调用点给了空串或 null。期望：不命中任何槽。失败说明空串会把全部槽都当成本只，关一个手柄等于关掉一圈。")
    void emptyIdMatchesNothing() {
        assertFalse(PadClose.matches("", KEY, NAME));
        assertFalse(PadClose.matches(null, KEY, NAME));
    }

    @Test
    @DisplayName("另一只名字、id 都对不上：不命中")
    @Description("前置：拿已知的 id 与名字去关一只别的设备。期望：不命中。")
    void otherPadIsLeftAlone() {
        assertFalse(PadClose.matches(KEY, "K:Gamepad#hw:5555ffff", "Gamepad"));
    }
}
