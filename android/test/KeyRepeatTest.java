import com.jamlee.ds4ipad.core.KeyDeduper;
import com.jamlee.ds4ipad.core.KeyRepeat;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 长按只算一次按下。单元测试，规模 small。
 *
 * 底层把按住拆成两条独立信号：按下、松开。按住不放时系统还会继续送 ACTION_DOWN，
 * repeatCount 从 0 递增（第一次约半秒后，之后每 50ms 一条）。这些重复属于同一次按住，
 * 不是又按了一下。
 *
 * 守的是「按住扳机变成连发」「按住面键把连招打很多遍」这两类错：界面上看不出异常，
 * 只有游戏里动作多了一倍。
 */
@DisplayName("长按只算一次")
@Epic("单元 · 纯计算（small）")
@Feature("长按只算一次")
class KeyRepeatTest {

    @Test
    @DisplayName("按住的重复事件不算新的按下")
    @Description("按下是 repeatCount 0，往后 1、2、3 都是同一次按住的重复。放行第一条、丢掉其余，"
            + "按住扳机才是一枪到底而不是连发，按住面键只打一遍连招。")
    void repeatsOfOneHoldAreNotNewPresses() {
        assertFalse(KeyRepeat.held(true, 0), "第一次按下必须放行");
        assertTrue(KeyRepeat.held(true, 1), "第一次重复必须丢掉");
        assertTrue(KeyRepeat.held(true, 2), "之后的重复同样丢掉");
    }

    @Test
    @DisplayName("松手永远放行")
    @Description("按下和松手是两个独立事件，松手只来一条。把它当成重复丢掉，位图里那一位就永远放着，"
            + "RetroArch 那头等于这个键卡住不放。")
    void releaseAlwaysPasses() {
        assertFalse(KeyRepeat.held(false, 0), "松手必须放行");
        assertFalse(KeyRepeat.held(false, 2), "万一松手也带了重复计数，仍然要放行");
    }

    @Test
    @DisplayName("40ms 去重抓不住长按，重复只能靠这一条挡")
    @Description("同一次按住的两条 ACTION_DOWN 相隔半秒以上，早已超出 40ms 去重窗口，去重器会把它们都放行。"
            + "所以「只认第一次」这个判断不能省：省掉以后去重看起来正常，按住却成了连发。")
    void deduperLetsHeldRepeatsThrough() {
        KeyDeduper d = new KeyDeduper();
        assertFalse(d.dup(96, 1, 1000), "第一次按下，去重器放行");
        assertFalse(d.dup(96, 1, 1600), "600ms 后的重复按下，去重器同样放行");
    }
}