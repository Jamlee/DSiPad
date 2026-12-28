package com.jamlee.ds4ipad.core;

/**
 * Which physical axis feeds each channel of a slot.
 *
 * <p>The axis names a pad exposes are decided by the key layout Android applies to it, not by the
 * Linux gamepad convention — a layout may rename a kernel axis. Every layout checked so far
 * (`Vendor_054c_Product_09cc.kl` for a DS4, `Vendor_045e_Product_0b12.kl` for an Xbox pad,
 * `Vendor_057e_Product_2009.kl` for a Switch Pro Controller) ends up with the right stick on
 * {@code Z/RZ} and the triggers on {@code LTRIGGER/RTRIGGER}. So the choice is made from the axes
 * the device declares, and a family only decides which half of a slot a single-stick pad writes.
 *
 * <p>A channel the device does not have is {@link #NONE} and is left untouched: that is what lets
 * two Joy-Cons share one slot without either clearing the other's half.
 */
public final class PadAxes {

    public static final int NONE = -1;
    public static final int X = 0;
    public static final int Y = 1;
    public static final int Z = 2;
    public static final int RX = 3;
    public static final int RY = 4;
    public static final int RZ = 5;
    public static final int LT = 6;
    public static final int RT = 7;

    /* Channel order of the plan array. */
    public static final int LX = 0;
    public static final int LY = 1;
    public static final int RX_C = 2;
    public static final int RY_C = 3;
    public static final int L2 = 4;
    public static final int R2 = 5;

    private PadAxes() { }

    /** Six channel-to-axis assignments, in {@link #LX}..{@link #R2} order. */
    public static int[] plan(PadKind.Family f, PadShape s) {
        int[] p = new int[6];
        p[LX] = s.axisX ? X : NONE;
        p[LY] = s.axisY ? Y : NONE;
        /* Right stick: Z/RZ on every pad whose layout names them so; RX/RY on a pad the generic
           layout left at the kernel's own numbers. */
        p[RX_C] = s.axisZ ? Z : (s.axisRx ? RX : NONE);
        p[RY_C] = s.axisRz ? RZ : (s.axisRy ? RY : NONE);
        p[L2] = s.lTrigger ? LT : NONE;
        p[R2] = s.rTrigger ? RT : NONE;

        if (f == PadKind.Family.JOYCON_L) {
            /* One stick, and it is the left one. Its ZL arrives as a key, not an axis. */
            if (p[LX] == NONE) { p[LX] = p[RX_C]; p[LY] = p[RY_C]; }
            p[RX_C] = NONE;
            p[RY_C] = NONE;
            p[R2] = NONE;
            return p;
        }
        if (f == PadKind.Family.JOYCON_R) {
            /* One stick, and it is the right one, whichever pair the kernel put it on. */
            if (p[RX_C] == NONE) { p[RX_C] = p[LX]; p[RY_C] = p[LY]; }
            p[LX] = NONE;
            p[LY] = NONE;
            p[L2] = NONE;
            return p;
        }
        return p;
    }

    /** Whether this axis is known to carry a value on this device. */
    public static boolean present(PadShape s, int axis) {
        switch (axis) {
            case X: return s.axisX;
            case Y: return s.axisY;
            case Z: return s.axisZ;
            case RX: return s.axisRx;
            case RY: return s.axisRy;
            case RZ: return s.axisRz;
            case LT: return s.lTrigger;
            case RT: return s.rTrigger;
            default: return false;
        }
    }
}