package com.jamlee.ds4ipad.core;

import com.jamlee.ds4ipad.core.PadKind.Family;

import java.util.List;

/**
 * Pure decisions about the Joy-Con halves: which slot is a left half, a spare right half, a merged
 * pair, and which right half a left half pairs with.
 *
 * <p>The bus fills a {@link View} from its slot and writes the changes back; this class holds no
 * InputDevice, no Context, and no preferences, so the pairing rules can be checked on the desktop.
 * A right half is half a controller: it holds no port whether it is waiting to be picked or alone
 * in range with no left half.
 */
public final class JoyPair {

    private JoyPair() {}

    /** Snapshot of one slot's pairing-relevant fields, filled by the bus. */
    public static final class View {
        public final Family family;
        public final String key;
        public final int peer;
        public final boolean occupied;
        public final boolean ble;
        public final boolean joyPair;

        public View(Family family, String key, int peer, boolean occupied,
                    boolean ble, boolean joyPair) {
            this.family = family;
            this.key = key == null ? "" : key;
            this.peer = peer;
            this.occupied = occupied;
            this.ble = ble;
            this.joyPair = joyPair;
        }
    }

    /** A left half with no right half merged into it: a player, but only half a controller. */
    public static boolean isLeftHalf(View v) {
        return v != null && v.occupied && !v.ble && !v.joyPair && v.peer < 0
                && v.family == Family.JOYCON_L;
    }

    /** A right half on its own: half a controller, shown as a quiet line and never a full card. */
    public static boolean isRightHalf(View v) {
        return v != null && v.occupied && !v.joyPair && v.peer < 0
                && v.family == Family.JOYCON_R;
    }

    /** This slot is a merged Joy-Con pair — the only kind that can pick which right half it uses. */
    public static boolean isJoyPair(View v) {
        return v != null && v.occupied && v.joyPair && v.peer >= 0;
    }

    /**
     * A right half that is only waiting to be picked: a candidate in the pair's picker, not a
     * controller of its own. A right half alone in range is an ordinary single pad and answers false.
     */
    public static boolean isSpareRight(View v, boolean hasLeft) {
        return hasLeft && isRightHalf(v);
    }

    /**
     * Which right half to pair: the remembered choice first, else the first free candidate. An empty
     * remembered choice means "take whichever is free".
     */
    public static String pickRight(List<String> rightKeys, String wantKey) {
        if (rightKeys == null || rightKeys.isEmpty()) return null;
        if (wantKey != null && !wantKey.isEmpty()) {
            for (String k : rightKeys) {
                if (wantKey.equals(k)) return k;
            }
        }
        return rightKeys.get(0);
    }
}
