import com.jamlee.ds4ipad.core.JoyCon2;
import com.jamlee.ds4ipad.core.PadKind;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 二代手柄的解码。单元测试，规模 small。
 *
 * <p>这条路径没有 Android 的输入栈兜底：字节解错就是按下去没反应，或者两个键换位，
 * 而且手上没有真手柄时看不出来。所以每个面键、每个摇杆位、命令帧和应答都单独钉一条。
 */
@DisplayName("二代手柄解码")
@Epic("单元 · 纯计算（small）")
@Feature("蓝牙手柄")
class JoyCon2Test {

    /* A common report with the given button word and both sticks at centre. */
    private static byte[] report(int buttons, int lx, int ly, int rx, int ry) {
        byte[] r = new byte[0x30];
        r[0] = JoyCon2.REPORT_COMMON;
        r[5] = (byte) (buttons & 0xff);
        r[6] = (byte) ((buttons >> 8) & 0xff);
        r[7] = (byte) ((buttons >> 16) & 0xff);
        r[8] = (byte) ((buttons >> 24) & 0xff);
        put(r, 0x0b, lx, ly);
        put(r, 0x0e, rx, ry);
        return r;
    }

    private static void put(byte[] r, int off, int x, int y) {
        r[off] = (byte) (x & 0xff);
        r[off + 1] = (byte) (((x >> 8) & 0x0f) | ((y & 0x0f) << 4));
        r[off + 2] = (byte) ((y >> 4) & 0xff);
    }

    @Test
    @DisplayName("B 是下面那颗，落在 ✕ 位")
    @Description("前置：Nintendo 的 B（南侧）。期望：位图第 0 位（✕）。"
            + "失败说明下面那颗键在游戏里成了别的键——二代手柄没有 kl 兜底，只能在这里对。")
    void southIsCross() {
        assertEquals(1 << 0, JoyCon2.bits(JoyCon2.B_B));
    }

    @Test
    @DisplayName("A 落在 ○ 位")
    @Description("前置：Nintendo 的 A（东侧）。期望：位图第 1 位（○）。"
            + "失败说明确定键换到了别的位，RetroArch 里确认变成取消。")
    void eastIsCircle() {
        assertEquals(1 << 1, JoyCon2.bits(JoyCon2.B_A));
    }

    @Test
    @DisplayName("X 落在 △ 位")
    @Description("前置：Nintendo 的 X（北侧）。期望：位图第 2 位（△）。"
            + "失败说明上面那颗键换了位。")
    void northIsTriangle() {
        assertEquals(1 << 2, JoyCon2.bits(JoyCon2.B_X));
    }

    @Test
    @DisplayName("Y 落在 □ 位")
    @Description("前置：Nintendo 的 Y（西侧）。期望：位图第 3 位（□）。"
            + "失败说明左边那颗键换了位。")
    void westIsSquare() {
        assertEquals(1 << 3, JoyCon2.bits(JoyCon2.B_Y));
    }

    @Test
    @DisplayName("肩键与摇杆按下各就各位")
    @Description("前置：L/R/ZL/ZR/L3/R3 一起按下。期望：第 4..9 位全亮。"
            + "失败说明扳机或摇杆按压错位，格斗游戏里的重拳会变成别的。")
    void shouldersAndSticks() {
        int b = JoyCon2.bits(JoyCon2.B_L | JoyCon2.B_R | JoyCon2.B_ZL
                | JoyCon2.B_ZR | JoyCon2.B_LSTK | JoyCon2.B_RSTK);
        assertEquals(0x3f0, b);
    }

    @Test
    @DisplayName("＋ 是 START，－ 是 SELECT")
    @Description("前置：PLUS 与 MINUS。期望：第 10 位与第 11 位。"
            + "失败说明菜单键和选择键互换，退出模拟器会变成暂停。")
    void plusMinus() {
        assertEquals(1 << 10, JoyCon2.bits(JoyCon2.B_PLUS));
        assertEquals(1 << 11, JoyCon2.bits(JoyCon2.B_MINUS));
    }

    @Test
    @DisplayName("HOME 不算位图里的键")
    @Description("前置：HOME 按下。期望：位图零，HOME 单独一个边沿标志。"
            + "失败说明 HOME 混进了十二格映射，它会占掉某一路本来能用的键。")
    void homeIsNotABit() {
        assertEquals(0, JoyCon2.bits(JoyCon2.B_HOME));
        assertTrue(JoyCon2.common(report(JoyCon2.B_HOME, 2048, 2048, 2048, 2048),
                1, JoyCon2.LANE_BOTH, null, null).home);
    }

    @Test
    @DisplayName("侧键、C 键、截图键不进位图")
    @Description("前置：SL/SR、C、GR/GL、CAPTURE 这些在通用帧里没有对应线位的键。期望：位图零，"
            + "也不顶替任何面键位。失败说明这些键被塞进了十二格中的某一格，映射页会多一个找不到来源的位。")
    void sideAndCaptureKeysAreNotBits() {
        int side = JoyCon2.B_SL_L | JoyCon2.B_SR_L | JoyCon2.B_SL_R | JoyCon2.B_SR_R
                | JoyCon2.B_C | JoyCon2.B_GR | JoyCon2.B_GL | JoyCon2.B_CAPTURE;
        assertEquals(0, JoyCon2.bits(side));
    }

    @Test
    @DisplayName("方向键走 hat，不进位图")
    @Description("前置：上、右两个方向位。期望：hatY=-1、hatX=1、位图为零。"
            + "失败说明方向键被当成面键，菜单里选东西会按成取消。")
    void dpadIsHat() {
        JoyCon2.Frame f = JoyCon2.common(report(JoyCon2.B_UP | JoyCon2.B_RIGHT,
                2048, 2048, 2048, 2048), 1, JoyCon2.LANE_BOTH, null, null);
        assertEquals(0, f.bits);
        assertEquals(-1, f.hatY);
        assertEquals(1, f.hatX);
    }

    @Test
    @DisplayName("12 位摇杆按 b0 | b1 低四位、b1 高四位 | b2 解包")
    @Description("前置：两组已知字节。期望：中点解成 (2048,2048)，满值解成 (4095,0)。"
            + "失败说明两个轴的分界错了一位，摇杆会一直往一个方向偏。")
    void sticksUnpack() {
        int[] mid = JoyCon2.unpack(new byte[]{0x00, 0x08, (byte) 0x80}, 0);
        assertEquals(2048, mid[0]);
        assertEquals(2048, mid[1]);
        int[] edge = JoyCon2.unpack(new byte[]{(byte) 0xff, 0x0f, 0x00}, 0);
        assertEquals(4095, edge[0]);
        assertEquals(0, edge[1]);
    }

    @Test
    @DisplayName("校准把两半各自缩放到 -1..1")
    @Description("前置：中点 2048、最大 3300、最小 900。期望：中点 0，最大 +1，最小 -1。"
            + "失败说明摇杆推到底只到一半，或者松手还在动。")
    void axisScalesEachHalf() {
        assertEquals(0f, JoyCon2.axis(2048, 2048, 900, 3300), 0.001f);
        assertEquals(1f, JoyCon2.axis(3300, 2048, 900, 3300), 0.001f);
        assertEquals(-1f, JoyCon2.axis(900, 2048, 900, 3300), 0.001f);
        assertEquals(1f, JoyCon2.axis(4095, 2048, 900, 3300), 0.001f);
    }

    @Test
    @DisplayName("竖轴按 Android/evdev 口径取反：上推为负、下推为正")
    @Description("前置：通用帧左摇杆竖轴原始高值（上）与低值（下），中点 2048、量程 0..4095。"
            + "期望：上推 ly=-1，下推 ly=+1，与 HID 路径读到的 AXIS_Y 同向。"
            + "失败说明竖轴没取反，游戏里摇杆上下反了。")
    void verticalAxisNegatedToAndroidSign() {
        JoyCon2.Frame up = JoyCon2.common(report(0, 2048, 4095, 2048, 2048),
                1, JoyCon2.LANE_LEFT, null, null);
        assertEquals(-1f, up.ly, 0.01f);
        JoyCon2.Frame down = JoyCon2.common(report(0, 2048, 0, 2048, 2048),
                1, JoyCon2.LANE_LEFT, null, null);
        assertEquals(1f, down.ly, 0.01f);
    }

    @Test
    @DisplayName("用户校准是空的时候退回出厂校准")
    @Description("前置：九字节全是 FF（这个槽位没写过校准）。期望：parse 返回 null。"
            + "失败说明空校准被当成真数据，中点算成 4095，松手摇杆就顶到底。")
    void emptyCalibrationMeansFactory() {
        byte[] d = new byte[11];
        d[0] = (byte) 0xff; d[1] = (byte) 0xff; d[2] = (byte) 0xff;
        assertNull(JoyCon2.Cal.parse(d, 0));
    }

    @Test
    @DisplayName("校准九字节按中心/最大/最小三段读")
    @Description("前置：中心 2048/2048、最大 3000/3000、最小 1000/1000。期望：三段各就各位。"
            + "失败说明三段顺序读反，满舵被当成中点。")
    void calibrationParsesThreePairs() {
        byte[] d = new byte[11];
        put(d, 0, 2048, 2048);
        put(d, 3, 3000, 3000);
        put(d, 6, 1000, 1000);
        JoyCon2.Cal c = JoyCon2.Cal.parse(d, 0);
        assertNotNull(c);
        assertEquals(2048, c.centerX);
        assertEquals(3000, c.maxX);
        assertEquals(1000, c.minX);
    }

    @Test
    @DisplayName("右手柄那一路写进右摇杆")
    @Description("前置：Joy-Con 2 (R) 的一帧。期望：右摇杆有值，左摇杆为零。"
            + "失败说明右半的摇杆跑到左路，两只手柄同时接上时互相打架。")
    void rightHalfWritesRightStick() {
        /* A half reports its only stick in the first lane; the lane number is what says whether
           that stick is the left or the right one. */
        JoyCon2.Frame f = JoyCon2.common(report(0, 4095, 2048, 2048, 2048),
                1, JoyCon2.lanes(JoyCon2.PID_JC2_R), null, null);
        assertEquals(1f, f.rx, 0.01f);
        assertEquals(0f, f.lx, 0.001f);
    }

    @Test
    @DisplayName("Pro 2 两路摇杆各读各的")
    @Description("前置：一帧里左摇杆满值、右摇杆反向满值。期望：左 +1，右 -1，两路不串。"
            + "失败说明第二路的偏移抄错，Pro 2 的右摇杆会跟着左摇杆走。")
    void proTwoReadsBothSticks() {
        JoyCon2.Frame f = JoyCon2.common(report(0, 4095, 2048, 0, 2048),
                1, JoyCon2.lanes(JoyCon2.PID_PRO2), null, null);
        assertEquals(1f, f.lx, 0.01f);
        assertEquals(-1f, f.rx, 0.01f);
        assertEquals(0f, f.ly, 0.001f);
    }

    @Test
    @DisplayName("右摇杆用自己那组校准")
    @Description("前置：右摇杆校准中心 3000，原始读数也是 3000。期望：读出 0。"
            + "失败说明第二路借用了左摇杆的校准，Pro 2 松手会一直往一边偏。")
    void rightLaneUsesItsOwnCalibration() {
        JoyCon2.Cal c2 = JoyCon2.Cal.plain();
        c2.centerX = 3000;
        JoyCon2.Frame f = JoyCon2.common(report(0, 2048, 2048, 3000, 2048),
                1, JoyCon2.LANE_BOTH, JoyCon2.Cal.plain(), c2);
        assertEquals(0f, f.rx, 0.001f);
    }

    @Test
    @DisplayName("功能请求帧是九字节，信封同一层")
    @Description("前置：序号 3，子命令「开启上报」。期望：九字节逐字节对得上。"
            + "失败说明开启上报的请求写错，手柄一条输入都不发，界面停在空白。")
    void featureFrameBytes() {
        assertArrayEquals(new byte[]{0x03, (byte) 0x91, 0x01, 0x0c, 0x00, 0x01, 0x00, 0x00, 0x02},
                JoyCon2.feature(3, JoyCon2.SUB_MLX_INIT));
    }

    @Test
    @DisplayName("校准块不够九字节就拒绝")
    @Description("前置：只有七字节的校准应答。期望：parse 返回 null。"
            + "失败说明短应答被当成完整校准，最大值读到相邻内存的内容。")
    void shortCalibrationRejected() {
        assertNull(JoyCon2.Cal.parse(new byte[7], 0));
    }

    @Test
    @DisplayName("满量程塌成一点时给 0，不除零")
    @Description("前置：中心与最大相等。期望：0。"
            + "失败说明校准写坏时摇杆输出 NaN，整帧被判成无效，卡片一直不动。")
    void flatSpanNeverDivides() {
        assertEquals(0f, JoyCon2.axis(2048, 2048, 0, 2048), 0.0001f);
    }

    @Test
    @DisplayName("上报太短就拒绝，不猜")
    @Description("前置：只有八字节的报文。期望：返回 null。"
            + "失败说明短包被当成完整帧读，越界或读到垃圾，摇杆乱跳。")
    void shortReportRejected() {
        assertNull(JoyCon2.common(new byte[8], 1, JoyCon2.LANE_LEFT, null, null));
    }

    @Test
    @DisplayName("通用帧与三条型号帧都被接受，其余 id 拒绝")
    @Description("前置：0x05 通用帧、0x07/0x08/0x09 型号专用帧以及其它 id。期望：四条已知帧被接受，"
            + "其余由客户端记日志后丢弃。失败说明未知帧被拿去按已知布局解，按键全错位。")
    void knownReportsAccepted() {
        assertTrue(JoyCon2.acceptsReport(JoyCon2.REPORT_COMMON));
        assertTrue(JoyCon2.acceptsReport(JoyCon2.REPORT_JC2_L));
        assertTrue(JoyCon2.acceptsReport(JoyCon2.REPORT_JC2_R));
        assertTrue(JoyCon2.acceptsReport(JoyCon2.REPORT_PRO2));
        assertFalse(JoyCon2.acceptsReport(0x00));
    }

    /* A model-specific report with the given button bytes; sticks at centre unless overridden. */
    private static byte[] modelReport(int len, int b2, int b3, int b4) {
        byte[] r = new byte[len];
        r[2] = (byte) b2;
        r[3] = (byte) b3;
        if (len > 4) r[4] = (byte) b4;
        put(r, 5, 2048, 2048);
        return r;
    }

    @Test
    @DisplayName("型号帧：左半的左肩、摇杆按下与方向键落位")
    @Description("前置：JC2(L) 型号帧，左字节 L(0x10)、方向上(0x08)、L3(0x80)。期望：位图 L 与 L3，"
            + "hatY=-1。失败说明左半型号帧的按键位抄错，肩键或方向键在游戏里错位。")
    void modelLeftHalfBits() {
        byte[] r = modelReport(0x08, 0x10 | 0x08 | 0x80, 0x00, 0x00);
        JoyCon2.Frame f = JoyCon2.model(JoyCon2.PID_JC2_L, r, 0, null, null);
        assertNotNull(f);
        assertEquals((1 << 4) | (1 << 8), f.bits);
        assertEquals(-1, f.hatY);
        assertEquals(0, f.hatX);
    }

    @Test
    @DisplayName("型号帧：右半的南侧键、R、R3 与 HOME")
    @Description("前置：JC2(R) 型号帧，右字节 B(0x01)、R(0x10)、R3(0x80)，额外字节 HOME(0x01)。"
            + "期望：位图 B/R/R3，HOME 单独成标志。失败说明右半型号帧面键或 HOME 错位。")
    void modelRightHalfBits() {
        byte[] r = modelReport(0x08, 0x01 | 0x10 | 0x80, 0x01, 0x00);
        JoyCon2.Frame f = JoyCon2.model(JoyCon2.PID_JC2_R, r, 0, null, null);
        assertNotNull(f);
        assertEquals((1 << 0) | (1 << 5) | (1 << 9), f.bits);
        assertTrue(f.home);
    }

    @Test
    @DisplayName("型号帧：Pro 2 三字节按键与双路摇杆")
    @Description("前置：Pro 2 型号帧，右字节 A(0x02)、左字节 MINUS(0x40)、额外字节 HOME(0x01)，"
            + "左摇杆中点、右摇杆满值。期望：位图 A/MINUS，HOME 标志，左摇杆 0、右摇杆 +1。"
            + "失败说明 Pro 2 型号帧第二路摇杆偏移或按键字节串位。")
    void modelProTwoSticks() {
        byte[] r = modelReport(0x0B, 0x02, 0x40, 0x01);
        put(r, 8, 4095, 2048);
        JoyCon2.Frame f = JoyCon2.model(JoyCon2.PID_PRO2, r, 0, null, null);
        assertNotNull(f);
        assertEquals((1 << 1) | (1 << 11), f.bits);
        assertTrue(f.home);
        assertEquals(0f, f.lx, 0.001f);
        assertEquals(1f, f.rx, 0.01f);
    }

    @Test
    @DisplayName("型号帧太短就拒绝，不猜")
    @Description("前置：少于该型号最小长度的型号帧。期望：model 返回 null。"
            + "失败说明短型号帧被当成完整帧读，越界读到相邻内存。")
    void modelShortReportRejected() {
        assertNull(JoyCon2.model(JoyCon2.PID_JC2_L, new byte[5], 0, null, null));
        assertNull(JoyCon2.model(JoyCon2.PID_PRO2, new byte[8], 0, null, null));
    }

    @Test
    @DisplayName("GC 握把没有型号帧解码器，输入回落通用特征")
    @Description("前置：GC2（0x2073）按 Pro2 长度造一条型号帧。期望：model 返回 null（公开参考只把它归 "
            + "Unknown、不给型号布局），inputUuid 等于通用输入特征，摇杆路数仍为双路。"
            + "失败说明 GC2 被套上未经资料支持的 Pro2 型号帧偏移。")
    void gcControllerRidesCommonCharacteristic() {
        byte[] r = new byte[0x0B];
        put(r, 5, 2048, 2048);
        assertNull(JoyCon2.model(JoyCon2.PID_GC2, r, 0, null, null));
        assertEquals(JoyCon2.UUID_INPUT, JoyCon2.inputUuid(JoyCon2.PID_GC2));
        assertEquals(JoyCon2.LANE_BOTH, JoyCon2.lanes(JoyCon2.PID_GC2));
    }

    @Test
    @DisplayName("GC 手柄通用帧：面键、肩键、方向键与双路摇杆对齐公开布局")
    @Description("前置：GC2（0x2073）通用帧，同时按 B/A/X/Y、R/ZR、L/ZL，方向上+右，C 位也置上。"
            + "期望：十二格面键与肩键全亮，hat 上+右，双路摇杆各读各的；C 位不占线位。"
            + "失败说明通用帧按键位或第二路摇杆偏移与公开参考（SDL switch2 驱动、switch2-controllers BLE 客户端）不符。")
    void gcCommonFrameLayout() {
        int b = JoyCon2.B_B | JoyCon2.B_A | JoyCon2.B_X | JoyCon2.B_Y
                | JoyCon2.B_R | JoyCon2.B_ZR | JoyCon2.B_L | JoyCon2.B_ZL
                | JoyCon2.B_UP | JoyCon2.B_RIGHT | JoyCon2.B_C;
        JoyCon2.Frame f = JoyCon2.common(report(b, 4095, 2048, 0, 2048),
                1, JoyCon2.lanes(JoyCon2.PID_GC2), null, null);
        assertEquals(0xff, f.bits, "C 位与未列的键不得混进十二格");
        assertEquals(-1, f.hatY);
        assertEquals(1, f.hatX);
        assertEquals(1f, f.lx, 0.01f);
        assertEquals(-1f, f.rx, 0.01f);
        assertFalse(f.home);
    }

    @Test
    @DisplayName("型号特征 UUID 按产品号取")
    @Description("前置：三个型号产品号。期望：各自映射到对应型号特征，其余回落通用特征。"
            + "失败说明订阅了错误特征，型号帧一条都收不到。")
    void modelInputUuidByPid() {
        assertEquals(JoyCon2.UUID_INPUT_JC2_L, JoyCon2.inputUuid(JoyCon2.PID_JC2_L));
        assertEquals(JoyCon2.UUID_INPUT_JC2_R, JoyCon2.inputUuid(JoyCon2.PID_JC2_R));
        assertEquals(JoyCon2.UUID_INPUT_PRO2, JoyCon2.inputUuid(JoyCon2.PID_PRO2));
        assertEquals(JoyCon2.UUID_INPUT, JoyCon2.inputUuid(JoyCon2.PID_GC2));
    }

    @Test
    @DisplayName("读命令的帧头逐字节固定")
    @Description("前置：读 SPI 0x1fc042 共 11 字节，序号 7。期望：十六字节完全对得上。"
            + "失败说明命令帧写错，手柄一条应答都不回，界面停在「读校准」。")
    void readFrameBytes() {
        byte[] f = JoyCon2.readMemory(7, JoyCon2.SPI_CAL1_USER, JoyCon2.CAL_LEN);
        assertArrayEquals(new byte[]{0x07, (byte) 0x91, 0x01, 0x02, 0x00, 0x08, 0x00, 0x00,
                0x0b, 0x7e, 0x00, 0x00, 0x42, (byte) 0xc0, 0x1f, 0x00}, f);
    }

    @Test
    @DisplayName("应答要认序号，数据要认地址")
    @Description("前置：一条序号 7、回显地址正确的应答，和一条地址不对的。期望：前者取出数据，后者拒绝。"
            + "失败说明错位的应答被当成本次结果，校准读到别的地址的内容。")
    void replyMatchesSeqAndAddress() {
        byte[] r = new byte[16 + 11];
        r[0] = 0x07;
        r[1] = 0x01;
        r[8] = 0x0b;
        r[9] = 0x7e;
        r[12] = 0x42; r[13] = (byte) 0xc0; r[14] = 0x1f; r[15] = 0x00;
        r[16] = 0x11;
        assertTrue(JoyCon2.replyOk(r, 7));
        assertFalse(JoyCon2.replyOk(r, 8));
        byte[] d = JoyCon2.replyData(r, JoyCon2.SPI_CAL1_USER, 11);
        assertNotNull(d);
        assertEquals(0x11, d[0] & 0xff);
        assertNull(JoyCon2.replyData(r, JoyCon2.SPI_CAL2_USER, 11));
    }

    @Test
    @DisplayName("产品号从公司块里取，不从块首两个字节取")
    @Description("前置：Nintendo 公司 id 0x0553 的一段数据，前两字节是 0x2067。"
            + "期望：得到 0x2067。失败说明扫描把公司 id 当成产品号，任何二代手柄都扫不出来。")
    void productComesFromThePayloadNotTheCompanyId() {
        assertEquals(JoyCon2.PID_JC2_L, JoyCon2.pidOf(JoyCon2.COMPANY,
                new byte[]{0x67, 0x20, 0x01, 0x00}));
    }

    @Test
    @DisplayName("别的厂商的数据直接丢掉")
    @Description("前置：公司 id 不是 Nintendo。期望：0。"
            + "失败说明别家设备的广播被当成手柄，列表里会冒出不存在的手柄。")
    void otherCompanyIsIgnored() {
        assertEquals(0, JoyCon2.pidOf(0x004c, new byte[]{0x67, 0x20}));
        assertEquals(0, JoyCon2.pidOf(JoyCon2.COMPANY, new byte[]{0x67}));
    }

    @Test
    @DisplayName("产品号决定名字、家族与摇杆路数")
    @Description("前置：三个二代产品号。期望：名字对得上，两半各归 Joy-Con 家族，Pro 是双路。"
            + "失败说明二代手柄在卡片上没有名字，或者半只手柄被当成整只。")
    void productIds() {
        assertEquals("Joy-Con 2 (L)", JoyCon2.name(JoyCon2.PID_JC2_L));
        assertEquals(PadKind.Family.JOYCON_L, JoyCon2.family(JoyCon2.PID_JC2_L));
        assertEquals(PadKind.Family.JOYCON_R, JoyCon2.family(JoyCon2.PID_JC2_R));
        assertEquals(JoyCon2.LANE_BOTH, JoyCon2.lanes(JoyCon2.PID_PRO2));
        assertNull(JoyCon2.name(0x1234));
    }

    @Test
    @DisplayName("左手柄那一路写进左摇杆")
    @Description("前置：Joy-Con 2 (L) 的一帧，单路摇杆满值。期望：左摇杆有值，右摇杆为零。"
            + "失败说明左半的摇杆跑到右路，两只半只同时接上时互相打架。")
    void leftHalfWritesLeftStick() {
        JoyCon2.Frame f = JoyCon2.common(report(0, 4095, 2048, 2048, 2048),
                1, JoyCon2.lanes(JoyCon2.PID_JC2_L), null, null);
        assertEquals(1f, f.lx, 0.01f);
        assertEquals(0f, f.rx, 0.001f);
    }

    @Test
    @DisplayName("方向键左与下落到 hat 的对应方向")
    @Description("前置：左、下两个方向位。期望：hatX=-1、hatY=1、位图为零。"
            + "失败说明方向键左右或上下方向判反，菜单里选左变成选右。")
    void dpadLeftAndDown() {
        JoyCon2.Frame f = JoyCon2.common(report(JoyCon2.B_LEFT | JoyCon2.B_DOWN,
                2048, 2048, 2048, 2048), 1, JoyCon2.LANE_BOTH, null, null);
        assertEquals(-1, f.hatX);
        assertEquals(1, f.hatY);
        assertEquals(0, f.bits);
    }

    @Test
    @DisplayName("同压左右/上下按固定方向优先，null 与负偏移坏帧不抛异常")
    @Description("前置：左右、上下位同时置上；另给 null 报文与负偏移。期望：hatX 取左、hatY 取上（与三元优先级一致）；"
            + "坏帧一律返回 null，不抛 NPE。失败说明冲突方向判成右边或下边，空包把解码线程打断。")
    void dpadPriorityAndGuardFrames() {
        JoyCon2.Frame f = JoyCon2.common(report(
                JoyCon2.B_LEFT | JoyCon2.B_RIGHT | JoyCon2.B_UP | JoyCon2.B_DOWN,
                2048, 2048, 2048, 2048), 1, JoyCon2.LANE_BOTH, null, null);
        assertEquals(-1, f.hatX, "左右同压时左优先");
        assertEquals(-1, f.hatY, "上下同压时上优先");
        assertNull(JoyCon2.common(null, 0, JoyCon2.LANE_BOTH, null, null));
        assertNull(JoyCon2.common(new byte[0x30], -1, JoyCon2.LANE_BOTH, null, null));
        assertNull(JoyCon2.model(JoyCon2.PID_JC2_L, null, 0, null, null));
        assertNull(JoyCon2.model(JoyCon2.PID_JC2_L, new byte[0x08], -1, null, null));
    }

    @Test
    @DisplayName("应答缺失或过短一律不认")
    @Description("前置：null 应答、单字节应答、长度不够取数据的应答。期望：replyOk 为 false、"
            + "replyData 为 null。失败说明错位短包被当成本次应答，校准读到相邻内存。")
    void replyRejectsMissing() {
        assertFalse(JoyCon2.replyOk(null, 1));
        assertFalse(JoyCon2.replyOk(new byte[1], 1));
        assertNull(JoyCon2.replyData(null, JoyCon2.SPI_CAL1_USER, 11));
        assertNull(JoyCon2.replyData(new byte[10], JoyCon2.SPI_CAL1_USER, 11));
    }

    @Test
    @DisplayName("其余产品号的名字、家族与路数")
    @Description("前置：右半、Pro 2、GameCube 适配握把三个产品号。期望：名字与家族对得上，"
            + "左半单路。失败说明这些型号在列表上无名或落错家族。")
    void remainingProductIds() {
        assertEquals("Joy-Con 2 (R)", JoyCon2.name(JoyCon2.PID_JC2_R));
        assertEquals("Switch 2 Pro", JoyCon2.name(JoyCon2.PID_PRO2));
        assertEquals("Switch 2 GameCube", JoyCon2.name(JoyCon2.PID_GC2));
        assertEquals(PadKind.Family.SWITCH_PRO, JoyCon2.family(JoyCon2.PID_PRO2));
        assertEquals(PadKind.Family.SWITCH_PRO, JoyCon2.family(JoyCon2.PID_GC2));
        assertEquals(JoyCon2.LANE_LEFT, JoyCon2.lanes(JoyCon2.PID_JC2_L));
        assertEquals(JoyCon2.LANE_BOTH, JoyCon2.lanes(JoyCon2.PID_GC2));
    }
}