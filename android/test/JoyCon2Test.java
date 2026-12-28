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
        r[0] = 0x05;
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
    @DisplayName("上报太短就拒绝，不猜")
    @Description("前置：只有八字节的报文。期望：返回 null。"
            + "失败说明短包被当成完整帧读，越界或读到垃圾，摇杆乱跳。")
    void shortReportRejected() {
        assertNull(JoyCon2.common(new byte[8], 1, JoyCon2.LANE_LEFT, null, null));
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
}