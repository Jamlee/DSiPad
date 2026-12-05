package com.jamlee.ds4ipad.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.Configurator;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;

import static org.junit.Assert.assertNotNull;

/** 界面用例的公共动作：开页面、等文字、截图、比像素。 */
final class Screen {

    private Screen() {}

    static UiDevice device() {
        /* 这个 App 有几页永远不「静止」：配置页每 50ms 刷一次摇杆读数，屏幕手柄每帧重绘。
           uiautomator 默认会等窗口空闲，等不到就每次查询白等 10 秒——一条用例要几秒，
           一整套要几分钟，还容易在等待里错过刚画出来的文字。500ms 足够让一次布局落定，
           剩下的抖动由 findText 的轮询负责。 */
        Configurator.getInstance().setWaitForIdleTimeout(500);
        return UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
    }

    /** 直接用 Intent 起页面，绕开首页点进去的路径 —— 少一次"前置界面没渲染好"的抖动。 */
    static <A extends Activity> ActivityScenario<A> open(Class<A> cls, Object... extras) {
        Intent i = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(), cls);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        for (int k = 0; k + 1 < extras.length; k += 2) {
            String key = (String) extras[k];
            Object val = extras[k + 1];
            if (val instanceof Integer) i.putExtra(key, (Integer) val);
            else i.putExtra(key, String.valueOf(val));
        }
        ActivityScenario<A> s = ActivityScenario.launch(i);
        SystemClock.sleep(600);
        return s;
    }

    static UiObject2 findText(String prefix, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        UiObject2 o = null;
        while (SystemClock.uptimeMillis() < end) {
            // A start match keeps the check tight, but several labels carry a decorative
            // prefix ("＋ 虚拟手柄"), so a substring match is the fallback.
            o = device().findObject(By.textStartsWith(prefix));
            if (o == null) o = device().findObject(By.textContains(prefix));
            if (o != null) return o;
            SystemClock.sleep(200);
        }
        return null;
    }

    static void mustSeeText(String prefix) {
        mustSeeText(prefix, 6000);
    }

    /** 同上，但等多久由调用方定：刚进一个冷启动的页面时 6 秒偶尔不够。 */
    static void mustSeeText(String prefix, long timeoutMs) {
        assertNotNull("界面上找不到「" + prefix + "」", findText(prefix, timeoutMs));
    }

    /**
     * 等某段文字消失，到时限还在就把那个节点交回去（用例自己断言 null）。
     *
     * 不能用 findText 充当「看不见」：它一找到就返回，等于「这一瞬间它还在」也算命中。
     * 提示条收起是异步的——扫描跑完、回调排到界面线程才换字——所以要给它一段时间。
     */
    static UiObject2 awaitGone(String prefix, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        UiObject2 o = null;
        while (SystemClock.uptimeMillis() < end) {
            o = device().findObject(By.textStartsWith(prefix));
            if (o == null) o = device().findObject(By.textContains(prefix));
            if (o == null) return null;
            SystemClock.sleep(150);
        }
        return o;
    }

    static Bitmap shot() {
        // 用 takeScreenshot(File) 而不是无参版本：后者要 uiautomator 2.3，旧版本上没有这个重载。
        try {
            java.io.File f = java.io.File.createTempFile("dsipad-shot", ".png");
            device().takeScreenshot(f);
            Bitmap b = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            f.delete();
            return b;
        } catch (java.io.IOException e) {
            throw new AssertionError("截图失败: " + e);
        }
    }

    /** 两张截图里有多少比例的像素不一样；1.0 是全变，0 是一模一样。 */
    static double diff(Bitmap a, Bitmap b) {
        if (a == null || b == null) return 1.0;
        int w = Math.min(a.getWidth(), b.getWidth());
        int h = Math.min(a.getHeight(), b.getHeight());
        long changed = 0, total = (long) w * h;
        for (int y = 0; y < h; y += 2) {
            for (int x = 0; x < w; x += 2) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) changed++;
            }
        }
        return (double) changed / ((double) total / 4.0);
    }

    /** 界面当前是不是在竖屏。虚拟手柄只该横屏。 */
    static boolean landscape() {
        return device().getDisplayWidth() > device().getDisplayHeight();
    }

    /**
     * Screenshot taken once the page has settled: two captures 250 ms apart must agree.
     *
     * A page that was just started can still be on its first frame, and a capture taken then
     * shows the previous screen (or a blank one) — which makes two different pages look
     * identical. Comparison-only callers should use this instead of shot().
     */
    static Bitmap shotStable() {
        Bitmap prev = shot();
        for (int i = 0; i < 8; i++) {
            SystemClock.sleep(250);
            Bitmap now = shot();
            if (diff(prev, now) < 0.0001) return now;
            prev = now;
        }
        return prev;
    }
}
