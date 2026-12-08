import com.jamlee.ds4ipad.core.PadProto;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 9000 端口的文本协议。单元测试，规模 small：纯字符串处理。
 *
 * 守的是"iPad 那边等不到回包"这一类问题：端口号后面多一个空格、CRLF 没去掉、
 * 空包没回 STATUS —— 任何一条都会让 iPad 侧的白等到超时。
 */
@DisplayName("iPad 协议")
@Epic("单元 · 纯计算（small）")
@Feature("iPad 报文")
class PadProtoTest {

    @Test
    @DisplayName("PING 0 回 PONG 0")
    @Description("探针发 PING 0，端口号原样抄回。iPad 靠这个数字算逐端口延时。")
    void pingZero() {
        assertEquals("PONG 0", PadProto.reply("PING 0"), "端口号要原样抄回");
    }

    @Test
    @DisplayName("带 CRLF 的 PING 3 回 PONG 3")
    @Description("报文带 CRLF。必须去掉再抄，带进回包会让 iPad 解析失败。")
    void pingWithCrlf() {
        assertEquals("PONG 3", PadProto.reply("PING 3\r\n"), "CRLF 必须被去掉，不能抄进回包");
    }

    @Test
    @DisplayName("PING 后面两个空格也认")
    @Description("PING 后面多一个空格（手写探针常见）。仍要回 PONG 2，不能降级成 STATUS。")
    void pingWithDoubleSpace() {
        assertEquals("PONG 2", PadProto.reply("PING  2"), "多一个空格不该让回包变成 STATUS");
    }

    @Test
    @DisplayName("负数端口号原样抄")
    @Description("端口号 -1 是非法值，但这里「回什么」比「对不对」重要：照样抄回，iPad 才不会干等。")
    void pingNegative() {
        assertEquals("PONG -1", PadProto.reply("PING -1"), "非法端口号也一样抄回去，iPad 才认得");
    }

    @Test
    @DisplayName("非数字端口号原样抄")
    @Description("端口号是 0x1。协议不校验，只负责原样回。")
    void pingNonNumeric() {
        assertEquals("PONG 0x1", PadProto.reply("PING 0x1"), "不校验数字，只负责回");
    }

    @Test
    @DisplayName("裸 PING（老探针）回 STATUS")
    @Description("不带端口号的 PING 是老探针的写法，只回 STATUS。")
    void barePing() {
        assertEquals("STATUS", PadProto.reply("PING"), "不带端口号的探针只回 STATUS");
    }

    @Test
    @DisplayName("PING 加空格、没端口号，也是 STATUS")
    @Description("只有前缀、没有数字，按普通包处理，回 STATUS。")
    void pingTrailingSpace() {
        assertEquals("STATUS", PadProto.reply("PING "), "只有前缀没有数字时当普通包处理");
    }

    @Test
    @DisplayName("空串回 STATUS")
    @Description("空串也要回 STATUS：任何包都不能让 iPad 等到超时。")
    void emptyPacket() {
        assertEquals("STATUS", PadProto.reply(""), "空包也要回，不能让 iPad 干等");
    }

    @Test
    @DisplayName("null 回 STATUS")
    @Description("上层传了 null。不许抛异常，同样回 STATUS。")
    void nullPacket() {
        assertEquals("STATUS", PadProto.reply(null), "null 不许抛，回 STATUS");
    }

    @Test
    @DisplayName("STATUS 原样回 STATUS")
    @Description("STATUS 查询原样回 STATUS，表示在线。")
    void statusEcho() {
        assertEquals("STATUS", PadProto.reply("STATUS"), "查询状态回同样的字");
    }

    @Test
    @DisplayName("THEME 不回包")
    @Description("THEME 是单向通知（安卓告诉 iPad 换皮肤），不回包；回包会打乱 iPad 侧顺序。")
    void themeIsSilent() {
        assertNull(PadProto.reply("THEME ink"), "换皮肤是单向的，回包会打乱时序");
    }

    @Test
    @DisplayName("THEME 没有名字时回 STATUS")
    @Description("THEME 后面没名字。空名字会把主题重置掉，所以故意不认，回 STATUS。")
    void themeWithoutName() {
        assertEquals("STATUS", PadProto.reply("THEME "), "空名字会把主题重置掉，故意不认");
    }

    @Test
    @DisplayName("5000 字节的大包仍原样抄回")
    @Description("5000 字节的大包。回包必须是 PONG + 空格 + 原文，不能被截断。")
    void bigPacketIsNotTruncated() {
        String big = "PING " + new String(new char[5000]).replace('\0', 'a');
        String rep = PadProto.reply(big);
        assertEquals(5005, rep.length(), "回包长度应为 PONG + 空格 + 5000，实际 " + rep.length());
        assertTrue(rep.startsWith("PONG "), "大包也要以 PONG 开头");
    }

    @Test
    @DisplayName("取皮肤名")
    @Description("从 THEME 包里取出皮肤名 ink。")
    void themeName() {
        assertEquals("ink", PadProto.themeOf("THEME ink"), "THEME 后面就是皮肤名");
    }

    @Test
    @DisplayName("皮肤名两边的空白要去掉")
    @Description("包里前后带空白和多余空格，要清洗成 ink，否则找不到皮肤文件。")
    void themeNameTrimmed() {
        assertEquals("ink", PadProto.themeOf("  THEME   ink  "), "前导/尾随空白与多余空格都要吃掉");
    }

    @Test
    @DisplayName("非皮肤包取不到名字")
    @Description("PING 包取皮肤名必须得到 null，不能被误当成换肤。")
    void themeOfOtherPacket() {
        assertNull(PadProto.themeOf("PING 0"), "PING 包不应被当成换肤");
    }

    @Test
    @DisplayName("null 取皮肤名返回 null")
    @Description("null 输入取皮肤名返回 null，不抛异常。")
    void themeOfNull() {
        assertNull(PadProto.themeOf(null), "null 不许抛");
    }
    @Test
    @DisplayName("只写了 PING 没带端口号，回 STATUS 不回 PONG")
    @Description("PONG 要带回原端口号，少一个数字就填不进 dsipadd 的 sscanf 里。"
            + "带不出端口号的 PING 就当普通探针，回一句 STATUS。")
    void pingWithoutPortFallsBackToStatus() {
        assertEquals(PadProto.STATUS, PadProto.reply("PING"));
        assertEquals(PadProto.STATUS, PadProto.reply("PING "));
        assertEquals(PadProto.PONG + "9001", PadProto.reply("PING 9001"));
        assertNull(PadProto.reply("THEME \u8d64\u971e"));
    }
}
