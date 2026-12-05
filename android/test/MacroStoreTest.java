import com.jamlee.ds4ipad.MacroStore;
import com.jamlee.ds4ipad.MacroStore.Step;

import io.qameta.allure.Description;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 连招串 → 时间轴。单元测试，规模 small：纯字符串处理，不碰 SharedPreferences。
 *
 * 这一段是用户存的那串符号和 iPad 真放出来的动作之间唯一的翻译层，
 * 早先「手写 8+A 方向被吃掉」就是这么进来的：串本身没错，翻译错了。
 * 每条用例的失败信息都带上当时的串，报告里不用回头翻源码。
 */
@DisplayName("连招串解析")
@Epic("行为场景")
@Feature("连招")
class MacroStoreTest {

    /* 一次取第 i 步，越界时给出人看得懂的失败信息，而不是 IndexOutOfBounds */
    private static Step at(List<Step> steps, int i, String seq) {
        assertTrue(i < steps.size(), "\"" + seq + "\" 只有 " + steps.size() + " 步，取不到第 " + i + " 步");
        return steps.get(i);
    }

    private static void assertStep(Step s, int hx, int hy, int bits, int ms, int gap, String what) {
        assertEquals(hx + "," + hy, s.hatX + "," + s.hatY, what + " 方向");
        assertEquals(bits, s.bits, what + " 按键位");
        assertEquals(ms, s.ms, what + " 时长");
        assertEquals(gap, s.gap, what + " 间隙");
    }

    /* ---------------- 毫秒写法（老格式） ---------------- */

    @Test
    @DisplayName("「→ ✕」是两步，最后一步多停 40ms")
    @Description("前提：老格式「→ ✕」，不写 @ 就没有节奏标记。期望：第一步 70ms，第二步 110ms，每步后插 24ms 间隙。"
            + "失败会怎样：收招跟得过紧，游戏里第二下还没判定就被下一步覆盖。")
    void legacyTwoStepsWithTail() {
        String seq = "→ ✕";
        List<Step> s = MacroStore.parse(seq);
        assertEquals(2, s.size(), "\"" + seq + "\" 应拆成两步");
        assertStep(at(s, 0, seq), 1, 0, 0, 70, 24, "第一步");
        assertStep(at(s, 1, seq), 0, 0, 1, 110, 24, "第二步");
    }

    @Test
    @DisplayName("写了 @25 就按 25ms 走，末步不再加长")
    @Description("前提：「↑+✕@25」。期望：唯一一步 25ms、间隙 24ms，末步的 110ms 补时不再生效。"
            + "失败会怎样：明确写了节奏的连招被额外拉长，帧数对不上目押。")
    void legacyExplicitMsWins() {
        String seq = "↑+✕@25";
        List<Step> s = MacroStore.parse(seq);
        assertEquals(1, s.size(), "\"" + seq + "\" 应只有一步");
        assertStep(at(s, 0, seq), 0, -1, 1, 25, 24, "这一步");
    }

    @Test
    @DisplayName("「8+A」同时出上方向和 ✕")
    @Description("前提：手写「8+A」。期望：一步同时带 up 与 ✕，不是只有 ✕。"
            + "失败会怎样：以前这里只认箭头，数字方向被吃掉，「上挑」变成原地普攻。")
    void legacyNumberDirectionSurvives() {
        String seq = "8+A";
        List<Step> s = MacroStore.parse(seq);
        assertEquals(1, s.size(), "\"" + seq + "\" 应只有一步");
        assertStep(at(s, 0, seq), 0, -1, 1, 110, 24, "这一步");
    }

    @Test
    @DisplayName("空串、null、认不出的字都不产生步骤")
    @Description("前提：null、空串、一串问号。期望：三种都返回空表，调用方据此不发包。"
            + "失败会怎样：发一张空表过去会把 iPad 正在放的连招清掉。")
    void nothingToPlayYieldsNoSteps() {
        assertEquals(0, MacroStore.parse(null).size(), "null 应返回空表");
        assertEquals(0, MacroStore.parse("").size(), "空串应返回空表");
        assertEquals(0, MacroStore.parse("???").size(), "认不出的字应跳过，不报错");
    }

    /* ---------------- 帧写法（一竖线一帧） ---------------- */

    @Test
    @DisplayName("「A@2|·|·|A@2」是 8 帧，每帧 17ms")
    @Description("前提：帧写法，`@2` 表示这一格再续 2 帧，`·` 是空帧。期望：3 + 1 + 1 + 3 = 8 帧，帧长 17ms，"
            + "帧写法不插间隙。失败会怎样：连招整体变慢或变快，60Hz 下目押全偏。")
    void frameNotationSetsLength() {
        String seq = "A@2|·|·|A@2";
        List<Step> s = MacroStore.parse(seq);
        assertEquals(8, s.size(), "\"" + seq + "\" 应是 8 帧");
        for (int i = 0; i < s.size(); i++) {
            assertEquals(17, s.get(i).ms, "第 " + i + " 帧应是一帧 17ms");
            assertEquals(0, s.get(i).gap, "帧写法不插间隙");
        }
        assertEquals(0, s.get(3).hatX + s.get(3).hatY + s.get(3).bits, "第 4 帧是空帧，应全松手");
        assertEquals(1, s.get(7).bits, "最后一帧按着 ✕");
    }

    @Test
    @DisplayName("空格子沿用上一格，不是松手")
    @Description("前提：「6||A」。期望：中间那格仍按住右，不是中性。"
            + "失败会怎样：连续推进被拆成一步一停，走位变成原地轻点。")
    void blankCellKeepsPrevious() {
        String seq = "6||A";
        List<Step> s = MacroStore.parse(seq);
        assertEquals(3, s.size(), "\"" + seq + "\" 应是 3 帧");
        assertStep(at(s, 1, seq), 1, 0, 0, 17, 0, "空格子");
    }

    @Test
    @DisplayName("「-」是明确松手，不是沿用")
    @Description("前提：「6|-|A」。期望：中间那帧两轴与按键全为零。"
            + "失败会怎样：松手写法失效，两个方向粘在一起，斜向永远出不来。")
    void dashClearsState() {
        String seq = "6|-|A";
        List<Step> s = MacroStore.parse(seq);
        assertEquals(3, s.size(), "\"" + seq + "\" 应是 3 帧");
        assertStep(at(s, 1, seq), 0, 0, 0, 17, 0, "「-」那一帧");
    }

    @Test
    @DisplayName("单独一格 @4 把上一格再续 4 帧")
    @Description("前提：「A|@4」。期望：总共 5 帧，全是按着 ✕。"
            + "失败会怎样：长按变成一帧，蓄力类招式放不出来。")
    void atCellRepeatsPrevious() {
        String seq = "A|@4";
        List<Step> s = MacroStore.parse(seq);
        assertEquals(5, s.size(), "\"" + seq + "\" 应是 5 帧");
        assertEquals(1, at(s, 4, seq).bits, "续出来的最后一帧仍按着 ✕");
    }

    @Test
    @DisplayName("总时长按帧累加")
    @Description("前提：「A@2|·|·|A@2」。期望：8 帧 × 17ms = 136ms，界面上的总时长与真正播放的长度一致。"
            + "失败会怎样：界面报的时长偏短，用户按它去对齐节奏会打空。")
    void totalMsAddsFrames() {
        assertEquals(136, MacroStore.totalMs("A@2|·|·|A@2"), "8 帧 × 17ms 应是 136ms");
    }

    /* ---------------- 老写法迁移与镜像 ---------------- */

    @Test
    @DisplayName("老写法「A|_2」摊成「A||」")
    @Description("前提：存里还留着下划线续帧的串。期望：读出来变成纯竖线写法，界面与播放只有一种写法。"
            + "失败会怎样：新界面显示不出这种串，用户以为连招丢了。")
    void legacyUnderlineExpandsToBlankCells() {
        assertEquals("A||", MacroStore.expand("A|_2"), "_2 应摊成一个空格子");
    }

    @Test
    @DisplayName("镜像只翻左右，上下与按键不动")
    @Description("前提：「6 4 3 1 9 7 2 8 A」。期望：左右对着换，2/8 与按键原样。"
            + "失败会怎样：按住 R1 反向出招时上下颠倒，跳攻变成下蹲。")
    void mirrorSwapsLeftRightOnly() {
        assertEquals("4 6 1 3 7 9 2 8 A", MacroStore.mirror("6 4 3 1 9 7 2 8 A"),
                "镜像只动 4/6、1/3、7/9");
    }

    @Test
    @DisplayName("空串镜像还是空串")
    @Description("前提：null 或空串。期望：返回空串，不抛异常。失败会怎样：没配连招的槽位一点就崩。")
    void mirrorOfNothing() {
        assertEquals("", MacroStore.mirror(null), "null 应得到空串");
        assertEquals("", MacroStore.mirror(""), "空串应得到空串");
    }

    /* ---------------- 交给原生端的编码 ---------------- */

    @Test
    @DisplayName("编码是 hx,hy,bits,ms,gap 用竖线连")
    @Description("前提：「↑+✕@25」。期望：「0,-1,1,25,24」，字段顺序与原生端一致。"
            + "失败会怎样：原生端按错位读，方向与按键全乱。")
    void encodeFieldOrder() {
        assertEquals("0,-1,1,25,24", MacroStore.encode("↑+✕@25"), "字段顺序不能变");
    }

    @Test
    @DisplayName("回显把连着的相同帧收成 @n")
    @Description("前提：「A|A|·」。期望：回显成「A|@1|·」——两帧同样的 ✕ 收成一格加续帧，空帧写 ·。"
            + "失败会怎样：长连招在界面上铺成几十格，人看不清节奏。")
    void prettyCollapsesRuns() {
        assertEquals("A|@1|·", MacroStore.pretty("A|A|·"), "相同帧应收成一格");
    }
}