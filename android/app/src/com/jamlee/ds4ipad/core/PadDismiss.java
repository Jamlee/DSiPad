package com.jamlee.ds4ipad.core;

/**
 * When a configuration page steps aside because the pad is being used.
 *
 * <p>The board is the page that stays; the mapping, settings, theme and log pages exist for one
 * tap and then sit in front of everything. A pad button pressed while one of them is open means
 * the player has gone back to the game, so that page closes.
 *
 * <p>Two events do not count: a held button's repeat, and anything inside the grace window right
 * after the page opened — a stick that is already deflected when the page appears would otherwise
 * close it before it could be read.
 */
public final class PadDismiss {

    /** How long a page stays put after opening, in milliseconds. */
    public static final long GRACE_MS = 600;

    private PadDismiss() {
    }

    /**
     * @param openedMs when the page opened, on the same clock as {@code nowMs}
     * @param nowMs    when the key event arrived
     * @param down     the event is a press, not a release
     * @param repeat   the event is the auto-repeat of a button already held
     * @return true when the page should close
     */
    public static boolean onPress(long openedMs, long nowMs, boolean down, boolean repeat) {
        return down && !repeat && nowMs - openedMs >= GRACE_MS;
    }
}