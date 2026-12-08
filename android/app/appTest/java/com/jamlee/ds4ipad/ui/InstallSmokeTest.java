package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import org.junit.Test;
import org.junit.runner.RunWith;

/** 冒烟：确认这个包真的装在设备上，且入口 Activity 声明正确。 */
@RunWith(AndroidJUnit4.class)
@SmallTest
public class InstallSmokeTest {

    @Test
    @Doc("这条是整个真机链路的地基：跑的所有界面用例都得先有一个能起来的包。"
            + "检查三件事——包名必须是 com.jamlee.ds4ipad，说明装上去的是我们自己的包、没被别的同名包顶掉；"
            + "包管理器必须能给出一个启动 Intent，说明声明表里那个 LAUNCHER 入口还在、没被改坏；"
            + "启动 Intent 指向的必须是 MainActivity，而不是某个测试用的、或者早就删掉的旧页面。"
            + "三条里任何一条不成立，后面所有界面用例都是在测一个装错的包，结论一律作废。")
    public void 包名与主入口都在() throws Exception {
        Context c = ApplicationProvider.getApplicationContext();
        assertEquals("com.jamlee.ds4ipad", c.getPackageName());
        Intent i = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        assertNotNull("没有启动入口：LAUNCHER 那一段声明丢了", i);
        assertEquals("com.jamlee.ds4ipad.MainActivity", i.getComponent().getClassName());
    }

    @Test
    @Doc("确认装上去的确实是 0.2.0-beta.1 这一版，而不是手机里残留的旧包。"
            + "版本号对不上时最容易出现的误判是：明明改了代码、跑出来还是老样子，最后怀疑到逻辑上。"
            + "同时确认 versionCode 不比 10 小——它只用来决定能不能覆盖安装，"
            + "一旦被谁改回 1 或者 2，安装器会直接拒绝升级，人却只会看到一句「安装失败」。")
    public void 装的是这一版() throws Exception {
        Context c = ApplicationProvider.getApplicationContext();
        PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
        assertEquals("0.2.0-beta.1", p.versionName);
        assertTrue("versionCode 是 " + p.versionCode + "，太小会导致装不上", p.versionCode >= 10);
    }

    @Test
    @Doc("确认这个包是 debuggable 的调试包，不是把正式包盖上去跑用例。"
            + "原因是界面用例要用 uiautomator 注入触摸、要读界面树，这些在 release 包里会被限制；"
            + "反过来，如果测试把 release 包当成 debug 包装上去，装的时候签名不同会失败，"
            + "或者更糟——签名相同、装成功了，但用例跑在一个没法注入触摸的包上，失败原因会非常难定位。")
    public void 跑的是调试包() throws Exception {
        Context c = ApplicationProvider.getApplicationContext();
        ApplicationInfo a = c.getApplicationInfo();
        assertTrue("这个包不是 debuggable，界面用例注入不了触摸", (a.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
    }
}
