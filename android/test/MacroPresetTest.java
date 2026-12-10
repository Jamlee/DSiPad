import com.jamlee.ds4ipad.MacroStore;
import com.jamlee.ds4ipad.MacroStore.Step;
import com.jamlee.ds4ipad.core.MacroWire;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内置连招一条一条走完整条路：串 → 时间轴 → MTRIG 报文。单元测试，规模 small。
 *
 * <p>守的是「选了某一条，屏幕上说得对，iPad 上什么也没放」：一条连招有两段翻译
 * （{@code MacroStore.parse} 把符号摊成帧，{@code MacroWire} 再拼成一行报文），
 * 只测其中一段时，坏的那段被另一段的用例挡在后面，表现为某一条招就是不生效。
 *
 * <p>所以这里对<b>每一条</b>内置招都跑一遍，失败信息带招式名——报告里直接看出是哪一条。
 */
@DisplayName("内置连招逐条出包")
@Epic("单元 · 纯计算（small）")
@Feature("连招")
class MacroPresetTest {

    /** 报文体：MTRIG <port> <x,y,bits,ms;…>，跳过前两个词才是帧表。 */
    private static String bodyOf(String packet) {
        int first = packet.indexOf(' ');
        int second = first < 0 ? -1 : packet.indexOf(' ', first + 1);
        return second < 0 ? "" : packet.substring(second + 1);
    }

    /** 一条招至少一步。 */
    private static int stepsIn(String packet) {
        String body = bodyOf(packet);
        if (body.isEmpty()) return 0;
        int n = 1;
        for (int i = 0; i < body.length(); i++) if (body.charAt(i) == ';') n++;
        return n;
    }

    @Test
    @DisplayName("每一个内置连招都能解析成帧、拼成一条 iPad 能读的 MTRIG")
    @Description("前提：内置连招表（按游戏分组）里的每一条。期望：解析出至少一步，拼出的报文以 MTRIG 加端口号开头，"
            + "步数与解析结果一致，且每一步的方向 / 按键 / 时长都出现在报文里。"
            + "失败会怎样：某一条招存进了 prefs，按下肩键却发不出去（或发出去只有半截），游戏里表现成「这一招没绑」。")
    void everyPresetBecomesOnePacket() {
        for (String game : MacroStore.GAMES) {
            for (String[] preset : MacroStore.presetsOf(game)) {
                String name = preset[1];
                String seq = preset[2];
                List<Step> steps = MacroStore.parse(seq);
                assertTrue(!steps.isEmpty(), "「" + game + " · " + name + "」解析出 0 步：\"" + seq + "\" 翻译不出动作");
                int[][] frames = new int[steps.size()][4];
                for (int i = 0; i < steps.size(); i++) {
                    Step s = steps.get(i);
                    frames[i][0] = s.hatX;
                    frames[i][1] = s.hatY;
                    frames[i][2] = s.bits;
                    frames[i][3] = s.ms + s.gap;
                }
                String packet = MacroWire.packet(3, frames, false);
                assertNotNull(packet, "「" + game + " · " + name + "」拼出的报文是 null");
                assertTrue(packet.startsWith("MTRIG 3 "),
                        "「" + game + " · " + name + "」报文头不对：" + packet);
                assertTrue(stepsIn(packet) == steps.size(),
                        "「" + game + " · " + name + "」解析出 " + steps.size() + " 步，报文里 "
                                + stepsIn(packet) + " 步：" + packet);
                /* 逐步核：方向、按键、时长都得原样出现在那一行里，拼串时漏一个字段就断在这 */
                for (int i = 0; i < steps.size(); i++) {
                    Step s = steps.get(i);
                    String one = s.hatX + "," + s.hatY + ","
                            + Integer.toHexString(s.bits) + "," + (s.ms + s.gap);
                    assertTrue(packet.contains(one), "「" + game + " · " + name + "」第 " + (i + 1)
                            + " 步应为 " + one + "，报文是 " + packet);
                }
            }
        }
    }

    @Test
    @DisplayName("内置连招里两次攻击之间至少隔 150 毫秒")
    @Description("前提：内置连招表里的每一条，按帧表算出两次「面键从松到按」之间的间隔（只按方向不算，冲刺的双击本来就要快）。"
            + "期望：间隔不少于 150 毫秒（约 9 帧）。"
            + "失败会怎样：上一段攻击的硬直还没走完就按下一次，游戏把这一次吞掉——"
            + "三连只出两连，玩家看到的是「连招少一下」，日志里却一切正常。")
    void presetsLeaveRoomBetweenAttacks() {
        for (String game : MacroStore.GAMES) {
            for (String[] preset : MacroStore.presetsOf(game)) {
                String name = preset[1];
                List<Step> steps = MacroStore.parse(preset[2]);
                int releaseMs = 0;
                boolean heldBefore = false, seenAttack = false;
                for (Step s : steps) {
                    boolean attack = s.bits != 0;
                    if (!attack) {
                        releaseMs += s.ms + s.gap;
                        heldBefore = false;
                        continue;
                    }
                    if (heldBefore) continue;   /* a later frame of the same hold, not a new press */
                    if (seenAttack) {
                        assertTrue(releaseMs >= 150, "「" + game + " · " + name + "」两次攻击只隔 "
                                + releaseMs + " 毫秒，游戏会吞掉后一次：" + preset[2]);
                    }
                    seenAttack = true;
                    heldBefore = true;
                    releaseMs = 0;
                }
            }
        }
    }

    @Test
    @DisplayName("同一条连招镜像时只翻左右，上下和按键不动")
    @Description("前提：同一条招分别按原样与按住 R1（镜像）出包。期望：每一步的 x 取反，y 与按键位、时长逐字相同。"
            + "失败会怎样：镜像写成整步取反，朝右出的招会变成朝左，玩家按着 R1 走位却往反方向闪。")
    void flipMirrorsOnlyTheHorizontalAxis() {
        for (String game : MacroStore.GAMES) {
            for (String[] preset : MacroStore.presetsOf(game)) {
                String name = preset[1];
                List<Step> steps = MacroStore.parse(preset[2]);
                int[][] frames = new int[steps.size()][4];
                for (int i = 0; i < steps.size(); i++) {
                    Step s = steps.get(i);
                    frames[i][0] = s.hatX;
                    frames[i][1] = s.hatY;
                    frames[i][2] = s.bits;
                    frames[i][3] = s.ms + s.gap;
                }
                String plain = MacroWire.packet(0, frames, false);
                String flipped = MacroWire.packet(0, frames, true);
                String[] a = bodyOf(plain).split(";");
                String[] b = bodyOf(flipped).split(";");
                for (int i = 0; i < a.length; i++) {
                    String[] pa = a[i].split(",");
                    String[] pb = b[i].split(",");
                    int hx = Integer.parseInt(pa[0]);
                    assertTrue(Integer.parseInt(pb[0]) == -hx,
                            "「" + game + " · " + name + "」第 " + (i + 1) + " 步镜像后 x 应为 " + (-hx)
                                    + "，实际 " + pb[0]);
                    assertTrue(pb[1].equals(pa[1]) && pb[2].equals(pa[2]) && pb[3].equals(pa[3]),
                            "「" + game + " · " + name + "」第 " + (i + 1) + " 步镜像时把上下 / 按键 / 时长也改了："
                                    + a[i] + " -> " + b[i]);
                }
            }
        }
    }
}
