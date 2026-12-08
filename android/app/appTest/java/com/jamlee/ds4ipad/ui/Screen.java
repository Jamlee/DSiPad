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

    /**
     * 关掉「需要打开无障碍」这个首次启动提示。
     *
     * 它不是系统弹窗，是 App 自己的：无障碍没挂上时，首页一起来就压一层对话框，整棵界面树只剩它，
     * 文字断言一律读不到，报出来却像是「首页没画出来」，指向完全错误的地方。
     * 真机上这个开关早就开着，所以这段只在干净机器上命中。
     */
    static void dismissFirstRunTip() {
        if (device().findObject(By.text("需要打开无障碍")) == null
                && device().findObject(By.text("Accessibility needed")) == null) {
            return;
        }
        UiObject2 later = device().findObject(By.text("稍后"));
        if (later == null) later = device().findObject(By.text("Later"));
        if (later != null) {
            later.click();
            SystemClock.sleep(300);
        }
    }

    /**
     * 首页那一个 ScrollView 挂上了、排好版了、里面已经有内容。
     *
     * <p>判「列表画完了」不能靠文字：「还没有手柄」只在零张卡时出现，「实体手柄」只在接了实体手柄
     * 时才出现，手机上只剩一张虚拟手柄卡（或者手柄刚拔掉）时两个都读不到，报出来却是「列表没画出来」。
     * 这里直接看视图本身：唯一那个 ScrollView 有高度、它的内容容器里有子控件。
     */
    static boolean listLaidOut(ActivityScenario<?> scenario) {
        final boolean[] ok = {false};
        scenario.onActivity(a -> {
            android.view.View v = scroll(a.getWindow().getDecorView());
            if (v == null || v.getHeight() <= 0) return;
            android.view.ViewGroup body = (android.view.ViewGroup) ((android.view.ViewGroup) v).getChildAt(0);
            ok[0] = body != null && body.getChildCount() >= 2;
        });
        return ok[0];
    }

    private static android.view.View scroll(android.view.View v) {
        if (v instanceof android.widget.ScrollView) return v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.view.View hit = scroll(g.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }

    /** 其中任意一段文字出现就返回它，超时返回 null。用于「列表画完了」这类多点判据。 */
    static String seeAny(long timeoutMs, String... prefixes) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < end) {
            for (String p : prefixes) {
                if (device().findObject(By.textStartsWith(p)) != null
                        || device().findObject(By.textContains(p)) != null) {
                    return p;
                }
            }
            SystemClock.sleep(200);
        }
        return null;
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

    /**
     * 和 findText 一样按文字找，但找不到就往下翻一次再找。
     *
     * 主题列表比一屏长：要挑的那一格可能还没被回收器摆出来，这时候 findText 等再久也是 null，
     * 报出来像是"这一格不存在"。翻到就返回，翻完还没有才认输。
     */
    static UiObject2 findTextScrolling(String prefix, long timeoutMs, int swipes) {
        UiObject2 o = findText(prefix, timeoutMs);
        for (int i = 0; i < swipes && o == null; i++) {
            int h = device().getDisplayHeight(), w = device().getDisplayWidth();
            device().swipe(w / 2, (int) (h * 0.72f), w / 2, (int) (h * 0.32f), 24);
            SystemClock.sleep(350);
            o = findText(prefix, 1500);
        }
        return o;
    }

    /** 同上，但等多久由调用方定：刚进一个冷启动的页面时 6 秒偶尔不够。 */
    static void mustSeeText(String prefix, long timeoutMs) {
        dismissFirstRunTip();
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
     * 等到屏幕真的换到想要的方向，返回最后读到的方向是不是它。
     *
     * 固定 sleep 是抖动源：转屏请求交上去了，这块 ROM 一到三秒才转完，用例那时读到的是竖屏，
     * 报出来却像 App 的沉浸式坏了。轮询只说「给它时间」，不放宽判据——一直不转仍然失败，只是失败得晚一点。
     */
    static boolean awaitOrientation(boolean wantLandscape, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        boolean last = !wantLandscape;
        while (SystemClock.uptimeMillis() < end) {
            last = landscape();
            if (last == wantLandscape) return true;
            SystemClock.sleep(200);
        }
        return last == wantLandscape;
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
