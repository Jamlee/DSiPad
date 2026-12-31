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
 * 守的是两类问题：
 *   1. 原点与方向的边界：这一层只有 (0,0) 算中性，死区交给 RetroArch；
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

    /* ---------------- 没有死区，只有原点 ---------------- */

    @Test
    @DisplayName("停在原点不输出方向")
    @Description("摇杆没被碰，输入 (0,0)。八方向映射必须输出 (0,0)：松手时只要残留一点方向，角色就会自己走。")
    void originIsNeutral() {
        assertMap(0f, 0f, 0f, 0f);
    }

    @Test
    @DisplayName("轻推 0.30 就算推出右")
    @Description("死区不在这一层。0.30 必须给出纯右 (1,0)：手机再滤一遍，RetroArch 那边的死区就成了第二道，"
            + "玩家会觉得杆要推很深才有反应。")
    void lightPushIsRight() {
        assertMap(0.30f, 0f, 1f, 0f);
    }

    @Test
    @DisplayName("老化漂移原样给出方向")
    @Description("老摇杆静止残留 (0.10,-0.30)，合力约 0.32。这一层照原样判成「上」，要不要动由 RetroArch 的死区决定。")
    void driftIsPassedThrough() {
        assertMap(0.10f, -0.30f, 0f, -1f);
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

    /* ---------------- neutral band (the flat the device declares) ---------------- */

    private static void assertMap(float x, float y, float fx, float fy, float wantX, float wantY) {
        float[] out = new float[2];
        Stick8.map(x, y, fx, fy, out);
        String at = "输入(" + x + "," + y + ") 静止带(" + fx + "," + fy + ")";
        assertEquals(wantX, out[0], 1e-6f, at + " 横轴");
        assertEquals(wantY, out[1], 1e-6f, at + " 纵轴");
    }

    @Test
    @DisplayName("中点差一格 raw 仍算中性")
    @Description("0..255 的摇杆中点是 128，归一化之后是 +0.0039，不是 0。带 flat=0.1176 时必须给 (0,0)："
            + "不滤这一格，静止的摇杆就是右下推满，RetroArch 里角色自己走。")
    void centreOffByOneRawStepIsNeutral() {
        assertMap(0.0039f, 0.0039f, 0.1176f, 0.1176f, 0f, 0f);
    }

    @Test
    @DisplayName("带外照旧给方向")
    @Description("0.30 在 flat=0.1176 之外，必须给纯右 (1,0)：静止带只滤硬件抖动，不是这一层的死区，"
            + "推杆的手感不能被它拖慢。")
    void outsideFlatStillGivesDirection() {
        assertMap(0.30f, 0f, 0.1176f, 0.1176f, 1f, 0f);
    }

    @Test
    @DisplayName("两个轴的带各管各的")
    @Description("(0.0039, 0.30)：横轴落在带里出 0，纵轴在带外出下。(0,1) 而不是 (1,1)——"
            + "一条带管两个轴，静止的那一轴会把另一轴的方向带成斜向。")
    void flatIsPerAxis() {
        assertMap(0.0039f, 0.30f, 0.1176f, 0.1176f, 0f, 1f);
    }

    @Test
    @DisplayName("不给带时一格也算推满")
    @Description("flat=0 是字面口径：0.0039 直接给 (1,1)。这条写下来是为了记住差异——"
            + "设备不声明 flat 时只剩这个口径，这也正是静止摇杆读成右下的现场。")
    void zeroFlatKeepsOneStep() {
        assertMap(0.0039f, 0.0039f, 0f, 0f, 1f, 1f);
    }

    @Test
    @DisplayName("设备不声明 flat 也垫一格")
    @Description("neutral(0) 必须给出 1/128：中点归一化后差一格的手柄（声明 flat=0 或者 ROM 不替我们滤），"
            + "只取声明值就又是静止即推满。这条钉的是垫底那一格，删掉它 bug 会原样回来。")
    void neutralPadsOneRawStep() {
        assertEquals(Stick8.RAW_STEP, Stick8.neutral(0f), 1e-6f, "声明 0 时应垫到 1/128");
    }

    @Test
    @DisplayName("设备声明了更大的 flat 就用设备的")
    @Description("neutral(0.1176) 必须原样返回 0.1176：声明值比一格宽时不许被压缩，"
            + "那是这台手柄真实的抖动带。")
    void neutralKeepsWiderDeclaration() {
        assertEquals(0.1176f, Stick8.neutral(0.1176f), 1e-6f, "声明值比一格宽时应原样返回");
    }

    @Test
    @DisplayName("真实手柄的静止局面给出中性")
    @Description("整条链按现场数据走一遍：0..255 摇杆中点 128 → +0.0039，静止带取 neutral(声明值)。"
            + "四个分量都必须落成 0——这就是「默认摇杆向右下」的那一屏。")
    void realPadAtRestIsNeutral() {
        float f = Stick8.neutral(0f);
        assertMap(0.0039f, 0.0039f, f, f, 0f, 0f);
        /* same result on a ROM that declares 0.1176 */
        float g = Stick8.neutral(0.1176f);
        assertMap(0.0039f, 0.0039f, g, g, 0f, 0f);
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
    @DisplayName("hat -0.50 也取 0，负向与正向边界对称")
    @Description("-0.50 正好压在负阈值上。按「小于 -0.5 才算 -1」，取 0，免得边界上反复跳。")
    void hatNegativeBoundaryIsZero() {
        assertEquals(0, Stick8.hat(-0.50f), "-0.50 正好在负边界上，算 0");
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
