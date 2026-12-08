package com.jamlee.ds4ipad.core;

/**
 * Is this ACTION_DOWN the system repeating a key that is already held?
 *
 * A gamepad button is not one event. Press and release are two independent signals, and holding
 * the button makes the platform re-deliver ACTION_DOWN with a rising repeat count (first repeat
 * about half a second later, then every ~50 ms). Only the first DOWN is a press; counted as new
 * presses, one held trigger becomes a burst of shots and one held face button replays a macro.
 *
 * {@code KeyDeduper} cannot catch this: its 40 ms window only filters the same event arriving from
 * the accessibility path and the window path, and a repeat arrives hundreds of milliseconds later.
 *
 * The numbers are the ones {@code android.view.KeyEvent} uses; they live here so the rule can be
 * unit-tested without an Android runtime.
 */
public final class KeyRepeat {

    private KeyRepeat() {
    }

    /**
     * @param down        ACTION_DOWN (true) or ACTION_UP (false)
     * @param repeatCount KeyEvent.getRepeatCount(): 0 for the first press, then 1, 2, 3…
     * @return true when the caller must ignore this event, because the key is already down
     */
    public static boolean held(boolean down, int repeatCount) {
        return down && repeatCount > 0;
    }
}