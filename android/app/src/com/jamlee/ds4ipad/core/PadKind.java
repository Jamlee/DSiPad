package com.jamlee.ds4ipad.core;

/**
 * Which family a device belongs to, and whether it may hold a port.
 *
 * <p>Two questions used to be answered in three places with a copy of the same inspection
 * ({@code PadBus.isPadDevice}, {@code PadBus.syncDevices}, {@code PadBus.adopt}); they are answered
 * here once so a device cannot be admitted by one path and dropped by another.
 *
 * <p>Identity comes from vendor and product when the kernel reports them. Bluetooth HID often
 * reports 0 for both — Android's bluedroid HID host fills them from the SDP record only when the
 * device publishes one — so the name is the second source. Names are the ones the pads print
 * themselves: {@code Pro Controller}, {@code Joy-Con (L)}, {@code Wireless Controller},
 * {@code DualSense}, {@code Xbox Wireless Controller}.
 */
public final class PadKind {

    public enum Family {
        /** A pad we take but know nothing specific about: generic HID layout. */
        OTHER,
        DS4,
        DS5,
        XBOX,
        SWITCH_PRO,
        /** Left half of a pair: one stick, its own d-pad, L, ZL, minus, capture. */
        JOYCON_L,
        /** Right half of a pair: one stick, its own face buttons, R, ZR, plus, home. */
        JOYCON_R
    }

    /* Nintendo, Microsoft, Sony */
    private static final int NINTENDO = 0x057e;
    private static final int MICROSOFT = 0x045e;
    private static final int SONY = 0x054c;

    private static final int JOYCON_L_PID = 0x2006;
    private static final int JOYCON_R_PID = 0x2007;
    private static final int SWITCH_PRO_PID = 0x2009;
    /* The charging grip presents the two halves as one pad with this product id. */
    private static final int SWITCH_GRIP_PID = 0x200e;
    /* Second generation. These ids only show up when something already turned the pad into a HID
       device — the charging grip, or a ROM whose Bluetooth stack knows it. A bare Joy-Con 2 speaks
       a private BLE protocol and never becomes an InputDevice, so no id-based rule reaches it. */
    private static final int JOYCON2_L_PID = 0x2067;
    private static final int JOYCON2_R_PID = 0x2066;
    private static final int SWITCH_PRO2_PID = 0x2069;

    private static final int DS4_USB_PID = 0x05c4;
    private static final int DS4_BT_PID = 0x09cc;
    private static final int DS4_V2_PID = 0x0ba0;
    private static final int DS5_PID = 0x0ce6;
    private static final int DS5_EDGE_PID = 0x0df2;

    private PadKind() { }

    /**
     * May this device hold a port?
     *
     * <p>Rejects the devices this ROM files under the gamepad source by mistake — the touchscreen,
     * the headset buttons, the power key — and the pads this app creates itself. Those carry
     * pixel-valued X axes or no stick at all; a controller, half or whole, has at least one analog
     * stick.
     */
    public static boolean admits(PadShape s) {
        if ((s.sources & (PadShape.SRC_TOUCHSCREEN | PadShape.SRC_TOUCHPAD)) != 0) return false;
        if ((s.sources & (PadShape.SRC_GAMEPAD | PadShape.SRC_JOYSTICK)) == 0) return false;
        if (s.name.startsWith("Virtual")) return false;    /* this app's own on-screen pad */
        if (!analogStick(s)) return false;
        return s.anyStick();
    }

    /**
     * A stick is -1..1 on both ends; the touchscreen in this ROM is 0..1080 on X.
     *
     * <p>Only a device that reports X can be judged on its X range. The right Joy-Con has no X axis
     * at all — its stick arrives on Z/RZ — and that half is judged by {@link PadShape#anyStick}
     * instead, otherwise a real pad would be refused for not having an axis it never uses.
     */
    public static boolean analogStick(PadShape s) {
        if (!s.axisX) return s.anyStick();
        return s.xMin < 0f && s.xMax > 0.5f && s.xMax <= PadShape.STICK_MAX + 0.001f;
    }

    public static Family family(PadShape s) {
        Family byId = byId(s.vendor, s.product);
        if (byId != null) return byId;
        return byName(s.name);
    }

    private static Family byId(int vendor, int product) {
        if (vendor == NINTENDO) {
            if (product == JOYCON_L_PID || product == JOYCON2_L_PID) return Family.JOYCON_L;
            if (product == JOYCON_R_PID || product == JOYCON2_R_PID) return Family.JOYCON_R;
            if (product == SWITCH_PRO_PID || product == SWITCH_GRIP_PID
                    || product == SWITCH_PRO2_PID) return Family.SWITCH_PRO;
        }
        if (vendor == MICROSOFT) return Family.XBOX;
        if (vendor == SONY) {
            if (product == DS5_PID || product == DS5_EDGE_PID) return Family.DS5;
            if (product == DS4_USB_PID || product == DS4_BT_PID || product == DS4_V2_PID) return Family.DS4;
            return Family.DS4;
        }
        return null;
    }

    /** Bluetooth HID with vendor 0: the name the pad prints is all there is. */
    static Family byName(String name) {
        if (name == null) return Family.OTHER;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.contains("joy-con") || n.contains("joycon")) {
            if (n.contains("(l") || n.contains(" left")) return Family.JOYCON_L;
            if (n.contains("(r") || n.contains(" right")) return Family.JOYCON_R;
            return Family.OTHER;
        }
        if (n.contains("pro controller")) return Family.SWITCH_PRO;
        if (n.contains("xbox")) return Family.XBOX;
        if (n.contains("dualsense")) return Family.DS5;
        if (n.contains("dualshock") || n.contains("wireless controller")) return Family.DS4;
        return Family.OTHER;
    }

    /** Label for the card: a half pad says which half it is. */
    public static String label(Family f, String fallback) {
        switch (f) {
            case JOYCON_L: return fallback + " (L)";
            case JOYCON_R: return fallback + " (R)";
            default: return fallback;
        }
    }

    /**
     * The table this family starts from before anyone maps it.
     *
     * <p>Only the Joy-Con halves need one: AOSP gives them no key layout, so the generic one applies
     * and the two face buttons that are not at the bottom arrive on each other's bits. A table the
     * user saves wins over this one — it is a starting point, not a policy.
     */
    public static String defaultMap(Family f) {
        if (f == Family.JOYCON_L || f == Family.JOYCON_R) return KeyMap.FACE_SWAP;
        return KeyMap.IDENTITY;
    }
}