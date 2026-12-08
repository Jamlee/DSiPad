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
    @DisplayName("一个手柄都没有时不挑")
    @Description("前提：列表为空（没插手柄、也没开虚拟手柄）。期望：-1，调用方据此显示空状态。失败会怎样：越界取第 0 项。")
    void empty() {
        assertEquals(-1, CardPick.heroIndex(Collections.<String>emptyList(), null));
        assertEquals(-1, CardPick.heroIndex(null, null));
    }
}
