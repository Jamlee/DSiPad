package com.jamlee.simpad;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The command language a test writes to drive the pads.
 *
 * <p>Parsing lives here, apart from the device, for one reason: a test that can only push buttons by
 * tapping screen coordinates breaks the first time the layout moves, and "点击没反应" then looks
 * like a broken pad. A line of text is stable.
 *
 * <pre>
 * attach 1 ds4 ; down 1 cross ; tap 1 options 120 ; hat 1 1 0 ; stick 1 0 -1 0 0 ; state
 * </pre>
 */
public final class Cmd {

    /** One verb and its arguments. */
    public static final class Step {
        public final String verb;
        public final List<String> args;

        Step(String verb, List<String> args) {
            this.verb = verb;
            this.args = args;
        }

        public String arg(int i) { return args.get(i); }

        public int iarg(int i) { return Integer.parseInt(args.get(i)); }

        public String toString() { return verb + args; }
    }

    private Cmd() { }

    /** Split on ';' and whitespace. Empty pieces are dropped, so a trailing ';' is harmless. */
    public static List<Step> parse(String line) {
        List<Step> out = new ArrayList<Step>();
        if (line == null) return out;
        for (String piece : line.split(";")) {
            String t = piece.trim();
            if (t.isEmpty()) continue;
            String[] parts = t.split("\\s+");
            out.add(new Step(parts[0].toLowerCase(),
                    new ArrayList<String>(Arrays.asList(parts).subList(1, parts.length))));
        }
        return out;
    }

    /**
     * A control name to the control, or null if the name is not one of ours.
     *
     * <p>Two vocabularies on purpose: a PlayStation name and an Xbox name for the same physical
     * button, because a test written for a DS4 should not have to translate itself when the slot is
     * switched to an Xbox pad.
     */
    public static PadProfile.Ctl ctl(String name) {
        String n = name.toLowerCase();
        if (n.equals("cross") || n.equals("a") || n.equals("✕")) return PadProfile.Ctl.CROSS;
        if (n.equals("circle") || n.equals("b") || n.equals("○")) return PadProfile.Ctl.CIRCLE;
        if (n.equals("triangle") || n.equals("y") || n.equals("△")) return PadProfile.Ctl.TRIANGLE;
        if (n.equals("square") || n.equals("x") || n.equals("□")) return PadProfile.Ctl.SQUARE;
        if (n.equals("l1") || n.equals("lb")) return PadProfile.Ctl.L1;
        if (n.equals("r1") || n.equals("rb")) return PadProfile.Ctl.R1;
        if (n.equals("l2") || n.equals("lt")) return PadProfile.Ctl.L2;
        if (n.equals("r2") || n.equals("rt")) return PadProfile.Ctl.R2;
        if (n.equals("l3") || n.equals("ls") || n.equals("thumbl")) return PadProfile.Ctl.L3;
        if (n.equals("r3") || n.equals("rs") || n.equals("thumbr")) return PadProfile.Ctl.R3;
        if (n.equals("start") || n.equals("options") || n.equals("menu")) return PadProfile.Ctl.START;
        if (n.equals("select") || n.equals("share") || n.equals("view")) return PadProfile.Ctl.SELECT;
        if (n.equals("ps") || n.equals("guide") || n.equals("home")) return PadProfile.Ctl.PS;
        return null;
    }

    /** Slot number as written ("1".."4") to a zero-based index, or -1. */
    public static int slot(String s) {
        try {
            int n = Integer.parseInt(s);
            return (n >= 1 && n <= 4) ? n - 1 : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}