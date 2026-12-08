import com.jamlee.ds4ipad.core.PortPick;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 新设备落哪个端口。单元测试，规模 small。
 *
 * 守的是「Xbox 插上了，界面却没这张卡」：屏幕手柄占着 P2 时，Xbox 又被分到 P2，
 * 两张卡并成一张，总线数据照样在发，界面上就是没有。
 */
@DisplayName("端口分配")
@Epic("单元 · 纯计算（small）")
@Feature("端口分配")
class PortPickTest {

    @Test
    @DisplayName("有空位就落在空位，不碰别人名下的端口")
    @Description("P1 实体、P2 屏幕手柄，新插的 Xbox 必须去 P3，不能挤 P2。")
    void skipsOwnedPorts() {
        boolean[] used = {true, true, false, false};
        String[] own = {"phys:hw:11", "virt", "", ""};
        assertEquals(2, PortPick.pick(used, own, "phys:12"), "应落在 P3（下标 2）");
    }

    @Test
    @DisplayName("自己名下的端口优先于别人的空位之外")
    @Description("拔插之后这台手柄回到原位上，卡片不会跳位。")
    void keepsItsOwnPort() {
        boolean[] used = {false, true, false, false};
        String[] own = {"phys:12", "virt", "", ""};
        assertEquals(0, PortPick.pick(used, own, "phys:12"), "P1 本来就是它的，应回 P1");
    }

    @Test
    @DisplayName("端口全被认领时兜底第一个空位")
    @Description("宁可挤一个位号，也不能让手柄完全消失——总线还在发它的包。")
    void fallsBackToFirstFree() {
        boolean[] used = {false, false, true, true};
        String[] own = {"virt", "phys:hw:11", "phys:12", "phys:13"};
        assertEquals(0, PortPick.pick(used, own, "phys:14"), "应兜底 P1");
    }

    @Test
    @DisplayName("四个都占满返回 -1")
    @Description("超过四支手柄不接；调用方拿到 -1 就放弃，不能写越界。")
    void full() {
        boolean[] used = {true, true, true, true};
        String[] own = {"phys:a", "phys:b", "phys:c", "phys:d"};
        assertEquals(-1, PortPick.pick(used, own, "phys:e"));
    }

    @Test
    @DisplayName("归属表缺失或过短时仍能给出位号")
    @Description("SharedPreferences 里可能一个 own 键都没有；这时 owner 传 null、传短表、表里有 null "
            + "都不能崩，还要能把新手柄放到空位上。")
    void toleratesMissingOwnerTable() {
        boolean[] occ = {false, false, false, false};
        assertEquals(-1, PortPick.pick(null, null, null));   /* 没有任何位可选 */
        assertEquals(0, PortPick.pick(occ, null, null));
        assertEquals(0, PortPick.pick(occ, new String[]{null}, "phys:7"));
        assertEquals(0, PortPick.pick(occ, new String[]{"", "virt"}, ""));
    }

    @Test
    @DisplayName("自己原来占的位优先，别人占着的不抢")
    @Description("手柄拔插一次就换一个位，在 iPad 上就是卡片来回跳；所以先认自己的旧位，没有旧位才拿空位。")
    void prefersOwnSlotThenFirstEmpty() {
        boolean[] occ = {false, true, false, false};
        assertEquals(0, PortPick.pick(occ, new String[]{"phys:1", "phys:2", "", ""}, "phys:1"));
        assertEquals(2, PortPick.pick(occ, new String[]{"phys:1", "phys:2", "", ""}, "phys:3"));
        assertEquals(3, PortPick.pick(new boolean[]{true, true, true, false},
                new String[]{"phys:1", "phys:2", "phys:3", ""}, "phys:9"));
        assertEquals(-1, PortPick.pick(new boolean[]{true, true, true, true}, null, null));
    }
    @Test
    @DisplayName("归属表里有空格子时也能落在第一个空位")
    @Description("旧 prefs 只写了前两位、而且是 null；不能把 null 当成「有人占着」而把手柄丢到后面的位。")
    void nullOwnerSlotsCountAsFree() {
        boolean[] occ = {false, false};
        assertEquals(0, PortPick.pick(occ, new String[]{null, ""}, ""));
        assertEquals(1, PortPick.pick(new boolean[]{true, false}, new String[]{null, null}, ""));
    }
    @Test
    @DisplayName("归属表整个不在或只有一格时也能选")
    @Description("没绑定时表可能是 null；手柄身份已知但表没这么长时，不能越界。两种都要能落到一个真存在的位上。")
    void shortOrMissingOwnerTableStillPicks() {
        assertEquals(0, PortPick.pick(new boolean[]{false, false}, null, "phys:1"));
        assertEquals(1, PortPick.pick(new boolean[]{false, false}, new String[]{"phys:1"}, "phys:9"));
    }
}
