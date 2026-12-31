import com.jamlee.ds4ipad.core.PadState;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 手机发给 iPad 的那一行状态正文。单元测试，规模 small。
 *
 * 这行字以前是 PadBus.send 里现拼的，只有插着手柄、iPad 在线、总线线程跑着才写得出一个字符；
 * 现在它是纯函数，可以对着一个字符串断言。守的是「iPad 上看到的按键是不是手机按下的那些」。
 */
@Epic("发送行为")
@Feature("状态帧正文")
public class PadStateTest {

    @Test
    @DisplayName("什么都没按：按键位 0，摇杆全 0，十字居中")
    @Description("前置：手全松开。期望：一行 9 段，0 0.000 0.000 0.000 0.000 0.000 0.000 0 0。"
            + "失败说明空手的帧不是空的，iPad 上会看到自己动的摇杆。")
    void idle() {
        assertEquals("0 0.000 0.000 0.000 0.000 0.000 0.000 0 0",
                PadState.of(0, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0));
    }

    @Test
    @DisplayName("摇杆推到底与推到一半：1 和 -0.5 都要写成三位")
    @Description("前置：左摇杆右上各推一档。期望：1 -> 1.000，-0.5 -> -0.500，0.25 -> 0.250。"
            + "失败说明位数不对，iPad 那头按小数点切段会切歪，整帧被丢。")
    void stickFormat() {
        assertEquals("1.000", PadState.fixed3(1f));
        assertEquals("-0.500", PadState.fixed3(-0.5f));
        assertEquals("0.250", PadState.fixed3(0.25f));
        assertEquals("-1.000", PadState.fixed3(-1f));
    }

    @Test
    @DisplayName("小数四舍五入到三位，不出现 1.9999 这种第四位")
    @Description("前置：给一个除不尽的浮点值。期望：1.9999 舍成 2.000，0.0004 舍成 0.000。"
            + "失败说明定点的进位没做，长摇杆慢慢推会出现 0.999 抖一下。")
    void fixedRounding() {
        assertEquals("2.000", PadState.fixed3(1.9999f));
        assertEquals("0.000", PadState.fixed3(0.0004f));
        assertEquals("-0.001", PadState.fixed3(-0.0006f));
    }

    @Test
    @DisplayName("肩键/扳机位（4..7）随帧发出：注入的 RA / PPSSPP 要读到 L/R")
    @Description("前置：按键位写成 0xFF（连肩键/扳机位一起按）。期望：高四位原样进包，首段是 ff。"
            + "失败说明肩键被抹掉，PPSSPP 里 PSP L/R 永远收不到按下。")
    void comboBitsSent() {
        assertEquals("ff 0.000 0.000 0.000 0.000 0.000 0.000 0 0",
                PadState.of(0xFF, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0));
        assertTrue(
                PadState.of(0xF0, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0).startsWith("f"),
                "只按肩键也要发出按键");
    }

    @Test
    @DisplayName("十字键八向：负值原样写，不用补零")
    @Description("前置：十字按左上。期望：最后两段是 -1 -1。失败说明方向被取绝对值，"
            + "游戏里往左走变成往右走。")
    void hatNegative() {
        assertEquals("0 0.000 0.000 0.000 0.000 0.000 0.000 -1 -1",
                PadState.of(0, 0f, 0f, 0f, 0f, 0f, 0f, -1, -1));
    }

    @Test
    @DisplayName("七段全给：6 个浮点 + 按键位 + 十字，一共 9 段")
    @Description("前置：按键位 1，各轴都给非零值。期望：切开空白正好 9 段，第 1 段是按键位、"
            + "第 8/9 段是十字。失败说明段数变了，iPad 的解析器按下标取值会整体错位。")
    void fieldCount() {
        String s = PadState.of(0x1, 0.5f, -0.5f, 0.25f, -0.25f, 1f, 0f, 1, 0);
        String[] f = s.split(" ");
        assertEquals(9, f.length, "段数不是 9：" + s);
        assertEquals("1", f[0]);
        assertEquals("1", f[7]);
        assertEquals("0", f[8]);
    }

    @Test
    @DisplayName("没名字的手柄也要报个名字，稳定 id 是名字加稳定键")
    @Description("前置：手柄没报名字。期望：label 退回 Pad，stableId 是 Pad#稳定键。"
            + "失败说明 iPad 上那张卡没标题，或者重连一次就重建一张新卡。")
    void nameAndId() {
        assertEquals("Pad", PadState.label(null));
        assertEquals("Pad", PadState.label(""));
        assertEquals("Wireless Controller", PadState.label("Wireless Controller"));
        assertEquals("Pad#hw:a718", PadState.stableId(null, "hw:a718"));
        assertEquals("Pad A#hw:ff", PadState.stableId("Pad A", "hw:ff"));
        assertEquals("Pad A#?", PadState.stableId("Pad A", ""), "没有稳定键也要有个非空 id");
        assertEquals("Pad A#?", PadState.stableId("Pad A", null), "稳定键为 null 同样退回 ?，不能空串");
        assertEquals("Pad#?", PadState.stableId(null, null), "名字与稳定键都缺时也要给非空 id");
    }
}
