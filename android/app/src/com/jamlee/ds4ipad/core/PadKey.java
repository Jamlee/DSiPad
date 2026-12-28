package com.jamlee.ds4ipad.core;

/**
 * The name a controller is filed under, kept across reconnects.
 *
 * <p>Android hands out a fresh int device id every time a pad is paired or plugged in again, so
 * anything keyed on that id — the port, the map table, the dead-zone band, the "closed" flag — is
 * forgotten on the next connection. Worse, the id is handed to whichever device is enumerated
 * next, so another pad can inherit the first one's slot and map: the visible symptom is a pad
 * whose map grew rows nobody set.
 *
 * <p>The input device's descriptor is the value the kernel keeps for the life of the device, so
 * that is the key. A device that reports none falls back to its name, plus an ordinal when two
 * pads of the same name are connected at once; those two are the only case that can still swap,
 * and an identical pair swapping ports changes nothing the user can see.
 */
public final class PadKey {

    /** Every physical key starts with this, so a log line reads {@code hw:a718a782...}. */
    public static final String HW = "hw:";

    private PadKey() {
    }

    /**
     * @param descriptor the input device's descriptor, may be empty on old kernels
     * @param name       the input device's name, used only when there is no descriptor
     * @param nth        1 for the first device with this name, 2 for the next one, …
     * @return the key, already prefixed with {@link #HW}
     */
    public static String of(String descriptor, String name, int nth) {
        String d = clean(descriptor);
        if (!d.isEmpty()) return HW + d;
        String n = clean(name);
        if (n.isEmpty()) n = "pad";
        return HW + "name:" + n + (nth > 1 ? "#" + nth : "");
    }

    /** Trimmed and lower-cased: the same device must not produce two keys. */
    private static String clean(String s) {
        return s == null ? "" : s.trim().toLowerCase(java.util.Locale.US)
                .replaceAll("\\s+", "_");
    }
}