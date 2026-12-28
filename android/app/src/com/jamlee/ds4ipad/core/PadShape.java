package com.jamlee.ds4ipad.core;

/**
 * What one controller declares about itself, copied out of {@code android.view.InputDevice}.
 *
 * <p>Every decision about a pad — is this a pad at all, which family is it, which axis feeds which
 * channel — is taken on this plain record, so cases can run on the desktop with a shape written by
 * hand. A half pad (one Joy-Con) and a full pad differ only in which fields are set.
 *
 * <p>The {@code SRC_*} values are {@code android.view.InputDevice} source bits, copied here because
 * {@code core} may not import {@code android.*}.
 */
public final class PadShape {

    /** android.view.InputDevice.SOURCE_GAMEPAD */
    public static final int SRC_GAMEPAD = 0x00000401;
    /** android.view.InputDevice.SOURCE_JOYSTICK */
    public static final int SRC_JOYSTICK = 0x01000010;
    /** android.view.InputDevice.SOURCE_TOUCHSCREEN */
    public static final int SRC_TOUCHSCREEN = 0x00001002;
    /** android.view.InputDevice.SOURCE_TOUCHPAD */
    public static final int SRC_TOUCHPAD = 0x00100008;

    /** A stick reports -1..1 on both ends; a touchscreen in this ROM reports pixels. */
    public static final float STICK_MIN = -1f;
    public static final float STICK_MAX = 1f;

    public String name = "";
    public int vendor;
    public int product;
    public int sources;

    public boolean axisX, axisY, axisZ, axisRx, axisRy, axisRz;
    public boolean hat, lTrigger, rTrigger;

    /** Range of the X axis in the device's own units. */
    public float xMin = STICK_MIN;
    public float xMax = STICK_MAX;

    public static PadShape of(String name, int vendor, int product, int sources) {
        PadShape s = new PadShape();
        s.name = name == null ? "" : name;
        s.vendor = vendor;
        s.product = product;
        s.sources = sources;
        return s;
    }

    /** Right-stick X, in whichever of the three axes this device puts it on. */
    public boolean rightStickX() {
        return axisRx || axisZ;
    }

    /** The single stick of a half pad lands on X/Y, on RX/RY or on Z/RZ; any pair counts as one. */
    public boolean anyStick() {
        return (axisX && axisY) || (axisRx && (axisRy || axisRz)) || (axisZ && axisRz);
    }
}