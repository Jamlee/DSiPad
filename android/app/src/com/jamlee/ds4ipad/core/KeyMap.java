package com.jamlee.ds4ipad.core;

/**
 * The mapping page's twelve values, applied to an incoming button.
 *
 * <p>Index is the physical button, in the same order as {@link KeyBits} (0 ✕ 1 ○ 2 △ 3 □ 4 L1 …
 * 11 SELECT); the value is the bit the iPad should receive. The page has always written this table
 * into prefs, but nothing ever read it back, so a saved mapping changed nothing on the wire.
 *
 * <p>Two physical buttons may point at the same target. The wire carries one bitmask, so pressing
 * either one lights that bit and releasing either one clears it: the table maps buttons, it does
 * not count them.
 */
public final class KeyMap {

    public static final int N = 12;

    /** No row changed: physical button i still sends bit i. Stored text for a pad nobody mapped. */
    public static final String IDENTITY = "0,1,2,3,4,5,6,7,8,9,10,11";

    /**
     * △ and □ exchanged: what a Joy-Con needs before anyone maps anything.
     *
     * <p>AOSP ships no key layout for either half (only the Pro Controller has one), so both arrive
     * on {@code Generic.kl}, which keeps the kernel's own numbers: the button at the top of the right
     * half comes in as {@code BUTTON_X} (□) and the one on the left as {@code BUTTON_Y} (△). Every
     * other pad gets this exchange from its own layout, so it belongs to the model, not to the user —
     * asking them to fix it by hand makes a physical top button nobody can find.
     */
    public static final String FACE_SWAP = "0,1,3,2,4,5,6,7,8,9,10,11";

    private KeyMap() { }

    /**
     * Twelve targets. Anything unreadable — null, a short or long list, a word, a target outside
     * 0..11 — comes back as identity in full: half a table must never half-apply, or one bad row
     * would silently move a button the user never touched.
     */
    public static int[] parse(String csv) {
        int[] out = new int[N];
        for (int i = 0; i < N; i++) out[i] = i;
        if (csv == null) return out;
        String[] parts = csv.split(",");
        if (parts.length != N) return out;
        int[] tmp = new int[N];
        for (int i = 0; i < N; i++) {
            int v;
            try {
                v = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                return out;
            }
            if (v < 0 || v >= N) return out;
            tmp[i] = v;
        }
        return tmp;
    }

    /** The bit the iPad gets while physical button {@code bit} is held. Unknown bits pass through. */
    public static int target(String csv, int bit) {
        if (bit < 0 || bit >= N) return bit;
        return parse(csv)[bit];
    }
}