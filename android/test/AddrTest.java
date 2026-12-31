import com.jamlee.ds4ipad.core.Addr;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 手填地址的清洗。单元测试，规模 small。
 *
 * 守的是「中文输入法把点号打成句号，地址就永远连不上」：界面只回一句「没有回应，确认同网」，
 * 人不会想到问题在自己那个「。」。
 */
@Epic("设置行为")
@Feature("手填地址清洗")
public class AddrTest {

    @Test
    @DisplayName("中文输入法的句号：10。1。2。123 要变成正常的点分地址")
    @Description("前置：地址格被中文输入法打了全角句号。期望：清洗后是 10.1.2.123。"
            + "失败说明手填这条路对中文用户彻底不通，且界面不会告诉他为什么。")
    void chineseFullStop() {
        assertEquals("10.1.2.123", Addr.ip("10。1。2。123"));
    }

    @Test
    @DisplayName("全角数字也一起转：１９２．１６８．１．２")
    @Description("前置：全角数字配全角句点。期望：转成 192.168.1.2。失败说明只有点号被清、数字还是全角，"
            + "包照样发不出去。")
    void fullWidthDigits() {
        assertEquals("192.168.1.2", Addr.ip("１９２．１６８．１．２"));
    }

    @Test
    @DisplayName("别的「点」也算点：日文句点、间隔号，以及夹在中间的空白")
    @Description("前置：地址里混着 ｡ 和空格。期望：都当点处理、空白去掉。失败说明只堵了一种输入法。")
    void otherDots() {
        assertEquals("10.0.0.7", Addr.ip(" 10｡0 ·0、7 "));
    }

    @Test
    @DisplayName("本来就干净的地址和主机名不动它")
    @Description("前置：输入已经是半角、或者用户填的是主机名。期望：原样返回。失败说明清洗把正常值改坏。")
    void cleanInputUntouched() {
        assertEquals("10.1.2.123", Addr.ip("10.1.2.123"));
        assertEquals("ipad.local", Addr.ip("ipad.local"));
        assertEquals("", Addr.ip(null));
    }

    @Test
    @DisplayName("端口：全角数字能读出来，读不出或越界就退回默认")
    @Description("前置：端口格写了全角 ９０００ / 写了 abc / 写了个 70000。期望：前者 9000，后两者退回 9000 这个默认值。"
            + "失败说明端口被解析成 0，包发到一个没人听的号上。")
    void portParsing() {
        assertEquals(9000, Addr.port("９０００", 9000));
        assertEquals(9100, Addr.port(" 9100 ", 9000));
        assertEquals(9000, Addr.port("abc", 9000));
        assertEquals(9000, Addr.port("70000", 9000));
        assertEquals(9000, Addr.port("0", 9000));
    }

    @Test
    @DisplayName("各种看上去像点的字都归一个英文句点，空白全去掉")
    @Description("输入法不同、语言不同，打出来的点也不同：好几种全角句点、日文句点、间隔号。"
            + "它们全都当点用；空格、制表符、不换行空格只是手滑，直接丢。")
    void everyDotVariantAndWhitespace() {
        for (String dot : new String[]{"。", "．", "｡", "·", "、", "▪"}) {
            assertEquals("10.1.2.3", Addr.ip("10" + dot + "1" + dot + "2" + dot + "3"), dot);
        }
        assertEquals("192.168.1.5", Addr.ip(" 192.168.1.5 "));
        assertEquals("192.168.1.5", Addr.ip("	192.168.1.5"));
        assertEquals("", Addr.ip(null));
        assertEquals("notanip", Addr.ip("not an ip"));   /* 空格也是手滑，一律丢 */
    }

    @Test
    @DisplayName("端口同样清全角数字，超出范围就退回默认")
    @Description("手填页的端口格和地址格是同一个输入法；清完是 0、负数、超 65535 或根本不是数字时，"
            + "回到默认端口，不能发到一个不存在的端口上。")
    void portCleansFullWidthDigitsAndFallsBack() {
        assertEquals(9000, Addr.port("９０００", 9000));
        assertEquals(9000, Addr.port("", 9000));
        assertEquals(9000, Addr.port("abc", 9000));
        assertEquals(9000, Addr.port("0", 9000));
        assertEquals(9000, Addr.port("-1", 9000));
        assertEquals(9000, Addr.port("70000", 9000));
        assertEquals(1234, Addr.port("1234", 9000));
        /* 端口上界 65535 可用，65536 越界退回默认。 */
        assertEquals(65535, Addr.port("65535", 9000));
        assertEquals(9000, Addr.port("65536", 9000));
    }
}
