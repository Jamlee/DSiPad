import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jamlee.ds4ipad.core.Binding;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 「这台手机认的是哪台 iPad」这件事本身，脱开界面验证。
 *
 * 过去这段在 MainActivity 的点击回调里，能测的只有「点得动」；真正会出事的是状态本身：
 * 名字清了地址没清，包就继续往旧 iPad 走。
 */
@DisplayName("认下哪台 iPad")
@Epic("BDD · 模块（medium）")
@Feature("扫描、连接、重设")
class BindingTest {

    @BeforeEach
    void labelTheEnd() {
        JvmSuite.label("安卓端（JVM，假通道）", getClass());
    }

    @Test
    @DisplayName("刚装完没认过任何一台，不许发")
    @Description("前提：没有名字也没有地址。期望：未绑定，发包目标为空。"
            + "失败会怎样：刚装完就朝空地址发包，或朝上次残留的地址发包。")
    void 没认过就是未绑定() {
        Binding b = Binding.none();
        assertFalse(b.bound());
        assertNull(b.target());
    }

    @Test
    @DisplayName("扫描里选中一台，名字和地址一起记住")
    @Description("前提：扫描返回 192.168.31.123，名字是「iPad · 12.5.8」。期望：已绑定，目标就是它。")
    void 扫描选中就绑定() {
        Binding b = Binding.none().choose("192.168.31.123", "iPad · 12.5.8");
        assertTrue(b.bound());
        assertEquals("192.168.31.123", b.target());
        assertEquals("iPad · 12.5.8", b.name());
    }

    @Test
    @DisplayName("手填地址但 WHOAMI 没回话：不算连上")
    @Description("前提：地址填了，对方没回名字。期望：仍是未绑定。"
            + "失败会怎样：填错一个数字就把手柄数据全发到别人机器上。")
    void 手填没应答不算绑定() {
        Binding b = Binding.none().manual("192.168.31.99", 9000, null);
        assertFalse(b.bound());
        assertNull(b.target());
    }

    @Test
    @DisplayName("手填并且 WHOAMI 回了名字：绑定成立")
    @Description("前提：地址 192.168.31.99、端口 9001、回包名字「书房 iPad」。期望：已绑定，端口照填的走。")
    void 手填有应答就绑定() {
        Binding b = Binding.none().manual("192.168.31.99", 9001, "书房 iPad");
        assertTrue(b.bound());
        assertEquals("192.168.31.99", b.target());
        assertEquals(9001, b.port());
    }

    @Test
    @DisplayName("重设之后，名字和地址全都清掉")
    @Description("前提：已经绑着一台。期望：重设后未绑定、目标为空。"
            + "失败会怎样：只清名字不清地址，闸门以为还指着旧 IP，重设完还在发。")
    void 重设清干净() {
        Binding b = Binding.none().choose("192.168.31.123", "iPad").reset();
        assertFalse(b.bound());
        assertNull(b.target());
        assertEquals("", b.name());
    }

    @Test
    @DisplayName("重设之后重新选一台，目标换成新的那台")
    @Description("前提：绑过 A，重设，再选 B。期望：目标是 B，A 的名字不留。")
    void 重设后再选换人() {
        Binding b = Binding.none().choose("192.168.31.10", "A")
                .reset().choose("192.168.31.20", "B");
        assertTrue(b.bound());
        assertEquals("192.168.31.20", b.target());
        assertEquals("B", b.name());
    }

    @Test
    @DisplayName("没给名字、没给地址都算未绑定，不能发包")
    @Description("字符串 null 不能演变成字面串 \"null\" 变成一个看起来合法的地址；"
            + "名字与地址少任一个，闸门就要关着，一个包都不发。")
    void nullsAreNotABinding() {
        assertFalse(Binding.of(null, null, 9000).bound());
        assertFalse(Binding.of("iPad", null, 9000).bound());
        assertFalse(Binding.of(null, "192.168.31.123", 9000).bound());
        assertEquals("", Binding.of(null, "192.168.31.1", 9000).name());
        assertEquals("192.168.31.1", Binding.of("iPad", "192.168.31.1", 9000).target());
    }

    @Test
    @DisplayName("手填地址后对面没回名字，就不算绑定")
    @Description("喝一句 WHOAMI 没人应答说明地址不对或对面没跑；这时把它当绑定会让界面显示「已连」而实际上没人接。")
    void manualWithoutReplyKeepsPrevious() {
        Binding before = Binding.none();
        assertSame(before, before.manual("192.168.31.123", 9000, null));
        assertSame(before, before.manual("192.168.31.123", 9000, ""));
        Binding after = before.manual("192.168.31.123", 9000, "iPad");
        assertTrue(after.bound());
        assertEquals("iPad", after.name());
        assertEquals(9000, after.port());
    }
}
