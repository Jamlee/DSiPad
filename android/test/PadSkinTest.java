import com.jamlee.ds4ipad.PadSkin;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 面键叫法按手柄品牌切换。单元测试，规模 small。
 *
 * 守的是「安卓主卡把 Xbox 手柄画成 △○✕□」那一类错：位置是对的，叫法是错的，
 * 拿着 Xbox 手柄的人在图上找不到自己的键。
 */
@DisplayName("面键符号")
@Epic("单元 · 纯计算（small）")
@Feature("面键符号")
class PadSkinTest {

    @Test
    @DisplayName("Xbox 名字识别：xbox / x-box / xinput，大小写都算")
    @Description("手柄报上来的名字不统一，Xbox Wireless Controller、XBOX 360、xinput 都是 Xbox，虚拟手柄不是。")
    void xboxNames() {
        assertTrue(PadSkin.isXbox("Xbox Wireless Controller"), "Xbox 开头应识别");
        assertTrue(PadSkin.isXbox("XBOX 360 Controller"), "全大写也应识别");
        assertTrue(PadSkin.isXbox("X-Box Gamepad"), "带连字符也应识别");
        assertTrue(PadSkin.isXbox("Xinput Pad 1"), "xinput 也应识别");
        assertFalse(PadSkin.isXbox("Wireless Controller"), "DS4 不是 Xbox");
        assertFalse(PadSkin.isXbox("屏幕手柄"), "屏幕手柄不是 Xbox");
        assertFalse(PadSkin.isXbox(null), "名字为空不能崩，也不算 Xbox");
    }

    @Test
    @DisplayName("框图四颗面键：上 右 下 左")
    @Description("框图按 上 右 下 左 画。DS4 是 △ ○ ✕ □，Xbox 是 Y B A X —— 位置一一对应，只换叫法。")
    void marksOrder() {
        assertArrayEquals(new String[]{"△", "○", "✕", "□"}, PadSkin.marks("Wireless Controller"),
                "DS4 的上 右 下 左 应为 △ ○ ✕ □");
        assertArrayEquals(new String[]{"Y", "B", "A", "X"}, PadSkin.marks("Xbox Wireless Controller"),
                "Xbox 的上 右 下 左 应为 Y B A X");
    }

    @Test
    @DisplayName("十二位叫法：Xbox 换 LB/RB/LT/RT/LSB/RSB/MENU/VIEW")
    @Description("映射页按品牌显示整套叫法。DS4 仍是 L1 R1 L2 R2 L3 R3 START SELECT，Xbox 换成 LB RB LT RT LSB RSB MENU VIEW；位序不变，只换印字。")
    void allLabels() {
        assertArrayEquals(
                new String[]{"✕", "○", "△", "□", "L1", "R1", "L2", "R2", "L3", "R3", "START", "SELECT"},
                PadSkin.all("Wireless Controller"), "DS4 标签保持原样");
        assertArrayEquals(
                new String[]{"A", "B", "Y", "X", "LB", "RB", "LT", "RT", "LSB", "RSB", "MENU", "VIEW"},
                PadSkin.all("Xbox Wireless Controller"), "Xbox 标签换成双套叫法");
    }

    @Test
    @DisplayName("位图顺序与框图顺序不能混")
    @Description("协议位图是 bit0..3 = 下 右 上 左，框图画的是 上 右 下 左，两者要能对上同一颗键。")
    void marksMatchFace() {
        String[] f = PadSkin.face("Xbox Wireless Controller");
        String[] m = PadSkin.marks("Xbox Wireless Controller");
        assertArrayEquals(new String[]{f[2], f[1], f[0], f[3]}, m,
                "marks 必须是 face 的 上(2) 右(1) 下(0) 左(3)");
    }
}
