import com.jamlee.ds4ipad.core.JoyPair;
import com.jamlee.ds4ipad.core.PadKind.Family;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Joy-Con 半柄配对判定与选右匹配。单元测试，规模 small。
 *
 * <p>这些规则原来绑在总线的槽位表和设备查询上，插着手柄才看得出；纯决策抽出来之后，
 * 左半/右半/合并对/备用右半的判据和「记住的那只优先」的匹配可以在桌面跑。
 */
@DisplayName("Joy-Con 配对判定")
@Epic("单元 · 纯计算（small）")
@Feature("手柄识别")
class JoyPairTest {

    private static JoyPair.View view(Family family, int peer, boolean joyPair) {
        return new JoyPair.View(family, "k", peer, true, false, joyPair);
    }

    @Test
    @DisplayName("空闲左半是玩家，半只手柄")
    @Description("前置：JOYCON_L，未配对、peer=-1。期望：isLeftHalf 为真。"
            + "失败说明左半被判成整只或拒收，插上来没有卡片。")
    void freeLeftIsLeftHalf() {
        assertTrue(JoyPair.isLeftHalf(view(Family.JOYCON_L, -1, false)));
    }

    @Test
    @DisplayName("已合并的槽位不再是左半")
    @Description("前置：合并对，family 已读成 SWITCH_PRO、peer>=0、joyPair。期望：isLeftHalf 假。"
            + "失败说明合并后的一对被又当成半只，两张半卡抢同一个位。")
    void mergedPairIsNotLeftHalf() {
        assertFalse(JoyPair.isLeftHalf(new JoyPair.View(Family.SWITCH_PRO, "k", 3, true, false, true)));
    }

    @Test
    @DisplayName("右半、Ble 槽位都不是左半")
    @Description("前置：JOYCON_R 空闲；BLE 通道上的左半。期望：isLeftHalf 均假。"
            + "失败说明右半或 BLE 手柄被当成左半玩家。")
    void rightHalfAndBleAreNotLeftHalf() {
        assertFalse(JoyPair.isLeftHalf(view(Family.JOYCON_R, -1, false)));
        JoyPair.View bleLeft = new JoyPair.View(Family.JOYCON_L, "k", -1, true, true, false);
        assertFalse(JoyPair.isLeftHalf(bleLeft));
    }

    @Test
    @DisplayName("空闲右半是半只手柄")
    @Description("前置：JOYCON_R，未配对、peer=-1。期望：isRightHalf 真。"
            + "失败说明右半整类不出现，两半合不成一对。")
    void freeRightIsRightHalf() {
        assertTrue(JoyPair.isRightHalf(view(Family.JOYCON_R, -1, false)));
    }

    @Test
    @DisplayName("左半和已配右半都不是空闲右半")
    @Description("前置：JOYCON_L 空闲；已合并对。期望：isRightHalf 均假。"
            + "失败说明左半被画成右半，或合并对的另一半被当成空闲候选。")
    void leftHalfAndPairAreNotRightHalf() {
        assertFalse(JoyPair.isRightHalf(view(Family.JOYCON_L, -1, false)));
        assertFalse(JoyPair.isRightHalf(new JoyPair.View(Family.SWITCH_PRO, "k", 3, true, false, true)));
    }

    @Test
    @DisplayName("合并对判定：joyPair 且有 peer")
    @Description("前置：joyPair 真、peer>=0。期望：isJoyPair 真；空闲半柄为假。"
            + "失败说明选右入口找不到合并对，界面上没法换另一只右半。")
    void mergedPairDetected() {
        assertTrue(JoyPair.isJoyPair(new JoyPair.View(Family.SWITCH_PRO, "k", 3, true, false, true)));
        assertFalse(JoyPair.isJoyPair(view(Family.JOYCON_L, -1, false)));
    }

    @Test
    @DisplayName("有左半在场时，空闲右半才是备用候选")
    @Description("前置：存在左半，右半空闲。期望：isSpareRight 真；没有左半时同一只右半为假。"
            + "失败说明独自在范围里的右半被当成可占端口的玩家，或备用候选被漏掉。")
    void spareRightNeedsALeft() {
        JoyPair.View right = view(Family.JOYCON_R, -1, false);
        assertTrue(JoyPair.isSpareRight(right, true));
        assertFalse(JoyPair.isSpareRight(right, false));
    }

    @Test
    @DisplayName("选右：记住的那只优先，其余按顺序取第一只")
    @Description("前置：候选 [a, b]，记住 b。期望：返回 b；记住空串或对不上时返回第一只 a。"
            + "失败说明重连后配到陌生的右半，或记住的选择被忽略。")
    void pickRightPrefersRemembered() {
        assertEquals("b", JoyPair.pickRight(Arrays.asList("a", "b"), "b"));
        assertEquals("a", JoyPair.pickRight(Arrays.asList("a", "b"), ""));
        assertEquals("a", JoyPair.pickRight(Arrays.asList("a", "b"), "ghost"));
    }

    @Test
    @DisplayName("没有候选时选右返回空")
    @Description("前置：空候选列表。期望：pickRight 返回 null，不抛。"
            + "失败说明空列表上取第一只会越界。")
    void pickRightEmptyIsNull() {
        assertEquals(null, JoyPair.pickRight(Collections.<String>emptyList(), "b"));
    }

    @Test
    @DisplayName("空快照不算任何半柄，不抛空指针")
    @Description("前置：总线某一路还没填出 View（null 快照）。期望：左半/右半/成对判定都为假，"
            + "不能因解引用空快照抛 NPE。失败说明设备枚举到一半的空档会把这一路判成玩家或半柄。")
    void nullSnapshotIsNotAnyHalf() {
        assertFalse(JoyPair.isLeftHalf(null));
        assertFalse(JoyPair.isRightHalf(null));
        assertFalse(JoyPair.isJoyPair(null));
    }

    @Test
    @DisplayName("候选列表为 null 时选右返回空")
    @Description("前置：候选列表本身是 null（不是空集合）。期望：pickRight 返回 null，不抛。"
            + "失败说明配对来源尚未就绪时取第一只候选会空指针崩掉扫描。")
    void pickRightNullListIsNull() {
        assertEquals(null, JoyPair.pickRight(null, "b"));
    }
}
