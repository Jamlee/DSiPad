package com.jamlee.ds4ipad.core;

/**
 * Which system bars this app shows, decided by orientation alone.
 *
 * Holding the phone sideways is how it gets propped into a controller mount, and there the status
 * bar (clock, wifi, battery) eats the top strip of a very short screen. Landscape therefore drops
 * both bars for good; portrait keeps them, just recoloured to match the skin.
 *
 * The flag numbers are the same as android.view.View, spelled out so this rule can be unit-tested
 * on the desktop; {@code ImmersiveTest} pins them against the real constants.
 */
public final class Immersive {

    private Immersive() {
    }

    public static final int LIGHT_STATUS = 0x00002000;
    public static final int LAYOUT_STABLE = 0x00000100;
    public static final int LAYOUT_HIDE_NAV = 0x00000200;
    public static final int LAYOUT_FULLSCREEN = 0x00000400;
    public static final int IMMERSIVE_STICKY = 0x00001000;
    public static final int HIDE_NAV = 0x00000002;
    public static final int FULLSCREEN = 0x00000004;

    /** Whether this orientation must hide the bars. */
    public static boolean hidden(boolean landscape) {
        return landscape;
    }

    /**
     * @param landscape current orientation
     * @param dark      dark skin, i.e. status bar icons must be light
     * @return flags for View.setSystemUiVisibility
     */
    public static int flags(boolean landscape, boolean dark) {
        if (!hidden(landscape)) return dark ? 0 : LIGHT_STATUS;
        int f = LAYOUT_STABLE | LAYOUT_FULLSCREEN | LAYOUT_HIDE_NAV | FULLSCREEN | HIDE_NAV | IMMERSIVE_STICKY;
        /* Swiping the top edge reveals the bar for a moment; it must still be dark-on-page then. */
        if (!dark) f |= LIGHT_STATUS;
        return f;
    }

    /** True when the bar should be hidden but is currently drawn, i.e. the flags must be re-applied. */
    public static boolean needsReapply(boolean landscape, int current) {
        return hidden(landscape) && (current & FULLSCREEN) == 0;
    }
}
