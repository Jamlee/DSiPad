import com.jamlee.ds4ipad.core.Combo;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 连招的扳机条件：按住哪颗肩键、面键按下去算不算叫招。单元测试，规模 small。
 *
 * 只看「物理肩键」这一个输入，所以一张改过的映射表挪走 L1/R1 也不能把这只手柄的连招关掉。
 */
@DisplayName("连招扳机")
@Epic("单元 · 纯计算（small）")
@Feature("连招")
class ComboTest {

    @Test
    @DisplayName("按住 L1 再按面键：出招，向左")
    @Description("前置：连招开着，物理 L1 按着。期望：四个面键按下都算叫招，flip 为假。"
            + "失败说明最基础的 L1 + 面键不响，页面上写着的用法就没了。")
    void l1WithFaceFiresLeft() {
        for (int face = 0; face <= 3; face++) {
            assertTrue(Combo.fires(true, Combo.L1, face, true), "面键 " + face + " 没叫出连招");
        }
        assertFalse(Combo.flip(Combo.L1), "L1 单独按着应该朝左打");
    }

    @Test
    @DisplayName("按住 R1 再按面键：同样出招，向右")
    @Description("前置：连招开着，物理 R1 按着。期望：面键按下算叫招且 flip 为真。"
            + "失败说明 R1 只当了一颗普通肩键，按住 R 再点圈/方框什么也不会发生。")
    void r1WithFaceFiresRight() {
        for (int face = 0; face <= 3; face++) {
            assertTrue(Combo.fires(true, Combo.R1, face, true), "面键 " + face + " 没叫出连招");
        }
        assertTrue(Combo.flip(Combo.R1), "R1 按着应该朝右打");
    }

    @Test
    @DisplayName("没按肩键：面键是普通面键")
    @Description("前置：连招开着但没有肩键。期望：面键按下不出招，原样进位图。"
            + "失败说明普通攻击被当成连招吞掉，游戏里少了这一下。")
    void faceAloneIsPlain() {
        assertFalse(Combo.fires(true, 0, 0, true));
        assertFalse(Combo.fires(true, 0, 3, true));
        assertFalse(Combo.flip(0));
    }

    @Test
    @DisplayName("连招总开关关掉：肩键和面键都原样转发")
    @Description("前置：连招关闭，L1 或 R1 按着。期望：press 一律不出招。"
            + "失败说明关掉连招仍然吞键，用户关它是为了让游戏的 R + ○ 自己生效。")
    void masterSwitchOffNeverFires() {
        assertFalse(Combo.fires(false, Combo.L1, 0, true));
        assertFalse(Combo.fires(false, Combo.R1, 3, true));
    }

    @Test
    @DisplayName("松开那一下不算叫招：一次按下只出一招")
    @Description("前置：L1 按着，面键抬起。期望：down 为假时不出招。"
            + "失败说明松手也打一招，一格连招被放两遍。")
    void releaseEdgeDoesNotFire() {
        assertFalse(Combo.fires(true, Combo.L1, 0, false));
        assertFalse(Combo.fires(true, Combo.R1, 2, false));
    }

    @Test
    @DisplayName("不是面键的位不进连招：肩键、Start、Select 各自保留原义")
    @Description("前置：L1 按着。期望：4..11 这些位一律不出招。"
            + "失败说明按住 L1 再按 Start 也会被吞成连招，暂停键失效。")
    void onlyFaceBitsAreCombos() {
        for (int bit = 4; bit < 12; bit++) {
            assertFalse(Combo.fires(true, Combo.L1, bit, true), "位 " + bit + " 不该进连招");
        }
        assertFalse(Combo.fires(true, Combo.R1, -1, true));
    }

    @Test
    @DisplayName("两个肩键一起按：出招朝右")
    @Description("前置：L1 与 R1 同时按着。期望：算叫招且 flip 为真（R1 指方向）。"
            + "失败说明两手都按着时方向和页面上写的不一致。")
    void bothShouldersFireRight() {
        int both = Combo.L1 | Combo.R1;
        assertTrue(Combo.holds(both));
        assertTrue(Combo.fires(true, both, 1, true));
        assertTrue(Combo.flip(both));
    }
}
