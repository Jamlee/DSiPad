import com.jamlee.ds4ipad.core.Stick8;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 摇杆 → 8 方向。单元测试，规模 small：纯计算，不碰 IO、不碰设备。
 *
 * 守的是历史上真实复活过的两类问题：
 *   1. DS4 老化后静止漂 0.1~0.3，被当成"一直往左推"；
 *   2. 22.5° 边界上直向与对角的判定。
 *
 * 期望/实际都写进断言的失败信息里 —— 只写 ok 看不出这条到底验了什么。
 */
@DisplayName("摇杆八方向")
@Epic("单元 · 纯计算（small）")
@Feature("摇杆")
class Stick8Test {

    /** 推一次，断言两个轴。 */
    private static void assertMap(float x, float y, float wantX, float wantY) {
        float[] out = new float[2];
        Stick8.map(x, y, out);
        String at = "输入(" + x + "," + y + ")";
        assertEquals(wantX, out[0], 1e-6f, at + " 横轴");
        assertEquals(wantY, out[1], 1e-6f, at + " 纵轴");
    }

    /* ---------------- 死区 ---------------- */

    @Test
    @DisplayName("停在原点不输出方向")
    @Description("摇杆没被碰，输入 (0,0)。八方向映射必须输出 (0,0)：松手时只要残留一点方向，角色就会自己走。")
    void originIsNeutral() {
        assertMap(0f, 0f, 0f, 0f);
    }

    @Test
    @DisplayName("轻推 0.30 不算推")
    @Description("手指轻搭，输入 0.30，小于死区 0.35。必须输出 0，轻微的接触抖动不该让角色动。")
    void lightPushIsIgnored() {
        assertMap(0.30f, 0f, 0f, 0f);
    }

    @Test
    @DisplayName("死区内侧 0.34 仍是中性")
    @Description("0.34 差一点到死区边界。仍算中性，说明死区判据是「大于 0.35」，不是「大于等于」。")
    void insideDeadZoneIsNeutral() {
        assertMap(0.34f, 0f, 0f, 0f);
    }

    @Test
    @DisplayName("死区外侧 0.36 推出右")
    @Description("0.36 刚过死区。应立刻给出纯右 (1,0)，不用等推满。")
    void justOutsideDeadZoneIsRight() {
        assertMap(0.36f, 0f, 1f, 0f);
    }

    @Test
    @DisplayName("老化漂移 (0.12,-0.28) 不许变成方向")
    @Description("老摇杆静止时残留 (0.12,-0.28)，合力约 0.30 还在死区内。不加补偿、不做归零，也不该出方向。")
    void driftDoesNotSteer() {
        assertMap(0.12f, -0.28f, 0f, 0f);
    }

    /* ---------------- 四个正方向（y 负为上） ---------------- */

    @Test
    @DisplayName("左")
    @Description("(-0.36,0) 推出左，单轴就给满：(-1,0)。")
    void left() {
        assertMap(-0.36f, 0f, -1f, 0f);
    }

    @Test
    @DisplayName("上（y 负）")
    @Description("(0,-0.36) 推出上。约定 y 为负是上，输出 (0,-1)。")
    void up() {
        assertMap(0f, -0.36f, 0f, -1f);
    }

    @Test
    @DisplayName("下（y 正）")
    @Description("(0,0.36) 推出下，输出 (0,1)。")
    void down() {
        assertMap(0f, 0.36f, 0f, 1f);
    }

    /* ---------------- 22.5° 边界 ---------------- */

    @Test
    @DisplayName("偏 22.6° 仍算直向")
    @Description("输入 (1.00,0.40)，角度约 21.8°，没到 22.5° 分界。仍判「直右」，只出横轴。")
    void justUnderDiagonalIsStraight() {
        assertMap(1.00f, 0.40f, 1f, 0f);
    }

    @Test
    @DisplayName("过了 22.5° 算对角")
    @Description("输入 (1.00,0.44)，角度约 23.7°，过了 22.5° 分界。判「右上」，两轴都出。")
    void pastDiagonalBecomesCorner() {
        assertMap(1.00f, 0.44f, 1f, 1f);
    }

    @Test
    @DisplayName("纵向的 22.5° 边界与横向对称")
    @Description("输入 (0.40,1.00)，角度约 21.8°。必须判「直下」只出纵轴。"
            + "失败会怎样：分界只按横轴写，纵向会一路判成对角，角色走不出直线。")
    void verticalBoundaryIsSymmetric() {
        assertMap(0.40f, 1.00f, 0f, 1f);
    }

    @Test
    @DisplayName("纵向过了分界算对角")
    @Description("输入 (0.44,1.00)，角度约 23.7°。判「右下」，两轴都出。和横轴那条一起，说明分界是同一个角。")
    void verticalPastBoundaryIsDiagonal() {
        assertMap(0.44f, 1.00f, 1f, 1f);
    }

    /* ---------------- 对角与夹紧 ---------------- */

    @Test
    @DisplayName("右上")
    @Description("(0.8,-0.8) 正 45°。输出 (1,-1)：两轴都给满，不按比例缩小。")
    void upRight() {
        assertMap(0.8f, -0.8f, 1f, -1f);
    }

    @Test
    @DisplayName("左下（y 正为下）")
    @Description("(-0.5,0.5) 左下 45°，输出 (-1,1)。")
    void downLeft() {
        assertMap(-0.5f, 0.5f, -1f, 1f);
    }

    @Test
    @DisplayName("左上")
    @Description("(-0.5,-0.5) 左上 45°，输出 (-1,-1)。四个斜角里最后一个，少一个就说明符号只处理了一半。")
    void upLeft() {
        assertMap(-0.5f, -0.5f, -1f, -1f);
    }

    @Test
    @DisplayName("超范围 (2.0,-0.5) 夹到 1")
    @Description("输入 2.0，超量程（个别驱动会给超范围值）。先夹到 1 再判方向，2.0 不能直接进报文。")
    void clampHorizontal() {
        assertMap(2.0f, -0.5f, 1f, -1f);
    }

    @Test
    @DisplayName("超范围 (0,2.0) 夹到 1")
    @Description("(0,2.0) 纵轴超量程，同样夹到 1。")
    void clampVertical() {
        assertMap(0f, 2.0f, 0f, 1f);
    }

    @Test
    @DisplayName("输出数组被复用也要整组覆盖")
    @Description("热路径复用同一个输出数组，事先塞满 5。输入 (0,0) 时两格都必须被写成 0，不能留着上一次的值。")
    void reusedArrayIsFullyOverwritten() {
        float[] out = { 5f, 5f };
        Stick8.map(0f, 0f, out);
        assertEquals(0f, out[0], 1e-6f, "横轴应被清成 0，不能留着上一次的 5");
        assertEquals(0f, out[1], 1e-6f, "纵轴应被清成 0，不能留着上一次的 5");
    }

    /* ---------------- 单轴量化 ---------------- */

    @Test
    @DisplayName("hat 0.51 取 1")
    @Description("十字键单轴量化阈值 0.5：0.51 应量化成 1。")
    void hatJustAbove() {
        assertEquals(1, Stick8.hat(0.51f), "0.51 应量化成 1");
    }

    @Test
    @DisplayName("hat 0.50 取 0")
    @Description("0.50 正好压在阈值上。按「大于 0.5 才算」，取 0，免得边界上反复跳。")
    void hatBoundaryIsZero() {
        assertEquals(0, Stick8.hat(0.50f), "0.50 正好在边界上，算 0");
    }

    @Test
    @DisplayName("hat -0.60 取 -1")
    @Description("-0.60 量化成 -1，负方向同样有效。")
    void hatNegative() {
        assertEquals(-1, Stick8.hat(-0.60f), "-0.60 应量化成 -1");
    }

    @Test
    @DisplayName("hat 0 取 0")
    @Description("0 量化成 0。")
    void hatZero() {
        assertEquals(0, Stick8.hat(0f), "原点应量化成 0");
    }

    /* ---------------- 扳机量程 ---------------- */

    @Test
    @DisplayName("扳机 -0.2 夹到 0")
    @Description("L2/R2 的原始值偶尔会略小于 0（老化、接触电阻）。期望夹到 0：负数进制会溢出成满值。")
    void clampLow() {
        assertEquals(0f, Stick8.clamp01(-0.2f), 1e-6f, "负值应夹到 0");
    }

    @Test
    @DisplayName("扳机 1.2 夹到 1")
    @Description("个别驱动会给出超过 1 的扳机值。期望夹到 1，不能让它溢出到报文的其他字段。")
    void clampHigh() {
        assertEquals(1f, Stick8.clamp01(1.2f), 1e-6f, "超过 1 应夹到 1");
    }

    @Test
    @DisplayName("量程内的扳机值原样通过")
    @Description("0.4 在 0..1 中间，不能被改动。失败会怎样：扳机的线性没了，按一半变成全按或全松。")
    void clampKeepsRange() {
        assertEquals(0.4f, Stick8.clamp01(0.4f), 1e-6f, "量程内的值应原样返回");
    }

    @Test
    @DisplayName("推到超出 -1 的极端值先裁回来")
    @Description("摇杆原始值可能超出 -1（刚插上去的瞬间、校准偏了的手柄）；不先裁就会算出一个不存在的方向。")
    void clampsBeyondMinusOne() {
        float[] out = new float[2];
        Stick8.map(-3f, -3f, out);
        assertArrayEquals(new float[]{-1f, -1f}, out, 0.001f);
        Stick8.map(3f, 3f, out);
        assertArrayEquals(new float[]{1f, 1f}, out, 0.001f);
        Stick8.map(-3f, 0f, out);
        assertArrayEquals(new float[]{-1f, 0f}, out, 0.001f);
        Stick8.map(0f, 0f, out);
        assertArrayEquals(new float[]{0f, 0f}, out, 0.001f);
    }
}
