package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.pm.ActivityInfo;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowInsets;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;

import com.jamlee.ds4ipad.MainActivity;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 横屏必须整窗全屏。手机是横着卡进手柄支架用的，那时状态栏（时间、WiFi、电量）会吃掉很矮的
 * 画面顶部一条；而系统还会在切前台、下拉通知、拔插之后自己把栏放回来。
 *
 * 这里不靠看截图，读的是窗口内边距：横屏时顶部内边距必须是 0（没有任何东西给状态栏让位），
 * 竖屏时必须大于 0（栏还在）。方向由 Activity 自己请求，不改系统设置，也不会影响别的用例。
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class FullscreenTest {

    private ActivityScenario<MainActivity> sc;

    @After
    public void tearDown() {
        if (sc != null) sc.close();
        sc = null;
        Screen.device().pressHome();
    }

    private static int topInset(MainActivity a) {
        View decor = a.getWindow().getDecorView();
        WindowInsets wi = decor.getRootWindowInsets();
        return wi == null ? -1 : wi.getSystemWindowInsetTop();
    }

    /**
     * Wait until the display really is in the wanted orientation.
     *
     * A fixed sleep was the flake: the request goes through, but this ROM finishes the rotation
     * somewhere between one and three seconds, and the case then read a portrait screen while
     * claiming the app had broken fullscreen. Polling says "give it time" without weakening the
     * assertion — when it never turns, the case still fails, just later.
     */
    private static boolean awaitOrientation(boolean landscape, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        boolean last = !landscape;
        while (SystemClock.uptimeMillis() < end) {
            last = Screen.landscape();
            if (last == landscape) return true;
            SystemClock.sleep(200);
        }
        return last == landscape;
    }

    /**
     * The window really is as wide as it is tall or the other way round.
     *
     * Checking the display's rotation is not enough: this ROM reports landscape while the activity
     * window is still portrait for a beat, and the case then read a 1080×2340 decor and called a
     * working fullscreen broken. Both have to agree before the insets are worth reading.
     */
    private boolean windowLandscape() {
        final boolean[] wide = new boolean[1];
        sc.onActivity(a -> {
            View d = a.getWindow().getDecorView();
            wide[0] = d.getWidth() > d.getHeight();
        });
        return wide[0];
    }

    private int awaitTopInset(boolean wantZero, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        int last = -1;
        while (SystemClock.uptimeMillis() < end) {
            if (windowLandscape() != wantZero) {
                SystemClock.sleep(300);
                continue;
            }
            final int[] got = new int[1];
            sc.onActivity(a -> got[0] = topInset(a));
            last = got[0];
            if (wantZero ? last == 0 : last > 0) return last;
            SystemClock.sleep(300);
        }
        return last;
    }

    @Test
    @Doc("横屏时状态栏与导航栏都不该留在画面上。判据是窗口顶部内边距为 0：只要它大于 0，"
            + "就说明系统栏还占着一条、内容被整体往下推了。失败通常意味着沉浸式标志没生效——"
            + "比如只在 onCreate 设过一次，转屏重建走的是另一条路径，或者被别的 setSystemUiVisibility 覆盖掉。")
    public void 横屏时顶部不留系统栏() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("iPad 地址");

        sc.onActivity(a -> a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        assertTrue("转屏后不是横屏", awaitOrientation(true, 6000));
        int top = awaitTopInset(true, 6000);
        final int[] vis = new int[1];
        final int[] wf = new int[1];
        final boolean[] focus = new boolean[1];
        final int[] size = new int[2];
        sc.onActivity(a -> {
            View d = a.getWindow().getDecorView();
            vis[0] = d.getSystemUiVisibility();
            wf[0] = a.getWindow().getAttributes().flags;
            focus[0] = d.hasWindowFocus();
            size[0] = d.getWidth();
            size[1] = d.getHeight();
        });
        assertEquals("横屏里状态栏还占着顶部（flags=0x" + Integer.toHexString(vis[0])
                + " win=0x" + Integer.toHexString(wf[0]) + " focus=" + focus[0]
                + " decor=" + size[0] + "x" + size[1] + "）", 0, top);
    }

    @Test
    @Doc("转回竖屏时状态栏要回来。全屏只在横屏成立，竖屏把它一起藏了的话，用户既看不到时间电量，"
            + "也没有下拉通知的位置，等于把系统的一部分吃掉了。这一条同时兜住「只进不出」的写法——"
            + "横屏设了全屏却忘了在竖屏撤销。")
    public void 竖屏时状态栏回来() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("iPad 地址");

        sc.onActivity(a -> a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        assertTrue("转回后仍是横屏", awaitOrientation(false, 6000));
        int top = awaitTopInset(false, 6000);
        assertTrue("竖屏里状态栏不见了，顶部内边距 " + top, top > 0);
    }
}
