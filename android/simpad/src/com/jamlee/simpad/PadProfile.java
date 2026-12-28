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
 * triggers live. The tables are generated into {@code test/golden/pad_codes.txt} by
 * {@code scripts/gen_pad_codes.py}; a model with no layout of its own says so, and falls back to
 * {@code Generic.kl} the way the platform does.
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

    /* evdev key numbers for the four directions, used by the models whose d-pad is buttons. */
    public static final int KEY_UP = 103;
    public static final int KEY_DOWN = 108;
    public static final int KEY_LEFT = 105;
    public static final int KEY_RIGHT = 106;

    public static final int STICK_MIN = -32768;
    public static final int STICK_MAX = 32767;
    public static final int TRIGGER_MIN = 0;
    public static final int TRIGGER_MAX = 255;
    public static final int HAT_MIN = -1;
    public static final int HAT_MAX = 1;

    /** No such control on this model. */
    public static final int NONE = -1;

    /**
     * The controls, in the order {@link Kind#keys} lists them. The ordinal is the index, so the two
     * stay in step without a lookup table that can drift.
     *
     * <p>The names are the positions we care about — ✕ is the bottom face button whatever a pad
     * prints on it — so one vocabulary covers every model.
     */
    public enum Ctl {
        CROSS("✕", "A", "B"),
        CIRCLE("○", "B", "A"),
        TRIANGLE("△", "Y", "X"),
        SQUARE("□", "X", "Y"),
        L1("L1", "LB", "L"),
        R1("R1", "RB", "R"),
        L2("L2", "LT", "ZL"),
        R2("R2", "RT", "ZR"),
        L3("L3", "LS", "LS"),
        R3("R3", "RS", "RS"),
        START("START", "MENU", "+"),
        SELECT("SELECT", "VIEW", "-"),
        PS("PS", "GUIDE", "HOME");

        public final String ps;
        public final String xb;
        public final String sw;

        Ctl(String ps, String xb, String sw) {
            this.ps = ps;
            this.xb = xb;
            this.sw = sw;
        }

        /** The label this control carries on the given model. */
        public String label(Kind k) {
            if (k == Kind.DS4) return ps;
            if (k.switchLayout()) return sw;
            return xb;
        }

        public boolean isTrigger() { return this == L2 || this == R2; }
    }

    /** A model: its layout file numbers, and where its sticks and triggers sit. */
    public enum Kind {
        /* Vendor_054c_Product_09cc.kl */
        DS4("Wireless Controller", 0x054c, 0x09cc,
                new int[]{0x131, 0x132, 0x133, 0x130, 0x134, 0x135, 0x136, 0x137,
                        0x13a, 0x13b, 0x139, 0x138, 0x13c},
                ABS_X, ABS_Y, ABS_Z, ABS_RZ, ABS_RX, ABS_RY, true),

        /* Vendor_045e_Product_0b12.kl -- no key for L2/R2 at all: on this pad the triggers are
           axes only, and a tool that invented keys for them would be testing a pad nobody has.
           The layout renames the kernel's RX/RY to Z/RZ, so the right stick reads as Z/RZ. */
        XBOX("Xbox Wireless Controller", 0x045e, 0x0b12,
                new int[]{304, 305, 308, 307, 310, 311, NONE, NONE, 317, 318, 315, 314, 316},
                ABS_X, ABS_Y, ABS_RX, ABS_RY, ABS_Z, ABS_RZ, true),

        /* Vendor_057e_Product_2009.kl -- right stick on Z/RZ, ZL/ZR are keys, and the layout moves
           the face buttons onto the positions Android expects, so 0x130 is the bottom one. */
        SWITCH_PRO("Pro Controller", 0x057e, 0x2009,
                new int[]{0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x138, 0x139,
                        0x13d, 0x13e, 0x13b, 0x13a, 0x135},
                ABS_X, ABS_Y, ABS_Z, ABS_RZ, NONE, NONE, false),

        /* No layout in AOSP for 0x2006: the half falls back to Generic.kl, whose face-button
           numbers are the kernel's own. Only the controls a left half really has are declared. */
        JOYCON_L("Joy-Con (L)", 0x057e, 0x2006,
                new int[]{NONE, NONE, NONE, NONE, 0x136, NONE, 0x138, NONE,
                        0x13d, NONE, NONE, 0x13a, NONE},
                ABS_X, ABS_Y, NONE, NONE, NONE, NONE, false),

        JOYCON_R("Joy-Con (R)", 0x057e, 0x2007,
                new int[]{0x130, 0x131, 0x133, 0x134, NONE, 0x137, NONE, 0x139,
                        NONE, 0x13e, 0x13b, NONE, 0x135},
                /* Its one stick speaks as X/Y: a device that declares only Z/RZ is never turned into
                   a joystick motion event, so the bench sent the half's keys but no stick and the
                   half read as dead in the very app it exists to test. */
                ABS_X, ABS_Y, NONE, NONE, NONE, NONE, false);

        public final String deviceName;
        public final int vendor;
        public final int product;
        /** Kernel code per {@link Ctl} ordinal, or {@link #NONE} when the model has no such control. */
        public final int[] keys;
        public final int absLx;
        public final int absLy;
        public final int absRx;
        public final int absRy;
        public final int absLt;
        public final int absRt;
        /** Whether the model declares HAT axes for its d-pad (some report keys only). */
        public final boolean hat;

        Kind(String deviceName, int vendor, int product, int[] keys,
             int absLx, int absLy, int absRx, int absRy, int absLt, int absRt, boolean hat) {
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
            this.hat = hat;
        }

        /** Nintendo's own button names, which differ from both other vocabularies. */
        public boolean switchLayout() {
            return this == SWITCH_PRO || this == JOYCON_L || this == JOYCON_R;
        }

        /** A half pad: one stick, and half the frame. */
        public boolean half() { return this == JOYCON_L || this == JOYCON_R; }

        /** Two or three letters for the screen and the report. */
        public String shortName() {
            switch (this) {
                case DS4: return "DS4";
                case XBOX: return "Xbox";
                case SWITCH_PRO: return "Switch Pro";
                case JOYCON_L: return "Joy-Con L";
                default: return "Joy-Con R";
            }
        }

        public Kind next() {
            Kind[] all = values();
            return all[(ordinal() + 1) % all.length];
        }

        /** The key that carries a control, or {@link #NONE} when it is an axis on this model. */
        public int key(Ctl c) { return keys[c.ordinal()]; }
    }

    private PadProfile() { }

    /**
     * A model name as written in a command to the model.
     *
     * <p>Only the names with no obvious rule are listed; anything else that starts with "x" is an
     * Xbox pad, which is how the command line has always read.
     */
    public static Kind kindOf(String name) {
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT).replace("_", "").replace("-", "");
        if (n.equals("switchpro") || n.equals("pro") || n.equals("procontroller")) return Kind.SWITCH_PRO;
        if (n.equals("joyconl") || n.equals("joycon(l)") || n.equals("jl") || n.equals("left")) {
            return Kind.JOYCON_L;
        }
        if (n.equals("joyconr") || n.equals("joycon(r)") || n.equals("jr") || n.equals("right")) {
            return Kind.JOYCON_R;
        }
        if (n.startsWith("x")) return Kind.XBOX;
        return Kind.DS4;
    }

    public static List<Ctl> controls() {
        List<Ctl> out = new ArrayList<Ctl>(Ctl.values().length);
        for (Ctl c : Ctl.values()) out.add(c);
        return out;
    }

    /** Every key this model declares, for creating the device. */
    public static int[] keyCodes(Kind k) {
        int n = 0;
        for (int c : k.keys) if (c != NONE) n++;
        /* A model without a hat axis reports its d-pad as four buttons, so those keys have to be
           declared here too: an undeclared key code is dropped by the kernel, and the direction
           would never reach Android at all. */
        int dpad = k.hat ? 0 : 4;
        int[] out = new int[n + dpad];
        int i = 0;
        for (int c : k.keys) if (c != NONE) out[i++] = c;
        if (!k.hat) {
            out[i++] = KEY_UP;
            out[i++] = KEY_DOWN;
            out[i++] = KEY_LEFT;
            out[i] = KEY_RIGHT;
        }
        return out;
    }

    /** The axes this model declares; a half pad has one stick and no trigger axis. */
    public static int[] axisCodes(Kind k) {
        int[] all = {k.absLx, k.absLy, k.absRx, k.absRy,
                k.hat ? ABS_HAT0X : NONE, k.hat ? ABS_HAT0Y : NONE, k.absLt, k.absRt};
        return present(all);
    }

    public static int[] axisMin(Kind k) {
        int[] out = new int[axisCodes(k).length];
        for (int i = 0; i < out.length; i++) {
            int code = axisCodes(k)[i];
            out[i] = (code == ABS_HAT0X || code == ABS_HAT0Y) ? HAT_MIN
                    : (code == k.absLt || code == k.absRt) ? TRIGGER_MIN : STICK_MIN;
        }
        return out;
    }

    public static int[] axisMax(Kind k) {
        int[] out = new int[axisCodes(k).length];
        for (int i = 0; i < out.length; i++) {
            int code = axisCodes(k)[i];
            if (code == ABS_HAT0X || code == ABS_HAT0Y) out[i] = HAT_MAX;
            else if (code == k.absLt || code == k.absRt) out[i] = TRIGGER_MAX;
            else out[i] = STICK_MAX;
        }
        return out;
    }

    /** Whether the trigger channels of this model are axes at all. */
    public static boolean hasTriggerAxis(Kind k) {
        return k.absLt != NONE || k.absRt != NONE;
    }

    /** A d-pad axis exists on this model. */
    public static boolean hasHat(Kind k) { return k.hat; }

    private static int[] present(int[] all) {
        int n = 0;
        for (int c : all) if (c != NONE) n++;
        int[] out = new int[n];
        int i = 0;
        for (int c : all) if (c != NONE) out[i++] = c;
        return out;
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