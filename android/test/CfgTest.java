import com.jamlee.ds4ipad.Cfg;
import com.jamlee.ds4ipad.core.Proto;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 手机这台设备存下来的设置规则。单元测试，规模 small。
 *
 * 守的是「配置会丢、位号会打架」这一层：端口互斥、一台设备只占一个位、静音只管一位、
 * 忘记要连映射一起清、老数据（名字当 id）要并到真 id 名下。这些规则原来绑在
 * SharedPreferences 上，只能插着手机手点；现在同一个类跑在内存里。
 */
@Epic("设置行为")
@Feature("设置落盘规则")
public class CfgTest {

    private static final float EPS = 0.0001f;

    private Cfg cfg;

    @BeforeEach
    void fresh() {
        cfg = new Cfg(new MapPrefs());
    }

    @Test
    @DisplayName("新装的 App：没绑定、位号空着、映射是原样")
    @Description("前置：一份空设置。期望：isBound 为假（界面显示扫描入口），四个位都空，"
            + "映射是 0..11 的原样，语言跟随系统，断开保留 10 秒。失败说明默认值被改过，"
            + "用户装完第一次打开就会看到别人的配置。")
    void defaults() {
        assertFalse(cfg.isBound(), "新装就是已绑定，首页会跳过扫描直接推数据");
        assertEquals("", cfg.ipadName());
        assertEquals(Proto.PORT_DATA, cfg.port());
        assertEquals("auto", cfg.lang());
        assertEquals(10, cfg.timeout());
        assertEquals(1, cfg.freePort(), "四个位都空时第一个空位是 1");
        assertEquals(0, cfg.portOf("任意"), "空表里任何设备都不该有位");
        assertEquals("0,1,2,3,4,5,6,7,8,9,10,11", cfg.map(1));
        assertEquals("0,1,2,3,4,5,6,7,8,9,10,11", cfg.map(4));
    }

    @Test
    @DisplayName("绑定一台手柄到 P2：名字跟着 id 走，P2 归它，空位只剩 1/3/4")
    @Description("前置：空设置。期望：owner(1) 写成 phys:手柄id，nameOf 给回显示名，"
            + "portOf 用 id 和用名字都认得出 P2。失败说明 id 和名字没有对上，"
            + "换个 USB 口就会被当成另一支手柄。")
    void bindById() {
        cfg.bind("aa:bb:cc", "Wireless Controller", 2);
        assertEquals("phys:aa:bb:cc", cfg.owner(1));
        assertEquals("Wireless Controller", cfg.nameOf("aa:bb:cc"));
        assertEquals(2, cfg.portOf("aa:bb:cc"));
        assertEquals(2, cfg.portOf("Wireless Controller"));
        assertEquals("Wireless Controller", cfg.physName(1), "physName 吃的是 0 基位下标（P2 = 1）");
        assertEquals(1, cfg.freePort());
    }

    @Test
    @DisplayName("两支手柄抢同一个位：后来的进，原先的被让出去")
    @Description("前置：A 在 P2。期望：B 也绑 P2 时 A 从表里消失（portOf 为 0），P2 归 B。"
            + "失败说明两个位同时给它发包，iPad 上会看到两份输入，而界面四张卡都正常。")
    void bindIsExclusive() {
        cfg.bind("aa", "Pad A", 2);
        cfg.bind("bb", "Pad B", 2);
        assertEquals(0, cfg.portOf("aa"), "A 还占着位，两位归属打架");
        assertEquals(2, cfg.portOf("bb"));
        assertEquals("phys:bb", cfg.owner(1));
    }

    @Test
    @DisplayName("同一支手柄换位：旧位让空，新位接管，不留第二个自己")
    @Description("前置：A 在 P2。期望：A 改绑 P3 后 P2 空、P3 归 A，portOf 只有一个答案。"
            + "失败说明同一台设备占了两个位，iPad 上会冒出两张卡。")
    void moveKeepsSingleSlot() {
        cfg.bind("aa", "Pad A", 2);
        cfg.bind("aa", "Pad A", 3);
        assertEquals(3, cfg.portOf("aa"));
        assertEquals("", cfg.owner(1), "旧位没让出来");
        assertEquals("phys:aa", cfg.owner(2));
        assertEquals("", cfg.owner(0));
    }

    @Test
    @DisplayName("历史数据里同一台占了两个位：去重只留编号最小的那个")
    @Description("前置：手写 own0 和 own2 都是这台（老版本留下的）。期望：dedupeOwners 之后只剩 P1。"
            + "失败说明老用户升级后一直带着重复卡片。")
    void dedupeKeepsLowest() {
        cfg.setOwner(0, "phys:aa");
        cfg.setOwner(2, "phys:aa");
        cfg.dedupeOwners();
        assertEquals("phys:aa", cfg.owner(0));
        assertEquals("", cfg.owner(2));
        assertEquals(1, cfg.portOf("aa"));
    }

    @Test
    @DisplayName("关掉一台手柄：按 id 和按名字都得认，恢复只清那一条")
    @Description("前置：空设置。期望：setOffId 之后 isOffId(id) 与 isOff(name) 都真，"
            + "恢复后都假。失败说明「关了还发包」或者「关不掉」，两种都让用户没法用安卓界面。")
    void offAndRestore() {
        cfg.setOffId("aa", "Pad A", true);
        assertTrue(cfg.isOffId("aa", "Pad A"));
        assertTrue(cfg.isOff("Pad A"), "按名字认不出关闭记录");
        assertEquals("Pad A", cfg.nameOf("aa"), "关闭时没登记显示名");
        cfg.setOffId("aa", "Pad A", false);
        assertFalse(cfg.isOffId("aa", "Pad A"));
        assertFalse(cfg.isOff("Pad A"));
    }

    @Test
    @DisplayName("忘记一台手柄：位号、映射、显示名、关闭记录、静音一起清掉")
    @Description("前置：P2 上绑着 A，带映射、静音、关闭记录。期望：forget 之后 portOf 为 0、"
            + "映射回原样、静音为假、不在关闭名单里。失败说明「忘记」只删了一半，下次接上还是老一套。")
    void forgetClearsEverything() {
        cfg.bind("aa", "Pad A", 2);
        cfg.setMap(2, "1,1,1,1,1,1,1,1,1,1,1,1");
        cfg.setMuted(2, true);
        cfg.setOffId("aa", "Pad A", true);

        cfg.forget("aa");

        assertEquals(0, cfg.portOf("aa"));
        assertEquals("", cfg.owner(1));
        assertEquals("0,1,2,3,4,5,6,7,8,9,10,11", cfg.map(2), "映射没跟着清，下次接上还是老一套");
        assertFalse(cfg.muted(2));
        assertFalse(cfg.isOff("aa"));
        assertEquals("aa", cfg.nameOf("aa"), "显示名没清，表里还留着一条");
    }

    @Test
    @DisplayName("映射跟着手柄走：换位号之后还是它自己那张表")
    @Description("前置：A 在 P1，第一格被改成 ○（表 1,1,2,…）。期望：把 A 挪到 P3 之后，P3 读出来是"
            + "同一张表。失败说明表是按位号存的——用户换一次位号等于换了一张空表，"
            + "页面上明明写着「映射与连招按手柄存」，按下去却全是错的键。")
    void mapFollowsTheControllerAcrossSlots() {
        cfg.bind("aa", "Pad A", 1);
        cfg.setMap(0, "1,1,2,3,4,5,6,7,8,9,10,11");

        cfg.setOwner(0, "");
        cfg.setOwner(2, "phys:aa");

        assertEquals("1,1,2,3,4,5,6,7,8,9,10,11", cfg.map(2),
                "换到 P3 之后读出来的不是 A 自己那张表");
        assertEquals("0,1,2,3,4,5,6,7,8,9,10,11", cfg.map(0),
                "P1 空出来了，却还留着 A 的表：下一支手柄接在这位上会直接吃别人的映射");
    }

    @Test
    @DisplayName("老数据迁移：名字当年当 id 用，真 id 来了要把那条并过去")
    @Description("前置：老记录把显示名「Pad A」占在 P1，真 id aa 还没有位。期望：迁移后 P1 写成 "
            + "phys:aa、nameOf(aa) 是 Pad A、关闭名单里的名字换成 id、表里不再有 phys:Pad A。"
            + "失败说明同一支手柄存两份，用户看到两张卡、位号互相顶。")
    void migrateMovesOldNameRecord() {
        cfg.setOwner(0, "phys:Pad A");
        cfg.setOffId("Pad A", "Pad A", true);

        cfg.migrateLegacy("aa", "Pad A");

        assertEquals("phys:aa", cfg.owner(0));
        assertEquals("Pad A", cfg.nameOf("aa"));
        assertEquals(1, cfg.portOf("aa"));
        assertTrue(cfg.isOffId("aa", "Pad A"), "关闭记录没搬到真 id 名下");
        assertFalse(cfg.offIds().contains("Pad A"), "旧名字那条关闭记录还在名单里");
    }

    @Test
    @DisplayName("老数据迁移时真 id 已经有位：旧名字那个位让出来，不占两个")
    @Description("前置：真 id aa 在 P1，旧名字「Pad A」占着 P3。期望：迁移后 P1 不动、P3 清空。"
            + "失败说明迁移把设备搬到第二个位上，正在用的位号会突然换掉。")
    void migrateDropsDuplicateSlot() {
        cfg.setOwner(0, "phys:aa");
        cfg.setOwner(2, "phys:Pad A");

        cfg.migrateLegacy("aa", "Pad A");

        assertEquals("phys:aa", cfg.owner(0));
        assertEquals("", cfg.owner(2), "旧名字那个位没让出来");
        assertEquals(1, cfg.portOf("aa"));
    }

    @Test
    @DisplayName("静音只管一位：静音 P2 不动 P1，也不等于关掉手柄")
    @Description("前置：A 在 P2。期望：setMuted(2,true) 后 muted(2) 真、muted(1) 假，"
            + "而 A 仍然占着 P2、也不在关闭名单里。失败说明静音被写成了关闭，"
            + "用户只是想这一位不推给 iPad，却把安卓本地的手柄也弄丢了。")
    void muteIsPerSlot() {
        cfg.bind("aa", "Pad A", 2);
        cfg.setMuted(1, true);          /* P2 */
        assertTrue(cfg.muted(1));
        assertFalse(cfg.muted(0));
        assertEquals(2, cfg.portOf("aa"), "静音把归属也清了");
        assertFalse(cfg.isOff("aa"), "静音被写成了关闭");
    }

    @Test
    @DisplayName("屏幕手柄占的位：算虚拟，没有实体 id，也不该有显示名")
    @Description("前置：P1 写 virt。期望：virt(1) 真、physId(1) 为 null、virtPorts 只有一个 1。"
            + "失败说明屏幕手柄被当成实体，映射页会去读一个不存在的设备名。")
    void virtualPort() {
        cfg.setOwner(0, "virt");
        assertTrue(cfg.virt(0));
        assertNull(cfg.physId(0));
        assertNull(cfg.physName(0));
        List<Integer> ports = cfg.virtPorts();
        assertEquals(1, ports.size());
        assertEquals(Integer.valueOf(1), ports.get(0));
    }

    @Test
    @DisplayName("界面重建的判据：位号、名字、静音、关闭名单任一变化都算变了")
    @Description("前置：空设置。期望：绑一台、改静音、加关闭记录，每一步 signature 都变；"
            + "再设同样的值它不变。失败说明界面该重建时没重建，用户点完没反应。")
    void signatureTracksWhatMatters() {
        String s0 = cfg.signature();
        cfg.bind("aa", "Pad A", 2);
        String s1 = cfg.signature();
        cfg.setMuted(2, true);
        String s2 = cfg.signature();
        cfg.setOffId("bb", "Pad B", true);
        String s3 = cfg.signature();

        assertNotEquals(s0, s1, "绑了手柄判据没变");
        assertNotEquals(s1, s2, "静音变了判据没变");
        assertNotEquals(s2, s3, "关闭名单变了判据没变");
        assertEquals(s3, cfg.signature());
    }

    @Test
    @DisplayName("地址、语言、端口号、断开保留时间都是写进去就能读回来")
    @Description("前置：空设置。期望：set 什么 get 什么。失败说明某一项没落盘，"
            + "用户重进 App 又得改一遍。")
    void plainValuesRoundTrip() {
        cfg.setIp("10.1.2.123");
        cfg.setIpadName("iPad mini 2 · iOS 12.5.8");
        cfg.setLang("zh");
        cfg.setPort(9999);
        cfg.setTimeout(30);

        assertEquals("10.1.2.123", cfg.ip());
        assertEquals("iPad mini 2 · iOS 12.5.8", cfg.ipadName());
        assertTrue(cfg.isBound(), "写了 iPad 名字却还是没绑定");
        assertEquals("zh", cfg.lang());
        assertEquals(9999, cfg.port());
        assertEquals(30, cfg.timeout());
    }

    @Test
    @DisplayName("关闭名单按名字查得到名字本身，不会因为 id 不同就漏")
    @Description("前置：只按 id 关掉了 aa，从没登记过名字。期望：isOffId(aa, 别的名字) 只认 id；"
            + "offNames 把 id 换回显示名（没登记就是 id 本身）。失败说明关闭名单在界面上显示不出名字。")
    void offNamesFallBackToId() {
        cfg.setOffId("aa", "Pad A", true);
        Set<String> names = cfg.offNames();
        assertTrue(names.contains("Pad A"), "关闭名单没换回显示名");
        assertTrue(cfg.isOffId("aa", null));
    }

    @Test
    @DisplayName("空值进设置：一律落成默认串，不落 null")
    @Description("前置：空设置。期望：名字、语言、归属传 null 时不写 null，而是写空串 / auto；"
            + "查 null 的 id 返回 null 而不是抛异常。失败说明某处调用传了 null，"
            + "下一次读设置会得到 null 并在界面拼接时崩掉。")
    void nullsBecomeDefaults() {
        cfg.setIpadName(null);
        cfg.setLang(null);
        cfg.setName(null, "名字");
        cfg.setOwner(0, null);
        cfg.setOffId(null, "名字", true);
        assertEquals("", cfg.ipadName());
        assertEquals("auto", cfg.lang());
        assertEquals("", cfg.owner(0));
        assertNull(cfg.nameOf(null));
        assertFalse(cfg.isOffId(null, null), "两个 null 都不该被判成已关闭");
    }

    @Test
    @DisplayName("忘记一个空名字：什么都不动")
    @Description("前置：P1 绑着 A。期望：forget(null)、forget(\"\") 之后 A 还在 P1。"
            + "失败说明空串被当成某个设备的 id，一次误调用就清掉别人的位。")
    void forgetEmptyIsNoop() {
        cfg.bind("aa", "A", 1);
        cfg.forget(null);
        cfg.forget("");
        assertEquals(1, cfg.portOf("aa"));
    }

    @Test
    @DisplayName("forget 用名字调：位、映射、静音、名字、关闭记录一起清")
    @Description("前置：A 绑 P2 并已静音、已关闭。期望：用名字 forget 之后，P2 空出来、"
            + "map2/mute2 回默认、名字和关闭记录都没了，portOf 用名字也查不到。"
            + "失败说明「忘记」只清了一半，下次接上还是老一套。")
    void forgetByNameClearsAll() {
        cfg.bind("aa", "A", 2);
        cfg.setMuted(2, true);
        cfg.setOffId("aa", "A", true);
        cfg.forget("A");
        assertEquals(0, cfg.portOf("aa"));
        assertEquals(0, cfg.portOf("A"));
        assertEquals(Proto.PORT_DATA, cfg.port());
        assertFalse(cfg.muted(2));
        assertFalse(cfg.isOffId("aa", "A"));
        assertEquals("aa", cfg.nameOf("aa"), "名字记录被清掉后，nameOf 退回 id 本身");
    }

    @Test
    @DisplayName("同一支手柄有两条老记录：迁移时真 id 已有位，旧位让出来")
    @Description("前置：真 id 已在 P1，老数据里名字还占着 P3。期望：migrateLegacy 之后 P3 清空，"
            + "P1 仍是这支手柄。失败说明同一支手柄占两个位，iPad 上两张卡争一路输入。")
    void migrateDropsSecondSlotOfSamePad() {
        cfg.bind("aa:bb", "Pad", 1);
        cfg.setOwner(2, "phys:Pad");
        cfg.migrateLegacy("aa:bb", "Pad");
        assertEquals("phys:aa:bb", cfg.owner(0));
        assertEquals("", cfg.owner(2));
        assertEquals(1, cfg.portOf("aa:bb"));
    }

    @Test
    @DisplayName("迁移时真 id 还没位：老名字那条位直接改写成真 id")
    @Description("前置：只有老数据 phys:Pad 在 P3。期望：迁移后 P3 写成 phys:aa:bb，不动别的位。"
            + "失败说明升级后手柄从界面消失，要重新配一次位。")
    void migrateRewritesLegacySlot() {
        cfg.setOwner(2, "phys:Pad");
        cfg.migrateLegacy("aa:bb", "Pad");
        assertEquals("phys:aa:bb", cfg.owner(2));
        assertEquals(3, cfg.portOf("aa:bb"));
    }

    @Test
    @DisplayName("迁移只搬关闭记录：没有老位，只把 off 里的名字换成 id")
    @Description("前置：Pad 在关闭名单里，没有任何位。期望：迁移后关闭名单换成了 id，"
            + "用名字仍能查到已关闭（名字记录还在，名字没在名单里了）。失败说明升级后"
            + "被关掉的手柄自己回来了。")
    void migrateMovesOffRecordOnly() {
        cfg.setOffId("Pad", "Pad", true);
        cfg.migrateLegacy("aa:bb", "Pad");
        assertTrue(cfg.isOffId("aa:bb", "Pad"));
        assertFalse(cfg.offIds().contains("Pad"), "老名字那条不该留在关闭名单里");
    }

    @Test
    @DisplayName("不该迁移的输入：id 为空、名字为空、id 就是名字")
    @Description("前置：Pad 占 P1 老记录。期望：三种输入都不改任何东西，P1 还是 phys:Pad。"
            + "失败说明空值被当成一次真迁移，把位清空了。")
    void migrateIgnoresDegenerateInput() {
        cfg.setOwner(0, "phys:Pad");
        cfg.migrateLegacy(null, "Pad");
        cfg.migrateLegacy("", "Pad");
        cfg.migrateLegacy("Pad", "Pad");
        cfg.migrateLegacy("aa", null);
        cfg.migrateLegacy("aa", "");
        assertEquals("phys:Pad", cfg.owner(0));
        assertEquals("aa", cfg.nameOf("aa"), "没有任何一次迁移该写下名字，nameOf 退回 id 本身");
    }

    @Test
    @DisplayName("释放位号只认 1..4，边界值不动设置")
    @Description("前置：P2 绑着 A。期望：freePortOf(0) 与 freePortOf(5) 不动 P2，"
            + "freePortOf(2) 把 P2 清空。失败说明越界下标写坏了别的位。")
    void freePortOfGuardsRange() {
        cfg.bind("aa", "A", 2);
        cfg.freePortOf(0);
        cfg.freePortOf(5);
        assertEquals(2, cfg.portOf("aa"));
        cfg.freePortOf(2);
        assertEquals(0, cfg.portOf("aa"));
    }

    @Test
    @DisplayName("关闭一支已改名的设备：名字那条老记录一起清掉")
    @Description("前置：P1 的 id 是 aa，显示名 Fancy。期望：setOffId(aa, Fancy, true) 之后"
            + "名单里只有 aa，用 Fancy 也能查到已关闭。失败说明同一台设备在名单里出现两条，"
            + "「恢复」一次清不干净。")
    void offByNewNameClearsOldNameRecord() {
        cfg.bind("aa", "Fancy", 1);
        cfg.setOffId("Fancy", "Fancy", true);
        cfg.setOffId("aa", "Fancy", true);
        assertTrue(cfg.isOffId("aa", "Fancy"));
        assertEquals(1, cfg.offIds().size());
    }

    @Test
    @DisplayName("开通一个空表里没有的位：写回一个都不改，留空表")
    @Description("前置：四个位都空。期望：dedupeOwners 之后仍是空表，freePort 仍是 1。"
            + "失败说明「没变也写一遍」把设置写坏，或自愈逻辑在空表上越界。")
    void dedupeOnEmptyTableWritesNothing() {
        cfg.dedupeOwners();
        assertEquals(1, cfg.freePort());
        assertEquals("", cfg.owner(0));
    }
    @Test
    @DisplayName("老名字同时占 P1 与 P3：只留最小那位，另一位让出")
    @Description("前置：老数据里 Pad 在 P1 与 P3 各有一条。期望：一次迁移后 P1 是真 id、"
            + "P3 被清空。失败说明一支手柄占两个位，iPad 上两张卡抢一路输入。")
    void migrateTwoLegacySlots() {
        cfg.setOwner(0, "phys:Pad");
        cfg.setOwner(2, "phys:Pad");
        cfg.migrateLegacy("aa:bb", "Pad");
        assertEquals("phys:aa:bb", cfg.owner(0));
        assertEquals("", cfg.owner(2));
    }

    @Test
    @DisplayName("没有任何东西要迁：一次都不写")
    @Description("前置：空设置。期望：迁移后四个位还是空、名字表里也没多出条目。"
            + "失败说明没事可做时也写了一次，把别的设置覆盖成空。")
    void migrateWithNothingToMove() {
        cfg.migrateLegacy("aa:bb", "Pad");
        assertEquals("", cfg.owner(0));
        assertEquals("", cfg.owner(3));
        assertEquals("Pad", cfg.nameOf("aa:bb"), "名字仍要登记，下次界面显示用");
    }

    @Test
    @DisplayName("忘记一个没占位的设备：名字与关闭记录一起清")
    @Description("前置：Pad 没占任何位，但在关闭名单里。期望：forget 后 P1 仍空、"
            + "关闭记录没了，下次接上不会被当成“已关掉”。失败说明无位设备忘不掉。")
    void forgetDeviceWithoutSlot() {
        cfg.setOffId("Pad", "Pad", true);
        cfg.forget("Pad");
        assertEquals(1, cfg.freePort());
        assertFalse(cfg.isOffId("Pad", "Pad"));
    }

    @Test
    @DisplayName("关闭时 id 就是名字：不会多写一次删除")
    @Description("前置：老数据路径 setOff(名字)。期望：名单里只有一条，开关两向都生效。"
            + "失败说明读写名单的两条路径不一致。")
    void offLegacyNamePath() {
        cfg.setOff("Pad", true);
        assertTrue(cfg.isOff("Pad"));
        assertEquals(1, cfg.offIds().size());
        cfg.setOff("Pad", false);
        assertFalse(cfg.isOff("Pad"));
    }

    @Test
    @DisplayName("登记名字时传 null：退回 id 本身")
    @Description("前置：空设置。期望：setName(id, null) 之后 nameOf 还是 id，"
            + "界面不会出现空白名字。失败说明名字被写成了 null。")
    void setNameNullFallsBackToId() {
        cfg.setName("aa:bb", null);
        assertEquals("aa:bb", cfg.nameOf("aa:bb"));
    }

    @Test
    @DisplayName("关闭名单里是另一台设备：按名字也不能算自己已关")
    @Description("前置：名单里只有 bb（名字 Other）。期望：查 aa 与 Pad 都不是已关。"
            + "失败说明按名字的比对把两台设备混成一台。")
    void offLookalikeOtherDevice() {
        cfg.setName("bb", "Other");
        cfg.setOffId("bb", "Other", true);
        assertFalse(cfg.isOffId("aa", "Pad"));
    }
    @Test
    @DisplayName("忘记一台从未关过的设备：不动关闭名单")
    @Description("前置：A 在 P1，没有关闭记录。期望：forget 之后 P1 空出来，关闭名单仍为空。"
            + "失败说明没撞上名单也写了一次，或反之把名单清成了别的东西。")
    void forgetWithoutOffRecord() {
        cfg.bind("aa", "A", 1);
        cfg.forget("aa");
        assertEquals(1, cfg.freePort());
        assertEquals(0, cfg.offIds().size());
    }

    @Test
    @DisplayName("连招总开关：新装默认关，写进去能读回来")
    @Description("前置：空设置。期望：combo() 默认为假；setCombo(true) 读到真，再设回假读到假。"
            + "失败说明默认档位又回到开：没绑过招的用户按住 L1 再按面键，肩键当组合键、"
            + "面键不进报文，游戏里 L 键看起来是坏的。")
    void comboSwitchRoundTrip() {
        assertFalse(cfg.combo(), "新装默认又开了连招，没绑招的人 L1/R1 不转发");
        cfg.setCombo(true);
        assertTrue(cfg.combo());
        cfg.setCombo(false);
        assertFalse(cfg.combo());
    }

    @Test
    @DisplayName("PS / Xbox 键打开哪个 App：默认 RetroArch，可切 PPSSPP")
    @Description("前置：空设置。期望：openTarget() 默认 retroarch；setOpenTarget(\"ppsspp\") 读回 ppsspp，再设回 retroarch。"
            + "失败说明默认目标被改，或选择没落盘，按键拉起的游戏与用户在面板上选的不一致。")
    void openTargetRoundTrip() {
        assertEquals("retroarch", cfg.openTarget(), "新装默认应拉起 RetroArch");
        cfg.setOpenTarget("ppsspp");
        assertEquals("ppsspp", cfg.openTarget());
        cfg.setOpenTarget("retroarch");
        assertEquals("retroarch", cfg.openTarget());
    }

    @Test
    @DisplayName("全局死区：新装默认 0.10，写进去读回，越界夹到 0..1000")
    @Description("前置：空设置。期望：deadzone() 默认就是 Cfg.DEFAULT_BAND（0.10，静止那一两千分不会推着人走）；"
            + "setDeadzone(150) 读回 150；显式设 0 才算关；超 1000 夹到 1000，负数夹到 0。"
            + "失败说明全局死区阈值没落盘或越界写坏了别处。")
    void globalDeadzoneRoundTrip() {
        assertEquals(Cfg.DEFAULT_BAND, cfg.deadzone(), "新装默认不做死区，静止漂移会直接推到 iPad");
        assertEquals(0.10f, cfg.deadzoneBand(0), EPS);
        cfg.setDeadzone(150);
        assertEquals(150, cfg.deadzone());
        cfg.setDeadzone(5000);
        assertEquals(1000, cfg.deadzone());
        cfg.setDeadzone(-5);
        assertEquals(0, cfg.deadzone());
    }

    @Test
    @DisplayName("按手柄死区：未设过继承全局，设过覆盖全局，忘记一并清掉")
    @Description("前置：A 绑到 P2（0 基 p=1）。期望：没单独设时 deadzoneFor=-1、band 跟全局；"
            + "setDeadzoneFor 之后按手柄值覆盖全局；越界夹到 0..1000；forget 清掉按手柄档后回到继承全局。"
            + "失败说明按手柄死区没跟手柄走，或忘记时残留成下一支手柄的设置。")
    void deadzonePerPadOverridesGlobal() {
        cfg.bind("aa", "Pad A", 2);
        int p = 1; /* P2, 0-based */

        assertEquals(-1, cfg.deadzoneFor(p), "没单独设过的手柄应标记为继承全局");
        cfg.setDeadzone(100);
        assertEquals(0.10f, cfg.deadzoneBand(p), EPS, "未设过的手柄沿用全局 0.10");

        cfg.setDeadzoneFor(p, 150);
        assertEquals(150, cfg.deadzoneFor(p));
        assertEquals(0.15f, cfg.deadzoneBand(p), EPS, "按手柄值覆盖全局");

        cfg.setDeadzoneFor(p, 5000);
        assertEquals(1000, cfg.deadzoneFor(p), "越上界夹到 1000");
        cfg.setDeadzoneFor(p, -5);
        assertEquals(0, cfg.deadzoneFor(p), "负数夹到 0");

        cfg.forget("aa");
        assertEquals(-1, cfg.deadzoneFor(p), "忘记后按手柄档应清掉");
        assertEquals(0.10f, cfg.deadzoneBand(p), EPS, "清掉后回到继承全局");
    }

    @Test
    @DisplayName("关闭接口只给 id 不给名字：不崩、不多写")
    @Description("前置：空设置。期望：setOffId(aa, null, true) 之后名单里只有 aa，"
            + "开关两向都生效。失败说明传 null 名字时把 null 写进了名单。")
    void offWithoutName() {
        cfg.setOffId("aa", null, true);
        assertTrue(cfg.isOffId("aa", null));
        cfg.setOffId("aa", null, false);
        assertFalse(cfg.isOffId("aa", null));
    }

    @Test
    @DisplayName("选右按左半记：两只左半各记各的右半，互不串")
    @Description("前置：空设置，两只左半 leftA/leftB。期望：记完 leftA 的右半，leftB 读回空，"
            + "空 key 也返回空。失败说明选右记成了按位号或全局，重连后配到别人的右半上。")
    void rightHalfChoiceIsPerLeftHalf() {
        assertEquals("", cfg.rightHalf("leftA"), "没选过的左半默认空");
        cfg.setRightHalf("leftA", "rightA");
        assertEquals("rightA", cfg.rightHalf("leftA"));
        assertEquals("", cfg.rightHalf("leftB"), "另一只左半不该带上 leftA 的选择");
        assertEquals("", cfg.rightHalf(null), "null key 返回空");
        assertEquals("", cfg.rightHalf(""), "空 key 返回空");
    }

    @Test
    @DisplayName("清空选右：把记的右半删掉，只清这一只")
    @Description("前置：leftA 已记 rightA，leftB 已记 rightB。期望：setRightHalf(leftA,\"\") 后"
            + "leftA 读回空，leftB 的选择还在。失败说明清空把别的左半的选择也删了，"
            + "或者只删了一条显示名、键还留着，下一拍又配回同一只。")
    void clearingRightHalfRemovesOnlyThatChoice() {
        cfg.setRightHalf("leftA", "rightA");
        cfg.setRightHalf("leftB", "rightB");
        cfg.setRightHalf("leftA", "");
        assertEquals("", cfg.rightHalf("leftA"));
        assertEquals("rightB", cfg.rightHalf("leftB"), "另一只左半的选择不能被连带清掉");
    }

    @Test
    @DisplayName("清空配对标记：记下哪只左半不再自动配，按左半隔离")
    @Description("前置：空设置。期望：noPair 默认假；setNoPair(leftA,true) 读回真，leftB 仍假；"
            + "再设回假。失败说明清空配对的标记串到别的左半，或标记没存住，下一拍自动配回同一只。")
    void noPairFlagIsPerLeftHalf() {
        assertFalse(cfg.noPair("leftA"), "默认不记清空");
        cfg.setNoPair("leftA", true);
        assertTrue(cfg.noPair("leftA"));
        assertFalse(cfg.noPair("leftB"), "标记按左半存，不该串到另一只");
        cfg.setNoPair("leftA", false);
        assertFalse(cfg.noPair("leftA"));
    }

    @Test
    @DisplayName("空 key 写选右与清空标记：不落盘、不抛")
    @Description("前置：空设置。期望：setRightHalf 与 setNoPair 传 null/空串时不写任何键，"
            + "读回默认值。失败说明空 key 拼出前缀键名，把设置写坏。")
    void emptyKeyPairWritesNothing() {
        cfg.setRightHalf(null, "rightA");
        cfg.setRightHalf("", "rightA");
        cfg.setNoPair(null, true);
        cfg.setNoPair("", true);
        assertEquals("", cfg.rightHalf(""));
        assertFalse(cfg.noPair(""));
    }
}
