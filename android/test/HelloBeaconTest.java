import com.jamlee.ds4ipad.core.HelloBeacon;
import com.jamlee.ds4ipad.core.Transport;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * When the phone reports in, decided with a fake wire instead of a socket.
 *
 * The real case cannot be written on a laptop otherwise: HELLO only matters after the iPad
 * reboots, so the version that opened a socket needed an iPad reboot on the bench to fail. Here
 * the clock is an argument and the wire is a list.
 */
@DisplayName("手机怎么让平板知道它还在")
@Epic("BDD · 模块（medium）")
@Feature("手机与平板互相认出对方")
class HelloBeaconTest {

    @BeforeEach
    void labelTheEnd() {
        JvmSuite.label("安卓端（JVM，假通道）", getClass());
    }

    /** Stands in for UDP: records what would have gone out, and can refuse. */
    static final class FakeWire implements Transport {
        final List<String> sent = new ArrayList<>();
        final List<Integer> ports = new ArrayList<>();
        boolean accept = true;

        public boolean send(String text, int port) {
            if (!accept) return false;
            sent.add(text);
            ports.add(port);
            return true;
        }
    }

    @Test
    @DisplayName("App 一启动就告诉平板一次（第 0 秒，发给 9009 端口）")
    @Description("前提：通道可用，机型 PBDM00。期望：t=0 立刻发一条 HELLO PBDM00 到 9009。"
            + "失败会怎样：iPad 重启后设备表是空的，手机不报到它就没处换肤，界面上是「换了皮肤手机不动」。")
    void firstBeatReportsImmediately() {
        FakeWire wire = new FakeWire();
        HelloBeacon beacon = new HelloBeacon(wire, "PBDM00");
        assertTrue(beacon.beat(0));
        assertEquals(List.of("HELLO PBDM00"), wire.sent);
        assertEquals(List.of(9009), wire.ports);
    }

    @Test
    @DisplayName("刚告诉过，5 秒内不再重复")
    @Description("前提：t=0 发过一条。期望：t=4999 这一拍不发，一条都不多。"
            + "失败会怎样：报到打成每帧一条，iPad 日志被刷满，真正的包反而容易丢。")
    void noRepeatInsideFiveSeconds() {
        FakeWire wire = new FakeWire();
        HelloBeacon beacon = new HelloBeacon(wire, "PBDM00");
        beacon.beat(0);
        assertFalse(beacon.beat(4999));
        assertEquals(1, wire.sent.size());
    }

    @Test
    @DisplayName("距上次满 5 秒，再告诉平板一次")
    @Description("前提：t=0 发过一条。期望：t=5000 再发一条，内容一样。"
            + "失败会怎样：只报一次，iPad 在中途重启就再也收不到报到，换肤从此静默失效。")
    void reportsAgainAtFiveSeconds() {
        FakeWire wire = new FakeWire();
        HelloBeacon beacon = new HelloBeacon(wire, "PBDM00");
        beacon.beat(0);
        assertTrue(beacon.beat(5000));
        assertEquals(List.of("HELLO PBDM00", "HELLO PBDM00"), wire.sent);
    }

    @Test
    @DisplayName("网还没通、发不出去时：不报错，下一次 5 秒再试")
    @Description("前提：还没绑定 iPad（通道拒收）。期望：beat 返回 false、不抛异常；t=5000 通道恢复后照常发。"
            + "失败会怎样：发送线程被异常打断，报到永久停摆——而且日志里只有一条栈，看着像偶发。")
    void refusedSendDoesNotThrow() {
        FakeWire wire = new FakeWire();
        wire.accept = false;
        HelloBeacon beacon = new HelloBeacon(wire, "PBDM00");
        assertFalse(beacon.beat(0));
        assertTrue(wire.sent.isEmpty());
        wire.accept = true;
        assertTrue(beacon.beat(5000));
        assertEquals(List.of("HELLO PBDM00"), wire.sent);
    }

    @Test
    @DisplayName("不知道手机型号时：只发 HELLO，不写 null 也不留多余空格")
    @Description("前提：型号为 null。期望：报文 trim 后就是 HELLO，不带 \"null\" 四个字母。"
            + "失败会怎样：iPad 卡片上出现一台叫 null 的设备，用户没法分辨是哪台手机。")
    void missingModelDoesNotBecomeNullText() {
        FakeWire wire = new FakeWire();
        new HelloBeacon(wire, null).beat(0);
        assertEquals("HELLO", wire.sent.get(0).trim());
        assertFalse(wire.sent.get(0).contains("null"));
    }

    @Test
    @DisplayName("把间隔调成 1 秒也照常，消息仍是一条 HELLO 带型号")
    @Description("前提：用 1000ms 构造。期望：t=999 不发，t=1000 发。"
            + "失败会怎样：间隔写死在类里，想让 iPad 更快认到设备就得改代码。")
    void intervalIsConfigurable() {
        FakeWire wire = new FakeWire();
        HelloBeacon beacon = new HelloBeacon(wire, "PBDM00", 1000);
        beacon.beat(0);
        assertFalse(beacon.beat(999));
        assertTrue(beacon.beat(1000));
        assertEquals("HELLO PBDM00", beacon.text());
    }
}




