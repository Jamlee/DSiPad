package com.jamlee.ds4ipad.core;

/**
 * 按键 → 位序。位序就是发给 iPad 的位图里的位置，改一个数字两边全部错位，
 * 所以放成常量并且有专门的用例对着 android.view.KeyEvent 逐条核对。
 *
 * 位序约定（和 iPad 端 Sym/BridgeService 一致）：
 *   0 ✕  1 ○  2 △  3 □  4 L1  5 R1  6 L2  7 R2  8 L3  9 R3  10 START  11 SELECT
 */
public final class KeyBits {

    public static final int A      = 96;   /* KEYCODE_BUTTON_A */
    public static final int B      = 97;   /* KEYCODE_BUTTON_B */
    public static final int C      = 98;   /* KEYCODE_BUTTON_C */
    public static final int X      = 99;   /* KEYCODE_BUTTON_X */
    public static final int Y      = 100;  /* KEYCODE_BUTTON_Y */
    public static final int Z      = 101;  /* KEYCODE_BUTTON_Z */
    public static final int L1     = 102;
    public static final int R1     = 103;
    public static final int L2     = 104;
    public static final int R2     = 105;
    public static final int L3     = 106;  /* BUTTON_THUMBL */
    public static final int R3     = 107;  /* BUTTON_THUMBR */
    public static final int START  = 108;
    public static final int SELECT = 109;
    /* Many pads label the key Back and report KEYCODE_BACK for it, so the card's SEL has to
       answer to both codes; without it that key looked dead on those pads. */
    public static final int BACK   = 4;
    public static final int MODE   = 110;  /* PS / Xbox 键，不参与位图 */

    public static final int DPAD_UP    = 19;
    public static final int DPAD_DOWN  = 20;
    public static final int DPAD_LEFT  = 21;
    public static final int DPAD_RIGHT = 22;

    private KeyBits() { }

    /** @return 0..11 的位序；不是映射键返回 -1 */
    public static int bitOf(int code) {
        switch (code) {
            case A:      return 0;
            case B:      return 1;
            case Y:      return 2;
            case X:      return 3;
            case L1:     return 4;
            case R1:     return 5;
            case L2:     return 6;
            case R2:     return 7;
            case L3:     return 8;
            case R3:     return 9;
            case START:  return 10;
            case SELECT: return 11;
            case BACK:   return 11;
            default:     return -1;
        }
    }

    /** 方向键的偏移；不是方向键返回 0 */
    public static int hatX(int code) {
        return code == DPAD_LEFT ? -1 : (code == DPAD_RIGHT ? 1 : 0);
    }

    public static int hatY(int code) {
        return code == DPAD_UP ? -1 : (code == DPAD_DOWN ? 1 : 0);
    }
}
