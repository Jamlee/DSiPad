import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jamlee.ds4ipad.core.KeyDeduper;
import com.jamlee.ds4ipad.core.MacroWire;
import com.jamlee.ds4ipad.core.PadFrame;
import com.jamlee.ds4ipad.core.PadProto;
import com.jamlee.ds4ipad.core.PortMove;
import com.jamlee.ds4ipad.core.Route;
import com.jamlee.ds4ipad.core.SlotPort;
import com.jamlee.ds4ipad.core.Stick8;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 行为场景：一条用例 = 给定情形 → 做了什么 → 该看到什么。
 *
 * 和单元测试问的不是同一件事：
 *   单元测试问「这个函数算得对不对」（给输入，断言输出）
 *   这里问「用户这么做，机器该有什么反应」（给情形，断言可观察的结果）
 *
 * 「假设 / 当」两段用 System.out 打出来，JUnit 会把 stdout 存进 <system-out>，
 * 报告里能直接看到这条用例当时站在什么前提下。
 */
@DisplayName("行为场景")
@Epic("单元 · 纯计算（small）")
class BehaviorTest {

    private static void 假设(String t) {
        System.out.println("假设：" + t);
    }

    private static void 当(String t) {
        System.out.println("当：" + t);
    }

    /* 期望/实际都写进断言消息，失败时报告里直接看到这两半；null 和空串都算「无」 */
    private static void 那么(String what, String expect, String actual) {
        assertEquals(norm(expect), norm(actual), what);
    }

    private static String norm(String s) {
        return s == null || s.isEmpty() ? "无" : s;
    }

    /* 把数组写成 "1,1" 这种人能读的形状 */
    private static String pairs(float[] v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v[i] == Math.rint(v[i]) ? String.valueOf((int) v[i]) : String.valueOf(v[i]));
        }
        return sb.toString();
    }

    @Test
    @DisplayName("按一下 L1+A，iPad 收到一张三帧的连招表")
    @Feature("连招")
    @Description("按下 L1+A，安卓把「三帧」的连招表整包发给 iPad。断言帧序、每帧时长与按键位都对。")
    void macroPacket() {
        int[][] frames = {{1, 0, 0x01, 70}, {0, 1, 0x00, 70}, {0, 0, 0x00, 70}};
        假设("连招配的是：右 70ms → 下 70ms → 停 70ms，端口 0，没按 R1");
        当("玩家按下 L1+A，安卓把整张帧表打成一条包");
        那么("报文", "MTRIG 0 1,0,1,70;0,1,0,70;0,0,0,70", MacroWire.packet(0, frames, false));
    }

    @Test
    @DisplayName("按住 R1 出招：左右翻，上下不翻")
    @Feature("连招")
    @Description("按住 R1 再按连招键。左右镜像（左变右、右变左），上下不变 —— 面向左和面向右用同一套连招。")
    void macroMirroredByR1() {
        int[][] frames = {{1, 0, 0x01, 70}, {0, 1, 0x00, 70}, {0, 0, 0x00, 70}};
        假设("同一张「右 → 下」的帧表");
        当("按住 R1 再触发，玩家期望整段招式镜像");
        那么("报文", "MTRIG 0 -1,0,1,70;0,1,0,70;0,0,0,70", MacroWire.packet(0, frames, true));
    }

    @Test
    @DisplayName("没配连招的键被按下：什么都不该发出去")
    @Feature("连招")
    @Description("按了没配连招的键。必须什么都不发：空表发过去会把 iPad 正在播的连招清掉。")
    void emptyMacroSendsNothing() {
        假设("这一格的连招是空的");
        当("玩家按了它");
        那么("报文", null, MacroWire.packet(0, new int[0][], false));
    }

    @Test
    @DisplayName("老化漂移 (0.20,0.10)：照原样上报，死区交给 RetroArch")
    @Feature("摇杆")
    @Description("DS4 用久了静止时摇杆会漂 0.2 左右。这一层不做死区，漂出来的方向原样给出去，"
            + "要不要让角色动由 RetroArch 的死区决定。失败会怎样：手机再滤一次，玩家会觉得杆要推很深才有反应。")
    void stickDriftIsPassedThrough() {
        float[] out = new float[2];
        假设("DS4 用久了静止时摇杆会漂 0.2 左右");
        当("采样到 x=0.20 y=0.10");
        Stick8.map(0.20f, 0.10f, out);
        那么("方向", "1,1", pairs(out));
    }

    @Test
    @DisplayName("推满右：只出右，不掺上下")
    @Feature("摇杆")
    @Description("推满右。期望横轴 1、纵轴 0，不掺上下分量。")
    void stickFullRightIsClean() {
        float[] out = new float[2];
        假设("摇杆推到最右，y 有轻微抖动");
        当("采样到 x=0.95 y=0.05");
        Stick8.map(0.95f, 0.05f, out);
        那么("方向", "1,0", pairs(out));
    }

    @Test
    @DisplayName("45° 斜推：两个轴一起给")
    @Feature("摇杆")
    @Description("45° 斜推（x≈0.7, y≈0.7）。两轴都要出满：格斗游戏里斜方向就是搓招的起手。")
    void stickDiagonalGivesBothAxes() {
        float[] out = new float[2];
        假设("摇杆推到右下 45°");
        当("采样到 x=0.8 y=0.8");
        Stick8.map(0.8f, 0.8f, out);
        那么("方向", "1,1", pairs(out));
    }

    @Test
    @DisplayName("同一个键被两个窗口各投递一次：只能报一次")
    @Feature("双路投递")
    @Description("同一个键被两个窗口（应用 + IME）各投一次。这里只该放行一条按下。"
            + "失败会怎样：一次按键被当成两次，确定键点不开。")
    void duplicateDeliveryReportedOnce() {
        KeyDeduper d = new KeyDeduper();
        假设("安卓把按键同时发给当前窗口和 IME，同一次按下会来两遍");
        当("0ms 第一次、20ms 第二次、100ms 第三次，都是同一个键按下");
        boolean first = d.dup(96, 0, 0);
        boolean second = d.dup(96, 0, 20);
        boolean third = d.dup(96, 0, 100);
        那么("第一次放行", "false", String.valueOf(first));
        那么("20ms 内那次被吞掉", "true", String.valueOf(second));
        那么("超出 40ms 窗口后重新放行", "false", String.valueOf(third));
    }

    @Test
    @DisplayName("iPad 换了主题，安卓要认出来")
    @Feature("主题同步")
    @Description("iPad 换主题后广播 THEME。安卓要认出这个 key 并落到本机的同一套皮肤上。"
            + "失败会怎样：iPad 已经换了，手机还是旧配色，看着像没连上。")
    void themeFromIpadIsRead() {
        假设("iPad 通过 9000 端口发来一句皮肤指令");
        当("收到 \"THEME jianma\"");
        那么("解析出的主题", "jianma", PadProto.themeOf("THEME jianma"));
        当("收到一条不是皮肤的包 \"PING 0\"");
        那么("解析出的主题", null, PadProto.themeOf("PING 0"));
    }

    @Test
    @DisplayName("iPad 探活：PING 0 必须回 PONG 0，空格不能少")
    @Feature("探活")
    @Description("iPad 发 PING 0 探活。安卓要回 PONG 0，中间那个空格不能少，少了 iPad 永远显示「等待设备上线」。")
    void probeGetsPong() {
        假设("iPad 每 0.5 秒发一次探针判断链路通不通");
        当("收到 \"PING 0\"");
        那么("应答", "PONG 0", PadProto.reply("PING 0"));
        当("收到不认识的一句 \"HELLO\"");
        那么("应答（让对面知道这口是活的）", "STATUS", PadProto.reply("HELLO"));
        当("收到皮肤包 \"THEME ink\"");
        那么("应答（皮肤包不需要回）", null, PadProto.reply("THEME ink"));
    }

    @Test
    @DisplayName("还没连上 iPad，按手柄不会发出任何包")
    @Feature("双路投递")
    @Description("刚装完、正在扫描、或者上一次连接被清掉的时候按手柄，必须一个包都不发。"
            + "破了这条，包会打到上次残留的地址上——别人的 iPad 动一下，自己的却没反应。")
    void noPacketBeforeBind() {
        假设("手机还没绑 iPad：没有目标地址，socket 可能已经建好");
        当("玩家按下手柄的任意键");
        那么("是否放行发包", "false", String.valueOf(Route.bound(true, false, true)));
        当("总线刚起来，socket 和地址都还没有");
        那么("是否放行发包", "false", String.valueOf(Route.bound(false, false, false)));
        当("地址绑好了，socket 也在");
        那么("是否放行发包", "true", String.valueOf(Route.bound(true, true, true)));
    }

    @Test
    @DisplayName("卡片上点 P3：iPad 收到的帧头是 2，不是 0")
    @Feature("端口分配")
    @Description("手柄还插在总线 0 号槽上，用户在卡片上把它指到 P3。发出去的帧头必须当场变成 2——"
            + "以前这里只认槽号，界面上标签翻成了 P3、包还从 0 出去，iPad 那头就是「切了没反应」。")
    void frameCarriesThePortOnItsCard() {
        String state = "1 0.000 0.000 0.000 0.000 0.000 0.000 0 0";
        假设("手柄物理上在 0 号槽，用户把这一路指到 P3");
        当("按一下 A，安卓按位号组包");
        那么("报文", "DS4P 2 7 " + state + " K", PadFrame.packet(SlotPort.wire(0, 3, false), 7, state));
    }

    @Test
    @DisplayName("换位之后，旧位号收到一句 GONE，iPad 上不留幽灵")
    @Feature("端口分配")
    @Description("iPad 那边一个位号就是一只手柄：某位号第一次收到包就建一只假手柄，旧的不会自己走"
            + "（P1 连 watchdog 都不回收）。所以「把这一路挪到 P3」必须补一句「P1 不要了」，"
            + "否则 iPad 上同一个格子里两个「未接」，RetroArch 里还多一只没人用的手柄。")
    void oldPortIsReleasedOnMove() {
        假设("这一路本来从 P1（位号 0）发，用户把它挪到 P3（位号 2）");
        当("下一帧算出要发的位置");
        int gone = PortMove.release(0, 2);
        那么("先放掉的旧位号", "0", String.valueOf(gone));
        那么("放号报文", "GONE 0", PadFrame.gone(gone));
        当("之后每一帧都还在 P3");
        那么("不该再说一次", "true",
                String.valueOf(PortMove.release(2, 2) == PortMove.NONE));
    }

    @Test
    @DisplayName("这一位设成 P空：按下去也一个包都不发")
    @Feature("端口分配")
    @Description("面板里选了 P空。手柄照抓、安卓本地照用，只是这一位不往 iPad 推。"
            + "以前静音只在界面上写了两个字，发送路径没查过，包照发——iPad 上就是「静音没反应」。")
    void mutedSlotSendsNoPacket() {
        假设("用户在面板里把这一位设成 P空");
        当("手柄继续被按着");
        那么("这一位还能不能发", "false",
                String.valueOf(SlotPort.wire(1, 2, true) != SlotPort.MUTED));
    }
}

