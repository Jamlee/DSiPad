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
        assertEquals(13, PadProfile.keyCodes(PadProfile.Kind.SWITCH_PRO).length);
        assertEquals(4, PadProfile.keyCodes(PadProfile.Kind.JOYCON_L).length);
        assertEquals(9, PadProfile.keyCodes(PadProfile.Kind.JOYCON_R).length);
        for (PadProfile.Kind k : PadProfile.Kind.values()) {
            for (int code : PadProfile.keyCodes(k)) assertTrue(code > 0, k.name());
        }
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
    @DisplayName("a model declares only the axes it really has")
    void axesAreWellFormed() {
        assertEquals(8, PadProfile.axisCodes(PadProfile.Kind.DS4).length);
        assertEquals(8, PadProfile.axisCodes(PadProfile.Kind.XBOX).length);
        /* A Switch pad's ZL/ZR are keys, and its d-pad is keys: two sticks only. */
        assertEquals(4, PadProfile.axisCodes(PadProfile.Kind.SWITCH_PRO).length);
        assertEquals(2, PadProfile.axisCodes(PadProfile.Kind.JOYCON_L).length);
        assertEquals(2, PadProfile.axisCodes(PadProfile.Kind.JOYCON_R).length);
        for (PadProfile.Kind k : PadProfile.Kind.values()) {
            int[] codes = PadProfile.axisCodes(k);
            assertEquals(codes.length, PadProfile.axisMin(k).length, k.name());
            assertEquals(codes.length, PadProfile.axisMax(k).length, k.name());
            for (int i = 0; i < codes.length; i++) {
                for (int j = i + 1; j < codes.length; j++) assertNotEquals(codes[i], codes[j]);
            }
        }
    }

    @Test
    @DisplayName("the d-pad is declared -1..1 and a trigger axis 0..255")
    void rangesSayWhatTheValuesMean() {
        for (PadProfile.Kind k : PadProfile.Kind.values()) {
            int[] codes = PadProfile.axisCodes(k);
            int[] lo = PadProfile.axisMin(k);
            int[] hi = PadProfile.axisMax(k);
            for (int i = 0; i < codes.length; i++) {
                if (codes[i] == PadProfile.ABS_HAT0X || codes[i] == PadProfile.ABS_HAT0Y) {
                    assertEquals(-1, lo[i]);
                    assertEquals(1, hi[i]);
                } else if (codes[i] == k.absLt || codes[i] == k.absRt) {
                    assertEquals(0, lo[i]);
                    assertEquals(255, hi[i]);
                } else {
                    assertEquals(PadProfile.STICK_MIN, lo[i]);
                    assertEquals(PadProfile.STICK_MAX, hi[i]);
                }
            }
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
    @DisplayName("switching the model walks every model and comes back")
    void kindCycles() {
        assertEquals(PadProfile.Kind.XBOX, PadProfile.Kind.DS4.next());
        assertEquals(PadProfile.Kind.SWITCH_PRO, PadProfile.Kind.XBOX.next());
        assertEquals(PadProfile.Kind.JOYCON_L, PadProfile.Kind.SWITCH_PRO.next());
        assertEquals(PadProfile.Kind.JOYCON_R, PadProfile.Kind.JOYCON_L.next());
        assertEquals(PadProfile.Kind.DS4, PadProfile.Kind.JOYCON_R.next());
    }

    @Test
    @DisplayName("a command names a model the way a person would")
    void kindFromName() {
        assertEquals(PadProfile.Kind.SWITCH_PRO, PadProfile.kindOf("switch_pro"));
        assertEquals(PadProfile.Kind.SWITCH_PRO, PadProfile.kindOf("pro"));
        assertEquals(PadProfile.Kind.JOYCON_L, PadProfile.kindOf("joycon_l"));
        assertEquals(PadProfile.Kind.JOYCON_R, PadProfile.kindOf("joycon_r"));
        assertEquals(PadProfile.Kind.XBOX, PadProfile.kindOf("xbox"));
        assertEquals(PadProfile.Kind.DS4, PadProfile.kindOf("ds4"));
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