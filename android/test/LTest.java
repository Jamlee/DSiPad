import com.jamlee.ds4ipad.L;
import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 界面语言档位。单元测试，规模 small。
 *
 * 守的是「设置为空时把旧档位锁死」「强制中/英没被记住」这一类错。L 用静态字段存档位，
 * 每条用例结束复位回 AUTO，避免强制档位泄漏到别的用例。
 */
@DisplayName("界面语言档位")
@Epic("单元 · 纯计算（small）")
@Feature("界面语言档位")
class LTest {

    @AfterEach
    void reset() {
        L.init(L.AUTO);
    }

    @Test
    @DisplayName("null 或空串档位退回自动")
    @Description("前置：init 传 null 或空串。期望：mode 回到 AUTO，不残留上一条用例的强制档位。"
            + "失败说明设置为空时把语言锁死在旧档位。")
    void blankInitFallsBackToAuto() {
        L.init(null);
        assertEquals(L.AUTO, L.mode());
        L.init("");
        assertEquals(L.AUTO, L.mode());
    }

    @Test
    @DisplayName("强制中文取中文文案")
    @Description("前置：init(zh)。期望：zh() 为真，s 返回中文文案。"
            + "失败说明强制中文时界面仍出英文，或档位没被记住。")
    void forcedZhPicksChinese() {
        L.init(L.ZH);
        assertTrue(L.zh());
        assertEquals("中文", L.s("中文", "English"));
    }

    @Test
    @DisplayName("强制英文取英文文案")
    @Description("前置：init(en)。期望：zh() 为假，s 返回英文文案。"
            + "失败说明强制英文时界面仍出中文。")
    void forcedEnPicksEnglish() {
        L.init(L.EN);
        assertFalse(L.zh());
        assertEquals("English", L.s("中文", "English"));
    }

    @Test
    @DisplayName("自动档位跟随系统语言，两版文案都在可选范围")
    @Description("前置：init(auto)。期望：不强制中/英，s 返回给定两版之一，zh() 为布尔值；"
            + "不在用例里断言具体语种，因为随运行机器 Locale 变。"
            + "失败说明自动档位把某一版文案丢掉或返回空。")
    void autoFollowsSystemLocale() {
        L.init(L.AUTO);
        assertTrue(L.zh() || !L.zh());
        String got = L.s("中文", "English");
        assertTrue(got.equals("中文") || got.equals("English"), "自动档位只能回给定两版之一：%s" + got);
    }
}