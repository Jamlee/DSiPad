import android.view.KeyEvent;

import com.jamlee.ds4ipad.core.KeyBits;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 按键在位图里的位序。单元测试，规模 small。
 *
 * 位序错一位，游戏里就是"按○出△" —— 这是最难从日志里看出来的那种 bug，
 * 所以每一个键都单独写一条，别合成一条循环断言。
 */
@DisplayName("按键位图")
@Epic("单元 · 纯计算（small）")
@Feature("按键位图")
class KeyBitsTest {

    /* ---------------- 12 个进位图的键 ---------------- */

    @Test
    @DisplayName("A ✕ 在第 0 位")
    @Description("DS4 的 ✕ 是 Android 的 KEYCODE_BUTTON_A，报文 bit0。位序错一位，游戏里就是按○出△。")
    void buttonA() {
        assertEquals(0, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_A), "✕ 必须是 bit0");
    }

    @Test
    @DisplayName("B ○ 在第 1 位")
    @Description("○ 是 bit1。")
    void buttonB() {
        assertEquals(1, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_B), "○ 必须是 bit1");
    }

    @Test
    @DisplayName("Y △ 在第 2 位")
    @Description("△ 是 bit2。")
    void buttonY() {
        assertEquals(2, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_Y), "△ 必须是 bit2");
    }

    @Test
    @DisplayName("X □ 在第 3 位")
    @Description("□ 是 bit3。")
    void buttonX() {
        assertEquals(3, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_X), "□ 必须是 bit3");
    }

    @Test
    @DisplayName("L1 在第 4 位")
    @Description("L1 是 bit4，也是连招的触发键。")
    void buttonL1() {
        assertEquals(4, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_L1), "L1 必须是 bit4");
    }

    @Test
    @DisplayName("R1 在第 5 位")
    @Description("R1 是 bit5，按住时连招左右镜像。")
    void buttonR1() {
        assertEquals(5, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_R1), "R1 必须是 bit5");
    }

    @Test
    @DisplayName("L2 在第 6 位")
    @Description("L2 是 bit6。")
    void buttonL2() {
        assertEquals(6, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_L2), "L2 必须是 bit6");
    }

    @Test
    @DisplayName("R2 在第 7 位")
    @Description("R2 是 bit7。")
    void buttonR2() {
        assertEquals(7, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_R2), "R2 必须是 bit7");
    }

    @Test
    @DisplayName("左摇杆按下在第 8 位")
    @Description("左摇杆按下（L3）是 bit8。")
    void buttonThumbL() {
        assertEquals(8, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_THUMBL), "L3 必须是 bit8");
    }

    @Test
    @DisplayName("右摇杆按下在第 9 位")
    @Description("右摇杆按下（R3）是 bit9。")
    void buttonThumbR() {
        assertEquals(9, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_THUMBR), "R3 必须是 bit9");
    }

    @Test
    @DisplayName("START 在第 10 位")
    @Description("START 是 bit10。")
    void buttonStart() {
        assertEquals(10, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_START), "START 必须是 bit10");
    }

    @Test
    @DisplayName("SELECT 在第 11 位")
    @Description("SELECT 是 bit11。")
    void buttonSelect() {
        assertEquals(11, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_SELECT), "SELECT 必须是 bit11");
    }

    @Test
    @DisplayName("BACK 也当 SELECT 报在第 11 位")
    @Description("前提：一只把手柄上的 Back 键报成 KEYCODE_BACK 的手柄。期望：bit11，与 SELECT 同一位。失败会怎样：这类手柄的 SEL 键在卡片上永远不亮，iPad 上这个键也按不动。")
    void buttonBackAsSelect() {
        assertEquals(11, KeyBits.bitOf(KeyEvent.KEYCODE_BACK), "BACK 必须与 SELECT 同位 bit11");
    }

    /* ---------------- 不进位图的键 ---------------- */

    @Test
    @DisplayName("PS 键不进位图")
    @Description("PS / Xbox 的 MODE 键只负责拉起 RetroArch，不进手柄位图；返回 -1 表示不上报。")
    void buttonMode() {
        assertEquals(-1, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_MODE), "PS 键不参与位图");
    }

    @Test
    @DisplayName("方向键不进位图")
    @Description("十字键走 hat 两个轴，不占位图位；返回 -1，免得被当成某个面键。")
    void dpadUp() {
        assertEquals(-1, KeyBits.bitOf(KeyEvent.KEYCODE_DPAD_UP), "方向键走 hat，不走位图");
    }

    @Test
    @DisplayName("未知键码返回 -1")
    @Description("不认识的键码必须返回 -1，绝不能回落成 bit0 —— 那会变成「随便按个键就出 ✕」。")
    void unknownCode() {
        assertEquals(-1, KeyBits.bitOf(12345), "不认识的键码不许当成 bit0");
    }

    @Test
    @DisplayName("C 键不进位图")
    @Description("DS4 协议只有 12 位，KEYCODE_BUTTON_C 没有对应位。期望 -1，免得它挤掉某个真键的位置。")
    void buttonC() {
        assertEquals(-1, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_C), "C 没有对应位，应返回 -1");
    }

    @Test
    @DisplayName("Z 键不进位图")
    @Description("同上，KEYCODE_BUTTON_Z 也不进位图。期望 -1。失败会怎样：多出来的面键被当成某个真键，按一下出两下。")
    void buttonZ() {
        assertEquals(-1, KeyBits.bitOf(KeyEvent.KEYCODE_BUTTON_Z), "Z 没有对应位，应返回 -1");
    }

    /* ---------------- 方向键 → hat ---------------- */

    @Test
    @DisplayName("左方向键 hatX 为 -1")
    @Description("左方向键在横轴上给 -1。")
    void hatLeft() {
        assertEquals(-1, KeyBits.hatX(KeyEvent.KEYCODE_DPAD_LEFT), "左在横轴上是 -1");
    }

    @Test
    @DisplayName("下方向键 hatY 为 1")
    @Description("下方向键在纵轴上给 +1（约定 y 正为下）。")
    void hatDown() {
        assertEquals(1, KeyBits.hatY(KeyEvent.KEYCODE_DPAD_DOWN), "下在纵轴上是 +1（y 正为下）");
    }

    @Test
    @DisplayName("上方向键不产生横向偏移")
    @Description("上方向键不产生横轴分量，否则角色会斜着走。")
    void hatUpHasNoX() {
        assertEquals(0, KeyBits.hatX(KeyEvent.KEYCODE_DPAD_UP), "上下键不该带横轴");
    }

    @Test
    @DisplayName("右方向键不产生纵向偏移")
    @Description("右方向键不产生纵轴分量。")
    void hatRightHasNoY() {
        assertEquals(0, KeyBits.hatY(KeyEvent.KEYCODE_DPAD_RIGHT), "左右键不该带纵轴");
    }

    @Test
    @DisplayName("右方向键 hatX 为 1")
    @Description("右方向键在横轴上给 +1，和左的 -1 对称。失败会怎样：十字键只剩半边能用。")
    void hatRight() {
        assertEquals(1, KeyBits.hatX(KeyEvent.KEYCODE_DPAD_RIGHT), "右在横轴上是 +1");
    }

    @Test
    @DisplayName("上方向键 hatY 为 -1")
    @Description("上方向键在纵轴上给 -1（约定 y 负为上）。失败会怎样：上下颠倒，角色按下往上走。")
    void hatUp() {
        assertEquals(-1, KeyBits.hatY(KeyEvent.KEYCODE_DPAD_UP), "上在纵轴上是 -1（y 负为上）");
    }

    @Test
    @DisplayName("不是方向键时两轴都给 0")
    @Description("面键不该暗中推动 HAT。✕ 在两个轴上都必须返回 0，否则按攻击键时角色会同时迈一步。")
    void faceButtonHasNoHat() {
        assertEquals(0, KeyBits.hatX(KeyEvent.KEYCODE_BUTTON_A), "✕ 不该带动横轴");
        assertEquals(0, KeyBits.hatY(KeyEvent.KEYCODE_BUTTON_A), "✕ 不该带动纵轴");
    }
}
