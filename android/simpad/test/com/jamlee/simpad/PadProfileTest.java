package com.jamlee.simpad;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shape of a pad profile and the arithmetic that turns a float into a device value.
 *
 * <p>Which kernel number belongs to which button is not asserted here: that is a fact about the key
 * layouts, it lives in `test/golden/pad_codes.txt`, and {@link PadCodesTest} holds the tables against
 * it. Keeping one copy of those numbers is the point — two hand-kept copies is how a swapped pair
 * stays green.
 */
class PadProfileTest {

    @Test
    @DisplayName("a model declares only the keys it really has")
    void declaredKeysSkipTheAxes() {
        assertEquals(13, PadProfile.keyCodes(PadProfile.Kind.DS4).length);
        assertEquals(11, PadProfile.keyCodes(PadProfile.Kind.XBOX).length);
        for (int code : PadProfile.keyCodes(PadProfile.Kind.XBOX)) assertTrue(code > 0);
    }

    @Test
    @DisplayName("the keys a model declares are distinct")
    void keysAreDistinct() {
        for (PadProfile.Kind k : PadProfile.Kind.values()) {
            int[] codes = PadProfile.keyCodes(k);
            for (int i = 0; i < codes.length; i++) {
                for (int j = i + 1; j < codes.length; j++) assertNotEquals(codes[i], codes[j]);
            }
        }
    }

    @Test
    @DisplayName("both models declare eight axes, all distinct")
    void axesAreWellFormed() {
        for (PadProfile.Kind k : PadProfile.Kind.values()) {
            int[] codes = PadProfile.axisCodes(k);
            assertEquals(8, codes.length, k.name());
            assertEquals(8, PadProfile.axisMin(k).length, k.name());
            assertEquals(8, PadProfile.axisMax(k).length, k.name());
            for (int i = 0; i < codes.length; i++) {
                for (int j = i + 1; j < codes.length; j++) assertNotEquals(codes[i], codes[j]);
            }
        }
    }

    @Test
    @DisplayName("the d-pad is declared -1..1 and the triggers 0..255")
    void rangesSayWhatTheValuesMean() {
        for (PadProfile.Kind k : PadProfile.Kind.values()) {
            int[] codes = PadProfile.axisCodes(k);
            int[] lo = PadProfile.axisMin(k);
            int[] hi = PadProfile.axisMax(k);
            for (int i = 0; i < codes.length; i++) {
                if (codes[i] == PadProfile.ABS_HAT0X || codes[i] == PadProfile.ABS_HAT0Y) {
                    assertEquals(-1, lo[i]);
                    assertEquals(1, hi[i]);
                }
            }
            assertEquals(0, lo[6]);
            assertEquals(255, hi[6]);
        }
    }

    @Test
    @DisplayName("stick values clamp at both ends and pass through the middle")
    void stickScales() {
        assertEquals(-32768, PadProfile.stickValue(-1f));
        assertEquals(0, PadProfile.stickValue(0f));
        assertEquals(32767, PadProfile.stickValue(1f));
        assertEquals(32767, PadProfile.stickValue(9f));
        assertEquals(-32768, PadProfile.stickValue(-9f));
    }

    @Test
    @DisplayName("trigger values clamp to 0..255")
    void triggerScales() {
        assertEquals(0, PadProfile.triggerValue(0f));
        assertEquals(255, PadProfile.triggerValue(1f));
        assertEquals(255, PadProfile.triggerValue(2f));
        assertEquals(0, PadProfile.triggerValue(-1f));
    }

    @Test
    @DisplayName("switching the model twice comes back to the first")
    void kindCycles() {
        assertEquals(PadProfile.Kind.XBOX, PadProfile.Kind.DS4.next());
        assertEquals(PadProfile.Kind.DS4, PadProfile.Kind.XBOX.next());
    }

    @Test
    @DisplayName("vendor and product name the model, which is what picks the layout")
    void idsPickTheLayout() {
        assertEquals(0x054c, PadProfile.Kind.DS4.vendor);
        assertEquals(0x09cc, PadProfile.Kind.DS4.product);
        assertEquals(0x045e, PadProfile.Kind.XBOX.vendor);
        assertEquals(0x0b12, PadProfile.Kind.XBOX.product);
    }

    @Test
    @DisplayName("both models label every control, in their own vocabulary")
    void labelsDifferPerModel() {
        assertEquals("✕", PadProfile.Ctl.CROSS.label(PadProfile.Kind.DS4));
        assertEquals("A", PadProfile.Ctl.CROSS.label(PadProfile.Kind.XBOX));
        for (PadProfile.Ctl c : PadProfile.Ctl.values()) {
            assertTrue(c.label(PadProfile.Kind.DS4).length() > 0);
            assertTrue(c.label(PadProfile.Kind.XBOX).length() > 0);
        }
    }

    @Test
    @DisplayName("only the two triggers are ever carried by an axis")
    void onlyTriggersAreAxes() {
        for (PadProfile.Ctl c : PadProfile.Ctl.values()) {
            assertEquals(c == PadProfile.Ctl.L2 || c == PadProfile.Ctl.R2, c.isTrigger(), c.name());
        }
    }
}