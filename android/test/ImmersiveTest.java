import com.jamlee.ds4ipad.core.Immersive;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * When the system bars are allowed on screen. Unit test, small — runs on every commit.
 *
 * The phone lives in a controller mount, held sideways; a status bar there costs the top strip of a
 * very short screen and shows a clock nobody asked for. Landscape must drop both bars, portrait
 * keeps them, and the numbers this rule emits have to stay identical to the platform constants or
 * the setting silently does nothing.
 */
@DisplayName("横屏全屏与系统栏")
@Epic("单元 · 纯计算（small）")
@Feature("窗口与系统栏")
class ImmersiveTest {

    @Test
    @DisplayName("横屏：标志位同时要求全屏、藏导航、沉浸粘滞")
    @Description("前提：手机转成横屏。期望：标志位同时含全屏、藏导航、沉浸式粘滞三种。失败会怎样：横屏顶部仍挂着时间、WiFi、电量，画面被压掉一条。")
    void landscapeHidesBothBars() {
        int f = Immersive.flags(true, true);
        assertTrue((f & android.view.View.SYSTEM_UI_FLAG_FULLSCREEN) != 0);
        assertTrue((f & android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) != 0);
        assertTrue((f & android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) != 0);
        assertTrue(Immersive.hidden(true));
    }

    @Test
    @DisplayName("竖屏：标志位不带全屏，图标深浅随皮肤")
    @Description("前提：手机竖着用。期望：不带全屏位，深色皮肤图标为白、浅色皮肤要求深色图标。失败会怎样：竖屏愣是把状态栏藏了，用户看不到时间与电量，还没法下拉。")
    void portraitKeepsBars() {
        assertEquals(0, Immersive.flags(false, true));
        assertEquals(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR, Immersive.flags(false, false));
        assertFalse(Immersive.hidden(false));
    }

    @Test
    @DisplayName("横屏下临时露出的状态栏仍是深字")
    @Description("前提：横屏 + 浅色皮肤，用户从顶部边缘划一下，系统栏短暂浮现。期望：标志位里仍带浅色状态栏位。失败会怎样：白字落在浅色画面上，那一瞬间什么都看不见。")
    void landscapeLightSkinKeepsLightStatusFlag() {
        assertTrue((Immersive.flags(true, false) & android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0);
        assertEquals(0, Immersive.flags(true, true) & android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    }

    @Test
    @DisplayName("标志位与平台常量一致")
    @Description("前提：规则里自己抄了一份数字，好在桌面上单测。期望：每个值与 android.view.View 的同名常量相等。失败会怎样：写错一位就整条设置失效，界面上看不出来，只能真机试。")
    void constantsMatchPlatform() {
        assertEquals(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR, Immersive.LIGHT_STATUS);
        assertEquals(android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE, Immersive.LAYOUT_STABLE);
        assertEquals(android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION, Immersive.LAYOUT_HIDE_NAV);
        assertEquals(android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN, Immersive.LAYOUT_FULLSCREEN);
        assertEquals(android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY, Immersive.IMMERSIVE_STICKY);
        assertEquals(android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION, Immersive.HIDE_NAV);
        assertEquals(android.view.View.SYSTEM_UI_FLAG_FULLSCREEN, Immersive.FULLSCREEN);
    }

    @Test
    @DisplayName("系统把状态栏放回来时要重新收一次")
    @Description("前提：横屏，但当前窗口标志里已经没有全屏位（切前台、下拉通知后常见）。期望：判定需要重设；已经有全屏位时不重复设。失败会怎样：用一会儿状态栏自己冒出来，再也回不去。")
    void reapplyOnlyWhenBarCameBack() {
        assertTrue(Immersive.needsReapply(true, 0));
        assertTrue(Immersive.needsReapply(true, Immersive.LIGHT_STATUS));
        assertFalse(Immersive.needsReapply(true, Immersive.flags(true, true)));
        assertFalse(Immersive.needsReapply(false, 0));
    }
}
