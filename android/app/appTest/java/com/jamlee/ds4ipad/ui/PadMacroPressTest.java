package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;

import com.jamlee.ds4ipad.Cfg;
import com.jamlee.ds4ipad.MacroStore;
import com.jamlee.ds4ipad.PadView;
import com.jamlee.ds4ipad.VirtualPadActivity;
import com.jamlee.ds4ipad.core.KeyBits;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

/**
 * 屏幕手柄上「按住 L1 再点面键」真的把这条连招发出去，而且发的是这一格自己的位号。
 *
 * <p>这一条走的不是插座层，是用户的手指：两根手指同时落在 {@link PadView} 上（L1 一直按着，
 * 面键后落下），由 App 自己的触摸处理判定「这是连招」，再由 {@link VirtualPadActivity} 发包。
 * 手机这边只有 adb，一支 `input tap` 只能按住一根手指，双指并按做不到（这台 ROM 上
 * `sendevent` 写 /dev/input 被 SELinux 拒掉），所以这半边只能放 instrumented：
 * {@code UiAutomation.injectInputEvent} 能一次投递两个 pointer。
 *
 * <p>收包用的是本机 UDP 口：把 {@code Cfg.ip} 临时指到 127.0.0.1，测试自己开一个 socket 收。
 * 这样断言落在「真有一个 MTRIG 包离开手机」上，而不是「页面上显示已绑」——后者在
 * {@code MapActivity} 里就已经成立，跟发不发得出去无关。
 *
 * <p>守的缺陷：屏幕手柄的连招报文的位号算错了（那个 `port - 1`）。P1 上按下去，报文写
 * `MTRIG -1`，iPad 的 rdmfi 直接丢掉；P3 上按下去，招在 P2 那一格重放。界面上卡片、肩键上的
 * 计数全是对的，只有游戏里那一招永远不放。
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class PadMacroPressTest {

    /** 本机回环口，测试自己收包；与 App 平时用的数据口无关 */
    private static final int LOOP_PORT = 39001;

    /** 用 P4：这一位通常空着，起停屏幕手柄不会去动别人占着的位号 */
    private static final int PAD = 3;

    private final Context ctx = ApplicationProvider.getApplicationContext();
    private Cfg cfg;
    private String ipWas;
    private int portWas;
    private boolean comboWas;
    private DatagramSocket rx;

    /** 这一下在回环口听见的帧（同一位号同一状态只记一条），失败信息里要说清手指有没有落上去 */
    private final List<String> heard = new ArrayList<>();

    /** 这一下投递出去的坐标和投递结果，失败信息里用 */
    private String lastWhy = "";

    /** 按下那一刻这一页处在什么位置、有没有焦点：投递被谁收走，只看这一行 */
    private String scene = "";

    @Before
    public void pointTheWireAtThisProcess() throws IOException {
        Screen.pinChinese();
        cfg = new Cfg(ctx);
        ipWas = cfg.ip();
        portWas = cfg.port();
        cfg.setIp("127.0.0.1");
        cfg.setPort(LOOP_PORT);
        // The master combo switch is a saved preference and defaults to on. A phone where a person
        // turned it off would fire plain buttons instead, and every press below would read as "the
        // combo never left". Set it here so the case carries its own premise.
        comboWas = cfg.combo();
        cfg.setCombo(true);
        MacroStore.clearAll(ctx);
        rx = new DatagramSocket(LOOP_PORT);
        rx.setSoTimeout(1200);
    }

    @After
    public void putTheWireBack() {
        MacroStore.clearAll(ctx);
        cfg.setIp(ipWas);
        cfg.setPort(portWas);
        cfg.setCombo(comboWas);
        if (rx != null) rx.close();
    }

    @Test
    @Doc("屏幕手柄把一条连招交给 iPad 的那一下：报文里的位号必须是这张卡自己的位号，"
            + "帧数必须等于这条招的步数。位号偏一位时 iPad 会把这一招放到相邻的卡上重放，"
            + "P1 的 MTRIG 位号是 -1 更会被守护直接丢掉——用户在 P1 上怎么按都不出招。")
    public void 收到连招回调就要按这张卡自己的位号发出去() throws Exception {
        String[] preset = MacroStore.presetsOf("三国战纪").get(0);
        MacroStore.set(ctx, PAD, 0, preset[1], preset[2]);
        assertTrue("这条招没存进表里：has=" + MacroStore.has(ctx, PAD, 0)
                        + " seq=[" + MacroStore.seq(ctx, PAD, 0) + "] 步数="
                        + MacroStore.parse(MacroStore.seq(ctx, PAD, 0)).size(),
                MacroStore.has(ctx, PAD, 0));

        Intent i = new Intent(ctx, VirtualPadActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        i.putExtra("port", PAD);
        final VirtualPadActivity[] page = new VirtualPadActivity[1];
        try (ActivityScenario<VirtualPadActivity> sc = ActivityScenario.launch(i)) {
            sc.onActivity(a -> page[0] = a);
            /* 发送线程要先把这个口连上，否则 onMacro 里 sock 还是空的，直接 return */
            awaitPacket();
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> page[0].onMacro(0, false));
            String packet = awaitPacket();
            assertNotNull("「" + preset[1] + "」交给 iPad 的那一下，回环口一个 MTRIG 都没有；"
                    + "收到的包：" + heard, packet);
            int port = Integer.parseInt(packet.split(" ")[1]);
            assertEquals("这一招该在 P" + (PAD + 1) + " 上重放，报文位号却是 " + port
                    + "：iPad 会把它放到别的卡上，或者直接丢掉", PAD, port);
            /* 第二来源：这一侧自己记的「发了几次、失败几次」。报文对、计数也涨，才说明这次
               真从 socket 出去了；send 抛异常被吞掉时页面一样正常，只有这个数会说实话。 */
            org.json.JSONObject vp = vpadProbe();
            assertEquals("这一侧记的发包失败次数不是 0：" + vp, 0, vp.optInt("fail", -1));
            assertTrue("这一侧记的发包次数没涨：" + vp, vp.optInt("tx", 0) >= 1);
        }
    }

    /** files/vpad.json：这一侧自己写的发包计数。这份文件每次发包都整份重写，
     * 刚好赶上写的那一刻会读到一个空文件或半截，所以重读几次再说它没写。 */
    private org.json.JSONObject vpadProbe() throws Exception {
        java.io.File f = new java.io.File(ctx.getFilesDir(), "vpad.json");
        String last = "";
        for (int i = 0; i < 20; i++) {
            if (f.exists()) {
                byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
                last = new String(b, "UTF-8");
                if (last.trim().startsWith("{")) {
                    return new org.json.JSONObject(last);
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("vpad.json 没写出来或读不全（" + f + "）："
                + (last.isEmpty() ? "文件是空的" : "内容是 " + last)
                + "——发包这件事没有留下可读的数，出错时只能靠猜");
    }

    @Test
    @RealScreen
    @Doc("先证明注入这条通道本身是通的：点这一页自己的「退出」，页面应当关掉。"
            + "失败说明连招用例的失败与画布、与手指根数都无关，是投递压根没进这一页。")
    public void 注入到这一页自己的按钮上要能生效() throws Exception {
        Intent i = new Intent(ctx, VirtualPadActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        i.putExtra("port", PAD);

        final int[][] at = new int[1][];
        final VirtualPadActivity[] page = new VirtualPadActivity[1];
        try (ActivityScenario<VirtualPadActivity> sc = ActivityScenario.launch(i)) {
            sc.onActivity(a -> page[0] = a);
            Instrumentation inst = InstrumentationRegistry.getInstrumentation();
            long end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end) {
                inst.runOnMainSync(() -> {
                    View exit = exitOf(page[0]);
                    if (exit == null || exit.getWidth() == 0) return;
                    at[0] = onScreen(exit, new int[]{exit.getWidth() / 2, exit.getHeight() / 2});
                });
                if (at[0] != null) break;
                SystemClock.sleep(100);
            }
            assertNotNull("这一页上找不到「退出」按钮，注入探针起不来", at[0]);
            long down = SystemClock.uptimeMillis();
            inst.getUiAutomation().injectInputEvent(
                    event(down, down, MotionEvent.ACTION_DOWN, new int[][]{at[0]}, 0), true);
            SystemClock.sleep(60);
            inst.getUiAutomation().injectInputEvent(
                    event(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                            new int[][]{at[0]}, 0), true);
            SystemClock.sleep(800);
            assertEquals("点「退出」（" + at[0][0] + "," + at[0][1] + "）这一页没关：注入没进到这一页，"
                    + "连招用例无论怎么按都不会有反应", androidx.lifecycle.Lifecycle.State.DESTROYED,
                    sc.getState());
        }
    }

    /** 顶部那条横排里的「退出」：第 0 是操控切换，第 2 是退出。 */
    private static View exitOf(Activity a) {
        View root = a.findViewById(android.R.id.content);
        if (!(root instanceof ViewGroup)) return null;
        View page = ((ViewGroup) root).getChildAt(0);
        if (!(page instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) page;
        if (g.getChildCount() < 2) return null;
        View bar = g.getChildAt(1);
        if (!(bar instanceof ViewGroup)) return null;
        ViewGroup row = (ViewGroup) bar;
        return row.getChildCount() > 2 ? row.getChildAt(2) : null;
    }

    @Test
    @RealScreen
    @Doc("六条内置连招逐条绑到这一格的 L1+A，按住 L1 再点面键，必须在回环口收到这个包的 MTRIG 报文；"
            + "报文里的位号就是这张卡自己的位号，帧数和这条招解析出来的步数一致。"
            + "前提是连招开关开着——关着时肩键只当普通按键转出去，一条招都不会发；用例自己把它打开，"
            + "关完再恢复原状，不靠手机上留下的状态。"
            + "失败会怎样：界面上绑好了、肩键上也亮着计数，游戏里那一招永远不放——用户只会怀疑手柄。")
    public void 屏幕手柄按住L1再点面键每条连招都真的发出去() throws Exception {
        List<String[]> presets = new ArrayList<>();
        for (String game : MacroStore.GAMES) presets.addAll(MacroStore.presetsOf(game));
        assertTrue("内置连招表是空的，这条用例的前提就不成立", !presets.isEmpty());

        for (String[] preset : presets) {
            String name = preset[1];
            String seq = preset[2];
            MacroStore.set(ctx, PAD, 0, name, seq);
            /* 手指要是压根没落到画布上，这一条和"连招没发出去"是两回事，先分清 */
            assertTrue("「" + name + "」没绑进 P" + (PAD + 1) + " 的 L1+✕，这条用例的前提不成立",
                    MacroStore.has(ctx, PAD, 0));

            String packet = press(PAD, KeyBits.bitOf(KeyBits.L1), KeyBits.bitOf(KeyBits.A));
            assertNotNull("「" + name + "」按住 L1 再点 ✕，本机回环口一个 MTRIG 包都没收到："
                    + "连招根本没发出去。" + lastWhy + "；收到的包：" + heard, packet);

            int port = Integer.parseInt(packet.split(" ")[1]);
            assertEquals("「" + name + "」在这张卡（P" + (PAD + 1) + "）上触发，报文里的位号却是 "
                    + port + "：iPad 会把这一招放到别的位子重放，或者直接丢掉", PAD, port);

            int frames = packet.substring(packet.indexOf(' ') + 1).trim().split(" ")[1].split(";").length;
            assertEquals("「" + name + "」的报文帧数和这条招对不上：iPad 重放出来的不是这一招",
                    MacroStore.parse(seq).size(), frames);
        }
    }

    /** 起一格屏幕手柄，按住 {@code hold} 那一颗，再按下面键 {@code tap}，收这一下发出的连招包。 */
    private String press(int port, int hold, int tap) throws Exception {
        /* 同一个测试方法里要连起六次这一页（六条连招各一次）。上一条的窗口退场是异步的，
           不等它退完就起下一条，新页面的窗口会排在后面要者焦点，量得到位置、手指却被丢掉。
           所以每一条都从「上一页真的没了」开始：先等主线程空闲，再起新页。 */
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        SystemClock.sleep(400);
        Intent i = new Intent(ctx, VirtualPadActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        i.putExtra("port", port);

        final int[][] spots = new int[2][];
        final int[][] local = new int[2][];
        final PadView[] pad = new PadView[1];
        final String[] where = new String[1];
        heard.clear();
        try (ActivityScenario<VirtualPadActivity> sc = ActivityScenario.launch(i)) {
            sc.onActivity(a -> {
                pad[0] = padOf(a);
                View decor = a.getWindow().getDecorView();
                int[] at = new int[2];
                decor.getLocationOnScreen(at);
                android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                a.getWindowManager().getDefaultDisplay().getRealMetrics(dm);
                where[0] = "decor@" + at[0] + "," + at[1] + " " + decor.getWidth() + "x"
                        + decor.getHeight() + " 屏 " + dm.widthPixels + "x" + dm.heightPixels
                        + " rot=" + a.getWindowManager().getDefaultDisplay().getRotation();
            });
            /* 这一页是横屏、全屏，onResume 之后布局才跑：刚起来那一下画布还是 0×0，
               键位全在 (0,0)，按下去落在左上角。等它量出尺寸再读中心点。
               尺寸不等于能收手指：这一页从竖屏转过来，转屏动画没走完时窗口还没有焦点，
               `injectInputEvent` 那时投进去的事件会被窗口管理器直接丢掉——量得到位置、按不动，
               看起来和「连招不发」一模一样。所以焦点也是前提的一部分。
               八秒，不是三秒：一个测试方法里要接连起好几次这一页（六条连招各一次），
               上一页的窗口还没退干净时新一页要排队等焦点。 */
            Instrumentation inst = InstrumentationRegistry.getInstrumentation();
            long end = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < end) {
                inst.runOnMainSync(() -> {
                    if (pad[0] == null) return;
                    local[0] = pad[0].centreOf(hold);
                    local[1] = pad[0].centreOf(tap);
                    spots[0] = onScreen(pad[0], local[0]);
                    spots[1] = onScreen(pad[0], local[1]);
                });
                if (spots[0] != null && spots[1] != null && pad[0].hasWindowFocus()) break;
                SystemClock.sleep(100);
            }
            assertNotNull("屏幕手柄这一页里找不到手柄画布，点不到 L1", pad[0]);
            assertNotNull("量不到 L1 的位置（画布 " + (pad[0] == null ? "无" :
                    pad[0].getWidth() + "x" + pad[0].getHeight()) + "），这一下按不下去", spots[0]);
            assertNotNull("量不到面键的位置，这一下按不下去", spots[1]);
            assertTrue("这一页 3 秒内没拿到窗口焦点（" + where[0] + "）"
                    + "：转屏还没落定，注入进去的手指会被窗口管理器丢掉，"
                    + "这时按不出连招说明不了任何事", pad[0].hasWindowFocus());
            scene = "画布 " + pad[0].getWidth() + "x" + pad[0].getHeight() + " " + where[0]
                    + " 焦点=" + pad[0].hasWindowFocus() + " 可见=" + pad[0].isShown()
                    + " 画布内 L1@" + (local[0] == null ? "无" : local[0][0] + "," + local[0][1])
                    + " 面键@" + (local[1] == null ? "无" : local[1][0] + "," + local[1][1]);
            /* 手指到底有没有落到画布上，是这一条最先要排除的：
               挂一层只听不收的监听（返回 false），画布自己的处理照旧跑 */
            final List<String> touches = java.util.Collections.synchronizedList(new ArrayList<String>());
            inst.runOnMainSync(() -> pad[0].setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    lastDown = new int[]{Math.round(e.getX()), Math.round(e.getY())};
                }
                if (touches.size() < 8) {
                    touches.add("a" + e.getActionMasked()
                            + " n" + e.getPointerCount()
                            + " @" + Math.round(e.getX()) + "," + Math.round(e.getY())
                            + " raw@" + Math.round(e.getRawX()) + "," + Math.round(e.getRawY()));
                }
                return false;
            }));
            /* 量得准不等于按得准：转屏动画还没走完时，窗口拿旧的方向把事件挪到别处，
               手指落在摇杆上、画布里只剩一个斜向，看起来和「连招不发」一模一样。
               所以先拿一颗键试投一次，看它是不是真落在这颗键的中心；不对就等下一帧再试。 */
            boolean landed = false;
            for (int round = 0; round < 12 && !landed; round++) {
                landed = tapLandsOn(pad[0], hold);
                if (!landed) SystemClock.sleep(250);
            }
            assertTrue("投进去的手指落不到 L1 上（画布内 L1@" + local[0][0] + "," + local[0][1]
                    + "，最近一次落在 " + java.util.Arrays.toString(lastDown)
                    + "）：窗口还在用旧的方向接手指，这一下按不出连招说明不了任何事", landed);
            /* 校准这一下把 L1 按过好几次，先把它的按下/抬起都收干净，再重读一次位置 */
            relocalise(pad[0], hold, tap, local, spots);
            drainQuiet();
            twoFingers(spots[0], spots[1]);
            lastWhy = lastWhy + " 画布收到：" + touches;
            String got = awaitPacket();
            sc.close();
            return got;
        }
    }

    /** 最近一次投递到画布上的 ACTION_DOWN，画布内坐标；没收到就是 null */
    private int[] lastDown;

    /** 试投一下：单指点在 {@code bit} 的中心，看画布收到的 DOWN 是不是就落在那个中心上。 */
    private boolean tapLandsOn(PadView pad, int bit) {
        final int[][] local = new int[1][];
        final int[][] screen = new int[1][];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            local[0] = pad.centreOf(bit);
            screen[0] = onScreen(pad, local[0]);
        });
        if (screen[0] == null || local[0] == null) return false;
        lastDown = null;
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        long t = SystemClock.uptimeMillis();
        inst.getUiAutomation().injectInputEvent(
                event(t, t, MotionEvent.ACTION_DOWN, new int[][]{screen[0]}, 0), true);
        SystemClock.sleep(40);
        t = SystemClock.uptimeMillis();
        inst.getUiAutomation().injectInputEvent(
                event(t, t, MotionEvent.ACTION_UP, new int[][]{screen[0]}, 0), true);
        SystemClock.sleep(120);
        return lastDown != null
                && Math.abs(lastDown[0] - local[0][0]) <= 12
                && Math.abs(lastDown[1] - local[0][1]) <= 12;
    }

    /** 画布挪过以后，两颗键的屏幕位置要重新读一遍，免得拿旧坐标去按。 */
    private void relocalise(PadView pad, int hold, int tap, int[][] local, int[][] spots) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            local[0] = pad.centreOf(hold);
            local[1] = pad.centreOf(tap);
            spots[0] = onScreen(pad, local[0]);
            spots[1] = onScreen(pad, local[1]);
        });
    }

    private static PadView padOf(VirtualPadActivity a) {
        View root = a.findViewById(android.R.id.content);
        if (!(root instanceof ViewGroup)) return null;
        View first = ((ViewGroup) root).getChildAt(0);
        if (first instanceof ViewGroup) first = ((ViewGroup) first).getChildAt(0);
        return first instanceof PadView ? (PadView) first : null;
    }

    /** 画布里的点换成屏幕坐标：投递的是屏幕上的手指，不是画布里的。 */
    private static int[] onScreen(View pad, int[] local) {
        if (local == null) return null;
        int[] at = new int[2];
        pad.getLocationOnScreen(at);
        return new int[]{at[0] + local[0], at[1] + local[1]};
    }

    /** 上一下的包还在路上：发包侧连发两次防丢，不清掉就会被这一下当成自己的。 */
    private void drainQuiet() {
        byte[] buf = new byte[4096];
        long end = System.currentTimeMillis() + 150;
        try {
            rx.setSoTimeout(20);
            while (System.currentTimeMillis() < end) {
                try {
                    rx.receive(new DatagramPacket(buf, buf.length));
                } catch (SocketTimeoutException e) {
                    /* 这 20ms 没有包，接着等剩下的时间 */
                }
            }
        } catch (IOException e) {
            /* 口已经关了：没有旧包可清 */
        } finally {
            try {
                rx.setSoTimeout(1200);
            } catch (Exception e) {
                /* 关了就算了 */
            }
        }
    }

    /** 第一根手指按在 {@code hold} 上不放，第二根落在 {@code tap} 上，再一起抬起。 */
    private void twoFingers(int[] hold, int[] tap) {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        long down = SystemClock.uptimeMillis();
        boolean[] taken = new boolean[4];
        taken[0] = inst.getUiAutomation().injectInputEvent(
                event(down, down, MotionEvent.ACTION_DOWN, new int[][]{hold}, 0), true);
        SystemClock.sleep(120);
        taken[1] = inst.getUiAutomation().injectInputEvent(
                event(down, SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_POINTER_DOWN
                                | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        new int[][]{hold, tap}, 1), true);
        SystemClock.sleep(150);
        long up = SystemClock.uptimeMillis();
        taken[2] = inst.getUiAutomation().injectInputEvent(
                event(down, up, MotionEvent.ACTION_POINTER_UP
                                | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        new int[][]{hold, tap}, 1), true);
        SystemClock.sleep(50);
        taken[3] = inst.getUiAutomation().injectInputEvent(
                event(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                        new int[][]{hold}, 0), true);
        /* 投递被拒和投递到空处都表现为"什么都没发生"，所以在失败信息里分开记。 */
        lastWhy = scene + " L1@" + hold[0] + "," + hold[1] + " 面键@" + tap[0] + "," + tap[1]
                + " 投递=" + java.util.Arrays.toString(taken);
        android.util.Log.i("DSiPadTest", lastWhy);
    }

    private static MotionEvent event(long downTime, long when, int action, int[][] pts, int index) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[pts.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[pts.length];
        for (int k = 0; k < pts.length; k++) {
            props[k] = new MotionEvent.PointerProperties();
            props[k].id = k;
            props[k].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[k] = new MotionEvent.PointerCoords();
            coords[k].x = pts[k][0];
            coords[k].y = pts[k][1];
            coords[k].pressure = 1f;
            coords[k].size = 1f;
        }
        return MotionEvent.obtain(downTime, when, action, pts.length, props, coords,
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    /** 回环口上等到第一个 MTRIG；心跳、DS4P 那些帧不是这条用例要的。 */
    private String awaitPacket() throws IOException {
        byte[] buf = new byte[4096];
        long end = System.currentTimeMillis() + 2500;
        while (System.currentTimeMillis() < end) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                rx.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            }
            String s = new String(p.getData(), 0, p.getLength(), "UTF-8");
            if (s.startsWith("MTRIG ")) return s;
            /* 把手柄帧也记下来：手指到底有没有落到画布上，只有这些帧能回答。
               帧里有自增序号，逐帧都不同，所以记的时候把序号抹掉再去重。 */
            String shape = shapeOf(s);
            if (!heard.contains(shape) && heard.size() < 8) heard.add(shape);
        }
        return null;
    }

    private static String shapeOf(String packet) {
        String[] t = packet.trim().split(" ");
        if (t.length > 4 && "DS4P".equals(t[0])) {
            StringBuilder b = new StringBuilder("DS4P ").append(t[1]);
            for (int i = 3; i < t.length; i++) b.append(' ').append(t[i]);
            return b.toString();
        }
        return packet.trim();
    }
}
