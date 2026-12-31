import com.jamlee.ds4ipad.core.PadAxes;
import com.jamlee.ds4ipad.core.PadKind;
import com.jamlee.ds4ipad.core.PadShape;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 哪根物理轴喂槽位的哪一路。单元测试，规模 small。
 *
 * 守的是「换一支手柄右摇杆就不动」「推左摇杆把右摇杆也带偏」这一类错。轴的名字由 Android 的
 * 键位布局决定（`Vendor_*.kl` 可以把内核轴改名），所以用例都按真实 kl 报出来的轴来写：
 * `test/golden/pad_codes.txt` 里 DS4、Xbox、Switch Pro 三家都是右摇杆 Z/RZ、扳机
 * LTRIGGER/RTRIGGER。
 */
@DisplayName("手柄轴分配")
@Epic("单元 · 纯计算（small）")
@Feature("手柄轴分配")
class PadAxesTest {

    @Test
    @DisplayName("DS4：右摇杆 Z/RZ，扳机 LTRIGGER/RTRIGGER")
    @Description("前置：一支按 Vendor_054c_Product_09cc.kl 报轴的 DS4。期望：rx 取 Z、ry 取 RZ、"
            + "l2/r2 取 LTRIGGER/RTRIGGER。失败说明右摇杆要么不动、要么跟着扳机走。")
    void ds4Axes() {
        PadShape s = PadShape.of("Wireless Controller", 0x054c, 0x09cc, PadShape.SRC_GAMEPAD);
        s.axisX = s.axisY = s.axisZ = s.axisRz = true;
        s.lTrigger = s.rTrigger = true;
        int[] p = PadAxes.plan(PadKind.Family.DS4, s);
        assertEquals(PadAxes.X, p[PadAxes.LX]);
        assertEquals(PadAxes.Y, p[PadAxes.LY]);
        assertEquals(PadAxes.Z, p[PadAxes.RX_C]);
        assertEquals(PadAxes.RZ, p[PadAxes.RY_C]);
        assertEquals(PadAxes.LT, p[PadAxes.L2]);
        assertEquals(PadAxes.RT, p[PadAxes.R2]);
    }

    @Test
    @DisplayName("DualSense：右摇杆 Z/RZ，扳机 LTRIGGER/RTRIGGER，通道与 DS4 相同")
    @Description("前置：按 Vendor_054c_Product_0ce6.kl 报轴的 DS5。期望：rx/ry 取 Z/RZ，"
            + "l2/r2 取 LTRIGGER/RTRIGGER。失败说明 DS5 被读错家族通道，右摇杆或扳机不动。")
    void ds5Axes() {
        PadShape s = PadShape.of("DualSense Wireless Controller", 0x054c, 0x0ce6, PadShape.SRC_GAMEPAD);
        s.axisX = s.axisY = s.axisZ = s.axisRz = true;
        s.lTrigger = s.rTrigger = true;
        int[] p = PadAxes.plan(PadKind.Family.DS5, s);
        assertEquals(PadAxes.Z, p[PadAxes.RX_C]);
        assertEquals(PadAxes.RZ, p[PadAxes.RY_C]);
        assertEquals(PadAxes.LT, p[PadAxes.L2]);
        assertEquals(PadAxes.RT, p[PadAxes.R2]);
    }

    @Test
    @DisplayName("Xbox：布局把内核 RX/RY 改名成 Z/RZ，读法与 DS4 相同")
    @Description("前置：一支按 Vendor_045e_Product_0b12.kl 报轴的 Xbox 手柄。期望：与 DS4 同一张分配。"
            + "失败说明代码按 Linux 惯例去读 RX/RY，而 Android 不报这根轴，右摇杆恒为 0。")
    void xboxAxes() {
        PadShape s = PadShape.of("Xbox Wireless Controller", 0x045e, 0x0b12, PadShape.SRC_GAMEPAD);
        s.axisX = s.axisY = s.axisZ = s.axisRz = true;
        s.lTrigger = s.rTrigger = true;
        int[] p = PadAxes.plan(PadKind.Family.XBOX, s);
        assertEquals(PadAxes.Z, p[PadAxes.RX_C]);
        assertEquals(PadAxes.RZ, p[PadAxes.RY_C]);
        assertEquals(PadAxes.LT, p[PadAxes.L2]);
        assertEquals(PadAxes.RT, p[PadAxes.R2]);
    }

    @Test
    @DisplayName("Switch Pro：右摇杆 Z/RZ，没有扳机轴（ZL/ZR 是按键）")
    @Description("前置：一支按 Vendor_057e_Product_2009.kl 报轴的手柄。期望：rx/ry 取 Z/RZ，"
            + "l2/r2 为 NONE。失败说明 ZL 被当成一根轴，而它其实是 key 0x138。")
    void switchProAxes() {
        PadShape s = PadShape.of("Pro Controller", 0x057e, 0x2009, PadShape.SRC_JOYSTICK);
        s.axisX = s.axisY = s.axisZ = s.axisRz = true;
        int[] p = PadAxes.plan(PadKind.Family.SWITCH_PRO, s);
        assertEquals(PadAxes.Z, p[PadAxes.RX_C]);
        assertEquals(PadAxes.RZ, p[PadAxes.RY_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.L2]);
        assertEquals(PadAxes.NONE, p[PadAxes.R2]);
    }

    @Test
    @DisplayName("Joy-Con L：只写左半，右半留空")
    @Description("前置：左 Joy-Con，只有 X/Y 一根摇杆。期望：lx/ly 有线，rx/ry 为 NONE，两端扳机都空。"
            + "失败说明左半只手柄会把右半清零，合并后右摇杆永远回中。")
    void joyconLeftAxes() {
        PadShape s = PadShape.of("Joy-Con (L)", 0x057e, 0x2006, PadShape.SRC_JOYSTICK);
        s.axisX = s.axisY = true;
        int[] p = PadAxes.plan(PadKind.Family.JOYCON_L, s);
        assertEquals(PadAxes.X, p[PadAxes.LX]);
        assertEquals(PadAxes.Y, p[PadAxes.LY]);
        assertEquals(PadAxes.NONE, p[PadAxes.RX_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.RY_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.L2]);
        assertEquals(PadAxes.NONE, p[PadAxes.R2]);
    }

    @Test
    @DisplayName("Joy-Con R：单摇杆报在 Z/RZ 也照样算右半")
    @Description("前置：右 Joy-Con 只有 Z/RZ 一根摇杆。期望：rx/ry 有线，lx/ly 为 NONE。"
            + "失败说明这根杆被当成左摇杆，合并后两只手柄的杆都往左边跑。")
    void joyconRightAxes() {
        PadShape s = PadShape.of("Joy-Con (R)", 0x057e, 0x2007, PadShape.SRC_JOYSTICK);
        s.axisZ = s.axisRz = true;
        int[] p = PadAxes.plan(PadKind.Family.JOYCON_R, s);
        assertEquals(PadAxes.NONE, p[PadAxes.LX]);
        assertEquals(PadAxes.NONE, p[PadAxes.LY]);
        assertEquals(PadAxes.Z, p[PadAxes.RX_C]);
        assertEquals(PadAxes.RZ, p[PadAxes.RY_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.L2]);
    }

    @Test
    @DisplayName("Joy-Con R 报在 X/Y 上也能挪到右半")
    @Description("前置：右 Joy-Con 的单摇杆被内核报成 X/Y。期望：rx/ry 仍然有线，lx/ly 为 NONE。"
            + "失败说明这种内核上右半只手柄完全不动。")
    void joyconRightOnLeftAxes() {
        PadShape s = PadShape.of("Joy-Con (R)", 0x057e, 0x2007, PadShape.SRC_JOYSTICK);
        s.axisX = s.axisY = true;
        int[] p = PadAxes.plan(PadKind.Family.JOYCON_R, s);
        assertEquals(PadAxes.X, p[PadAxes.RX_C]);
        assertEquals(PadAxes.Y, p[PadAxes.RY_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.LX]);
        assertEquals(PadAxes.NONE, p[PadAxes.LY]);
    }

    @Test
    @DisplayName("Joy-Con L 报在 Z/RZ 上也能挪到左半")
    @Description("前置：左 Joy-Con 的单摇杆被内核报成 Z/RZ。期望：lx/ly 仍然有线，rx/ry 为 NONE。"
            + "失败说明这种内核上左半只手柄完全不动。")
    void joyconLeftOnRightAxes() {
        PadShape s = PadShape.of("Joy-Con (L)", 0x057e, 0x2006, PadShape.SRC_JOYSTICK);
        s.axisZ = s.axisRz = true;
        int[] p = PadAxes.plan(PadKind.Family.JOYCON_L, s);
        assertEquals(PadAxes.Z, p[PadAxes.LX]);
        assertEquals(PadAxes.RZ, p[PadAxes.LY]);
        assertEquals(PadAxes.NONE, p[PadAxes.RX_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.RY_C]);
    }

    @Test
    @DisplayName("没有 kl 的通用手柄：右摇杆在 RX/RY")
    @Description("前置：一支布局没被改名的 HID 手柄，只报 X/Y 与 RX/RY。期望：rx/ry 取 RX/RY。"
            + "失败说明没列过表的手柄右摇杆读的是 Z/RZ，动了没反应。")
    void genericPrefersRx() {
        PadShape s = PadShape.of("BT Gamepad", 0, 0, PadShape.SRC_GAMEPAD);
        s.axisX = s.axisY = s.axisRx = s.axisRy = true;
        int[] p = PadAxes.plan(PadKind.Family.OTHER, s);
        assertEquals(PadAxes.RX, p[PadAxes.RX_C]);
        assertEquals(PadAxes.RY, p[PadAxes.RY_C]);
    }

    @Test
    @DisplayName("没报的轴不给值，不猜")
    @Description("前置：一支只报 X/Y 的设备。期望：rx/ry/l2/r2 全为 NONE。"
            + "失败说明代码去读设备根本没有的轴，读回来恒为 0，看起来像「摇杆坏了」。")
    void absentAxesNotGuessed() {
        PadShape s = PadShape.of("p", 0, 0, PadShape.SRC_GAMEPAD);
        s.axisX = s.axisY = true;
        int[] p = PadAxes.plan(PadKind.Family.OTHER, s);
        assertEquals(PadAxes.NONE, p[PadAxes.RX_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.RY_C]);
        assertEquals(PadAxes.NONE, p[PadAxes.L2]);
        assertEquals(PadAxes.NONE, p[PadAxes.R2]);
    }

    @Test
    @DisplayName("present 按设备报不报认已知轴，未知轴一律 false")
    @Description("前置：一支把八根已知轴都报出来的设备，再看一支什么轴都没报的设备。期望：八根已知轴在前一支上 true、"
            + "后一支上 false；未知轴号恒为 false。失败说明 present 把没报的轴当成有值，通道去重或跳过逻辑读到不存在的轴。")
    void presentReadsShapeKnownAxis() {
        PadShape all = PadShape.of("p", 0, 0, PadShape.SRC_GAMEPAD);
        all.axisX = all.axisY = all.axisZ = true;
        all.axisRx = all.axisRy = all.axisRz = true;
        all.lTrigger = all.rTrigger = true;
        assertTrue(PadAxes.present(all, PadAxes.X));
        assertTrue(PadAxes.present(all, PadAxes.Y));
        assertTrue(PadAxes.present(all, PadAxes.Z));
        assertTrue(PadAxes.present(all, PadAxes.RX));
        assertTrue(PadAxes.present(all, PadAxes.RY));
        assertTrue(PadAxes.present(all, PadAxes.RZ));
        assertTrue(PadAxes.present(all, PadAxes.LT));
        assertTrue(PadAxes.present(all, PadAxes.RT));

        PadShape empty = PadShape.of("p", 0, 0, PadShape.SRC_GAMEPAD);
        assertFalse(PadAxes.present(empty, PadAxes.X));
        assertFalse(PadAxes.present(empty, PadAxes.RT));
        assertFalse(PadAxes.present(empty, 99));
    }
}