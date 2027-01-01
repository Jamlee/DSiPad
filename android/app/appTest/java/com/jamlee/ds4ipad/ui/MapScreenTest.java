package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.uiautomator.UiObject2;

import com.jamlee.ds4ipad.Cfg;
import com.jamlee.ds4ipad.MapActivity;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 配置页：两个页签，「按钮映射」和「连招」，改完即存。
 *
 * 这一页改版过一次：以前标题写「P1 配置」，一眼能看出在改哪一位；现在映射与连招按手柄存，
 * 标题换成了手柄名字，位号只在首页的卡片上出现。用例跟着改成断言当前界面：
 * 标题栏旁边那行说明（映射跟手柄走）、两个页签、以及改版后仍要能按任意位号打开。
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class MapScreenTest {

    private ActivityScenario<?> sc;

    @After
    public void tearDown() {
        if (sc != null) sc.close();
        sc = null;
        Screen.device().pressHome();
    }

    @Test
    @Doc("配置页要能说清「这份配置属于谁」：顶部那行说明写着映射与连招按手柄存、换到哪一位都跟着这台走，"
            + "两个页签「按钮映射」「连招」都画出来。说明的必要性在于这一页改过版——标题已经是手柄名字，"
            + "不再写位号，没有这行话，人分不清自己改的是一台手柄还是一整个位号；"
            + "页签缺一个，说明这一页只装配了一半。两样一起断言，是因为它们共同构成「这页可用」。"
            + "第三句断的是映射表上面那行操作提示：这行被删到只剩一句话，谁把它删了或者改回去，"
            + "人打开这一页就只剩一张没有说明的表。")
    public void 配置页有说明与两个页签() {
        sc = Screen.open(MapActivity.class, "pad", 0);
        Screen.mustSeeText("映射与连招按手柄存");
        Screen.mustSeeText("按钮映射");
        Screen.mustSeeText("连招");
        Screen.mustSeeText("点一行就地改");
    }

    @Test
    @Doc("点「连招」页签以后，下面出现的是连招那一段说明文字（讲清楚按住 L1 能挂、按住 R1 是朝右打）。"
            + "这条专门用来区分「页签只是高亮变了、内容没换」这种坏法：如果只是背景色变化，"
            + "说明切页签时漏了重绘内容区，人看到的是两套内容叠在一起或者干脆还是旧内容，"
            + "改连招就会改到看不见的地方去。文字必须来自内容区，所以它能证明切换真的发生了。"
            + "前提是连招开关开着：关着时这段文案换成「已关连招」，两句话本来就不同，"
            + "用例自己把开关打开，不靠上一轮在手机上留下的状态。")
    public void 切到连招页签() {
        // 开关是存下来的偏好，默认开着，但设备上可能被上一轮或手动操作关掉；先按它的状态摆正。
        new Cfg((android.content.Context) ApplicationProvider.getApplicationContext()).setCombo(true);
        sc = Screen.open(MapActivity.class, "pad", 0);
        /* 先等页面整体起来，再去找页签：真机上 Activity 的第一次组合偶尔要两秒多，
           直接查页签会把「还没画完」误报成「页签没了」 */
        Screen.mustSeeText("按钮映射");
        UiObject2 tab = Screen.findText("连招", 8000);
        assertTrue("页面已经画出来了，但找不到连招页签", tab != null);
        tab.click();
        Screen.mustSeeText("按住 L1 再点面键");
    }

    @Test
    @Doc("P4 是位号的上界，这一条防的是数组越界类的问题：页面按位号取值，"
            + "如果某处把「第几位」当成了「第几个」，最后一位就会读到别人或者读到空，"
            + "表现出来可能是崩溃，也可能是一页空白。"
            + "用 3（P4）打开能正常画出说明和页签，说明四个位号走的是同一套代码、边界没差一。"
            + "注意这里不再断言标题里的位号——新版把位号从标题上拿掉了，标题是手柄的名字。")
    public void 最后一位也能打开() {
        sc = Screen.open(MapActivity.class, "pad", 3);
        Screen.mustSeeText("映射与连招按手柄存");
        Screen.mustSeeText("按钮映射");
    }
}