package com.jamlee.ds4ipad.core;

/**
 * Face-button name to bit number: cross 0, circle 1, triangle 2, square 3.
 *
 * Kept out of the drawing view so the mapping can be tested without a screen.
 * Only the DS shape characters count; a Latin letter such as the Xbox "X" is
 * a face label, not a glyph, so it must not be redrawn as a cross.
 */
public final class SymBits {

    /** Not one of the four face buttons. */
    public static final int NONE = -1;

    private SymBits() {}

    public static int bitOf(String s) {
        if (s == null || s.length() != 1) return NONE;
        switch (s.charAt(0)) {
            case '✕': return 0;
            case '○': return 1;
            case '△': return 2;
            case '□': return 3;
            default: return NONE;
        }
    }

    public static boolean isFace(String s) { return bitOf(s) >= 0; }
}
