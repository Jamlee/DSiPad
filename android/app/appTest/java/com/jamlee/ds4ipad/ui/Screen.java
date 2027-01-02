package com.jamlee.ds4ipad.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;

import com.jamlee.ds4ipad.Cfg;
import com.jamlee.ds4ipad.L;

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

    /**
     * Pin the app's own wording to Chinese before a page opens.
     *
     * <p>The setting starts at {@code auto}, which follows the device locale, and a CI tablet
     * boots in English: every case that reads the app's Chinese text then fails on a device that
     * is perfectly healthy. This writes exactly what the settings page writes, and every activity
     * re-reads it in {@code onCreate}, so the page that follows is Chinese wherever it runs.
     */
    static void pinChinese() {
        Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
        new Cfg(c).setLang(L.ZH);
    }

    /**
     * Put the device back in its natural orientation before a page opens.
     *
     * <p>Rotation is device state, not page state: the cases that ask for landscape leave the
     * tablet turned, and on a headless emulator that outlives the activity - every later case then
     * reads a portrait layout squeezed into 320x640 and reports the text as missing. Doing it here
     * rather than in a tearDown covers a case that failed before its own cleanup ran.
     */
    static void faceUp() {
        UiDevice d = device();
        try {
            d.setOrientationNatural();
            d.unfreezeRotation();
        } catch (android.os.RemoteException e) {
            throw new AssertionError("设备转不回竖屏，后面每一条用例的布局都不可信：" + e);
        }
    }

    /** 直接用 Intent 起页面，绕开首页点进去的路径 —— 少一次"前置界面没渲染好"的抖动。 */
    static <A extends Activity> ActivityScenario<A> open(Class<A> cls, Object... extras) {
        pinChinese();
        faceUp();
        Intent i = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(), cls);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        for (int k = 0; k + 1 < extras.length; k += 2) {
            String key = (String) extras[k];
            Object val = extras[k + 1];
            if (val instanceof Integer) i.putExtra(key, (Integer) val);
            else i.putExtra(key, String.valueOf(val));
        }
        ActivityScenario<A> s = ActivityScenario.launch(i);
        /* 上一条用例刚把进程收掉时，新的一次 launch 偶尔落在旧的收尾里：Activity 建了又立刻销毁，
           屏幕上只剩桌面，之后每个 mustSeeText 都在读 Launcher。判据用 RESUMED，不用固定 sleep ——
           这条在 api33 上让「换位号后卡片上的字跟着改」红了两次（2026-12-10）。 */
        if (!resumed(s, 5000)) {
            s.close();
            SystemClock.sleep(500);
            s = ActivityScenario.launch(i);
            resumed(s, 5000);
        }
        SystemClock.sleep(400);
        closeOldTargetDialog();
        dismissAnrDialog();
        return s;
    }

    private static boolean resumed(ActivityScenario<?> sc, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < end) {
            if (sc.getState() == androidx.lifecycle.Lifecycle.State.RESUMED) return true;
            SystemClock.sleep(100);
        }
        return sc.getState() == androidx.lifecycle.Lifecycle.State.RESUMED;
    }

    /**
     * 关掉「需要打开无障碍」这个首次启动提示。
     *
     * 它不是系统弹窗，是 App 自己的：无障碍没挂上时，首页一起来就压一层对话框，整棵界面树只剩它，
     * 文字断言一律读不到，报出来却像是「首页没画出来」，指向完全错误的地方。
     * 真机上这个开关早就开着，所以这段只在干净机器上命中。
     */
    static void dismissFirstRunTip() {
        /* 认按钮，不认标题：这个框的标题是「DSiPad」，正文是一整段说明，两样都不会是
           「需要打开无障碍」——照标题找等于永远找不到。整个界面里只有这一处有「稍后」。 */
        UiObject2 later = device().findObject(By.text("稍后"));
        if (later == null) later = device().findObject(By.text("Later"));
        if (later != null) {
            later.click();
            SystemClock.sleep(300);
        }
    }

    /** 等这一页真的拿到窗口焦点再往里注手指。
     *
     * <p>转屏刚落下那几帧，窗口还没接手触摸，`sendPointerSync` 会被窗口管理器当成「不是我们的」
     * 扔掉并抛 IllegalArgumentException——报出来是注入失败，看起来像这一页坏了。 */
    static void awaitWindowFocus(ActivityScenario<?> sc, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        final boolean[] got = new boolean[1];
        while (SystemClock.uptimeMillis() < end) {
            sc.onActivity(a -> got[0] = a.getWindow().getDecorView().hasWindowFocus());
            if (got[0]) return;
            SystemClock.sleep(150);
        }
        throw new AssertionError("这一页 " + timeoutMs + "ms 内没拿到窗口焦点，"
                + "这时候注入的手指会被窗口管理器丢掉，按不出东西说明不了任何事");
    }

    /**
     * 关掉系统替 App 弹的「This app was built for an older version of Android」。
     *
     * <p>App 的 targetSdk 是 28，API 34 起第一次启动就会压这一层，标题是 App 名、正文是一段说明，
     * 按标题找不到，框留在上面，之后每条用例读到的都是它。它只跟设备有关，跟被测页面无关，
     * 所以开页面时就可以先点掉；「需要打开无障碍」那条是 App 自己的提示，有的用例要看到它，
     * 不能顺手一起关。
     */
    static void closeOldTargetDialog() {
        for (int i = 0; i < 2; i++) {
            if (device().findObject(By.textContains("built for an older version")) == null) return;
            UiObject2 ok = device().findObject(By.text("OK"));
            if (ok == null) ok = device().findObject(By.text("好"));
            if (ok == null) return;
            ok.click();
            SystemClock.sleep(300);
        }
    }

    /**
     * 「Pixel Launcher isn't responding」这类系统框。
     *
     * <p>软件 GPU 的模拟器上，被测 App 之外的进程会安静好几十秒，系统就把 ANR 框摆到最前面，
     * 之后每条用例读到的都是它——而 `hide_error_dialogs` 在新一点的镜像上不一定生效（见
     * `.github/workflows/test.yml`）。点「Wait」让它自己过去：这里判的是被测页面，不是启动器。
     */
    static void dismissAnrDialog() {
        UiObject2 box = device().findObject(By.textContains("isn't responding"));
        if (box == null) box = device().findObject(By.textContains("无响应"));
        if (box == null) return;
        UiObject2 wait = device().findObject(By.text("Wait"));
        if (wait == null) wait = device().findObject(By.text("等待"));
        if (wait == null) wait = device().findObject(By.res("android:id/aerr_wait"));
        if (wait == null) return;
        wait.click();
        SystemClock.sleep(500);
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

    /**
     * Find a row by its leading text, scrolling the page when it sits below the fold. Unlike
     * {@link #findText}, no substring fallback: a footer that lists every section name would
     * otherwise match while the real row is off screen, and a tap on the footer goes nowhere.
     */
    static UiObject2 scrollToTextStartsWith(String prefix, long timeoutMs, int swipes) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        UiObject2 o = device().findObject(By.textStartsWith(prefix));
        for (int i = 0; o == null && i < swipes && SystemClock.uptimeMillis() < end; i++) {
            int h = device().getDisplayHeight(), w = device().getDisplayWidth();
            device().swipe(w / 2, (int) (h * 0.72f), w / 2, (int) (h * 0.32f), 24);
            SystemClock.sleep(350);
            o = device().findObject(By.textStartsWith(prefix));
        }
        while (o == null && SystemClock.uptimeMillis() < end) {
            o = device().findObject(By.textStartsWith(prefix));
            if (o == null) SystemClock.sleep(150);
        }
        return o;
    }

    /** 同上，但等多久由调用方定：刚进一个冷启动的页面时 6 秒偶尔不够。 */
    static void mustSeeText(String prefix, long timeoutMs) {
        dismissFirstRunTip();
        closeOldTargetDialog();
        dismissAnrDialog();
        UiObject2 o = findText(prefix, timeoutMs);
        /* 「找不到」自己被查过一百次了，能救人的是当时屏幕上到底是什么：树里只有一行背景、
           还是整棵都在只是换了语言，看这一眼就分得清。 */
        assertNotNull("界面上找不到「" + prefix + "」；此刻的界面树：" + tree(), o);
    }

    /** 当前窗口上所有带字的节点，按出现顺序拼成一行：报错里带得动，也一眼看得出停在哪一页。 */
    private static String tree() {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try {
            device().dumpWindowHierarchy(out);
        } catch (java.io.IOException e) {
            return "(dump 失败：" + e + ")";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("text=\"([^\"]*)\"[^>]*resource-id=\"([^\"]*)\"")
                .matcher(out.toString());
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            if (m.group(1).isEmpty()) continue;
            if (b.length() > 0) b.append(" | ");
            b.append(m.group(1)).append(" <").append(m.group(2)).append(">");
        }
        return b.length() == 0 ? "(界面上没有一个带字的节点)" : b.toString();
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
