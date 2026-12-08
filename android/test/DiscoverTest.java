import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jamlee.ds4ipad.core.Discover;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 扫描本来只会在真机上跑：发 254 个包、等 1.2 秒、把回包变成选项。
 *
 * 拆出「网段怎么算」「回包怎么读」「同一台回来两次怎么算」之后，这些不需要手机也能验，
 * 而真机上只剩发字节和等待两件事。
 */
@DisplayName("扫描局域网里的 iPad")
@Epic("BDD · 模块（medium）")
@Feature("扫描、连接、重设")
class DiscoverTest {

    @BeforeEach
    void labelTheEnd() {
        JvmSuite.label("安卓端（JVM，假通道）", getClass());
    }

    @Test
    @DisplayName("本机 192.168.31.44：扫的就是 192.168.31.1 到 254")
    @Description("前提：本机地址四段。期望：前缀 192.168.31.，最后一个点保留。")
    void 网段前缀() {
        assertEquals("192.168.31.", Discover.prefix("192.168.31.44"));
    }

    @Test
    @DisplayName("拿不到本机地址：不扫，让界面提示先连 Wi-Fi")
    @Description("前提：地址为 null 或空。期望：返回 null，调用方据此提示，而不是去扫 0.0.0.0。")
    void 没地址不扫() {
        assertNull(Discover.prefix(null));
        assertNull(Discover.prefix(""));
        assertNull(Discover.prefix("192.168.31"));
    }

    @Test
    @DisplayName("HERE 回包：取到设备名字")
    @Description("前提：回包是「HERE iPad · 12.5.8」。期望：名字正好是后半段。")
    void 解析名字() {
        assertEquals("iPad · 12.5.8", Discover.nameFromReply("HERE iPad · 12.5.8"));
    }

    @Test
    @DisplayName("HERE 后面什么都没有：名字算空，界面兜底写 iPad")
    @Description("前提：回包只有一个 HERE。期望：名字是空串，显示时兜底成 iPad，不留空行。")
    void 空名字兜底() {
        assertEquals("", Discover.nameFromReply("HERE"));
        assertEquals("iPad", Discover.label(""));
    }

    @Test
    @DisplayName("不是 HERE 的包不算：PONG、STATUS 都可能是邻居发来的")
    @Description("前提：回包是 PONG 0 或 STATUS。期望：返回 null，不进候选列表。"
            + "失败会怎样：路由器、别人的调试工具回一句什么，都会被当成一台 iPad。")
    void 别的包不算() {
        assertNull(Discover.nameFromReply("PONG 0"));
        assertNull(Discover.nameFromReply("STATUS"));
        assertNull(Discover.nameFromReply(null));
    }

    @Test
    @DisplayName("同一台回两次，只出现一条")
    @Description("前提：192.168.31.123 回了两次 HERE。期望：候选里只有一条，名字保留先到的那个。")
    void 同一台只算一次() {
        Discover.Found f = new Discover.Found();
        f.add("192.168.31.123", "iPad · 12.5.8");
        f.add("192.168.31.123", "别的名字");
        assertEquals(1, f.ips().size());
        assertEquals("iPad · 12.5.8", f.nameAt(0));
    }

    @Test
    @DisplayName("两台都回：按先到的顺序列两条")
    @Description("前提：A 先回、B 后回。期望：候选顺序是 A、B，名字各自对得上。")
    void 两台都收下() {
        Discover.Found f = new Discover.Found();
        f.add("192.168.31.10", "A");
        f.add("192.168.31.20", "B");
        assertEquals(2, f.ips().size());
        assertEquals("A", f.nameAt(0));
        assertEquals("B", f.nameAt(1));
    }

    @Test
    @DisplayName("谁都没回：候选是空的，界面提示「没有回应」")
    @Description("前提：一个包都没回来。期望：isEmpty 为真。")
    void 谁都没回就是空() {
        assertTrue(new Discover.Found().isEmpty());
    }

    @Test
    @DisplayName("半截的地址不能算网段")
    @Description("开机时 IPv4 可能还没拿到，空一段或带字母的地址一律算「没有网段」，界面据此提示先连 Wi-Fi，"
            + "不能拿 192.168. 这种半截网段去扫 254 个空地址。")
    void prefixRejectsIncompleteAddress() {
        assertNull(Discover.prefix(null));
        assertNull(Discover.prefix("192.168.31"));
        assertNull(Discover.prefix("192.168.31.1.5"));
        assertNull(Discover.prefix("192.168..1"));
        assertNull(Discover.prefix("192.168.a.1"));
        assertEquals("192.168.31.", Discover.prefix("192.168.31.176"));
    }

    @Test
    @DisplayName("回包的名字为空就写 iPad，重复回包只算一台")
    @Description("守华为手机上那个「选一台」的列表：同一台 iPad 对 254 个探针可能回好几次，名字可能先空后有。")
    void foundKeepsOnePerIpAndFillsBlankName() {
        assertEquals("iPad", Discover.label(null));
        assertEquals("iPad", Discover.label(""));
        assertEquals("iPad 12.5", Discover.label("iPad 12.5"));

        Discover.Found found = new Discover.Found();
        found.add(null, "x");
        found.add("", "x");
        assertTrue(found.isEmpty());
        found.add("192.168.31.123", null);
        found.add("192.168.31.123", "iPad");
        found.add("192.168.31.123", "iPad");
        assertEquals(1, found.ips().size());
        assertEquals("iPad", found.nameAt(0));
        found.add("192.168.31.9", "");
        assertEquals(2, found.ips().size());
        assertEquals("iPad", found.nameAt(1));
    }
    @Test
    @DisplayName("先回空名字、再回还是空名字，不能把名字写成 null")
    @Description("同一台 iPad 对不同探针回包，名字可能一直是空；此时保留空串，由 label() 兜底成 iPad，"
            + "不能把 null 存进去——界面拿 nameAt() 直接显示，null 会让列表里出现一行空白。")
    void repeatedBlankNameStaysBlank() {
        Discover.Found found = new Discover.Found();
        found.add("192.168.31.5", "");
        found.add("192.168.31.5", "");
        found.add("192.168.31.5", null);
        assertEquals(1, found.ips().size());
        assertEquals("iPad", found.nameAt(0));
    }
    @Test
    @DisplayName("同一台又回一条空名字，名字不变")
    @Description("探针每半秒一发，名字只在第一次回包里带一次；后面那些空名字的回包不能把已经拿到的名字抹掉。")
    void blankRepliesDoNotOverwrite() {
        Discover.Found found = new Discover.Found();
        found.add("192.168.31.7", "iPad 12.5");
        found.add("192.168.31.7", "");
        found.add("192.168.31.7", null);
        assertEquals("iPad 12.5", found.nameAt(0));
    }
}
