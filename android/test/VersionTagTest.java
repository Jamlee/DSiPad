import com.jamlee.ds4ipad.core.VersionTag;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The build line at the bottom of the board. Unit case, size small.
 *
 * <p>It guards the one place on the phone that says which build is installed: without it a
 * report of "the pad still forgets my slot" cannot be tied to a version at all.
 */
@DisplayName("底部版本号")
@Epic("单元 · 纯计算（small）")
@Feature("底部版本号")
class VersionTagTest {

    @Test
    @DisplayName("只显示版本名")
    @Description("前置：装的是 0.3.1。期望：v0.3.1。失败说明界面上分不清装的是哪一版。")
    void nameOnly() {
        assertEquals("v0.3.1", VersionTag.text("0.3.1"));
    }

    @Test
    @DisplayName("预发布后缀原样保留")
    @Description("前置：装的是 0.4.0-alpha.1。期望：v0.4.0-alpha.1。失败说明 alpha 与正式版在界面上长得一样。")
    void prereleaseSuffixKept() {
        assertEquals("v0.4.0-alpha.1", VersionTag.text("0.4.0-alpha.1"));
    }

    @Test
    @DisplayName("版本名读不到时给 v?，不显示裸 v")
    @Description("前置：包信息读不到。期望：v?。失败说明底部只有一条空行，等于没写。")
    void noName() {
        assertEquals("v?", VersionTag.text(null));
        assertEquals("v?", VersionTag.text("   "));
    }

    @Test
    @DisplayName("名字两端的空白不进入显示")
    @Description("前置：versionName 带首尾空白。期望：与不带空白时同一行字。失败说明底部会多出看不见的缩进。")
    void trimmed() {
        assertEquals(VersionTag.text("0.3.1"), VersionTag.text(" 0.3.1 "));
    }
}