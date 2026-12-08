import com.jamlee.ds4ipad.MacroStore;
import com.jamlee.ds4ipad.MacroStore.Step;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 连招串 → 时间轴。单元测试，规模 small：纯字符串处理，不碰 SharedPreferences。
 *
 * 这一段是用户存的那串符号和 iPad 真放出来的动作之间唯一的翻译层，
 * 早先「手写 8+A 方向被吃掉」就是这么进来的：串本身没错，翻译错了。
 * 每条用例的失败信息都带上当时的串，报告里不用回头翻源码。
 */
@DisplayName("连招串解析")
@Epic("单元 · 纯计算（small）")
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
    /* ---------------- 存下来的表：换到内存设置后 ---------------
       这几条守的是「存错了就再也对不上」：位号串了、清不全、越界写到第 5 份表。 */

    @Test
    @DisplayName("存一条连招：按端口分开，P2 有的 P1 没有")
    @Description("前置：空的 macros 设置。期望：P2 的第 0 位存进去后，P2 读得回名字与指令，"
            + "P1 仍为空。失败说明四手柄共用了一张表，换手柄会带出别人的招。")
    void storageKeepsPadsApart() {
        MapPrefs prefs = new MapPrefs();
        MacroStore.set(prefs, 1, 0, "普攻", "A@2|A");
        assertEquals("普攻", MacroStore.name(prefs, 1, 0));
        assertEquals("A@2|A", MacroStore.seq(prefs, 1, 0));
        assertTrue(MacroStore.has(prefs, 1, 0));
        assertEquals("", MacroStore.name(prefs, 0, 0));
        assertFalse(MacroStore.has(prefs, 0, 0));
    }

    @Test
    @DisplayName("越界的端口号：归到最近那一个，不写第五份表")
    @Description("前置：空设置。期望：端口写 9 等于写 P4，写 -1 等于写 P1。"
            + "失败说明越界号落到了没人读的键上，界面上存了却没生效。")
    void storageClampsPad() {
        MapPrefs prefs = new MapPrefs();
        MacroStore.set(prefs, 9, 1, "hi", "A");
        assertEquals("hi", MacroStore.name(prefs, 3, 1));
        MacroStore.set(prefs, -1, 1, "lo", "B");
        assertEquals("lo", MacroStore.name(prefs, 0, 1));
    }

    @Test
    @DisplayName("位号越界：不读不写")
    @Description("前置：空设置。期望：位 -1 与 4 读回空串，set 也不写任何东西，"
            + "count 仍为 0。失败说明越界位把字段写到了空中楼阁。")
    void storageIgnoresBitOutOfRange() {
        MapPrefs prefs = new MapPrefs();
        assertEquals("", MacroStore.name(prefs, 0, -1));
        assertEquals("", MacroStore.seq(prefs, 0, MacroStore.N));
        MacroStore.set(prefs, 0, -1, "x", "A");
        MacroStore.set(prefs, 0, MacroStore.N, "x", "A");
        assertEquals(0, MacroStore.count(prefs, 0));
    }

    @Test
    @DisplayName("存 null 名字与 null 指令：落成空串，不崩")
    @Description("前置：空设置。期望：set(p, 0, 0, null, null) 之后两个读回都是空串，has 为假。"
            + "失败说明 null 被写成了字面量或读时抛空指。")
    void storageNullsBecomeEmpty() {
        MapPrefs prefs = new MapPrefs();
        MacroStore.set(prefs, 0, 0, null, null);
        assertEquals("", MacroStore.name(prefs, 0, 0));
        assertEquals("", MacroStore.seq(prefs, 0, 0));
        assertFalse(MacroStore.has(prefs, 0, 0));
    }

    @Test
    @DisplayName("清一格：只清这一格，别的招还在")
    @Description("前置：P1 第 0 位与第 1 位都存了招。期望：clear 第 0 位后它为空、第 1 位不变。"
            + "失败说明清一格把整张表抹了，用户每次都要重录。")
    void clearOneLeavesTheRest() {
        MapPrefs prefs = new MapPrefs();
        MacroStore.set(prefs, 0, 0, "a", "A");
        MacroStore.set(prefs, 0, 1, "b", "B");
        MacroStore.clear(prefs, 0, 0);
        assertFalse(MacroStore.has(prefs, 0, 0));
        assertTrue(MacroStore.has(prefs, 0, 1));
    }

    @Test
    @DisplayName("全清：四个端口、老键、上次翻到的分组一起归零")
    @Description("前置：四个端口各存一条，另有老格式键 n0 与 lastGame。期望：全清后 any 为假、"
            + "lastGame 回 0、老键也没了。失败说明“全部清除”只清了当前端口，升级残留一直在报。")
    void clearAllWipesEverything() {
        MapPrefs prefs = new MapPrefs();
        for (int pad = 0; pad < MacroStore.PADS; pad++) MacroStore.set(prefs, pad, 0, "n" + pad, "A");
        prefs.edit().putString("n0", "old").putInt("lastGame", 0).apply();
        MacroStore.clearAll(prefs);
        assertFalse(MacroStore.any(prefs));
        assertEquals("", prefs.getString("n0", ""));
        assertEquals(0, MacroStore.lastGame(prefs));
    }

    @Test
    @DisplayName("数招式：按端口数，任一端口有就算有")
    @Description("前置：P3 存两条，其余空。期望：count(P3) 为 2、count(P1) 为 0、any 为真。"
            + "失败说明原生端字段要不要带上的判据翻了，没招也会带空字段。")
    void countPerPadAndAny() {
        MapPrefs prefs = new MapPrefs();
        assertFalse(MacroStore.any(prefs));
        MacroStore.set(prefs, 2, 0, "a", "A");
        MacroStore.set(prefs, 2, 3, "b", "B");
        assertEquals(2, MacroStore.count(prefs, 2));
        assertEquals(0, MacroStore.count(prefs, 0));
        assertTrue(MacroStore.any(prefs));
    }

    @Test
    @DisplayName("上次翻到的分组：越界写不进，读到脏值归 0")
    @Description("前置：空设置，单分组的游戏表。期望：默认 0；写 -1 与 9 被忽略；"
            + "设置里直接有个越界值时读出 0。失败说明弹层开在一个不存在的分组上，一片空白。")
    void lastGameIsBounded() {
        MapPrefs prefs = new MapPrefs();
        assertEquals(0, MacroStore.lastGame(prefs));
        MacroStore.setLastGame(prefs, -1);
        MacroStore.setLastGame(prefs, MacroStore.GAMES.length);
        MacroStore.setLastGame(prefs, 9);
        assertEquals(0, MacroStore.lastGame(prefs));
        prefs.edit().putInt("lastGame", 9).apply();
        assertEquals(0, MacroStore.lastGame(prefs), "存成脏值也要回到第一组");
    }

    /* ---------------- 帧写法里没走到的分支 ---------------- */

    @Test
    @DisplayName("超过 180 的 @ 当毫秒用：一步 250ms")
    @Description("前提：字符串 “A|@250”（老串里写过 @250 这种毫秒停顿）。期望："
            + "多出一步、时长 250ms，而不是 250 个 17ms 的帧。失败说明老连招被拉长成原来的 4 秒。")
    void atNumberOver180IsMilliseconds() {
        List<Step> l = MacroStore.parse("A|@250");
        assertEquals(2, l.size());
        assertStep(at(l, 1, "A|@250"), 0, 0, 1, 250, 0, "@250");
    }

    @Test
    @DisplayName("@0 与 _0 都当 1：空帧不会减成零步")
    @Description("前提：字符串 “A|@0” 与 “A|_0”。期望：各多出一步，而不是 0 步。"
            + "失败说明写错一个数字就把整段动作吞掉了。")
    void zeroCountsStillProduceOneStep() {
        assertEquals(2, MacroStore.parse("A|@0").size());
        assertEquals(2, MacroStore.parse("A|_0").size());
    }

    @Test
    @DisplayName("续帧 _3 与 重复 6@2：都是展开成多步")
    @Description("前提：字符串 “6|_3” 与 “6@2”。期望：前者 1+3 步（后三步沿用 6），"
            + "后者 1+2 步。失败说明续帧与同帧重复两种写法长度不一致。")
    void underlineAndRepeatBothExpand() {
        List<Step> u = MacroStore.parse("6|_3");
        assertEquals(4, u.size());
        assertStep(at(u, 3, "6|_3"), 1, 0, 0, 17, 0, "_3");
        assertEquals(3, MacroStore.parse("6@2|").size(), "帧写法里 6@2 是一格加两格");
    }

    @Test
    @DisplayName("空帧与认不出的字：空帧清状态，怪字直接跳过")
    @Description("前提：字符串 “|A|·|.|-|Z|”。期望：三种空帧写法都归零，Z 不产生步，"
            + "首尾的 | 不多出一步。失败说明手写一个怪字就把整段拆乱或报错。")
    void blankFramesAndUnknownTokens() {
        assertEquals(4, MacroStore.parse("|A|·|.|-|Z|").size());
    }

    @Test
    @DisplayName("毫秒写法的分隔符与内部加号")
    @Description("前提：字符串 “8+A，B、C；D”（中英标点都用）。期望：四步，第一步方向与按键同时在，"
            + "后三步只有按键。失败说明中文标点输入的连招被当成一步。")
    void legacyMixedSeparators() {
        List<Step> l = MacroStore.parse("8+A，B、C；D");
        assertEquals(4, l.size());
        assertStep(at(l, 0, "8+A"), 0, -1, 1, 70, 24, "8+A");
        assertStep(at(l, 3, "D"), 0, 0, 8, 110, 24, "末步");
    }

    @Test
    @DisplayName("镜像：四个斜向与两个横向都翻，上下不动")
    @Description("前提：字符串 “147369”。期望：变成 “369147”。"
            + "失败说明按着 R1 触发时方向没翻，朝右走的招跑向左。")
    void mirrorAllSixDirections() {
        assertEquals("369147", MacroStore.mirror("147369"));
    }

    @Test
    @DisplayName("下划线展开：没有就原样，数字后面跟怪字不展开")
    @Description("前提：字符串 “A|_x”。期望：原字返回；而 “A|_2” 变 “A||”。"
            + "失败说明展开时把无关的字也吞了。")
    void expandOnlyRealUnderscoreCounts() {
        assertEquals("A|_x", MacroStore.expand("A|_x"));
        assertEquals("A||", MacroStore.expand("A|_2"));
    }

    @Test
    @DisplayName("长串回显：超过 72 个字就截断加省略号")
    @Description("前提：30 步不同状态的帧串。期望：pretty 结果以省略号结尾。"
            + "失败说明弹层里一屏显示不下的字符溢出到界面外。")
    void prettyTruncatesLongSequence() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 60; i++) sb.append(i % 2 == 0 ? "6" : "4").append("|");
        String out = MacroStore.pretty(sb.toString());
        assertTrue(out.endsWith("…"), "长串该截断，实际：" + out);
    }

    @Test
    @DisplayName("编码上限：超过 128 步只发前 128 步")
    @Description("前提：200 帧的帧串。期望：encode 出来正好 128 段。"
            + "失败说明原生端的缓冲区被写爆，或尾巴被静静丢掉。")
    void encodeStopsAtMaxSteps() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) sb.append("6|");
        assertEquals(MacroStore.MAX_STEPS, MacroStore.encode(sb.toString()).split("\\|", -1).length);
    }

    @Test
    @DisplayName("预设：没有的游戏给空表，三国战纪至少有一招")
    @Description("前提：调 presetsOf。期望：不存在的游戏名返回空表；已知游戏返回非空。"
            + "失败说明选招弹层在空分组上还显示别人的招。")
    void presetsLookup() {
        assertEquals(0, MacroStore.presetsOf("不存在").size());
        assertTrue(MacroStore.presetsOf("三国战纪").size() > 0);
    }

    @Test
    @DisplayName("空串与 null：一步都不产生，总时长 0")
    @Description("前提：parse(null)、只有空格的串、totalMs(null)。期望：都是 0 步、0 毫秒，不抛空指。"
            + "失败说明没存过连招的位在界面上就崩。")
    void emptyAndNullInputs() {
        assertEquals(0, MacroStore.parse(null).size());
        assertEquals(0, MacroStore.parse("   ").size());
        assertEquals(0, MacroStore.totalMs(null));
    }
    @Test
    @DisplayName("八个方向与十一个按键全认：老字符串里每个符号都有意义")
    @Description("前提：把 ↑↓←→↖↗↙↘ 与 △○✕□ L1 R1 L2 R2 L3 R3 各写一步。期望："
            + "方向与按键位都对上，unknown 不产生步。失败说明某个方向或按键在翻译时被当成不认识。")
    void everyDirectionAndButtonIsKnown() {
        int[][] dirs = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}, {-1, -1}, {1, -1}, {-1, 1}, {1, 1}};
        String[] arrows = {"↑", "↓", "←", "→", "↖", "↗", "↙", "↘"};
        for (int i = 0; i < arrows.length; i++) {
            List<Step> l = MacroStore.parse(arrows[i]);
            assertEquals(1, l.size(), arrows[i] + " 应该是一步");
            assertEquals(dirs[i][0] + "," + dirs[i][1], l.get(0).hatX + "," + l.get(0).hatY, arrows[i]);
        }
        String[] btns = {"△", "○", "✕", "□", "L1", "R1", "L2", "R2", "L3", "R3"};
        for (int i = 0; i < btns.length; i++) {
            List<Step> l = MacroStore.parse(btns[i]);
            assertTrue(l.size() == 1, btns[i] + " 应该是一步");
            assertTrue(l.get(0).bits != 0, btns[i] + " 没认出按键位");
        }
        assertEquals(0, MacroStore.parse("unknown").size());
    }

    @Test
    @DisplayName("怪写法不崩：空字段、多余的 + 与 , 都跳过")
    @Description("前提：字符串 “,A” 与 “A++B”。期望：第一个只有一步，第二个也只有一步（A+B 同时按）。"
            + "失败说明多一个逗号就多一个空步，连招节奏被拉长。")
    void straySeparatorsDoNotAddSteps() {
        assertEquals(1, MacroStore.parse(",A").size());
        List<Step> l = MacroStore.parse("A++B");
        assertEquals(1, l.size());
        assertEquals(3, l.get(0).bits, "A 与 B 同时按");
    }

    @Test
    @DisplayName("展开与回显的边角：null、没下划线、多位数字")
    @Description("前提：expand(null)、expand(不含下划线的串)、expand(带 _12 的串)；pretty(null)、pretty(毫秒写法)。"
            + "期望：null 原样返回，12 帧展开成 12 个空格，毫秒写法去掉 @n 回显。"
            + "失败说明边角字符串把界面弄成空白或报错。")
    void expandAndPrettyEdgeCases() {
        assertEquals(null, MacroStore.expand(null));
        assertEquals("A", MacroStore.expand("A"));
        assertEquals("A|" + "|".repeat(11), MacroStore.expand("A|_12"));
        assertEquals("", MacroStore.pretty(null));
        assertEquals("→ ✕", MacroStore.pretty("→@25 ✕"));
    }

    @Test
    @DisplayName("上次分组写负数：读出第一组")
    @Description("前提：设置里 lastGame = -1。期望：读出 0，不负下标越界。"
            + "失败说明弹层按负下标取分组，崩在打开选招那一下。")
    void lastGameNegativeStoredValue() {
        MapPrefs prefs = new MapPrefs();
        prefs.edit().putInt("lastGame", -3).apply();
        assertEquals(0, MacroStore.lastGame(prefs));
    }
    @Test
    @DisplayName("帧写法里的数字与字母：1/2/3/7/9 与 A-D 都翻成方向与按键位")
    @Description("前提：字符串 “1|2|3|7|9|A+B|”。期望：前五格方向各归其位（小键盘 等于 ↙），"
            + "第六格 A 与 B 同时按。失败说明帧写法里的数字被当成普通字符丢了，斜向跑成直向。")
    void frameDigitsAndLetters() {
        List<Step> l = MacroStore.parse("1|2|3|7|9|A+B|");
        assertEquals(6, l.size());
        assertStep(at(l, 0, "1"), -1, 1, 0, 17, 0, "1");
        assertStep(at(l, 1, "2"), 0, 1, 0, 17, 0, "2");
        assertStep(at(l, 2, "3"), 1, 1, 0, 17, 0, "3");
        assertStep(at(l, 3, "7"), -1, -1, 0, 17, 0, "7");
        assertStep(at(l, 4, "9"), 1, -1, 0, 17, 0, "9");
        assertStep(at(l, 5, "A+B"), 0, 0, 3, 17, 0, "A+B");
    }

    @Test
    @DisplayName("回显把九个方向都写回数字，同一格多个按键用 + 连")
    @Description("前提：九个方向各一帧的帧串。期望：pretty 回显为 “8|2|4|6|1|3|7|9” 这样的数字，"
            + "而不是方向符号或空白。失败说明界面上看不出这一帧按了什么。")
    void prettyRendersEveryDirection() {
        assertEquals("8|2|4|6|1|3|7|9", MacroStore.pretty("8|2|4|6|1|3|7|9|"));
        assertEquals("A+B", MacroStore.pretty("A+B|"));
    }

    @Test
    @DisplayName("回显不合并不一样的邻帧：方向、按键、时长任一不同就分开")
    @Description("前提：字符串 “6|4|”、“A|B|”、“6|@250|。期望：方向不同与按键不同都不合并，"
            + "时长不同也不合并。失败说明两帧不一样却被压成 “@n”，用户看不到真实节奏。")
    void prettyKeepsDifferentFramesApart() {
        assertTrue(MacroStore.pretty("6|4|").contains("6|4"), MacroStore.pretty("6|4|"));
        assertTrue(MacroStore.pretty("A|B|").contains("A|B"), MacroStore.pretty("A|B|"));
        /* 一步 250ms 的停顿与 17ms 的帧时长不同，回显不能按“同一格”合并，三格各写一次 6 */
        assertEquals("6|6|6", MacroStore.pretty("6|@250|6|"));
    }

    @Test
    @DisplayName("怪字在帧写法里与毫秒写法里都不产生步")
    @Description("前提：帧串 “Z|A|” 与 毫秒串 “Z A”。期望：各只产生一步，Z 被忽略。"
            + "失败说明怪字被当成一步空动作，连招多出一拍。")
    void unknownTokenInBothNotations() {
        assertEquals(1, MacroStore.parse("Z|A|").size());
        assertEquals(1, MacroStore.parse("Z A").size());
    }
    @Test
    @DisplayName("帧写法里的肩键：L1/R1/L2/R2/L3/R3 都认")
    @Description("前提：字符串 “L1+R1|L2|R2|L3|R3|”。期望：四步且每步按键位不为 0。"
            + "失败说明肩键在帧写法里被忽略，连招里的 L1 组合键永远发不出去。")
    void frameShoulderButtons() {
        List<Step> l = MacroStore.parse("L1+R1|L2|R2|L3|R3|");
        assertEquals(5, l.size());
        for (int i = 0; i < l.size(); i++) assertTrue(l.get(i).bits != 0, "第 " + i + " 步没认出肩键");
    }

    @Test
    @DisplayName("毫秒写法里 @0 不当节奏标记：最后一步仍多停")
    @Description("前提：字符串 “↑@0 ✕”。期望：两步都是默认 70ms，末步 110ms（@0 不算节奏标记）。"
            + "失败说明一个 @0 把整段的收招停顿取消了，段式连招会拖带。")
    void legacyZeroExplicitIsNotACadence() {
        List<Step> l = MacroStore.parse("↑@0 ✕");
        assertEquals(2, l.size());
        assertEquals(110, l.get(1).ms);
    }

    @Test
    @DisplayName("展开上后面跟字母：不是数字就原样保留")
    @Description("前提：字符串 “A|_1x”。期望：按 1 帧展开（原格已算一格），x 保留。"
            + "失败说明展开时把 _1x 后面的字符吞了。")
    void expandStopsAtNonDigit() {
        assertEquals("A|x", MacroStore.expand("A|_1x"));
    }

    @Test
    @DisplayName("边界：位号写到 N-1 与 -1 的两个读法都管")
    @Description("前提：空设置。期望：name 与 seq 对 bit = N 与 bit = -1 都返回空串，"
            + "不读到别的位。失败说明越界位落到了相邻位上，界面显示错招。")
    void bothReadsGuardBothEnds() {
        MapPrefs prefs = new MapPrefs();
        assertEquals("", MacroStore.name(prefs, 0, MacroStore.N));
        assertEquals("", MacroStore.seq(prefs, 0, -1));
    }
    @Test
    @DisplayName("多余加号与加号两边的空格：都只当一步")
    @Description("前提：帧串 “A++B|” 与毫秒串 “A  +  B”。期望：两者都只产生一步（A+B 同时按）。"
            + "失败说明手写时在 + 两边带了空格，同一帧同时按被拆成先后按，连招走样。")
    void extraPlusIsSkipped() {
        List<Step> a = MacroStore.parse("A++B|");
        assertEquals(1, a.size());
        assertEquals(3, a.get(0).bits);
        List<Step> b = MacroStore.parse("A  +  B");
        assertEquals(1, b.size());
        assertEquals(3, b.get(0).bits);
    }
}
