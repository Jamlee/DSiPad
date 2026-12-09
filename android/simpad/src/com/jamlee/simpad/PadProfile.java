package com.jamlee.simpad;

import java.util.ArrayList;
import java.util.List;

/**
 * What each simulated pad reports, in kernel terms.
 *
 * <p>The numbers are not a free choice. Android matches a device on vendor and product and then
 * reads a key layout out of {@code /system/usr/keylayout/}, so a pad claiming to be a DualShock 4 is
 * interpreted with Sony's layout, not the generic one — and the two disagree about almost every
 * button. {@code Vendor_054c_Product_09cc.kl} maps {@code 0x130} to {@code BUTTON_X} (□) and
 * {@code 0x131} to {@code BUTTON_A} (✕); the generic layout maps {@code 0x130} to {@code BUTTON_A}.
 * Copying the wrong table here would produce a pad whose ✕ arrives as □ — and nothing on either
 * side of the wire would look broken.
 *
 * <p>So each model below is written from its own layout file, including where the sticks and
 * triggers live: a DS4 puts the right stick on Z/RZ and the triggers on RX/RY, an Xbox pad the other
 * way round.
 */
public final class PadProfile {

    /* linux/input-event-codes.h, kept as plain ints so this class needs no native header */
    public static final int ABS_X     = 0x00;
    public static final int ABS_Y     = 0x01;
    public static final int ABS_Z     = 0x02;
    public static final int ABS_RX    = 0x03;
    public static final int ABS_RY    = 0x04;
    public static final int ABS_RZ    = 0x05;
    public static final int ABS_HAT0X = 0x10;
    public static final int ABS_HAT0Y = 0x11;

    public static final int EV_SYN = 0x00;
    public static final int EV_KEY = 0x01;
    public static final int EV_ABS = 0x03;

    public static final int STICK_MIN = -32768;
    public static final int STICK_MAX = 32767;
    public static final int TRIGGER_MIN = 0;
    public static final int TRIGGER_MAX = 255;
    public static final int HAT_MIN = -1;
    public static final int HAT_MAX = 1;

    /**
     * The controls, in the order {@link Kind#keys} lists them. The ordinal is the index, so the two
     * stay in step without a lookup table that can drift.
     */
    public enum Ctl {
        CROSS("✕", "A"),
        CIRCLE("○", "B"),
        TRIANGLE("△", "Y"),
        SQUARE("□", "X"),
        L1("L1", "LB"),
        R1("R1", "RB"),
        L2("L2", "LT"),
        R2("R2", "RT"),
        L3("L3", "LS"),
        R3("R3", "RS"),
        START("START", "MENU"),
        SELECT("SELECT", "VIEW"),
        PS("PS", "GUIDE");

        public final String ps;
        public final String xb;

        Ctl(String ps, String xb) {
            this.ps = ps;
            this.xb = xb;
        }

        /** The label this control carries on the given model. */
        public String label(Kind k) { return k == Kind.DS4 ? ps : xb; }

        public boolean isTrigger() { return this == L2 || this == R2; }
    }

    /** A model: its layout file numbers, and where its sticks and triggers sit. */
    public enum Kind {
        /* Vendor_054c_Product_09cc.kl */
        DS4("Wireless Controller", 0x054c, 0x09cc,
                new int[]{0x131, 0x132, 0x133, 0x130, 0x134, 0x135, 0x136, 0x137,
                        0x13a, 0x13b, 0x139, 0x138, 0x13c},
                ABS_X, ABS_Y, ABS_Z, ABS_RZ, ABS_RX, ABS_RY),

        /* Vendor_045e_Product_0b12.kl -- no key for L2/R2 at all: on this pad the triggers are
           axes only, and a tool that invented keys for them would be testing a pad nobody has. */
        XBOX("Xbox Wireless Controller", 0x045e, 0x0b12,
                new int[]{304, 305, 308, 307, 310, 311, -1, -1, 317, 318, 315, 314, 316},
                ABS_X, ABS_Y, ABS_RX, ABS_RY, ABS_Z, ABS_RZ);

        public final String deviceName;
        public final int vendor;
        public final int product;
        /** Kernel code per {@link Ctl} ordinal, or -1 when the model has no such key. */
        public final int[] keys;
        public final int absLx;
        public final int absLy;
        public final int absRx;
        public final int absRy;
        public final int absLt;
        public final int absRt;

        Kind(String deviceName, int vendor, int product, int[] keys,
             int absLx, int absLy, int absRx, int absRy, int absLt, int absRt) {
            this.deviceName = deviceName;
            this.vendor = vendor;
            this.product = product;
            this.keys = keys;
            this.absLx = absLx;
            this.absLy = absLy;
            this.absRx = absRx;
            this.absRy = absRy;
            this.absLt = absLt;
            this.absRt = absRt;
        }

        public Kind next() { return this == DS4 ? XBOX : DS4; }

        /** The key that carries a control, or -1 when it is an axis on this model. */
        public int key(Ctl c) { return keys[c.ordinal()]; }
    }

    private PadProfile() { }

    public static List<Ctl> controls() {
        List<Ctl> out = new ArrayList<Ctl>(Ctl.values().length);
        for (Ctl c : Ctl.values()) out.add(c);
        return out;
    }

    /** Every key this model declares, for creating the device. */
    public static int[] keyCodes(Kind k) {
        int n = 0;
        for (int c : k.keys) if (c >= 0) n++;
        int[] out = new int[n];
        int i = 0;
        for (int c : k.keys) if (c >= 0) out[i++] = c;
        return out;
    }

    /** Eight axes: two sticks, the hat, two triggers. */
    public static int[] axisCodes(Kind k) {
        return new int[]{k.absLx, k.absLy, k.absRx, k.absRy, ABS_HAT0X, ABS_HAT0Y, k.absLt, k.absRt};
    }

    public static int[] axisMin(Kind k) {
        return new int[]{STICK_MIN, STICK_MIN, STICK_MIN, STICK_MIN,
                HAT_MIN, HAT_MIN, TRIGGER_MIN, TRIGGER_MIN};
    }

    public static int[] axisMax(Kind k) {
        return new int[]{STICK_MAX, STICK_MAX, STICK_MAX, STICK_MAX,
                HAT_MAX, HAT_MAX, TRIGGER_MAX, TRIGGER_MAX};
    }

    /** Float stick (-1..1) to the axis range the device declared. */
    public static int stickValue(float v) {
        float c = v < -1f ? -1f : (v > 1f ? 1f : v);
        return (int) (c >= 0 ? c * STICK_MAX : c * -STICK_MIN);
    }

    /** Float trigger (0..1) to 0..255. */
    public static int triggerValue(float v) {
        float c = v < 0f ? 0f : (v > 1f ? 1f : v);
        return (int) (c * TRIGGER_MAX);
    }
}