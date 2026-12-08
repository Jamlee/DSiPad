import com.jamlee.ds4ipad.core.SlotPort;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 手柄帧从哪个位号发。单元测试，规模 small。
 *
 * 守的是「卡片上点 P3，iPad 那头还在 P1」：总线槽号只说明插在哪个格子，用户指过的位号才是
 * 包里的位号；P空 更狠，一条包都不该出去。
 */
@DisplayName("发包位号")
@Epic("单元 · 纯计算（small）")
@Feature("端口分配")
class SlotPortTest {

    @Test
    @DisplayName("还没指过位号：跟着总线槽号走")
    @Description("刚插上的手柄没进过端口面板，own 是 0。这时包里的位号必须等于它现在占的槽，"
            + "否则新插的手柄会全部挤到 0 号上。")
    void unassignedFollowsLiveSlot() {
        assertEquals(2, SlotPort.wire(2, 0, false), "槽 2、没指过，应从 2 发");
    }

    @Test
    @DisplayName("指到 P3：包里的位号变成 2")
    @Description("用户在卡片上把这一路指到 P3（own=3），而它物理上还在槽 0。"
            + "包里的位号必须跟着卡片走，这是「切换 P 位」唯一能观察到的地方。")
    void assignedPortWins() {
        assertEquals(2, SlotPort.wire(0, 3, false), "卡片写 P3，包就该从 2 发");
    }

    @Test
    @DisplayName("P空：一条包都不发")
    @Description("这一位置空后，发送路径必须整个跳过。只把标签改成 P空、包照发，"
            + "在 iPad 上就是「静音没反应」，游戏里还是有人在按。")
    void mutedSendsNothing() {
        assertEquals(SlotPort.MUTED, SlotPort.wire(1, 2, true), "P空 不该有包");
    }

    @Test
    @DisplayName("指过位号又置空：先看静音，别退回槽号")
    @Description("own 有值时静音，不能因为「有位号」就放行——否则 P空 对指过位的手柄失效。")
    void mutedWinsOverAssignedPort() {
        assertEquals(SlotPort.MUTED, SlotPort.wire(3, 4, true), "P空 优先于指定位号");
    }

    @Test
    @DisplayName("卡片位号跟着指定走，不看槽号")
    @Description("手柄物理上还插在槽 0，用户把它指到 P3。卡片左下角必须写 P3，"
            + "写 P1 的话点完界面和发包说的是两件事，用户看到的就是「换 P 没反应」。")
    void cardShowsAssignedPort() {
        assertEquals(3, SlotPort.card(0, 3), "槽 0 指到 P3，卡片写 P3");
    }

    @Test
    @DisplayName("没指过位号：卡片写槽号加一")
    @Description("刚插上的手柄没有 own，卡片写自己占的那一格，和发出去的位号一致。")
    void cardFallsBackToLiveSlot() {
        assertEquals(2, SlotPort.card(1, 0), "槽 1 没指过，卡片写 P2");
    }
}