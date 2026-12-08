import com.jamlee.ds4ipad.Ui;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 两端皮肤表对齐。单元测试，规模 small：读两份源码比字符串。
 *
 * 守的是「iPad 点了皮肤、手机没变化」这一类问题：iPad 只发 key，
 * 手机 key 表里没有这个 key 就静默丢掉，界面上什么都不会发生。
 * 任何一边加了第 14 套皮肤而另一边没跟上，这里就会红。
 */
@DisplayName("两端皮肤表")
@Epic("单元 · 纯计算（small）")
@Feature("跨端换肤")
class ThemeSyncTest {

    /** iPad 的皮肤表写在 DsiPad.m 里，形如 t1.key = @"default"; */
    private static List<String> ipadKeys() throws Exception {
        Path p = Paths.get("..", "..", "ios", "DsiPad", "DsiPad.m");   /* Gradle 的测试工作目录是 android/app */
        if (!Files.exists(p)) p = Paths.get("..", "ios", "DsiPad", "DsiPad.m");
        if (!Files.exists(p)) p = Paths.get("ios", "DsiPad", "DsiPad.m");
        String src = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        List<String> keys = new ArrayList<>();
        Matcher m = Pattern.compile("t\\d+\\.key\\s*=\\s*@\"([^\"]+)\"").matcher(src);
        while (m.find()) keys.add(m.group(1));
        return keys;
    }

    @Test
    @DisplayName("两边皮肤数量一致")
    @Description("iPad 13 套、安卓 13 套。数量不等说明有一边漏了新皮肤。")
    void sameCount() throws Exception {
        assertEquals(Ui.THEMES.length, ipadKeys().size(), "两端皮肤数量必须一致");
    }

    @Test
    @DisplayName("两边皮肤 key 逐位相同")
    @Description("顺序也要一样：iPad 用它算下标，顺序错位会换成另一套皮肤。")
    void sameKeysInOrder() throws Exception {
        List<String> ipad = ipadKeys();
        for (int i = 0; i < Ui.THEMES.length && i < ipad.size(); i++) {
            assertEquals(Ui.THEMES[i].key, ipad.get(i), "第 " + (i + 1) + " 套皮肤的 key 要对上");
        }
    }

    @Test
    @DisplayName("每个 key 都能在手机端找到下标")
    @Description("PadProto 收到 THEME <key> 后靠 Ui.indexOfKey 落地，返回 -1 就等于没换。")
    void everyKeyResolves() throws Exception {
        for (String k : ipadKeys()) {
            assertTrue(Ui.indexOfKey(k) >= 0, "手机端认不出皮肤 key：" + k);
        }
    }

    @Test
    @DisplayName("不认识的 key 返回 -1")
    @Description("拼错的 key 必须落到 -1，好让上层知道这次换肤无效，而不是错换到第一套。")
    void unknownKey() {
        assertEquals(-1, Ui.indexOfKey("not-a-theme"), "未知 key 不能落到默认皮肤");
        assertEquals(-1, Ui.indexOfKey(null), "空 key 不能崩");
    }
}
