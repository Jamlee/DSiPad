import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which way round each page is allowed to be. Unit test, small — runs on every commit.
 *
 * The virtual pad is a landscape page (two thumbs on the sides); the list page is portrait. When the
 * pad finishes while the phone is still held sideways, the list used to inherit that landscape and
 * every card was squeezed into half a screen. The manifest is the only place that decides it, so the
 * check reads the manifest itself rather than trusting that nobody edited it back.
 */
@DisplayName("横竖屏：手柄页横、列表页竖")
@Epic("单元 · 纯计算（small）")
@Feature("窗口与系统栏")
class OrientationTest {

    /** Returns the `<activity ...>` block for the given android:name. */
    private static String activityBlock(String name) throws Exception {
        File f = new File("app/AndroidManifest.xml");
        if (!f.isFile()) f = new File("../app/AndroidManifest.xml");
        String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        int at = src.indexOf("android:name=\"" + name + "\"");
        assertTrue(at > 0, "manifest has no activity " + name);
        int start = src.lastIndexOf('<', at);
        int end = src.indexOf('>', at);
        assertTrue(start >= 0 && end > start, "malformed activity block for " + name);
        return src.substring(start, end + 1);
    }

    @Test
    @DisplayName("列表页在清单里声明 portrait")
    @Description("前提：从横屏的虚拟手柄退回列表页。期望：MainActivity 声明 portrait。"
               + "失败会怎样：手还横着，列表页就留在横屏，卡片被挤成半屏，得自己把手机转回来。")
    void listIsPortrait() throws Exception {
        assertTrue(activityBlock(".MainActivity").contains("android:screenOrientation=\"portrait\""),
                   "MainActivity must be portrait, or leaving the pad keeps the list sideways");
    }

    @Test
    @DisplayName("手柄页在清单里声明 landscape")
    @Description("前提：点开虚拟手柄。期望：VirtualPadActivity 声明 landscape。"
               + "失败会怎样：手柄页跟着竖屏走，左右两个拇指区被压到一起，玩不了。")
    void padIsLandscape() throws Exception {
        String b = activityBlock(".VirtualPadActivity");
        assertTrue(b.contains("android:screenOrientation=\"landscape\""),
                   "VirtualPadActivity must stay landscape");
    }
}
