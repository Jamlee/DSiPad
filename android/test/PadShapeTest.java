import com.jamlee.ds4ipad.core.PadShape;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 设备自报的轴位组合算不算一根摇杆。单元测试，规模 small。
 *
 * <p>A half pad and a full pad put their stick on different axis pairs, and a device that reports
 * one side of a pair only reports no stick at all. The family rules rely on this record, so the
 * three valid pairs and the half-axis rejections are pinned here without an InputDevice.
 */
@DisplayName("摇杆轴位判定")
@Epic("单元 · 纯计算（small）")
@Feature("手柄轴分配")
class PadShapeTest {

    private static PadShape empty() {
        return PadShape.of("p", 0, 0, PadShape.SRC_GAMEPAD | PadShape.SRC_JOYSTICK);
    }

    @Test
    @DisplayName("X/Y 成对算一根摇杆")
    @Description("前置：设备在 X 与 Y 上都报轴。期望：anyStick 为真。"
            + "失败说明最常见的左摇杆落点被判成无摇杆，整支手柄被拒收。")
    void stickOnXY() {
        PadShape s = empty();
        s.axisX = true;
        s.axisY = true;
        assertTrue(s.anyStick());
    }

    @Test
    @DisplayName("RX/RY 成对算一根摇杆")
    @Description("前置：设备在 RX 与 RY 上都报轴（内核惯用的右摇杆轴名）。期望：anyStick 为真。"
            + "失败说明沿用 RX/RY 命名的手柄右摇杆被判成没有摇杆。")
    void stickOnRXRy() {
        PadShape s = empty();
        s.axisRx = true;
        s.axisRy = true;
        assertTrue(s.anyStick());
    }

    @Test
    @DisplayName("RX/RZ 成对也算一根摇杆")
    @Description("前置：设备在 RX 与 RZ 上都报轴。期望：anyStick 为真。"
            + "失败说明这一混合落点被漏掉，手柄插上来不出现。")
    void stickOnRXRz() {
        PadShape s = empty();
        s.axisRx = true;
        s.axisRz = true;
        assertTrue(s.anyStick());
    }

    @Test
    @DisplayName("Z/RZ 成对算一根摇杆（右半 Joy-Con）")
    @Description("前置：Joy-Con (R) 没有 X/Y，摇杆落在 Z/RZ。期望：anyStick 为真。"
            + "失败说明右半手柄因没有 X 轴被整类拒收，两半合不成一对。")
    void stickOnZRz() {
        PadShape s = empty();
        s.axisZ = true;
        s.axisRz = true;
        assertTrue(s.anyStick());
    }

    @Test
    @DisplayName("只报一对里的一根轴不算摇杆")
    @Description("前置：分别只报 X、只报 RX、只报 Z，缺少搭档轴。期望：anyStick 全假。"
            + "失败说明单边轴被当成摇杆，耳机按键、扳机杆这类设备占掉一个位号。")
    void singleAxisIsNoStick() {
        PadShape onlyX = empty();
        onlyX.axisX = true;
        assertFalse(onlyX.anyStick());

        PadShape onlyRx = empty();
        onlyRx.axisRx = true;
        assertFalse(onlyRx.anyStick());

        PadShape onlyZ = empty();
        onlyZ.axisZ = true;
        assertFalse(onlyZ.anyStick());
    }

    @Test
    @DisplayName("右摇杆 X 认 RX 或 Z，都没有就没有")
    @Description("前置：分别只报 RX、只报 Z、两者都无。期望：rightStickX 在前两种为真、都无时为假。"
            + "失败说明右摇杆横向读数取错轴，右摇杆左右推不动。")
    void rightStickXReadsRxOrZ() {
        PadShape rx = empty();
        rx.axisRx = true;
        assertTrue(rx.rightStickX());

        PadShape z = empty();
        z.axisZ = true;
        assertTrue(z.rightStickX());

        PadShape none = empty();
        assertFalse(none.rightStickX());
    }
}
