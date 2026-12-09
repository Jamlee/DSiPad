import com.jamlee.ds4ipad.core.KeyBits;
import com.jamlee.ds4ipad.core.KeyMap;
import com.jamlee.ds4ipad.core.PadFrame;
import com.jamlee.ds4ipad.core.PadState;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 从一个真实键码走到真正发出去的那一行字。单元测试，规模 small。
 *
 * <p>映射缺陷漏网是因为所有断言都停在「页面十二格」——App 自己写、自己读的数，怎么改都对自己。
 * 这里把链条接完：{@code KeyEvent} 的键码 → 位序 → 映射表 → 位图 → {@code DS4P} 报文，
 * 断言落在那行字符串的第几个十六进制位上。链路中间任何一环没接上，这条就红，
 * 而且红的地方就是用户按下去那一刻真正发生的事，不用插手柄、不用 iPad。
 */
@DisplayName("按键 → 报文")
@Epic("单元 · 纯计算（small）")
@Feature("按键映射")
class KeyWireTest {

    /** 和平板上一样的位号与序号，只用来看字符串。 */
    private static final int PORT = 0;
    private static final long SEQ = 3;

    /** 手指按住的那一下：物理键码 → 映射后的位 → 一整行报文。 */
    private static String lineFor(String mapCsv, int... keyCodes) {
        int bits = 0;
        for (int code : keyCodes) {
            int bit = KeyBits.bitOf(code);
            if (bit >= 0) bits |= 1 << KeyMap.target(mapCsv, bit);
        }
        return PadFrame.packet(PORT, SEQ, PadState.of(bits, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0));
    }

    @Test
    @DisplayName("没改过映射，按 ✕ 发出去的就是第 0 位")
    @Description("恒等表的整行字面量。这条钉住「按下到字节」这整条链本身是通的："
            + "位序错、报文前缀错、状态正文格式错，都会在这里断掉，而不是等到插上手柄才发现。")
    void identityReachesTheWire() {
        assertEquals("DS4P 0 3 1 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K",
                lineFor(KeyMap.IDENTITY, KeyBits.A));
    }

    @Test
    @DisplayName("映射 ✕→○ 之后，按 ✕ 发出去的是第 1 位")
    @Description("用户把第一行改成 ○。期望：出站正文是 2 而不是 1。"
            + "失败会怎样：映射页存得好好的，游戏里按 ✕ 还是 ✕——这正是用户报的那个缺陷。")
    void mappingReachesTheWire() {
        String swapped = "1,0,2,3,4,5,6,7,8,9,10,11";
        assertEquals("DS4P 0 3 2 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K",
                lineFor(swapped, KeyBits.A));
    }

    @Test
    @DisplayName("映射后两个键同时按住，两位都在")
    @Description("✕ 和 ○ 互换之后同时按住两只：物理上是 ✕+○，发出去该是 3（两位都亮）。"
            + "失败会怎样：只发出一个键，格斗里同时按的组合读不出来。")
    void twoKeysBothOnTheWire() {
        String swapped = "1,0,2,3,4,5,6,7,8,9,10,11";
        assertEquals("DS4P 0 3 3 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K",
                lineFor(swapped, KeyBits.A, KeyBits.B));
    }

    @Test
    @DisplayName("松开清的是映射后的那一位，不是原来那一位")
    @Description("按住 ✕ 与 ○ 同时（映射下是位 1 与位 0）再松开 ✕：剩下的一行必须只亮 ○ 该占的那一位，"
            + "而不是「松开时按原键计算」把两者都清掉或清错。"
            + "失败会怎样：松开清错位，第 0 位留下一只永远按着的键，游戏里人物自己往前走。")
    void releaseClearsTheMappedBit() {
        String swapped = "1,0,2,3,4,5,6,7,8,9,10,11";
        assertEquals("DS4P 0 3 3 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K",
                lineFor(swapped, KeyBits.A, KeyBits.B));
        assertEquals("DS4P 0 3 1 0.000 0.000 0.000 0.000 0.000 0.000 0 0 K",
                lineFor(swapped, KeyBits.B));
    }
}