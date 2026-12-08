package com.jamlee.ds4ipad.core;

/**
 * Face-button name to bit number: cross 0, circle 1, triangle 2, square 3.
 *
 * Kept out of the drawing view so the mapping can be tested without a screen.
 * Both spellings count: the shape characters our own UI uses, and the Latin
 * letters a gamepad name reports ("X", "O", "T", "S").
 */
public final class SymBits {

    /** Not one of the four face buttons. */
    public static final int NONE = -1;

    private SymBits() {}

    public static int bitOf(String s) {
        if (s == null || s.length() != 1) return NONE;
        switch (s.charAt(0)) {
            case '✕': case 'X': return 0;
            case '○': case 'O': return 1;
            case '△': case 'T': return 2;
            case '□': case 'S': return 3;
            default: return NONE;
        }
    }

    public static boolean isFace(String s) { return bitOf(s) >= 0; }
}
