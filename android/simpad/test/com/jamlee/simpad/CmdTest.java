package com.jamlee.simpad;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The line a test writes, read as steps.
 *
 * <p>A test drives the pads with text because coordinates rot: an instrumented case that taps a
 * button breaks when the layout moves, and the failure reads as "the pad did nothing". Text also
 * makes the failure legible — "down 1 cros" says which word was wrong.
 */
class CmdTest {

    @Test
    @DisplayName("a line splits on semicolons into verbs with arguments")
    void splitsOnSemicolons() {
        List<Cmd.Step> steps = Cmd.parse("attach 1 ds4; down 1 cross ; tap 1 options 120");
        assertEquals(3, steps.size());
        assertEquals("attach", steps.get(0).verb);
        assertEquals(2, steps.get(0).args.size());
        assertEquals("down", steps.get(1).verb);
        assertEquals("tap", steps.get(2).verb);
        assertEquals(120, steps.get(2).iarg(2));
    }

    @Test
    @DisplayName("a trailing semicolon and stray spaces add no step")
    void toleratesLooseInput() {
        assertEquals(1, Cmd.parse("   state  ; ").size());
        assertEquals(0, Cmd.parse("").size());
        assertEquals(0, Cmd.parse("   ").size());
    }

    @Test
    @DisplayName("verbs are matched whatever their case")
    void verbsAreCaseInsensitive() {
        assertEquals("attach", Cmd.parse("ATTACH 1").get(0).verb);
    }

    @Test
    @DisplayName("a PlayStation name and an Xbox name reach the same control")
    void bothVocabulariesWork() {
        assertEquals(Cmd.ctl("cross"), Cmd.ctl("a"));
        assertEquals(Cmd.ctl("circle"), Cmd.ctl("b"));
        assertEquals(Cmd.ctl("triangle"), Cmd.ctl("y"));
        assertEquals(Cmd.ctl("square"), Cmd.ctl("x"));
        assertEquals(Cmd.ctl("options"), Cmd.ctl("start"));
        assertEquals(Cmd.ctl("share"), Cmd.ctl("select"));
        assertEquals(Cmd.ctl("ps"), Cmd.ctl("guide"));
        assertEquals(Cmd.ctl("l2"), Cmd.ctl("lt"));
        assertEquals(Cmd.ctl("r3"), Cmd.ctl("rs"));
    }

    @Test
    @DisplayName("each name reaches its own control, not a neighbour's")
    void namesDoNotCollide() {
        String[] names = {"cross", "circle", "triangle", "square", "l1", "r1", "l2", "r2",
                "l3", "r3", "start", "select", "ps"};
        for (int i = 0; i < names.length; i++) {
            assertNotNull(Cmd.ctl(names[i]), names[i]);
            for (int j = i + 1; j < names.length; j++) {
                assertEquals(false, Cmd.ctl(names[i]) == Cmd.ctl(names[j]),
                        names[i] + " and " + names[j] + " share a control");
            }
        }
        assertEquals(13, names.length);
    }

    @Test
    @DisplayName("an unknown control name says so instead of pressing something")
    void unknownNameIsRejected() {
        assertNull(Cmd.ctl("cros"));
        assertNull(Cmd.ctl(""));
    }

    @Test
    @DisplayName("slots are 1..4 and anything else is refused")
    void slotsAreOneToFour() {
        assertEquals(0, Cmd.slot("1"));
        assertEquals(3, Cmd.slot("4"));
        assertEquals(-1, Cmd.slot("0"));
        assertEquals(-1, Cmd.slot("5"));
        assertEquals(-1, Cmd.slot("p1"));
    }
}