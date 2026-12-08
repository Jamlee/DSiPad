import com.jamlee.ds4ipad.core.MacroWire;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 连招帧表的线格式。单元测试，规模 small：只拼字符串，不发包。
 *
 * 报文是 iPad 唯一的输入来源：这里多一个空格、少一个分号、位图写成十进制，
 * iPad 那边整条招式就散了，而安卓这一侧不会报任何错。所以字段顺序、
 * 分隔符、十六进制写法都要逐条钉住。
 */
@DisplayName("连招报文")
@Epic("单元 · 纯计算（small）")
@Feature("连招")
class MacroWireTest {

    @Test
    @DisplayName("一帧的报文：前缀 + 端口 + 四元组")
    @Description("前提：端口 0，一帧「右 70ms，按 ✕」。期望：MTRIG 0 1,0,1,70。"
            + "失败会怎样：前缀或空格错一个字符，iPad 侧把它当普通包丢掉，按键像没反应。")
    void singleFrame() {
        int[][] frames = { { 1, 0, 1, 70 } };
        assertEquals("MTRIG 0 1,0,1,70", MacroWire.packet(0, frames, false));
    }

    @Test
    @DisplayName("端口号原样写进报文")
    @Description("前提：端口 3。期望：报文头是 MTRIG 3。失败会怎样：招式打到别人的槽位上，P4 的连招跑到 P1 去。")
    void portIsEchoed() {
        int[][] frames = { { 0, 0, 0, 17 } };
        assertEquals("MTRIG 3 0,0,0,17", MacroWire.packet(3, frames, false));
    }

    @Test
    @DisplayName("多帧用分号连，末尾不带分号")
    @Description("前提：两帧。期望：中间一个分号，结尾干净。失败会怎样：末尾多一个分号会让 iPad 多解析出一个空帧，收招多停一拍。")
    void framesAreSemicolonSeparated() {
        int[][] frames = { { 1, 0, 0, 70 }, { 0, 1, 0, 70 } };
        String p = MacroWire.packet(0, frames, false);
        assertEquals("MTRIG 0 1,0,0,70;0,1,0,70", p);
        assertTrue(p.endsWith("70"), "报文不该以分号收尾");
    }

    @Test
    @DisplayName("按键位是十六进制，字母小写")
    @Description("前提：一帧同时按着 ✕○△□（bits=0x1ff=511）。期望：写成 1ff，不是 511，也不是 1FF。"
            + "失败会怎样：iPad 按十六进制读，十进制会被读成一个完全不相干的按键组合。")
    void bitsAreLowercaseHex() {
        int[][] frames = { { 0, 0, 0x1ff, 17 } };
        assertEquals("MTRIG 0 0,0,1ff,17", MacroWire.packet(0, frames, false));
    }

    @Test
    @DisplayName("镜像翻横轴，纵轴与按键不动")
    @Description("前提：一帧「左上 + L1」，flip=true。期望：x 从 -1 变 1，y 仍是 1，bits 仍是 5。"
            + "失败会怎样：按住 R1 时上下也翻，跳攻变成下蹲。")
    void flipNegatesXOnly() {
        int[][] frames = { { -1, 1, 5, 70 } };
        assertEquals("MTRIG 0 1,1,5,70", MacroWire.packet(0, frames, true));
    }

    @Test
    @DisplayName("镜像时 x=0 仍是 0，不写出 -0")
    @Description("前提：一帧只有纵向分量，flip=true。期望：x 写 0。失败会怎样：写出 -0 后 iPad 的解析器不认这个数字。")
    void flipKeepsZeroClean() {
        int[][] frames = { { 0, -1, 2, 70 } };
        assertEquals("MTRIG 0 0,-1,2,70", MacroWire.packet(0, frames, true));
    }

    @Test
    @DisplayName("空表返回 null，调用方据此不发包")
    @Description("前提：null 帧表、空帧表。期望：两种都返回 null。失败会怎样：发一张空表过去会清掉 iPad 正在播的连招。")
    void nothingToSendYieldsNull() {
        assertNull(MacroWire.packet(0, null, false), "null 帧表不该产生报文");
        assertNull(MacroWire.packet(0, new int[0][], false), "空帧表不该产生报文");
    }
}