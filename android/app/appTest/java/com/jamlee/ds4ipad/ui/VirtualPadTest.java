package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.UiDevice;

import com.jamlee.ds4ipad.VirtualPadActivity;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 屏幕手柄页（虚拟屏幕）。这一页整块是自绘 Canvas：没有控件树、没有可点的 View，
 * 所以断言只能落在「按下前后画面有没有真的变」上。
 *
 * 坐标不是猜的，是照着 PadView.onSizeChanged 里的布局算出来的：
 * 面键圆心在宽 82.5%、高 56% 处，四个面键各自往外偏 18% 屏高；
 * 左摇杆原位在宽 18%、高 52% 处，半径 17% 屏高。
 * 布局哪天改了，这里会先红——这正是我们要的：改了布局就该有人来复核这几条断言。
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
@RealScreen
public class VirtualPadTest {

    private ActivityScenario<?> sc;

    @After
    public void tearDown() {
        if (sc != null) sc.close();
        sc = null;
    }

    @Test
    @Doc("屏幕手柄页只该横屏。竖着拿手机、屏幕手柄挤成一列的话，两个拇指根本没法同时落在摇杆和面键上，"
            + "这页就等于废了。这条读的是当前显示区域的宽高比：宽必须大于高。"
            + "它同时能兜住另一种故障——Activity 的方向锁写在声明表里，"
            + "哪天被人顺手删了，这里会立刻红，而不是等到有人躺床上玩的时候才发现按键错位。")
    public void 屏幕手柄是横屏() {
        sc = Screen.open(VirtualPadActivity.class, "port", 0);
        Screen.awaitWindowFocus(sc, 10000);
        UiDevice d = Screen.device();
        assertTrue("宽 " + d.getDisplayWidth() + " 高 " + d.getDisplayHeight() + "，不是横屏",
                d.getDisplayWidth() > d.getDisplayHeight());
    }

    @Test
    @Doc("整页是不是真的画出来了。判据和首页那条一样但阈值更高：这页上至少要有摇杆圈、四个面键、"
            + "四个肩键、SELECT/START、以及几行文字，颜色种类远多于 5 种；"
            + "如果只剩背景色（比如 onDraw 里某个 shader 建设失败后整段跳过），颜色数会掉到个位数以下。"
            + "这一条不关心画得好看不好看，只关心「画了没有」，因为画不出来时其它触摸断言会连带全红，"
            + "而这条能第一时间把「渲染坏了」和「命中框坏了」区分开。")
    public void 手柄画出来了不是空白() {
        sc = Screen.open(VirtualPadActivity.class, "port", 0);
        Bitmap b = Screen.shot();
        java.util.HashSet<Integer> colors = new java.util.HashSet<>();
        for (int y = 0; y < b.getHeight(); y += 11) {
            for (int x = 0; x < b.getWidth(); x += 11) colors.add(b.getPixel(x, y));
        }
        assertTrue("只有 " + colors.size() + " 种颜色", colors.size() >= 5);
    }

    @Test
    @Doc("按住 ○（右下面键）时画面必须变亮。做法是手工造一个 ACTION_DOWN 注入到屏幕、按住不放、"
            + "截一张图，再和按下之前的图比：只要超过 0.08% 的像素变了就算通过。"
            + "为什么按住不放而不是点一下：这页的按键是「按住亮、松开灭」，"
            + "点一下的话截到的已经是松开后的画面，什么也看不出来。"
            + "这条失败通常意味着命中的矩形算错了位置——人会遇到「明明按在按钮上却没反应」，"
            + "而这种问题在真机上比崩还难查，因为没有任何报错。")
    public void 按住面键画面变亮() {
        sc = Screen.open(VirtualPadActivity.class, "port", 0);
        Screen.awaitWindowFocus(sc, 10000);
        UiDevice d = Screen.device();
        int w = d.getDisplayWidth(), h = d.getDisplayHeight();
        int x = (int) (w * 0.825f + h * 0.180f);
        int y = (int) (h * 0.56f);

        Bitmap before = Screen.shot();
        Bitmap pressed = pressAndShootUntilChange(x, y, before);
        release(x, y);
        double seen = Screen.diff(before, pressed);
        assertTrue("按住 ○ 后画面几乎没变（变化 "
                + String.format("%.4f", seen) + "），按键没有按下反馈",
                seen > 0.0008);
    }

    @Test
    @RealScreen
    @Doc("推左摇杆时摇杆帽要跟着手指走。做法是从摇杆原位按下，不动，再往右挪 10% 屏宽，然后截图比对。"
            + "它证明两件事：左侧那块操控区真的接管了触摸（而不是被上层某个透明层吃掉），"
            + "以及摇杆帽的绘制位置是跟着触点算的、不是画死在原位。"
            + "如果这一条红了而面键那条是绿的，问题就在「左侧区域判定」这一段逻辑上，"
            + "而不是整个 Canvas 的触摸都坏了——这正是把两条分开写的意义。")
    public void 推摇杆摇杆帽跟着走() {
        sc = Screen.open(VirtualPadActivity.class, "port", 0);
        Screen.awaitWindowFocus(sc, 10000);
        UiDevice d = Screen.device();
        int w = d.getDisplayWidth(), h = d.getDisplayHeight();
        int x = (int) (w * 0.180f), y = (int) (h * 0.52f);

        Bitmap before = Screen.shot();
        Bitmap dragged = dragAndShoot(x, y, x + (int) (w * 0.10f), y);
        release(x + (int) (w * 0.10f), y);
        assertTrue("推摇杆后画面几乎没变（变化 "
                + String.format("%.4f", Screen.diff(before, dragged)) + "）",
                Screen.diff(before, dragged) > 0.0008);
    }

    @Test
    @Doc("连开连关三次，每次都要是一张画满的页面。这页里有一批静态状态：当前按下的触点表、"
            + "摇杆的偏移、连招缓存、上一次选中的位号。退页面时如果哪个没清，第二次进来就会带着上次的残留，"
            + "典型表现是摇杆帽一开始就偏在一边、或者某个键一直是亮的。"
            + "这条每次重新打开都数一遍颜色种类，等于每次都要求「重新画满」，"
            + "能把这类「第一次好用、第二次白屏」的脏状态问题挡下来。")
    public void 连开三次都正常() {
        for (int i = 0; i < 3; i++) {
            sc = Screen.open(VirtualPadActivity.class, "port", 0);
            Bitmap b = Screen.shot();
            java.util.HashSet<Integer> colors = new java.util.HashSet<>();
            for (int y = 0; y < b.getHeight(); y += 17) {
                for (int x = 0; x < b.getWidth(); x += 17) colors.add(b.getPixel(x, y));
            }
            assertTrue("第 " + (i + 1) + " 次打开时界面是空的（只有 " + colors.size() + " 种颜色）",
                    colors.size() >= 5);
            sc.close();
            sc = null;
            SystemClock.sleep(400);
        }
    }

    // ---- 手势：按下不放，截完图再抬手 ----

    /**
     * 按住不放，一直截到画面确实变了为止，返回变化最大的那一张。
     *
     * 按下后的高亮是界面线程下一帧才画的，固定 sleep 280ms 在忙的时候会截到还没亮的帧，
     * 于是同一份代码一次绿一次红。这里改成按住期间反复截图，给它最多 2 秒。
     */
    private Bitmap pressAndShootUntilChange(int x, int y, Bitmap before) {
        long t = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(e);
        e.recycle();
        Bitmap best = Screen.shot();
        double bestDiff = Screen.diff(before, best);
        for (int i = 0; i < 8 && bestDiff <= 0.0008; i++) {
            SystemClock.sleep(220);
            Bitmap now = Screen.shot();
            double d = Screen.diff(before, now);
            if (d > bestDiff) { best = now; bestDiff = d; }
        }
        return best;
    }

    private Bitmap dragAndShoot(int x0, int y0, int x1, int y1) {
        long t = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y0, 0);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(down);
        down.recycle();
        SystemClock.sleep(120);
        MotionEvent move = MotionEvent.obtain(t, t + 200, MotionEvent.ACTION_MOVE, x1, y1, 0);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(move);
        move.recycle();
        SystemClock.sleep(280);
        return Screen.shot();
    }

    private void release(int x, int y) {
        long t = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(up);
        up.recycle();
        SystemClock.sleep(120);
    }
}
