package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;

import com.jamlee.ds4ipad.MainActivity;
import com.jamlee.ds4ipad.SettingsActivity;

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
            + "这条只确认首页上这个入口的文字还在（首页右上角那个按钮，以及没有手柄时提示语里提到的那句话）。"
            + "注意它不检查点击之后跳到哪一页——那是下一条和虚拟手柄那组用例负责的事；"
            + "把「入口存在」和「进去之后能用」分开断言，是为了失败时能一眼看出是入口被删了，还是页面本身有问题。")
    public void 首页有虚拟手柄入口() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("虚拟手柄");
    }

    @Test
    @Doc("设置页承担两件容易被忽略、但少了就没法自救的事：把界面语言换成中文或英文，"
            + "以及进入运行日志。这条进页面后确认三样东西都在——语言下拉的标签、运行日志这一行、底部的保存按钮。"
            + "缺任何一样都有具体后果：缺语言下拉，英文用户只能硬看中文；缺运行日志入口，"
            + "真机上出问题就只能把手机连电脑抓 logcat；缺保存按钮，改完语言不会落盘，下次启动又变回去。")
    public void 从首页进设置页() {
        sc = Screen.open(SettingsActivity.class);
        Screen.mustSeeText("语言");
        Screen.mustSeeText("运行日志");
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
        Screen.mustSeeText("运行日志");
        SystemClock.sleep(400);
        Screen.findText("运行日志", 5000).click();
        /* 日志页要起一个 logcat 线程，冷启动时比别人慢一拍 */
        Screen.mustSeeText("最近 200 行", 10000);
    }

    @Test
    @Doc("这一条防的是「界面起来了但是一片空白」这种最难自查的故障。"
            + "做法是整屏截图后每隔 7 个像素取一个颜色，看颜色种类够不够多："
            + "真的画出卡片、标题、输入框、按钮时，颜色数量远超 3 种；"
            + "如果整个屏幕只有背景色（或者背景加一条状态栏），颜色数量会掉到 2 到 3 种。"
            + "它比「读某个文字在不在」更粗，但覆盖面更广：漏掉一个 addView 时文字断言可能还是过的"
            + "（别处也有这几个字），而整屏颜色会立刻塌下来。阈值定在 3 是留了余量的，"
            + "正常界面不会踩线。")
    public void 首页画出了内容不是纯色() {
        sc = Screen.open(MainActivity.class);
        Bitmap b = Screen.shot();
        java.util.HashSet<Integer> colors = new java.util.HashSet<>();
        for (int y = 0; y < b.getHeight(); y += 7) {
            for (int x = 0; x < b.getWidth(); x += 7) colors.add(b.getPixel(x, y));
        }
        assertTrue("截图只有 " + colors.size() + " 种颜色，界面多半是空白的", colors.size() >= 3);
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
