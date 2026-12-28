import com.jamlee.ds4ipad.Cfg;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 位号上的旧表不许落到后来那支手柄身上。单元测试，规模 small。
 *
 * 守的是「映射自己长了一行、✕ 变成 R1，而我从来没配过」：表按位号存的那个年代留下的
 * {@code map0} / {@code dz0} 无法归属到某一支手柄，只要还在盘上，谁坐这位就继承谁。
 */
@DisplayName("位号旧表不外溢")
@Epic("单元 · 纯计算（small）")
@Feature("按键映射")
class SlotTableLeakTest {

    private static MapPrefs withStaleSlot() {
        MapPrefs p = new MapPrefs();
        p.edit()
                .putString("own0", "phys:hw:abc")
                .putString("map0", "5,0,2,3,4,5,6,7,8,9,10,11")
                .putInt("dz0", 300)
                .apply();
        return p;
    }

    @Test
    @DisplayName("手柄名下没有表时读到恒等表，不读位号上那张")
    @Description("前置：P1 是一支手柄（hw:abc），它自己没有映射表，位号上留着别人的 5,0,2,…。"
            + "期望：读到恒等表，页面上 ✕ 还是 ✕。失败说明用户会看到一行自己没配过的映射，"
            + "按 ✕ 实际发出 R1，而页面上看不出是哪来的。")
    void padWithoutItsOwnTableStartsFromIdentity() {
        Cfg c = new Cfg(withStaleSlot());
        assertEquals("0,1,2,3,4,5,6,7,8,9,10,11", c.mapFor(0));
    }

    @Test
    @DisplayName("读过一次就把位号上那张删掉，换一支手柄也不会接住")
    @Description("前置：同上。期望：读完 map0、dz0 都不在盘上了。失败说明这张表还会落到下一支插进 P1 的手柄，"
            + "同一条缺陷隔一支手柄复发一次。")
    void staleSlotRecordsAreDropped() {
        MapPrefs p = withStaleSlot();
        Cfg c = new Cfg(p);
        c.mapFor(0);
        assertNull(p.getString("map0", null));
        assertEquals(-1, p.getInt("dz0", -1));
    }

    @Test
    @DisplayName("手柄有自己的表时用它，位号那张不动")
    @Description("前置：hw:abc 有自己的表。期望：读到它自己的表。失败说明换过位号的手柄会读到原位的表。")
    void ownTableWins() {
        MapPrefs p = withStaleSlot();
        p.edit().putString("map@phys:hw:abc", "1,0,2,3,4,5,6,7,8,9,10,11").apply();
        Cfg c = new Cfg(p);
        assertEquals("1,0,2,3,4,5,6,7,8,9,10,11", c.mapFor(0));
    }

    @Test
    @DisplayName("位号上没有主人时仍然读位号那张表")
    @Description("前置：P1 没有归属（屏幕手柄那一档就是这么存的）。期望：读到 5,0,2,…。"
            + "失败说明位号表的正常用法被这次修复一起砍掉，屏幕手柄的映射会失效。")
    void slotTableStillServesAnUnownedSlot() {
        MapPrefs p = new MapPrefs();
        p.edit().putString("map0", "5,0,2,3,4,5,6,7,8,9,10,11").apply();
        Cfg c = new Cfg(p);
        assertEquals("5,0,2,3,4,5,6,7,8,9,10,11", c.mapFor(0));
    }

    @Test
    @DisplayName("手柄没有自己的死区时继承全局，不继承位号上那条")
    @Description("前置：P1 是 hw:abc，自己没有死区，位号上留着 dz0=300。期望：-1（表示继承全局），"
            + "并且 dz0 被删掉。失败说明一支手柄会莫名带上别人调过的死区，摇杆推一点点就没反应。")
    void deadzoneDoesNotLeak() {
        MapPrefs p = withStaleSlot();
        Cfg c = new Cfg(p);
        assertEquals(-1, c.deadzoneFor(0));
        assertEquals(-1, p.getInt("dz0", -1));
    }

    @Test
    @DisplayName("手柄没有自己的表时，读到的是这个型号的默认表")
    @Description("前置：P1 是 hw:abc，自己没有映射表，位号上留着别人的 5,0,2,…；传入的默认表是 △/□ 对调。"
            + "期望：读到 △/□ 对调那张，位号那张照样被删掉。失败说明 Joy-Con 的默认纠正到不了发送侧，"
            + "用户还是得进映射页手改，而页面上显示的又和他按下去的不一致。")
    void fallbackIsTheModelDefault() {
        MapPrefs p = withStaleSlot();
        Cfg c = new Cfg(p);
        assertEquals("0,1,3,2,4,5,6,7,8,9,10,11", c.mapFor(0, "0,1,3,2,4,5,6,7,8,9,10,11"));
        assertNull(p.getString("map0", null));
    }

    @Test
    @DisplayName("手柄自己的表压过型号默认表")
    @Description("前置：hw:abc 自己的表把 ✕ 指到 ○。期望：读到它自己的表，不是型号默认。"
            + "失败说明用户存过的映射会被型号默认悄悄盖掉，怎么保存都不生效。")
    void ownTableBeatsModelDefault() {
        MapPrefs p = withStaleSlot();
        p.edit().putString("map@phys:hw:abc", "1,0,2,3,4,5,6,7,8,9,10,11").apply();
        Cfg c = new Cfg(p);
        assertEquals("1,0,2,3,4,5,6,7,8,9,10,11", c.mapFor(0, "0,1,3,2,4,5,6,7,8,9,10,11"));
    }

    @Test
    @DisplayName("手柄自己的死区优先于位号上那条")
    @Description("前置：hw:abc 自己有一条 120。期望：读到 120，位号那条不动也不影响。失败说明同一支手柄会读错死区。")
    void ownDeadzoneWins() {
        MapPrefs p = withStaleSlot();
        p.edit().putInt("dz@phys:hw:abc", 120).apply();
        Cfg c = new Cfg(p);
        assertEquals(120, c.deadzoneFor(0));
    }
}