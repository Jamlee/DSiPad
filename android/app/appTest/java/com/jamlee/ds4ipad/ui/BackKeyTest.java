package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.pm.ActivityInfo;
import android.os.SystemClock;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.uiautomator.UiDevice;

import com.jamlee.ds4ipad.MainActivity;
import com.jamlee.ds4ipad.core.Immersive;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 沉浸式不能把返回键吃掉。
 *
 * 手机是横着卡进手柄支架用的，所以横屏时整窗全屏。全屏该藏的是系统栏，不是返回键：人想离开
 * 这个 App 时，返回是唯一一个不占屏幕的出口。写成「隐藏系统栏的同时也拦掉返回」是这类代码
 * 最常见的一种走样（把 immersive 当 kiosk 用，或者加了个 onBackPressed 分支忘了留出口），
 * 表现是画面一切正常、返回按下去没反应，人只能去最近任务里划掉。
 *
 * 判据是前台包名：按完返回、本 App 不再是前台，才算真的退出了。只看某个文字消失不够——
 * 页面被别的东西盖住时文字也会消失，而 App 还在前台。
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class BackKeyTest {

    private static final String PKG = "com.jamlee.ds4ipad";

    private ActivityScenario<MainActivity> sc;

    @After
    public void tearDown() {
        if (sc != null) sc.close();
        sc = null;
        Screen.device().pressHome();
    }

    @Test
    @RealScreen
    @Doc("横屏沉浸式开着时按返回键，App 必须退出。前半段先确认沉浸式真的开了（全屏标志位在），"
            + "否则这条用例验的就不是「沉浸式下返回还能用」；后半段按返回并等前台不再是自己。"
            + "失败意味着返回被拦掉了——用户能看到画面、能操作手柄，却退不出去，"
            + "只能靠最近任务清理，而这台机器被卡在支架上时连那个手势都不好做。")
    public void 横屏沉浸时按返回键能退出App() {
        sc = Screen.open(MainActivity.class);
        Screen.mustSeeText("iPad 地址");

        sc.onActivity(a -> a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        assertTrue("转屏后不是横屏，这条用例要验的是横屏沉浸",
                Screen.awaitOrientation(true, 6000));

        final int[] vis = new int[1];
        sc.onActivity(a -> vis[0] = a.getWindow().getDecorView().getSystemUiVisibility());
        assertTrue("横屏了但全屏标志不在（flags=0x" + Integer.toHexString(vis[0])
                        + "），沉浸式没生效，这条用例的前提不成立",
                (vis[0] & Immersive.FULLSCREEN) != 0);

        Screen.device().pressBack();

        UiDevice d = Screen.device();
        long end = SystemClock.uptimeMillis() + 8000;
        String now = d.getCurrentPackageName();
        while (SystemClock.uptimeMillis() < end && PKG.equals(now)) {
            SystemClock.sleep(200);
            now = d.getCurrentPackageName();
        }
        assertNotEquals("按返回键后前台仍是本 App：返回被沉浸式或者 onBackPressed 拦掉了",
                PKG, now);
    }
}