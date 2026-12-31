import com.jamlee.ds4ipad.core.PadKey;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 一支手柄的稳定身份。单元测试，规模 small。
 *
 * 守的是「重连一次就忘了刚设的 P、映射也跟着丢」这一类错：Android 每插拔一次就换一个 int
 * 设备号，拿它当身份，端口、映射表、死区、关闭记录全都落在旧名字下，再也找不回来。
 */
@DisplayName("手柄稳定身份")
@Epic("单元 · 纯计算（small）")
@Feature("手柄稳定身份")
class PadKeyTest {

    @Test
    @DisplayName("有描述符就用描述符，名字不参与")
    @Description("前置：设备报了描述符。期望：key 是 hw:加描述符。失败说明换一台同名手柄会抢到同一份映射，"
            + "或者同一支手柄插拔一次就变成新设备。")
    void descriptorWins() {
        assertEquals("hw:a718a782", PadKey.of("a718a782", "Wireless Controller", 1));
        assertEquals(PadKey.of("a718a782", "Wireless Controller", 1),
                PadKey.of("a718a782", "Wireless Controller", 2),
                "有描述符时序号不改变 key");
    }

    @Test
    @DisplayName("没描述符退回名字，同名第二支挂序号")
    @Description("前置：两个同型号有线手柄都没有描述符。期望：第一支 hw:name:…，第二支 hw:name:…#2。"
            + "失败说明两支一模一样的手柄并进同一槽，界面上少一张卡，游戏里两支抢一个位号。")
    void nameFallbackWithOrdinal() {
        assertEquals("hw:name:xbox_pad", PadKey.of("", "Xbox Pad", 1));
        assertEquals("hw:name:xbox_pad#2", PadKey.of(null, "Xbox Pad", 2));
        assertNotEquals(PadKey.of("", "Xbox Pad", 1), PadKey.of("", "Xbox Pad", 2));
    }

    @Test
    @DisplayName("大小写与空白不制造第二个身份")
    @Description("前置：描述符或名字大小写不同。期望：key 完全相同。失败说明同一支手柄会存两份记录，"
            + "映射在其中一份上，另一份读不到。")
    void caseAndSpaceInsensitive() {
        assertEquals(PadKey.of("A718A782", "x", 1), PadKey.of(" a718a782 ", "x", 1));
        assertEquals(PadKey.of("", "Xbox  Pad", 1), PadKey.of("", "xbox pad", 1));
    }

    @Test
    @DisplayName("名字也没有时给一个能存进 prefs 的 key")
    @Description("前置：设备既没描述符也没名字（内核早期枚举）。期望：hw:name:pad，不为空、不带空格。"
            + "失败说明 own 表里会写进一个空 id，之后每次读表都对不上。")
    void nothingAtAll() {
        assertEquals("hw:name:pad", PadKey.of(null, null, 1));
        assertEquals("hw:name:pad", PadKey.of("   ", "", 1));
    }

    @Test
    @DisplayName("纯空白描述符按没有描述符退回名字")
    @Description("前置：描述符只含空格、名字在场。期望：退回名字那一路，同名第二支仍挂序号，"
            + "不能生成空描述符的 key。失败说明只报空白描述符的手柄拿不到名字兜底，两支会并错身份。")
    void blankDescriptorFallsBackToName() {
        assertEquals("hw:name:xbox_pad", PadKey.of("   ", "Xbox Pad", 1));
        assertEquals("hw:name:xbox_pad#2", PadKey.of("\t", "Xbox Pad", 2));
    }
}