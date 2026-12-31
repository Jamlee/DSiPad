import com.jamlee.ds4ipad.core.CardPick;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Which controller gets the hero card. Unit test, small — runs on every commit.
 *
 * The failure this guards is subtle: if the pick is not preserved, a background refresh silently
 * jumps the hero card back to the first controller, and the buttons under the drawing then apply
 * to a pad the user was not looking at.
 */
@DisplayName("主卡挑选")
@Epic("单元 · 纯计算（small）")
@Feature("主卡与列表")
class CardPickTest {

    private static final List<String> KEYS =
            Arrays.asList("phys:DUALSHOCK 4", "phys:Xbox 360", "virt:1");

    @Test
    @DisplayName("选中的手柄还在时保持不动")
    @Description("前提：三个手柄，用户选了第二个。期望：仍返回第二个。失败会怎样：每次刷新主卡都跳回第一个，用户点过的映射作用在别的手柄上。")
    void keepsSelection() {
        assertEquals(1, CardPick.heroIndex(KEYS, "phys:Xbox 360"));
    }

    @Test
    @DisplayName("选中的手柄拔掉后回到第一个")
    @Description("前提：选中第二个，第二个已从列表消失。期望：返回 0。失败会怎样：主卡停在空位上，列表第一行永远不会被选中。")
    void fallsBackToFirstWhenGone() {
        List<String> left = Arrays.asList("phys:DUALSHOCK 4", "virt:1");
        assertEquals(0, CardPick.heroIndex(left, "phys:Xbox 360"));
    }

    @Test
    @DisplayName("从没选过时第一项当主卡")
    @Description("前提：冷启动，选择为空。期望：返回 0。失败会怎样：首屏没有主卡，只剩一排列表。")
    void firstWhenNothingPicked() {
        assertEquals(0, CardPick.heroIndex(KEYS, null));
    }

    @Test
    @DisplayName("只剩一个手柄时它就是主卡")
    @Description("前提：只有一个手柄，且用户上次选的是别的。期望：返回 0。失败会怎样：单手柄时界面空着。")
    void singleEntry() {
        assertEquals(0, CardPick.heroIndex(Collections.singletonList("virt:1"), "phys:Xbox 360"));
    }

    @Test
    @DisplayName("两个同型号手柄的卡片身份不同")
    @Description("前提：两只手柄的显示名都是 Wireless Controller，设备 id 不同。期望：key 不同。失败会怎样：两只都和主卡键相等，各画一张大卡，四只手套上看起来只有两张大卡。")
    void sameModelPadsGetDifferentKeys() {
        String a = CardPick.key("50", false, "Wireless Controller", 1);
        String b = CardPick.key("51", false, "Wireless Controller", 2);
        assertNotEquals(a, b);
        assertEquals("50", a);
    }

    @Test
    @DisplayName("同一只手柄在归属表和总线上的身份一致")
    @Description("前提：一只刚恢复的手柄，归属表报裸 id「50」，总线报「hw:50」。期望：两者 key 相等。失败会怎样：恢复的那一秒主卡跳回第一张，用户点过的映射作用到别的手柄。")
    void bareAndPrefixedIdAreOnePad() {
        assertEquals(CardPick.key("50", false, "Wireless Controller", 1),
                CardPick.key("hw:50", false, "Wireless Controller", 1));
    }

    @Test
    @DisplayName("没有 id 的条目用端口区分")
    @Description("前提：条目没有 id（旧记录）。期望：同名不同端口 key 不同。失败会怎样：退回按名字当键，同型号的手柄再次合成一张卡。")
    void fallsBackToNameAndPort() {
        assertNotEquals(CardPick.key(null, false, "Wireless Controller", 1),
                CardPick.key(null, false, "Wireless Controller", 2));
    }

    @Test
    @DisplayName("虚拟手柄没有 id 时按端口出 virt 键")
    @Description("前提：屏幕手柄没有稳定 id，靠端口区分。期望：键是 virt:加端口，不同端口键不同。"
            + "失败会怎样：虚拟手柄退回 phys 前缀或同名，两张虚拟卡被合成一张大卡。")
    void virtualPadKeyUsesPort() {
        assertEquals("virt:3", CardPick.key(null, true, "Virtual", 3));
        assertNotEquals(CardPick.key(null, true, "Virtual", 1),
                CardPick.key(null, true, "Virtual", 2));
    }

    @Test
    @DisplayName("一个手柄都没有时不挑")
    @Description("前提：列表为空（没插手柄、也没开虚拟手柄）。期望：-1，调用方据此显示空状态。失败会怎样：越界取第 0 项。")
    void empty() {
        assertEquals(-1, CardPick.heroIndex(Collections.<String>emptyList(), null));
        assertEquals(-1, CardPick.heroIndex(null, null));
    }
}
