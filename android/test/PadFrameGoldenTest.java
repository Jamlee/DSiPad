package com.jamlee.ds4ipad.core;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据口上的那一行，逐字节对着 {@code test/golden/pad_frame.txt} 比。
 *
 * <p>这条覆盖的是全项目唯一「两侧各自绿、中间断着」的地方：{@code DS4P} 报文有两个生产者
 * （{@code PadBus} 发 K、{@code VirtualPadActivity} 发 V）、三个消费者（{@code dsipadd} 的
 * 白名单、{@code rdmfi} 的解析、{@code DsiPad.m} 的卡片身份），而末尾那个 K/V 正是 iPad 上
 * 卡片徽标写「实体」还是「屏幕」的依据。以前这条缝上一条用例都没有：改坏一个空格，两端
 * 各自的用例都还是绿的。
 *
 * <p>基准文件不是「当前输出抄一遍」——它是一份可读的记录：端口、序号、状态、末尾标记各占
 * 一列，人看得懂发的是什么。要改格式，就得改这份文件，读 diff 的人立刻看见动了线上报文。
 *
 * <p>每一行是一个独立用例，所以在报告里能数出「6 条里过了几条」；以前它们挤在一条用例里，
 * 失败只知道整体不成立。重新冻结：{@code ./gradlew :app:testDebugUnitTest -Dgolden.update=1}，
 * 然后自己读一遍 diff。
 */
@Epic("单元 · 纯计算（small）")
@Feature("报文")
@DisplayName("帧黄金样本")
class PadFrameGoldenTest {

    /**
     * 一行用例：变体、位号、序号、状态那九个数字；期望的整行在基准文件里。
     *
     * <p>状态正文由 {@link PadState#of} 拼，不在用例里手写一份——手写的那份只证明「这一行长得像
     * 报文」，证明不了「我们发出去的就是这一行」。同理，iPad 侧的解析用例读的是同一个文件，
     * 于是「手机怎么拼」和「iPad 怎么拆」对着同一串字符，而不是各自对着自己写的字面量。
     */
    private static final Object[][] CASES = {
            /* 变体, 位号, 序号, 位图, lx, ly, rx, ry, l2, r2, 十字x, 十字y */
            {'K', 0, 0L, 0x0, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0},
            {'K', 3, 42L, 0x3f, 1f, -1f, 0.5f, -0.5f, 0.25f, 0.75f, 1, -1},
            {'K', 2, 3600000L, 0xf, 0.123f, 0.456f, -0.789f, 1f, 0f, 1f, 0, 1},
            {'V', 0, 0L, 0x0, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0},
            {'V', 1, 7L, 0x1f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0},
            {'G', 2, 0L, null, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0},
    };

    /** 这一行的状态正文：G 行没有正文，其余由产物自己拼。 */
    private static String state(Object[] c) {
        if (c[3] == null) return "";
        return PadState.of((Integer) c[3], (Float) c[4], (Float) c[5], (Float) c[6], (Float) c[7],
                (Float) c[8], (Float) c[9], (Integer) c[10], (Integer) c[11]);
    }

    private static String line(char variant, int port, long seq, String state) {
        if (variant == 'K') return PadFrame.packet(port, seq, state);
        if (variant == 'V') return PadFrame.virtualPacket(port, seq, state);
        return PadFrame.gone(port);
    }

    private static Path golden() {
        String root = System.getProperty("repo.root");
        assertTrue(root != null && root.length() > 0,
                "缺 -Drepo.root：app/build.gradle 的 unitTests.all 里指向仓库根，找不到就没法比基准");
        return Paths.get(root, "test", "golden", "pad_frame.txt");
    }

    private static String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("# DS4P 报文的逐字节基准。每行：变体|位号|序号|状态正文|期望的整行\n");
        sb.append("# 变体 K = 实体手柄（PadFrame.packet），V = 屏幕手柄（PadFrame.virtualPacket），\n");
        sb.append("# G = 放掉位号（PadFrame.gone）。末尾那个字母决定 iPad 卡片徽标写「实体」还是「屏幕」。\n");
        sb.append("# 改格式必须同时改这里；重新冻结：-PgoldenUpdate=1\n");
        for (Object[] c : CASES) {
            char v = (Character) c[0];
            int port = (Integer) c[1];
            long seq = (Long) c[2];
            String state = state(c);
            sb.append(v).append('|').append(port).append('|').append(seq).append('|')
              .append(state).append('|').append(line(v, port, seq, state)).append('\n');
        }
        return sb.toString();
    }

    @Test
    @Tag("opt-in")
    @EnabledIfSystemProperty(named = "golden.update", matches = "1")
    @DisplayName("重新冻结基准（只在 -PgoldenUpdate=1 时跑）")
    void 重新冻结() throws IOException {
        Path f = golden();
        Files.createDirectories(f.getParent());
        Files.write(f, render().getBytes(StandardCharsets.UTF_8));
    }

    @TestFactory
    @DisplayName("发出去的 DS4P 每一行都与基准逐字节一致")
    @Description("前提：test/golden/pad_frame.txt 是两端共同承认的报文形状。"
            + "每一行基准各成一条记录：本条只比它自己那一行，期望 PadFrame 拼出的这一行与文件同位置的字节完全一致。"
            + "失败意味着手机发出的这一行字节变了——iPad 的卡片身份、位号、按键跟着错，而两端各自的用例仍会绿。")
    Collection<DynamicTest> 每行都对得上基准() throws IOException {
        /* 重新冻结的那一轮不比：文件正要被隔壁那条用例改写，这一轮比的是改写前的字节。
           正常情况下（没有 -PgoldenUpdate=1）这几条一定跑。 */
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "1".equals(System.getProperty("golden.update")),
                "这一轮是重新冻结，不比对；冻结完再跑一次");
        Path f = golden();
        assertTrue(Files.exists(f), "基准文件不存在：" + f);
        List<String> want = new ArrayList<>();
        for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (l.startsWith("#") || l.trim().isEmpty()) continue;
            want.add(l);
        }
        assertEquals(CASES.length, want.size(), "基准里的行数与用例数不一致：" + f);
        List<DynamicTest> out = new ArrayList<>();
        for (int i = 0; i < CASES.length; i++) {
            final int n = i + 1;
            final Object[] c = CASES[i];
            final String row = want.get(i);
            out.add(DynamicTest.dynamicTest(
                    "第 %d 行 %c|%s".formatted(n, (Character) c[0], c[1]),
                    () -> {
                        String expect = line((Character) c[0], (Integer) c[1], (Long) c[2], state(c));
                        assertEquals(expect, row.substring(row.lastIndexOf('|') + 1),
                                "第 %d 行变了（基准 %s）：报文字节不许悄悄改".formatted(n, row));
                    }));
        }
        return out;
    }
}
