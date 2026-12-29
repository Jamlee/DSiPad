import com.jamlee.ds4ipad.core.PadKind;
import com.jamlee.ds4ipad.core.PadShape;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 一台设备是不是手柄、是哪一家。单元测试，规模 small。
 *
 * 守的是「插上没反应」「半只手柄整类不出现」「触摸屏被当成手柄自己往左走」这一类错：
 * 判定以前在 PadBus 里抄了三份，现在只此一处，用例直接喂一个手写的设备描述。
 */
@DisplayName("手柄识别")
@Epic("单元 · 纯计算（small）")
@Feature("手柄识别")
class PadKindTest {

    private static PadShape pad(String name, int vendor, int product) {
        PadShape s = PadShape.of(name, vendor, product, PadShape.SRC_GAMEPAD | PadShape.SRC_JOYSTICK);
        s.axisX = true;
        s.axisY = true;
        return s;
    }

    @Test
    @DisplayName("触摸屏不算手柄：X 轴是像素不是 -1..1")
    @Description("前置：这块屏被 ROM 标成 GAMEPAD 源，X 轴 0..1080。期望：不收。"
            + "失败说明不碰摇杆游戏里也一直往左，因为像素被当成满舵。")
    void touchscreenRejected() {
        PadShape s = pad("touchpanel", 0, 0);
        s.sources = PadShape.SRC_GAMEPAD | PadShape.SRC_TOUCHSCREEN;
        s.xMin = 0f;
        s.xMax = 1080f;
        assertFalse(PadKind.admits(s));
    }

    @Test
    @DisplayName("本应用自己的虚拟手柄不收")
    @Description("前置：设备名以 Virtual 开头。期望：不收。失败说明屏幕摇杆和实体手柄抢同一个位号。")
    void ownVirtualPadRejected() {
        PadShape s = pad("Virtual Stick", 0, 0);
        s.axisRz = true;
        assertFalse(PadKind.admits(s));
    }

    @Test
    @DisplayName("触控板不算手柄：DS4/DS5 触摸板是独立设备")
    @Description("前置：source 含 TOUCHPAD，且有 X/Y 轴。期望：不收。"
            + "失败说明把手触摸板被当成第二支手柄，占掉一个玩家位号。")
    void touchpadRejected() {
        PadShape s = pad("Touchpad", 0, 0);
        s.sources = PadShape.SRC_GAMEPAD | PadShape.SRC_TOUCHPAD;
        assertFalse(PadKind.admits(s));
    }

    @Test
    @DisplayName("只有一根摇杆的手柄也认（单只 Joy-Con）")
    @Description("前置：Joy-Con (L)，只有 X/Y 一根摇杆，没有右摇杆轴。期望：收，家族判成 JOYCON_L。"
            + "失败说明单只 Joy-Con 整类不出现，插上也永远没有卡片。")
    void halfPadAdmitted() {
        PadShape s = pad("Joy-Con (L)", 0x057e, 0x2006);
        assertTrue(PadKind.admits(s));
        assertEquals(PadKind.Family.JOYCON_L, PadKind.family(s));
    }

    @Test
    @DisplayName("只报 Z/RZ 的半只手柄也认（Joy-Con (R) 没有 X 轴）")
    @Description("前置：Joy-Con (R)，摇杆在 Z/RZ 上，根本没有 X/Y 轴。期望：收，家族 JOYCON_R。"
            + "失败说明右半只插上不出现，两只 Joy-Con 永远合不成一支。")
    void rightHalfWithNoXAxisAdmitted() {
        PadShape s = PadShape.of("Joy-Con (R)", 0x057e, 0x2007,
                PadShape.SRC_GAMEPAD | PadShape.SRC_JOYSTICK);
        s.axisZ = true;
        s.axisRz = true;
        assertTrue(PadKind.admits(s));
        assertEquals(PadKind.Family.JOYCON_R, PadKind.family(s));
    }

    @Test
    @DisplayName("两根摇杆都没有的设备不收")
    @Description("前置：有手柄源但没有摇杆轴（耳机按键、电源键）。期望：不收。失败说明这些按键会被占掉一个位号。")
    void noStickRejected() {
        PadShape s = PadShape.of("gpio-keys", 0, 0, PadShape.SRC_GAMEPAD);
        assertFalse(PadKind.admits(s));
    }

    @Test
    @DisplayName("厂家号为 0 时按名字认")
    @Description("前置：蓝牙 HID 常把 vendor/product 报成 0。期望：Pro Controller 认成 SWITCH_PRO，"
            + "Wireless Controller 认成 DS4，DualSense 认成 DS5。失败说明蓝牙接上的手柄拿不到自家的轴表。")
    void familyByName() {
        assertEquals(PadKind.Family.SWITCH_PRO, PadKind.family(pad("Pro Controller", 0, 0)));
        assertEquals(PadKind.Family.DS4, PadKind.family(pad("Wireless Controller", 0, 0)));
        assertEquals(PadKind.Family.DS5, PadKind.family(pad("DualSense Wireless Controller", 0, 0)));
        assertEquals(PadKind.Family.XBOX, PadKind.family(pad("Xbox Wireless Controller", 0, 0)));
    }

    @Test
    @DisplayName("厂家号在场时压过名字")
    @Description("前置：名字写成通用串，product 是 Switch Pro 的 0x2009。期望：认成 SWITCH_PRO。"
            + "失败说明改了名字的第三方 Switch 布局手柄拿不到 Switch 的轴表。")
    void idWinsOverName() {
        assertEquals(PadKind.Family.SWITCH_PRO, PadKind.family(pad("Gamepad", 0x057e, 0x2009)));
        assertEquals(PadKind.Family.JOYCON_R, PadKind.family(pad("Gamepad", 0x057e, 0x2007)));
        assertEquals(PadKind.Family.DS5, PadKind.family(pad("Gamepad", 0x054c, 0x0ce6)));
    }

    @Test
    @DisplayName("Edge、初代 Xbox One、Elite 2 按产品号也认得")
    @Description("前置：厂家号 0x054c 产品号 0x0df2（DualSense Edge），0x045e 的产品号 0x02d1"
            + "（初代 Xbox One，2013）与 0x0b00（Elite 2）。期望：Edge 认成 DS5，两款 Xbox 认成 XBOX。"
            + "失败说明这几只没有专属型号表的手柄会掉进 OTHER，摇杆和扳机拿不到家族轴表，"
            + "README 手柄表里标给它们的「模拟测试」也就不成立。")
    void idsWithoutTheirOwnTable() {
        assertEquals(PadKind.Family.DS5, PadKind.family(pad("Gamepad", 0x054c, 0x0df2)));
        assertEquals(PadKind.Family.XBOX, PadKind.family(pad("Gamepad", 0x045e, 0x02d1)));
        assertEquals(PadKind.Family.XBOX, PadKind.family(pad("Gamepad", 0x045e, 0x0b00)));
    }

    @Test
    @DisplayName("二代 Joy-Con 与 Pro Controller 2 按产品号也认得")
    @Description("前置：厂家号 0x057e，产品号是二代的 0x2067（左）、0x2066（右）、0x2069（Pro 2）。"
            + "期望：认成和一代相同的三种家族，名字写成通用串也一样。"
            + "失败说明二代插在充电握把上或系统认成 HID 时会被当成不认识的 OTHER，"
            + "面键不再对调、两半也不再合并——同一只手柄一代表能用、二代不能用。")
    void secondGenerationIds() {
        assertEquals(PadKind.Family.JOYCON_L, PadKind.family(pad("Gamepad", 0x057e, 0x2067)));
        assertEquals(PadKind.Family.JOYCON_R, PadKind.family(pad("Gamepad", 0x057e, 0x2066)));
        assertEquals(PadKind.Family.SWITCH_PRO, PadKind.family(pad("Gamepad", 0x057e, 0x2069)));
        assertEquals(PadKind.Family.JOYCON_R, PadKind.family(pad("Joy-Con 2 (R)", 0, 0)));
    }

    @Test
    @DisplayName("两半 Joy-Con 是两种家族，不会并错")
    @Description("前置：名字分别是 Joy-Con (L) 与 Joy-Con (R)。期望：一个 JOYCON_L 一个 JOYCON_R；"
            + "只说 Joy-Con 不猜左右。失败说明左右半边会被当成同一个设备，合并时互相盖掉。")
    void halvesAreDistinct() {
        assertEquals(PadKind.Family.JOYCON_L, PadKind.family(pad("Joy-Con (L)", 0, 0)));
        assertEquals(PadKind.Family.JOYCON_R, PadKind.family(pad("Joy-Con (R)", 0, 0)));
        assertEquals(PadKind.Family.OTHER, PadKind.family(pad("Joy-Con", 0, 0)));
    }

    @Test
    @DisplayName("认不出的手柄照样收")
    @Description("前置：一支名字不认识的手柄，有 X/Y 与 RZ。期望：收，家族 OTHER。"
            + "失败说明只有列过表的型号能用，别的手柄全被拒。")
    void unknownPadStillAdmitted() {
        PadShape s = pad("BT Gamepad", 0, 0);
        s.axisRz = true;
        assertTrue(PadKind.admits(s));
        assertEquals(PadKind.Family.OTHER, PadKind.family(s));
    }

    @Test
    @DisplayName("标签：半只带上左右，整只原样")
    @Description("前置：L/R 家族与一个整只家族。期望：半只在名字后加 (L)/(R)，整只原样。"
            + "失败说明卡片上分不清哪只是左半，一对两只点到错的那只上。")
    void labelKeepsTheHalf() {
        assertEquals("Joy-Con (L)", PadKind.label(PadKind.Family.JOYCON_L, "Joy-Con"));
        assertEquals("Joy-Con (R)", PadKind.label(PadKind.Family.JOYCON_R, "Joy-Con"));
        assertEquals("Pro Controller", PadKind.label(PadKind.Family.SWITCH_PRO, "Pro Controller"));
    }

    @Test
    @DisplayName("DS4 的 USB、蓝牙、二代三个产品号都归 DS4")
    @Description("前置：0x05c4（USB）、0x09cc（蓝牙）、0x0ba0（二代 V2），厂商 0x054c。期望：都是 DS4。"
            + "失败说明某一代 DS4 掉进 OTHER，扳机和摇杆拿不到 PS4 的轴表。")
    void ds4PidsAreDualshock() {
        assertEquals(PadKind.Family.DS4, PadKind.family(pad("Gamepad", 0x054c, 0x05c4)));
        assertEquals(PadKind.Family.DS4, PadKind.family(pad("Gamepad", 0x054c, 0x09cc)));
        assertEquals(PadKind.Family.DS4, PadKind.family(pad("Gamepad", 0x054c, 0x0ba0)));
    }

    @Test
    @DisplayName("充电握把、dualshock 名字、Sony 未知 pid 的兜底")
    @Description("前置：握把产品号 0x200e 归 Switch Pro；名字含 dualshock 归 DS4；Sony 厂商但产品号不在表内"
            + "也兜底 DS4。期望：三者都不掉进 OTHER。失败说明握把里的一对半机被当成陌生整只，"
            + "或新出的 Sony 手柄拿不到 DS4 轴表。")
    void gripDualshockAndUnknownSonyFallback() {
        assertEquals(PadKind.Family.SWITCH_PRO, PadKind.family(pad("Pro Controller", 0x057e, 0x200e)));
        assertEquals(PadKind.Family.DS4, PadKind.family(pad("DualShock 4 Controller", 0, 0)));
        assertEquals(PadKind.Family.DS4, PadKind.family(pad("Gamepad", 0x054c, 0x0001)));
    }

    @Test
    @DisplayName("英文 Left/Right 写法也认得左右")
    @Description("前置：名字 \"Joy-Con Left\" 与 \"Joy-Con Right\"，厂商号为 0。期望：分别 L/R。"
            + "失败说明换了措辞的半只手柄被当成整只，两只合不成一对。")
    void englishLeftRightNames() {
        assertEquals(PadKind.Family.JOYCON_L, PadKind.family(pad("Joy-Con Left", 0, 0)));
        assertEquals(PadKind.Family.JOYCON_R, PadKind.family(pad("Joy-Con Right", 0, 0)));
    }

    @Test
    @DisplayName("摇杆判定看 X 轴范围，不看名字")
    @Description("前置：X 轴 -1..1（摇杆）与 0..1（部分触发杆）两种。期望：前者收、后者也收；"
            + "1 以上（像素）不收。失败说明「是不是摇杆」的判据又回到设备名上。")
    void analogStickByRange() {
        PadShape stick = pad("p", 0, 0);
        assertTrue(PadKind.analogStick(stick));
        PadShape pixel = pad("p", 0, 0);
        pixel.xMin = 0f;
        pixel.xMax = 2340f;
        assertFalse(PadKind.analogStick(pixel));
    }

    @Test
    @DisplayName("simpad 的十二个型号 id 都认出对应家族")
    @Description("前置：android/simpad 造的十二只假手柄各自的厂商/产品号，对照 PadKind.byId 的家族表。"
            + "期望：十二组全部落到预期家族，没有掉进 OTHER。失败说明台架型号改了 id 而识别表没跟上，"
            + "simpad 跑通的路径在真机上认不出这只手柄。")
    void simpadModelIdsResolveToTheirFamily() {
        expectFamily(0x054c, 0x09cc, PadKind.Family.DS4);
        expectFamily(0x054c, 0x0ce6, PadKind.Family.DS5);
        expectFamily(0x054c, 0x0df2, PadKind.Family.DS5);
        expectFamily(0x045e, 0x0b12, PadKind.Family.XBOX);
        expectFamily(0x045e, 0x02d1, PadKind.Family.XBOX);
        expectFamily(0x045e, 0x0b00, PadKind.Family.XBOX);
        expectFamily(0x057e, 0x2009, PadKind.Family.SWITCH_PRO);
        expectFamily(0x057e, 0x2069, PadKind.Family.SWITCH_PRO);
        expectFamily(0x057e, 0x2006, PadKind.Family.JOYCON_L);
        expectFamily(0x057e, 0x2067, PadKind.Family.JOYCON_L);
        expectFamily(0x057e, 0x2007, PadKind.Family.JOYCON_R);
        expectFamily(0x057e, 0x2066, PadKind.Family.JOYCON_R);
    }

    private static void expectFamily(int vendor, int product, PadKind.Family family) {
        assertEquals(family, PadKind.family(pad("Gamepad", vendor, product)),
                "0x" + Integer.toHexString(vendor) + ":" + Integer.toHexString(product));
    }
}
