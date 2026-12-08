package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.uiautomator.UiObject2;

import com.jamlee.ds4ipad.ThemeActivity;
import com.jamlee.ds4ipad.Ui;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 主题页：13 套皮肤，点哪套用哪套。
 *
 * 这页是唯一能把「界面配色」换掉的地方，而换肤是全局状态：换了以后每一页都要跟着变，
 * 下次开 App 还得记住。所以这里断言三件事——网格与当前标记画出来了、
 * 点一下真的重绘并落盘、退出再进仍是那一套。
 *
 * 用例会把皮肤改掉，@After 必须还原成用例开始前的那一套：这台手机上的主题是用户自己选的，
 * 不是测试的副产品。
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class ThemeActivityTest {

    private ActivityScenario<?> sc;
    private int before;

    @Before
    public void rememberTheme() {
        before = Ui.index(ApplicationProvider.getApplicationContext());
    }

    @After
    public void restoreTheme() {
        if (sc != null) sc.close();
        sc = null;
        Ui.setIndex(ApplicationProvider.getApplicationContext(), before);
        Screen.device().pressHome();
    }

    /** 换到「不是当前这一套」的那一格，并返回它的下标。取 0/1 是因为它们在第一行，一定在屏幕上。 */
    private static int otherTheme() {
        Context c = ApplicationProvider.getApplicationContext();
        return Ui.index(c) == 0 ? 1 : 0;
    }

    @Test
    @Doc("主题页要同时给出三样东西：这页是干什么的（「13 套皮肤，点哪套用哪套」）、"
            + "13 格皮肤、以及哪一套正在用（格子上的「当前」徽标和页脚的「当前「默认」」）。"
            + "缺说明，人不知道点一下会发生什么；缺「当前」标记，人分不清自己现在用的是哪套，"
            + "在 13 套深色皮肤里尤其分不清；缺页脚，换完没有回执，人会怀疑到底点没点上。"
            + "这三样一起断言，是因为它们共同构成『这页可用』，少一样用户就得靠猜。")
    public void 主题页列出皮肤并标出当前() {
        sc = Screen.open(ThemeActivity.class);
        Screen.mustSeeText("套皮肤");
        Screen.mustSeeText("当前");
        String cur = Ui.THEMES[before].label;
        Screen.mustSeeText("当前「" + cur + "」");
    }

    @Test
    @Doc("点另一套皮肤以后，这一页要当场换成新皮肤，不是只改一行字。"
            + "判据有三个：整屏截图必须明显变化（换的是底色、卡片和字色，不是页脚），"
            + "页脚必须报出新的那套名字，设置里存的必须是新下标——前两个是给人看的回执，"
            + "第三个才是下次开 App 的依据。只断言页脚文字的话，界面没重绘也能过，"
            + "人会看到一行写着「水墨」、页面却还是粉色的状态。")
    public void 点另一套皮肤会重绘并落盘() {
        sc = Screen.open(ThemeActivity.class);
        int target = otherTheme();
        String label = Ui.THEMES[target].label;
        Bitmap beforeShot = Screen.shotStable();

        UiObject2 cell = Screen.findTextScrolling(label, 6000, 4);
        assertTrue("找不到皮肤「" + label + "」那一格", cell != null);
        cell.click();
        Screen.mustSeeText("当前「" + label + "」");

        Bitmap afterShot = Screen.shotStable();
        double d = Screen.diff(beforeShot, afterShot);
        assertTrue(String.format("点了「%s」以后整屏只变了 %.4f，页面没换肤", label, d), d > 0.05);

        assertEquals("设置里存的皮肤下标没变", target,
                Ui.index(ApplicationProvider.getApplicationContext()));
    }

    @Test
    @Doc("换完皮肤退出页面再进来，还得是那一套。这条防的是「只在内存里换了」："
            + "当前主题如果只改了静态字段没落盘，这一页看起来完全正常，但下次冷启动就回默认，"
            + "用户每次开 App 都得重新挑一遍。重开页面读的是设置里的值，"
            + "所以页脚能报出新名字，就说明落盘和读取两头都通了。")
    public void 换肤结果重进仍在() {
        sc = Screen.open(ThemeActivity.class);
        int target = otherTheme();
        String label = Ui.THEMES[target].label;
        UiObject2 cell = Screen.findTextScrolling(label, 6000, 4);
        assertTrue("找不到皮肤「" + label + "」那一格", cell != null);
        cell.click();
        Screen.mustSeeText("当前「" + label + "」");

        sc.close();
        sc = null;
        sc = Screen.open(ThemeActivity.class);
        Screen.mustSeeText("当前「" + label + "」");
    }
}
