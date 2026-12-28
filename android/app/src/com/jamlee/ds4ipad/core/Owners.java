package com.jamlee.ds4ipad.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * The four pad slots and who owns them: {@code ""}, {@code "phys:<deviceId>"} or
 * {@code "virt"}. Pure functions over the slot table, so the exclusivity rules can
 * be checked without SharedPreferences.
 *
 * One physical pad must never hold two slots: the two owners fight over the same
 * port, the phone sends to one and the other reads nothing.
 */
public final class Owners {

    public static final int MAXP = 4;
    public static final String VIRT = "virt";
    public static final String PHYS = "phys:";

    private Owners() {}

    /** Device id behind a slot, or null when the slot is empty or virtual. */
    public static String physId(String slot) {
        return slot != null && slot.startsWith(PHYS) ? slot.substring(PHYS.length()) : null;
    }

    public static boolean isVirt(String slot) { return VIRT.equals(slot); }

    /** Slot number 1..4 held by this id or display name, 0 when unassigned. */
    public static int portOf(String[] own, String idOrName, Function<String, String> nameOf) {
        if (idOrName == null) return 0;
        for (int p = 0; p < MAXP && p < own.length; p++) {
            String id = physId(own[p]);
            if (id == null) continue;
            if (id.equals(idOrName)) return p + 1;
            String name = nameOf != null ? nameOf.apply(id) : null;
            if (name != null && name.equals(idOrName)) return p + 1;
        }
        return 0;
    }

    /** First empty slot, 1..4; 0 when all four are taken. */
    public static int freePort(String[] own) {
        for (int p = 0; p < MAXP; p++) {
            if (p >= own.length || own[p] == null || own[p].isEmpty()) return p + 1;
        }
        return 0;
    }

    /**
     * Who holds slot {@code port} (1..4) right now: {@code ""} when nobody, {@code "virt"} for the
     * on-screen pad, {@code "phys:<id>"} for a physical one. Out of range reads as empty.
     *
     * The picker asks this before writing a slot: a physical pad about to take the on-screen pad's
     * slot has to close that pad first, otherwise both sides keep writing the same port.
     */
    public static String occupant(String[] own, int port) {
        if (port < 1 || port > MAXP || own == null || port - 1 >= own.length) return "";
        String v = own[port - 1];
        return v == null ? "" : v;
    }

    /**
     * Put {@code id} on {@code port} (1..4), freeing every slot it held before.
     * Returns a new table; the caller writes back the slots that changed.
     */
    public static String[] bind(String[] own, String id, int port) {
        String target = PHYS + id;
        String[] out = copy(own);
        for (int p = 0; p < MAXP; p++) {
            if (target.equals(out[p])) out[p] = "";
        }
        if (port >= 1 && port <= MAXP) out[port - 1] = target;
        return out;
    }

    /**
     * Move every slot that holds {@code oldId} onto {@code newId}, keeping the slot numbers.
     *
     * <p>Used once per pad, when a legacy key (the volatile Android device id) is replaced by the
     * stable one. Both spellings name the same device, so the slot must not move; if the stable key
     * already holds a slot, the legacy one is cleared instead of handing one pad two slots.
     */
    public static String[] rename(String[] own, String oldId, String newId) {
        String[] out = copy(own);
        String target = PHYS + newId;
        boolean taken = false;
        for (int p = 0; p < MAXP; p++) if (target.equals(out[p])) taken = true;
        for (int p = 0; p < MAXP; p++) {
            if (!(PHYS + oldId).equals(out[p])) continue;
            out[p] = taken ? "" : target;
            if (!taken) taken = true;
        }
        return out;
    }

    /** Keep the lowest slot per device and clear the rest. */
    public static String[] dedupe(String[] own) {
        String[] out = copy(own);
        Set<String> seen = new HashSet<>();
        for (int p = 0; p < MAXP; p++) {
            String id = physId(out[p]);
            if (id == null) continue;
            if (!seen.add(id)) out[p] = "";
        }
        return out;
    }

    public static List<Integer> virtPorts(String[] own) {
        List<Integer> l = new ArrayList<>();
        for (int p = 0; p < MAXP && p < own.length; p++) if (isVirt(own[p])) l.add(p + 1);
        return l;
    }

    private static String[] copy(String[] own) {
        String[] out = new String[MAXP];
        for (int p = 0; p < MAXP; p++) out[p] = p < own.length && own[p] != null ? own[p] : "";
        return out;
    }
}
