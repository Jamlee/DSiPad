import com.jamlee.ds4ipad.core.Owners;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 四个端口位的归属规则。单元测试，规模 small。
 *
 * 守的是「同一支手柄占了两个位」这一类错：两个位同时给它发包，iPad 上看到两份输入，
 * 而界面上的四张卡看起来都正常。以前这段逻辑埋在 SharedPreferences 里，只能靠手点验。
 */
@DisplayName("端口归属")
@Epic("单元 · 纯计算（small）")
@Feature("端口归属")
class OwnersTest {

    private static String[] slots(String a, String b, String c, String d) {
        return new String[]{a, b, c, d};
    }

    @Test
    @DisplayName("空位从 1 开始，第一个空位就是它的号")
    @Description("新接的手柄要落在这个号上。返回 0 表示四个位都满了，界面必须给「先让一个位」的提示。")
    void freePort() {
        assertEquals(1, Owners.freePort(slots("", "", "", "")));
        assertEquals(2, Owners.freePort(slots("phys:a", "", "", "")));
        assertEquals(4, Owners.freePort(slots("phys:a", "virt", "phys:b", "")));
        assertEquals(0, Owners.freePort(slots("phys:a", "virt", "phys:b", "phys:c")));
        assertEquals(1, Owners.freePort(new String[0]), "表还没建起来时也要给出 1 号位");
    }

    @Test
    @DisplayName("按 id 和按名字都能找到端口")
    @Description("老数据里 own 存的是名字，新数据存 MAC。两种都要查到，否则同一支手柄会显示未分配。")
    void portOfByIdOrName() {
        String[] own = slots("", "phys:aa:bb", "virt", "");
        Map<String, String> names = new HashMap<>();
        names.put("aa:bb", "Xbox 手柄");
        assertEquals(2, Owners.portOf(own, "aa:bb", names::get), "按 id 查到 2 号位");
        assertEquals(2, Owners.portOf(own, "Xbox 手柄", names::get), "按名字查到同一个位");
        assertEquals(0, Owners.portOf(own, "别的名字", names::get), "查不到就是 0");
        assertEquals(0, Owners.portOf(own, null, names::get), "null 不参与匹配");
    }

    @Test
    @DisplayName("绑到新位会把同一支手柄的旧位让出来")
    @Description("这是互斥的本体：搬位后旧位必须空，不然同一支手柄往两个位里发，iPad 上两份输入。")
    void bindFreesTheOldSlot() {
        String[] own = slots("phys:aa:bb", "", "", "");
        String[] next = Owners.bind(own, "aa:bb", 3);
        assertArrayEquals(slots("", "", "phys:aa:bb", ""), next);
    }

    @Test
    @DisplayName("绑到已被别人占的位是抢占，原主人被清掉")
    @Description("界面上的拖拽是「放到这一格」，语义就是抢占；原主人回到未分配，卡片显示为待分配。")
    void bindTakesOverTheTarget() {
        String[] next = Owners.bind(slots("phys:aa", "phys:bb", "", ""), "bb", 1);
        assertArrayEquals(slots("phys:bb", "", "", ""), next);
    }

    @Test
    @DisplayName("绑到 0 或 5 只解绑，不占任何位")
    @Description("「取消分配」走的是同一个入口。越界的号不能写进表里，否则下次启动会读出一个不存在的位。")
    void bindOutOfRangeOnlyUnbinds() {
        String[] own = slots("", "phys:aa", "", "");
        assertArrayEquals(slots("", "", "", ""), Owners.bind(own, "aa", 0));
        assertArrayEquals(slots("", "", "", ""), Owners.bind(own, "aa", 5));
    }

    @Test
    @DisplayName("换身份：同一个位号跟着走，不留旧名")
    @Description("升级时把按 int 设备号存的归属换成稳定键。位号是用户的设定，搬家不能搬丢，"
            + "也不能因为两个名字都出现就让一支手柄占两位。")
    void renameKeepsTheSlot() {
        assertArrayEquals(slots("phys:hw:abc", "", "", ""),
                Owners.rename(slots("phys:hw:5", "", "", ""), "hw:5", "hw:abc"));
        assertArrayEquals(slots("", "", "phys:hw:abc", ""),
                Owners.rename(slots("phys:hw:5", "", "phys:hw:abc", ""), "hw:5", "hw:abc"));
        assertArrayEquals(slots("", "", "", ""),
                Owners.rename(slots("", "", "", ""), "hw:5", "hw:abc"));
    }

    @Test
    @DisplayName("自愈：同一支手柄占多个位时只留最小的那个号")
    @Description("老版本搬位没清旧记录会留下这种表。自愈必须是确定的，否则每次启动留哪个位都在变。")
    void dedupeKeepsLowest() {
        String[] next = Owners.dedupe(slots("phys:aa", "virt", "phys:aa", "phys:bb"));
        assertArrayEquals(slots("phys:aa", "virt", "", "phys:bb"), next);
    }

    @Test
    @DisplayName("虚拟手柄可以同时占多个位，不算重复")
    @Description("虚拟手柄是软件发出来的，几个位就是几个虚拟手柄，不能被自愈当成重复清掉。")
    void virtMayRepeat() {
        assertArrayEquals(slots("virt", "", "virt", ""),
                Owners.dedupe(slots("virt", "", "virt", "")));
        assertEquals(Arrays.asList(1, 3), Owners.virtPorts(slots("virt", "phys:a", "virt", "")));
    }

    @Test
    @DisplayName("非实体位读不出设备 id")
    @Description("空位和虚拟位都要返回 null，调用方靠它区分「这条卡是实体手柄还是虚拟手柄」。")
    void physIdOnlyForPhysical() {
        assertNull(Owners.physId(""));
        assertNull(Owners.physId("virt"));
        assertNull(Owners.physId(null));
        assertEquals("aa", Owners.physId("phys:aa"));
        assertTrue(Owners.isVirt("virt"));
    }

    @Test
    @DisplayName("读表的空位不会把长度不足的表弄崩")
    @Description("首次启动时 SharedPreferences 里一个 own 键都没有，表可能只有两格；这时仍要给出正确的空位号。")
    void shortTable() {
        String[] own = new String[2];
        assertEquals(1, Owners.freePort(own));
        assertEquals(0, Owners.portOf(own, "aa", null));
        List<Integer> none = Owners.virtPorts(own);
        assertTrue(none.isEmpty());
    }

    @Test
    @DisplayName("按名字找位号：名字来源为空时不崩，名字对上就给号")
    @Description("名字是第二个认证（手柄没有稳定 id 时靠它）；nameOf 传 null 代表调用方没提供查名方法，"
            + "这时只能按 id 认，不能因为少一个参数就报空指。")
    void portOfByNameAndMissingLookup() {
        String[] own = slots("phys:aa", "", "virt", "");
        assertEquals(0, Owners.portOf(own, "NotMe", null));
        assertEquals(1, Owners.portOf(own, "aa", null));
        assertEquals(1, Owners.portOf(own, "8BitDo", id -> "aa".equals(id) ? "8BitDo" : null));
        assertEquals(0, Owners.portOf(own, "8BitDo", id -> null));
    }

    @Test
    @DisplayName("给不足四格的表补位：null 与短表都当成空")
    @Description("bind 会把表补成四格；这里验的是补的时候 null 不能变成字面串 \"null\"。")
    void copyPadsShortAndNullEntries() {
        String[] out = Owners.bind(new String[]{"phys:aa", null}, "bb", 1);
        assertEquals(4, out.length);
        assertEquals("phys:bb", out[0]);
        assertEquals("", out[1]);
        assertEquals("", out[3]);
    }

    @Test
    @DisplayName("谁占着这一位：实体、虚拟、空位都分得出来")
    @Description("实体手柄要指到某一位时，界面先问这一句：占着的是屏幕手柄就得先让它收摊。"
            + "不问就写进去，两份包顶着同一个位号，游戏里按什么都没反应。")
    void occupantTellsWhoHoldsTheSlot() {
        String[] own = slots("virt", "phys:aa", "", "");
        assertEquals("virt", Owners.occupant(own, 1));
        assertEquals("phys:aa", Owners.occupant(own, 2));
        assertEquals("", Owners.occupant(own, 3));
        assertEquals("", Owners.occupant(own, 9), "越界的号当成空位，不能读崩");
    }

    @Test
    @DisplayName("实体手柄接手屏幕手柄那一位：表里不再留虚拟主人")
    @Description("接手是覆盖，不是并存。留下两份主人，PadBus 会因为「屏幕手柄还占着这一位」把实体"
            + "手柄挡住，而 iPad 上两张卡都写着同一个位号。")
    void physicalTakesOverVirtualSlot() {
        String[] next = Owners.bind(slots("virt", "phys:aa", "", ""), "bb", 1);
        assertArrayEquals(slots("phys:bb", "phys:aa", "", ""), next);
        assertTrue(Owners.virtPorts(next).isEmpty(), "P1 已经归实体手柄，不该再算虚拟位");
    }
}
