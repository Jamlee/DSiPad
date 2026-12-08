import com.jamlee.ds4ipad.PadBus;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What one incoming datagram means, with no socket and no Activity.
 *
 * These cases exist because the same decision used to live inside the receive loop, where only a
 * phone on the bench could exercised it. The failure they guard is quiet: a THEME that is answered
 * looks like a successful delivery on the sender's side while the phone repaints nothing.
 */
@DisplayName("收包分派")
@Epic("单元 · 纯计算（small）")
@Feature("9000 端口文本协议")
class IncomingPacketTest {

    /** Records what the receive loop would have done, instead of touching the real UI. */
    static final class FakeSink implements PadBus.Sink {
        final List<String> themes = new ArrayList<>();
        final List<String> forgotten = new ArrayList<>();
        public void theme(String key) { themes.add(key); }
        public void forget(String id) { forgotten.add(id); }
    }

    @Test
    @DisplayName("THEME 交给界面去换肤，并且不回包")
    @Description("前提：iPad 下发 THEME galaxy。期望：界面收到 galaxy，且一个字节都不回。"
            + "失败会怎样：回了包，iPad 把它当成探针应答，延时数字变成假的；或者界面没收到，"
            + "iPad 换了手机不动。")
    void themeIsHandedOverAndNotAnswered() {
        FakeSink sink = new FakeSink();
        assertEquals(null, PadBus.onPacket("THEME galaxy", sink));
        assertEquals(List.of("galaxy"), sink.themes);
    }

    @Test
    @DisplayName("THEME 后面的空白不算皮肤名")
    @Description("前提：包里带换行（不同发送路径会带 \\r\\n）。期望：key 仍是 galaxy。"
            + "失败会怎样：key 变成 \"galaxy\\n\"，13 套皮肤一套都对不上，界面停在旧皮肤。")
    void themeKeyIsTrimmed() {
        FakeSink sink = new FakeSink();
        PadBus.onPacket("THEME galaxy\r\n", sink);
        assertEquals(List.of("galaxy"), sink.themes);
    }

    @Test
    @DisplayName("FORGET 只忘那一台，不回包")
    @Description("前提：iPad 删掉 K:Wireless Controller#18。期望：把这个 id 交给界面处理。"
            + "失败会怎样：iPad 上删了卡片，手机上绑定还在，下次插上又冒出幽灵设备。")
    void forgetIsHandedOver() {
        FakeSink sink = new FakeSink();
        assertEquals(null, PadBus.onPacket("FORGET K:Wireless Controller#18", sink));
        assertEquals(List.of("K:Wireless Controller#18"), sink.forgotten);
        assertTrue(sink.themes.isEmpty());
    }

    @Test
    @DisplayName("PING 带端口就原样回 PONG")
    @Description("前提：iPad 探针发 PING 3。期望：回 PONG 3，端口号一位不差。"
            + "失败会怎样：dsipadd 的 sscanf 认不出，四路手柄的延时全显示「—」。")
    void pingIsAnsweredWithTheSamePort() {
        FakeSink sink = new FakeSink();
        assertEquals("PONG 3", PadBus.onPacket("PING 3", sink));
        assertTrue(sink.themes.isEmpty());
    }

    @Test
    @DisplayName("看不懂的包回 STATUS，不抛异常")
    @Description("前提：收到半截包或别的程序发的垃圾。期望：回 STATUS。"
            + "失败会怎样：异常把应答线程打断，之后所有探针都没人回，延时永久变「—」。")
    void junkGetsStatus() {
        FakeSink sink = new FakeSink();
        assertEquals("STATUS", PadBus.onPacket("hello?", sink));
        assertEquals("STATUS", PadBus.onPacket("", sink));
    }
}
