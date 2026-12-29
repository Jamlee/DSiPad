package com.jamlee.ds4ipad.core;

/**
 * Joy-Con 2 (L/R) and Switch 2 Pro, decoded without Android's input stack.
 *
 * <p>These pads speak BLE with a Nintendo-private pairing and a packed report; Android gives them
 * no InputDevice, so nothing arrives as a KeyEvent and the whole pipeline that watches
 * InputManager never sees them. This class is the pure half of the alternative: bytes in, one
 * {@link Frame} out, plus the command frames needed to ask the pad for its calibration.
 *
 * <p>The layout is the one published by the {@code joy2-protocol} crate and the
 * {@code switch2-controllers} client. It has not been seen on a real pad in this project yet, so
 * {@link #common} refuses a short report instead of guessing, and the GATT client logs the raw
 * bytes next to every frame it rejects. A wrong guess here then shows up as one log line, not as
 * a pad that silently does nothing.
 */
public final class JoyCon2 {

    /* ---- what to look for while scanning ---- */

    /** Bluetooth SIG company id Nintendo uses in advertising data. */
    public static final int COMPANY = 0x0553;
    public static final int VID = 0x057e;

    public static final int PID_JC2_L = 0x2067;
    public static final int PID_JC2_R = 0x2066;
    public static final int PID_PRO2 = 0x2069;
    public static final int PID_GC2 = 0x2073;

    /* ---- GATT characteristics ---- */

    /** Packed input report, all second-generation pads. */
    public static final String UUID_INPUT = "ab7de9be-89fe-49ad-828f-118f09df7fd2";
    /** Command write, write-without-response. */
    public static final String UUID_CMD = "649d4ac9-8eb7-4e6c-af44-1ea54fe5f005";
    /** Command acknowledgement, notify. */
    public static final String UUID_RESP = "c765a961-d9d8-4d36-a20a-5315b111836a";
    /** Standard client-characteristic-configuration descriptor. */
    public static final String UUID_CCCD = "00002902-0000-1000-8000-00805f9b34fb";

    /* ---- command bytes ---- */

    public static final int CMD_MEMORY = 0x02;
    public static final int CMD_MLX = 0x0c;
    public static final int CMD_LEDS = 0x09;
    public static final int SUB_READ = 0x04;
    public static final int SUB_MLX_INIT = 0x02;
    public static final int SUB_MLX_ENABLE = 0x04;

    /* ---- SPI addresses ---- */

    /** Controller info: serial, vendor, product, colours. 0x40 bytes. */
    public static final int SPI_INFO = 0x00013000;
    /** Stick 1 calibration, user then factory. Joy-Con: the only stick. Pro 2: the left one. */
    public static final int SPI_CAL1_USER = 0x1fc042;
    public static final int SPI_CAL1_FACTORY = 0x0130a8;
    public static final int SPI_CAL2_USER = 0x1fc062;
    public static final int SPI_CAL2_FACTORY = 0x0130e8;
    public static final int CAL_LEN = 0x0b;

    /* ---- button bits of the packed uint32 ---- */

    public static final int B_Y = 0x0000001;
    public static final int B_X = 0x0000002;
    public static final int B_B = 0x0000004;
    public static final int B_A = 0x0000008;
    public static final int B_SR_R = 0x0000010;
    public static final int B_SL_R = 0x0000020;
    public static final int B_R = 0x0000040;
    public static final int B_ZR = 0x0000080;
    public static final int B_MINUS = 0x0000100;
    public static final int B_PLUS = 0x0000200;
    public static final int B_RSTK = 0x0000400;
    public static final int B_LSTK = 0x0000800;
    public static final int B_HOME = 0x0001000;
    public static final int B_CAPTURE = 0x0002000;
    public static final int B_C = 0x0004000;
    public static final int B_DOWN = 0x0010000;
    public static final int B_UP = 0x0020000;
    public static final int B_RIGHT = 0x0040000;
    public static final int B_LEFT = 0x0080000;
    public static final int B_SR_L = 0x0100000;
    public static final int B_SL_L = 0x0200000;
    public static final int B_L = 0x0400000;
    public static final int B_ZL = 0x0800000;
    public static final int B_GR = 0x1000000;
    public static final int B_GL = 0x2000000;

    /* ---- which stick a half reports in its single lane ---- */

    /** One lane, it is the left stick (Joy-Con 2 L). */
    public static final int LANE_LEFT = 1;
    /** One lane, it is the right stick (Joy-Con 2 R). */
    public static final int LANE_RIGHT = 2;
    /** Two lanes, left then right (Pro Controller 2). */
    public static final int LANE_BOTH = 3;

    private JoyCon2() { }

    /** One decoded sample, in the units the rest of the app already speaks. */
    public static final class Frame {
        /** Wire bitmap after the Nintendo-to-✕○△□ translation, before the user's mapping table. */
        public int bits;
        public int hatX, hatY;
        public float lx, ly, rx, ry;
        /** HOME, which the rest of the app treats as the MODE key rather than a bit. */
        public boolean home;

        public Frame copyFrom(Frame o) {
            bits = o.bits; hatX = o.hatX; hatY = o.hatY;
            lx = o.lx; ly = o.ly; rx = o.rx; ry = o.ry; home = o.home;
            return this;
        }
    }

    /** Per-stick calibration; the neutral reading of this pad, not a global constant. */
    public static final class Cal {
        public int centerX = 2048, centerY = 2048;
        public int minX = 0, maxX = 4095, minY = 0, maxY = 4095;

        public static Cal plain() { return new Cal(); }

        /**
         * Nine packed bytes: centre, maximum, minimum, each as a 12-bit x/y pair.
         *
         * @return null when the pad has no user calibration in that slot (0xFFFFFF), which is the
         *         signal to read the factory block instead
         */
        public static Cal parse(byte[] d, int off) {
            if (d == null || d.length < off + 9) return null;
            if ((d[off] & 0xff) == 0xff && (d[off + 1] & 0xff) == 0xff && (d[off + 2] & 0xff) == 0xff) {
                return null;
            }
            int[] c = unpack(d, off);
            int[] mx = unpack(d, off + 3);
            int[] mn = unpack(d, off + 6);
            Cal cal = new Cal();
            cal.centerX = c[0]; cal.centerY = c[1];
            cal.maxX = mx[0]; cal.maxY = mx[1];
            cal.minX = mn[0]; cal.minY = mn[1];
            return cal;
        }
    }

    /** 12-bit x/y out of three bytes: x = b0 | (b1 & 0x0f) << 8, y = b1 >> 4 | b2 << 4. */
    public static int[] unpack(byte[] d, int off) {
        int b0 = d[off] & 0xff, b1 = d[off + 1] & 0xff, b2 = d[off + 2] & 0xff;
        return new int[]{b0 | ((b1 & 0x0f) << 8), (b1 >> 4) | (b2 << 4)};
    }

    /**
     * One 12-bit reading as -1..1, each side of centre scaled by its own half range.
     *
     * <p>The vertical sign is not verified on hardware: raw above centre is returned as positive,
     * which is the direction Android's own pads report up. If the first real pad pushes down on
     * screen, this is the one line to flip.
     */
    public static float axis(int raw, int center, int min, int max) {
        float v;
        if (raw >= center) {
            int span = max - center;
            if (span <= 0) return 0f;
            v = (raw - center) / (float) span;
        } else {
            int span = center - min;
            if (span <= 0) return 0f;
            v = (raw - center) / (float) span;
        }
        return v > 1f ? 1f : (v < -1f ? -1f : v);
    }

    /** Nintendo button word to the app's twelve wire bits (0 ✕ 1 ○ 2 △ 3 □ … 10 START 11 SELECT). */
    public static int bits(int n) {
        int b = 0;
        if ((n & B_B) != 0) b |= 1 << 0;        /* B is the south key: the wire calls it ✕ */
        if ((n & B_A) != 0) b |= 1 << 1;        /* A east  → ○ */
        if ((n & B_X) != 0) b |= 1 << 2;        /* X north → △ */
        if ((n & B_Y) != 0) b |= 1 << 3;        /* Y west  → □ */
        if ((n & B_L) != 0) b |= 1 << 4;
        if ((n & B_R) != 0) b |= 1 << 5;
        if ((n & B_ZL) != 0) b |= 1 << 6;
        if ((n & B_ZR) != 0) b |= 1 << 7;
        if ((n & B_LSTK) != 0) b |= 1 << 8;
        if ((n & B_RSTK) != 0) b |= 1 << 9;
        if ((n & B_PLUS) != 0) b |= 1 << 10;
        if ((n & B_MINUS) != 0) b |= 1 << 11;
        return b;
    }

    public static int hatX(int n) {
        return (n & B_LEFT) != 0 ? -1 : ((n & B_RIGHT) != 0 ? 1 : 0);
    }

    public static int hatY(int n) {
        return (n & B_UP) != 0 ? -1 : ((n & B_DOWN) != 0 ? 1 : 0);
    }

    /** Report id of the packed input report every second-generation pad can send. */
    public static final int REPORT_COMMON = 0x05;

    /**
     * Whether this report id is decoded. Per-model ids {@code 0x07/0x08/0x09} put the buttons in
     * different bytes and are logged with their bytes, not decoded here.
     */
    public static boolean acceptsReport(int id) {
        return id == REPORT_COMMON;
    }

    /**
     * The common input report (id 0x05) that every second-generation pad can send.
     *
     * <p>Offsets are relative to {@code off}, the first payload byte after the report id:
     * time u32 at 0x00, buttons u32 at 0x04, left stick at 0x0A, right stick at 0x0D.
     *
     * @param cal1 calibration of the pad's single or left stick, null for the plain centre
     * @param cal2 calibration of the right stick, only read when {@code lanes} is {@link #LANE_BOTH}
     * @return null when the report is too short to hold the fields this method reads
     */
    public static Frame common(byte[] r, int off, int lanes, Cal cal1, Cal cal2) {
        if (r == null || off < 0 || r.length < off + 0x10) return null;
        int n = (r[off + 4] & 0xff) | ((r[off + 5] & 0xff) << 8)
                | ((r[off + 6] & 0xff) << 16) | ((r[off + 7] & 0xff) << 24);
        Frame f = new Frame();
        f.bits = bits(n);
        f.hatX = hatX(n);
        f.hatY = hatY(n);
        f.home = (n & B_HOME) != 0;

        Cal c1 = cal1 == null ? Cal.plain() : cal1;
        int[] s1 = unpack(r, off + 0x0a);
        float x1 = axis(s1[0], c1.centerX, c1.minX, c1.maxX);
        float y1 = axis(s1[1], c1.centerY, c1.minY, c1.maxY);
        if (lanes == LANE_RIGHT) {
            f.rx = x1;
            f.ry = y1;
        } else {
            f.lx = x1;
            f.ly = y1;
        }
        if (lanes == LANE_BOTH) {
            Cal c2 = cal2 == null ? Cal.plain() : cal2;
            int[] s2 = unpack(r, off + 0x0d);
            f.rx = axis(s2[0], c2.centerX, c2.minX, c2.maxX);
            f.ry = axis(s2[1], c2.centerY, c2.minY, c2.maxY);
        }
        return f;
    }

    /** A memory read: {@code [seq, 0x91, 0x01, 0x02, 0, 8, 0, 0, len, 0x7e, 0, 0, addr(4 LE)]}. */
    public static byte[] readMemory(int seq, int address, int length) {
        byte[] f = new byte[16];
        f[0] = (byte) seq;
        f[1] = (byte) 0x91;
        f[2] = 0x01;
        f[3] = (byte) CMD_MEMORY;
        f[4] = 0x00;
        f[5] = 0x08;
        f[6] = 0x00;
        f[7] = 0x00;
        f[8] = (byte) length;
        f[9] = 0x7e;
        f[10] = 0x00;
        f[11] = 0x00;
        f[12] = (byte) (address & 0xff);
        f[13] = (byte) ((address >> 8) & 0xff);
        f[14] = (byte) ((address >> 16) & 0xff);
        f[15] = (byte) ((address >> 24) & 0xff);
        return f;
    }

    /** A feature (report mode) request: same envelope, one byte of data. */
    public static byte[] feature(int seq, int sub) {
        byte[] f = new byte[9];
        f[0] = (byte) seq;
        f[1] = (byte) 0x91;
        f[2] = 0x01;
        f[3] = (byte) CMD_MLX;
        f[4] = 0x00;
        f[5] = 0x01;
        f[6] = 0x00;
        f[7] = 0x00;
        f[8] = (byte) sub;
        return f;
    }

    /** Does this notification acknowledge command {@code seq}? */
    public static boolean replyOk(byte[] r, int seq) {
        return r != null && r.length > 2 && (r[0] & 0xff) == (seq & 0xff) && (r[1] & 0xff) == 0x01;
    }

    /**
     * The bytes a memory read answered with, or null when the shape does not match the request.
     *
     * <p>Body layout: 8 bytes of envelope, then {@code [len, 0x7e, 0, 0, addr(4 LE)]}, then data.
     */
    public static byte[] replyData(byte[] r, int address, int length) {
        if (r == null || r.length < 16 + length) return null;
        int at = ((r[12] & 0xff)) | ((r[13] & 0xff) << 8) | ((r[14] & 0xff) << 16) | ((r[15] & 0xff) << 24);
        if (at != address) return null;
        byte[] d = new byte[length];
        System.arraycopy(r, 16, d, 0, length);
        return d;
    }

    /**
     * Product id out of one manufacturer-data block, or 0 when the block is not Nintendo's.
     *
     * <p>The company id is the block's key, not its first two bytes: reading the payload as if it
     * began with the id returns {@code 0x0553} for every Nintendo advert, which names no product and
     * makes the scan find nothing at all.
     */
    public static int pidOf(int company, byte[] d) {
        if (company != COMPANY || d == null || d.length < 2) return 0;
        return (d[0] & 0xff) | ((d[1] & 0xff) << 8);
    }

    /** Which stick lanes a product id reports. */
    public static int lanes(int pid) {
        if (pid == PID_JC2_R) return LANE_RIGHT;
        if (pid == PID_JC2_L) return LANE_LEFT;
        return LANE_BOTH;
    }

    /** Human name for the product id in advertising data, or null when it is not one of these. */
    public static String name(int pid) {
        switch (pid) {
            case PID_JC2_L: return "Joy-Con 2 (L)";
            case PID_JC2_R: return "Joy-Con 2 (R)";
            case PID_PRO2:  return "Switch 2 Pro";
            case PID_GC2:   return "Switch 2 GameCube";
            default:        return null;
        }
    }

    /** Family a product id belongs to, so a second-generation half lands in the Joy-Con row. */
    public static PadKind.Family family(int pid) {
        if (pid == PID_JC2_L) return PadKind.Family.JOYCON_L;
        if (pid == PID_JC2_R) return PadKind.Family.JOYCON_R;
        return PadKind.Family.SWITCH_PRO;
    }
}