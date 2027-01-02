package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;

import com.jamlee.ds4ipad.MainActivity;
import com.jamlee.ds4ipad.SettingsActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 首页与设置页。这两页是人打开 App 之后一定会看到的东西：
 * 首页负责「连上 iPad、看到手柄」这条主线，设置页负责语言和日志这两个兜底入口。
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class MainScreenTest {

    private ActivityScenario<?> sc;

    @After
    public void tearDown() {
        if (sc != null) sc.close();
        sc = null;
        Screen.device().pressHome();
    }

    @Test
    @Doc("首页是这台手机上唯一的入口，第一眼能不能用就看它。"
            + "这条检查的是首页上那块「iPad 地址」区域真的画出来了，包含输入框、连接按钮这一整段。"
            + "它不在的典型原因是：首页布局在某次改动里整体塌了一层（比如某个容器忘了 addView），"
            + "或者页面起来就被一个异常顶掉、只剩背景色。这两种情况下 App 看起来是「打开就一片空白」，"
            + "人根本没法把地址填进去，也就没法开始连 iPad。文字是靠无障碍树读出来的，"
            + "读不到就意味着这块内容对读屏软件同样是不可见的，属于真坏了，不是测试太苛刻。")
    public void 首页显示iPad地址输入区() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("iPad 地址");
    }

    @Test
    @Doc("「虚拟手柄」是手上没有实体手柄时唯一的输入手段，入口丢了等于把这类用户彻底挡在门外。"
            + "这条只确认首页上这个入口的文字还在（「手柄源」行右端的按钮，以及没有手柄时提示语里提到的那句话）。"
            + "注意它不检查点击之后跳到哪一页——那是下一条和虚拟手柄那组用例负责的事；"
            + "把「入口存在」和「进去之后能用」分开断言，是为了失败时能一眼看出是入口被删了，还是页面本身有问题。")
    public void 首页有虚拟手柄入口() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("虚拟手柄");
    }

    @Test
    @Doc("卡片左下角那个 P1/P2 小按钮是换位号唯一的入口，换完卡片上写的字必须跟着变。"
            + "这条点开它、选一个和当前不同的位号，然后要求那张卡片上出现新的字，并数一遍位号按钮没多没少。"
            + "它守的是「界面写的位号」和「发包用的位号」是不是同一件事：以前卡片和发送两边都拿总线槽号，"
            + "一起错，看起来正常；只改一边的话，人点完 P3 界面还写着 P1，iPad 那头也什么都没变，"
            + "报出来就是「换 P 没反应」。没有手柄时这条自己点一次「＋ 虚拟手柄」备一张卡片，"
            + "虚拟手柄和实体手柄走的是同一段画卡片的代码。")
    public void 换位号后卡片上的字跟着改() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("iPad 地址");
        if (portChips().isEmpty()) {
            UiObject2 add = Screen.findText("虚拟手柄", 6000);
            assertNotNull("首页上找不到「虚拟手柄」入口，备不出一张卡片", add);
            add.click();
            SystemClock.sleep(1000);
        }
        List<UiObject2> before = awaitPortChips(8000);
        assertFalse("首页上一个位号按钮都没有，卡片没画出来", before.isEmpty());
        String from = chipTexts(before).get(0);
        String to = "P3".equals(from) ? "P4" : "P3";

        portChips().get(0).click();
        UiObject2 row = Screen.findText(to, 4000);
        assertNotNull("点位号按钮后没有出现「" + to + "」这一行", row);
        row.click();
        /* Wait for the panel to close, not a fixed sleep: portChips() matches every P1..P4
           text on screen, so while the panel is still up its rows count as chips and the
           size check below fails (or passes) for a reason that is not the code. The card
           itself now reads the picked port, so "P1..P4 nodes == chip count" means the panel
           is gone. awaitGone(to) would be wrong here: the picked text stays on the card. */
        long end = SystemClock.uptimeMillis() + 4000;
        while (portChips().size() != before.size() && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(150);
        }

        List<UiObject2> after = portChips();
        assertEquals("换位号后位号按钮的个数变了：换位不该多出或少掉卡片",
                before.size(), after.size());
        /* Read the texts, do not hold the objects: a node re-created between findObjects and
           getText answers StaleObjectException, and that says nothing about the code. */
        assertTrue("换到 " + to + " 之后卡片上仍然没有写 " + to + "，界面没跟着改",
                chipTexts(after).contains(to));
    }

    /**
     * The text of each chip, re-found once if a node went stale mid-read.
     *
     * <p>The card redraws itself whenever the bus reports a new slot, so a list captured a moment
     * earlier can point at nodes that no longer exist. The chip set is what the assertion is
     * about; which object instance answers is not.
     */
    private static List<String> chipTexts(List<UiObject2> chips) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < chips.size(); i++) {
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    out.add(chips.get(i).getText());
                    break;
                } catch (androidx.test.uiautomator.StaleObjectException stale) {
                    chips = portChips();
                    SystemClock.sleep(120);
                }
            }
        }
        return out;
    }

    /** 首页上所有「P1」…「P4」文字的节点，按排版顺序；端口面板关着时它们就是卡片上的位号按钮。 */
    private static List<UiObject2> portChips() {
        List<UiObject2> l = Screen.device().findObjects(By.text(Pattern.compile("^P[1-4]$")));
        return l == null ? new ArrayList<UiObject2>() : l;
    }

    /**
     * 等位号按钮出现，最多 timeoutMs。
     *
     * <p>备一张卡片是「点一下 + 界面重排」，固定 sleep 在慢机上就是抢跑：卡片还在排，这里已经数到
     * 零个按钮，报出来是「卡片没画出来」，而它其实只是还没画完。
     */
    private static List<UiObject2> awaitPortChips(long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        List<UiObject2> l = portChips();
        while (l.isEmpty() && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(200);
            l = portChips();
        }
        return l;
    }

    @Test
    @Doc("设置页承担两件容易被忽略、但少了就没法自救的事：把界面语言换成中文或英文，"
            + "以及进入运行日志。这条进页面后确认三样东西都在——语言下拉的标签、运行日志这一行、底部的保存按钮。"
            + "缺任何一样都有具体后果：缺语言下拉，英文用户只能硬看中文；缺运行日志入口，"
            + "真机上出问题就只能把手机连电脑抓 logcat；缺保存按钮，改完语言不会落盘，下次启动又变回去。")
    public void 从首页进设置页() {
        sc = Screen.open(SettingsActivity.class);
        Screen.mustSeeText("语言");
        assertNotNull("设置页找不到「运行日志」一行",
                Screen.scrollToTextStartsWith("运行日志", 5000, 2));
        Screen.mustSeeText("保存");
    }

    @Test
    @Doc("点「运行日志」这一行要能跳到日志页，页面标题必须还是「运行日志」，"
            + "并且带着「最近 200 行」这句说明——这两样同时在，说明进的是日志页本身，"
            + "而不是被别的页面接住、或者停在一个空壳上。"
            + "这条与上一条分工不同：上一条只证明入口画出来了，这一条证明它挂着点击事件、"
            + "点下去不会崩。日志页是这套东西唯一的现场证据来源——手柄扫不到、iPad 没回应、"
            + "主题推不过去，最后都是靠这一页的文字定位的。入口点不动，等于所有现场信息都拿不到。")
    public void 设置页能进运行日志() {
        sc = Screen.open(SettingsActivity.class);
        /* 等整页画完再点：页面刚起来时行还在排版，按当时的位置点下去会落在别的行上，
           报出来却是「日志页没打开」 */
        Screen.mustSeeText("语言");
        SystemClock.sleep(400);
        UiObject2 logRow = Screen.scrollToTextStartsWith("运行日志", 5000, 2);
        assertNotNull("设置页找不到可点的「运行日志」一行", logRow);
        logRow.click();
        /* 日志页要起一个 logcat 线程，冷启动时比别人慢一拍 */
        Screen.mustSeeText("最近 200 行", 10000);
    }

    @Test
    @Doc("这一条防的是「界面起来了但是一片空白」这种最难自查的故障。"
            + "做法是等页面画稳后整屏截图，掐掉顶部状态栏那一条，再每隔 7 个像素取一个颜色："
            + "真的画出卡片、标题、输入框、按钮时，App 自己那块区域颜色远超 8 种；"
            + "只剩背景色时是 1 到 2 种。以前不掐状态栏、阈值只要 3，"
            + "一条带图标和时钟的状态栏自己就能凑够 3 种颜色——App 整个塌成纯色也能过，"
            + "这条检查等于没设防。它比「读某个文字在不在」更粗，但覆盖面更广："
            + "漏掉一个 addView 时文字断言可能还是过的（别处也有这几个字），而整屏颜色会立刻塌下来。")
    public void 首页画出了内容不是纯色() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("iPad 地址");
        Bitmap b = Screen.shotStable();
        /* Skip the status bar: its clock and icons alone used to satisfy the old >=3 check
           while the app below was a single flat colour. Only the app's own area counts. */
        int top = b.getHeight() / 12;
        java.util.HashSet<Integer> colors = new java.util.HashSet<>();
        for (int y = top; y < b.getHeight(); y += 7) {
            for (int x = 0; x < b.getWidth(); x += 7) colors.add(b.getPixel(x, y));
        }
        assertTrue("App 区域只有 " + colors.size() + " 种颜色，界面多半是空白的", colors.size() >= 8);
    }

    @Test
    @Doc("下拉刷新是首页上唯一一条「我说了算」的入口：手柄列表平时靠轮询自己更新，"
            + "只有下拉会要求它立刻重扫一遍。这条按真手指的走法做一遍：按住往下拖过阈值，"
            + "标题必须变成「松开重新扫描」；松手以后标题必须收起，并且不能停在「重新扫描手柄…」。"
            + "前半条防的是手势没被接住（拖了半天没有任何提示，人以为这功能没了），"
            + "后半条防的是松手没触发刷新——刷新回调没跑，刷新中的状态就永远挂着，"
            + "标题会一直停在「重新扫描手柄…」，之后每一次下拉都被它挡掉，这就是「松开失效」。"
            + "判据只看文字：这层提示条和状态机是同一份代码驱动的，文字对不上就说明状态机没走到。")
    public void 下拉过阈值松手会重新扫描() {
        sc = Screen.open(MainActivity.class);
        awaitListReady();
        UiDevice d = Screen.device();

        long down = dragToThreshold(d);
        // 提示语必须当场出现：走到这里状态机已经过了阈值，标题要请人松手
        assertTrue("拖过阈值后没看到「松开重新扫描」，手势没被接住",
                Screen.findText("松开重新扫描", 3000) != null);

        lift(d, down);
        // 松手后状态机复位：两条提示语都该消失，尤其不能卡在「重新扫描手柄…」。
        // 收起是异步的（扫完一轮才换字），所以这里等它消失，不是「这一瞬间不在」。
        assertNull("松手后仍停在「重新扫描手柄…」，刷新回调没有收尾",
                Screen.awaitGone("重新扫描手柄", 6000));
        assertNull("松手后「松开重新扫描」没有收起",
                Screen.awaitGone("松开重新扫描", 2000));
    }

    @Test
    @Doc("同一页连拉两次，第二次还得是好的。这条防的是「第一次好用、第二次失效」："
            + "刷新回调没收尾时手势一直停在刷新中，之后无论拉多远都不再出提示，"
            + "人只会觉得下拉坏了，而且这一页没有别的入口能补救。"
            + "判据是第二次拖动时「松开重新扫描」必须再出现一次——它出现就说明 capture 又接住了手势。")
    public void 松手扫完还能再拉一次() {
        sc = Screen.open(MainActivity.class);
        awaitListReady();
        UiDevice d = Screen.device();

        lift(d, dragToThreshold(d));
        assertNull("第一次松手后仍停在「松开重新扫描」，提示条没收",
                Screen.awaitGone("松开重新扫描", 3000));

        long again = dragToThreshold(d);
        assertTrue("第二次下拉没有出现「松开重新扫描」，刷新之后手势没重新武装",
                Screen.findText("松开重新扫描", 3000) != null);
        lift(d, again);
    }

    /**
     * 等手柄列表真正布好再动手。
     *
     * 下拉刷的是手柄列表，不是 iPad：所以要等的是列表本体的标记——没有手柄时那句「还没有手柄」，
     * 有手柄时那行「实体手柄」。等「iPad 地址」只说明上面那张网络卡画出来了，下面这段列表还可能是空的。
     * 注入的 DOWN 走窗口派发：列表还没挂上时按下去没有接收者，整串拖动被丢掉，报出来却是「手势没被接住」。
     */
    private void awaitListReady() {
        /* 刚装完包的机器上首页一起来就压一层「需要打开无障碍」的对话框（卸载重装会把无障碍授权一起清掉），
           整棵可见树只剩它自己，列表自然读不到；不点掉这条会报成「列表没画出来」。 */
        Screen.closeOldTargetDialog();
        Screen.dismissFirstRunTip();
        /* 判据看视图本身，不看文字：列表里有一张卡时「还没有手柄」不出现，接的是屏幕手柄时
           「实体手柄」也不出现——按文字判会在「只剩一张虚拟手柄卡」的机器上误报没画出来。 */
        long end = SystemClock.uptimeMillis() + 8000;
        while (SystemClock.uptimeMillis() < end && !Screen.listLaidOut(sc)) {
            SystemClock.sleep(200);
        }
        assertTrue("首页的手柄列表没画出来（列表容器没挂上，或还没排版）", Screen.listLaidOut(sc));
        SystemClock.sleep(400);
    }

    @Test
    @Doc("无障碍没开是最常见的一种「装好了但不工作」：熄屏、切后台之后手柄就断了，"
            + "而首页看起来一切正常，人只会怀疑手柄或者 iPad。这条把那个前提摆出来——关掉无障碍服务、"
            + "清掉「已经提醒过」的标记，再冷启动首页——要求提示必须出现，并且带着「去打开」这个自救入口；"
            + "点「稍后」之后首页必须照常可用（「iPad 地址」读得到）。"
            + "前半条防的是提示被某次改动顺手删掉、或者判断条件写反（服务明明关着也不提示）；"
            + "后半条防的是提示框关不掉、把整个首页挡住，那等于用提示把人锁在门外。")
    public void 无障碍没开时会提示一次且还能用() throws Exception {
        UiDevice d = Screen.device();
        Context c = ApplicationProvider.getApplicationContext();
        String before = shell(d, "settings get secure enabled_accessibility_services").trim();
        /* 「同一个版本只提示一次」的标记存在 App 自己的 prefs 里；不清掉的话装过一遍之后就再也看不到提示 */
        c.getSharedPreferences("dsipad.ui", Context.MODE_PRIVATE).edit().remove("accAsked").apply();
        shell(d, "settings put secure enabled_accessibility_services null");
        try {
            sc = Screen.open(MainActivity.class);
            assertNotNull("无障碍关着，首页却没有提示打开",
                    Screen.findText("去打开", 8000));
            Screen.findText("稍后", 3000).click();
            Screen.mustSeeText("iPad 地址");
        } finally {
            shell(d, "settings put secure enabled_accessibility_services " + (before.isEmpty() ? "null" : before));
        }
    }

    /** 跑一条 shell，返回 stdout；设备侧没有 root，settings 是 shell 用户能改的那几个之一。 */
    private static String shell(UiDevice d, String cmd) {
        try {
            return d.executeShellCommand(cmd);
        } catch (java.io.IOException e) {
            throw new AssertionError("adb shell 失败：" + cmd + " — " + e);
        }
    }

    /**
     * 按住往下拖过阈值，但不松手；返回按下时刻，松手时得用同一个 downTime。
     * 坐标取屏幕中线偏下——首页那一段是列表本体，拖在这里才是真的拖列表。
     */
    private static long dragToThreshold(UiDevice d) {
        int x = d.getDisplayWidth() / 2;
        int y0 = (int) (d.getDisplayHeight() * 0.55f);
        long down = SystemClock.uptimeMillis();
        touch(MotionEvent.ACTION_DOWN, x, y0, down);
        SystemClock.sleep(120);
        touch(MotionEvent.ACTION_MOVE, x, y0 + 120, down);
        SystemClock.sleep(80);
        touch(MotionEvent.ACTION_MOVE, x, y0 + 220, down);
        SystemClock.sleep(80);
        touch(MotionEvent.ACTION_MOVE, x, y0 + 340, down);
        return down;
    }

    /** 松手：停在最后一帧的位置上抬起来，和真手指一样 */
    private static void lift(UiDevice d, long downTime) {
        touch(MotionEvent.ACTION_UP, d.getDisplayWidth() / 2,
                (int) (d.getDisplayHeight() * 0.55f) + 340, downTime);
    }

    /** 向应用窗口注入一个触摸事件，走的是和手指一样的派发路径。 */
    private static void touch(int action, int x, int y, long downTime) {
        MotionEvent e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(e);
        e.recycle();
    }
}
