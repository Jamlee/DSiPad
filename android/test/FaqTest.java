import com.jamlee.ds4ipad.core.Faq;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The FAQ link at the foot of the board. Unit case, size small.
 *
 * <p>A dead link is only found by the person who needed the answer, so the two pages are pinned
 * here: the phone opens one of exactly these.
 */
@DisplayName("常见问题链接")
@Epic("单元 · 纯计算（small）")
@Feature("常见问题链接")
class FaqTest {

    @Test
    @DisplayName("中文界面去中文页")
    @Description("前置：界面语言是中文。期望：https://dsipad.pages.dev/zh/faq.html。失败说明中文用户被丢到英文页。")
    void zh() {
        assertEquals("https://dsipad.pages.dev/zh/faq.html", Faq.url(true));
    }

    @Test
    @DisplayName("英文界面去英文页")
    @Description("前置：界面语言是英文。期望：https://dsipad.pages.dev/faq.html。失败说明英文用户被丢到中文页。")
    void en() {
        assertEquals("https://dsipad.pages.dev/faq.html", Faq.url(false));
    }

    @Test
    @DisplayName("两页都在同一个站点下")
    @Description("前置：两个地址并排看。期望：同一个主机名，只有路径不同。失败说明其中一页换了域名，"
            + "站点搬家时会被漏掉。")
    void sameSite() {
        assertEquals(Faq.EN.substring(0, Faq.EN.indexOf("/faq.html")),
                Faq.ZH.substring(0, Faq.ZH.indexOf("/zh/faq.html")));
    }
}