import com.jamlee.ds4ipad.Cfg;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 把按 int 设备号存的旧记录搬到稳定名下。单元测试，规模 small。
 *
 * 用户看到的是「重连之后 P 又没了」「映射自己长了两行」；盘上只是键名换了。
 * 这段只在升级后第一次见到那支手柄时跑一次，搬错就等于把用户的设置删了。
 */
@DisplayName("手柄身份迁移")
@Epic("单元 · 纯计算（small）")
@Feature("手柄稳定身份")
class PadMigrateTest {

    private static MapPrefs legacy() {
        MapPrefs p = new MapPrefs();
        p.edit()
                .putString("own0", "phys:hw:5")
                .putString("nm_hw:5", "Wireless Controller")
                .putString("map@phys:hw:5", "0,1,2,3,4,5,6,7,8,9,10,11")
                .putInt("dz@phys:hw:5", 120)
                .apply();
        return p;
    }

    @Test
    @DisplayName("端口、映射、死区、名字、关闭记录一起搬家")
    @Description("前置：一支手柄按旧设备号 5 存着 P1、一张映射表、一条死区、一个名字。期望：换成稳定键之后"
            + "五项都在新键下，旧键一个不留。失败说明升级之后用户的 P 与映射全部回到默认。")
    void movesEverything() {
        MapPrefs p = legacy();
        Cfg c = new Cfg(p);
        c.migrateKey("hw:5", "hw:abc");

        assertEquals("phys:hw:abc", c.owner(0), "P1 还是 P1");
        assertEquals("Wireless Controller", p.getString("nm_hw:abc", null));
        assertEquals("0,1,2,3,4,5,6,7,8,9,10,11", p.getString("map@phys:hw:abc", null));
        assertEquals(120, p.getInt("dz@phys:hw:abc", -1));

        assertNull(p.getString("nm_hw:5", null), "旧名字要删掉，不能留两份");
        assertNull(p.getString("map@phys:hw:5", null), "旧映射要删掉");
        assertEquals(-1, p.getInt("dz@phys:hw:5", -1), "旧死区要删掉");
    }

    @Test
    @DisplayName("退化输入不搬：空键、同键都不动盘上任何记录")
    @Description("前置：P1 已归 hw:5。期望：from/to 为 null、空串，或二者相等时 migrateKey 直接返回，"
            + "归属、映射、死区、名字、关闭记录一概不变。失败说明一次退化调用把正在用的设置清空。")
    void degenerateInputsLeaveTheBoardAlone() {
        MapPrefs p = legacy();
        Cfg c = new Cfg(p);
        c.migrateKey(null, "hw:abc");
        c.migrateKey("hw:5", null);
        c.migrateKey("", "hw:abc");
        c.migrateKey("hw:5", "");
        c.migrateKey("hw:5", "hw:5");
        assertEquals("phys:hw:5", c.owner(0), "退化调用不该改动归属");
        assertEquals("0,1,2,3,4,5,6,7,8,9,10,11", p.getString("map@phys:hw:5", null));
        assertEquals(120, p.getInt("dz@phys:hw:5", -1));
    }

    @Test
    @DisplayName("稳定键已经占了位：旧位让出来，不出现一支手柄两个位")
    @Description("前置：盘上同时有旧记录 P1 与稳定记录 P3（升级前那次重连已经存过一份）。期望：只留 P3。"
            + "失败说明同一支手柄占两个位，两边同时发包，iPad 上两份输入打架。")
    void keepsOneSlotWhenStableKeyAlreadyOwnsOne() {
        MapPrefs p = legacy();
        p.edit().putString("own2", "phys:hw:abc").apply();
        Cfg c = new Cfg(p);
        c.migrateKey("hw:5", "hw:abc");

        assertEquals("", c.owner(0), "旧位让出来");
        assertEquals("phys:hw:abc", c.owner(2), "稳定键那位不动");
    }

    @Test
    @DisplayName("稳定键已经有自己的映射表时，不拿旧表覆盖它")
    @Description("前置：新键下已有一张表（升级后用户改过）。期望：新表保留，旧表删掉。"
            + "失败说明升级会把用户后来的修改冲掉。")
    void keepsTheNewerTable() {
        MapPrefs p = legacy();
        p.edit().putString("map@phys:hw:abc", "3,2,1,0,4,5,6,7,8,9,10,11").apply();
        Cfg c = new Cfg(p);
        c.migrateKey("hw:5", "hw:abc");

        assertEquals("3,2,1,0,4,5,6,7,8,9,10,11", p.getString("map@phys:hw:abc", null));
        assertNull(p.getString("map@phys:hw:5", null));
    }

    @Test
    @DisplayName("稳定键已经有自己的死区档时，不拿旧档覆盖它")
    @Description("前置：旧键死区 120，新键已被用户设成 180（与映射表同一条迁移路径）。期望：新档 180 保留，"
            + "旧键死区删掉。失败说明升级把用户后来调过的死区冲回旧值，静止漂移或误触跟着变。")
    void keepsTheNewerDeadzoneBand() {
        MapPrefs p = legacy();
        p.edit().putInt("dz@phys:hw:abc", 180).apply();
        Cfg c = new Cfg(p);
        c.migrateKey("hw:5", "hw:abc");

        assertEquals(180, p.getInt("dz@phys:hw:abc", -1), "新键已有死区，不该被旧档覆盖");
        assertEquals(-1, p.getInt("dz@phys:hw:5", -1), "旧键死区记录要删掉");
    }

    @Test
    @DisplayName("关闭名单里的旧键改名，不会把「关掉的手柄」变成插上就能用")
    @Description("前置：用户在卡片上关掉了 hw:9。期望：迁移后关闭记录在 hw:abc 上。"
            + "失败说明关掉的手柄升级之后自己冒回来，还抢一个位号。")
    void carriesTheClosedFlag() {
        MapPrefs p = legacy();
        p.edit().putStringSet("offids", new HashSet<>(java.util.Arrays.asList("hw:9"))).apply();
        Cfg c = new Cfg(p);
        c.migrateKey("hw:9", "hw:abc");

        assertTrue(c.offIds().contains("hw:abc"));
        assertFalse(c.offIds().contains("hw:9"));
    }
}