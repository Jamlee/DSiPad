package com.jamlee.ds4ipad.core;

/**
 * Whether a face press is a combo call, and which direction it fires.
 *
 * <p>The modifier is the physical shoulder, not the bit it was mapped to. The map table rewrites
 * the wire bitmap, so reading the modifier out of that bitmap made a remapped L1/R1 silently kill
 * every combo on that pad: the twelve cells still looked right on the page, and no combo ever fired.
 *
 * <p>L1 arms the combo, R1 arms it and flips the direction (right by default, left when L1 alone).
 * Both arms together fire to the right, because R1 is the one that names a direction.
 */
public final class Combo {

    public static final int L1 = 1 << 4;
    public static final int R1 = 1 << 5;

    private Combo() { }

    /** Does this physical modifier state arm a combo? */
    public static boolean holds(int mod) {
        return (mod & (L1 | R1)) != 0;
    }

    /**
     * @param comboOn  the master switch; off means every shoulder is a plain button
     * @param mod      physical L1/R1 state, see {@link #L1}
     * @param faceBit  the mapped face button, 0..3; anything else is not a face press
     * @param down     true on the press edge, false on the release
     */
    public static boolean fires(boolean comboOn, int mod, int faceBit, boolean down) {
        return comboOn && down && faceBit >= 0 && faceBit <= 3 && holds(mod);
    }

    /** Which side this call fires to: right when R1 is held, left otherwise. */
    public static boolean flip(int mod) {
        return (mod & R1) != 0;
    }
}
