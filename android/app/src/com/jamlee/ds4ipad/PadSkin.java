package com.jamlee.ds4ipad;

/**
 * 面键符号按手柄品牌显示：
 *   DS4   → ✕ ○ △ □
 *   Xbox  → A B Y X（Xbox 的 A 在下、B 在右、Y 在上、X 在左，跟 DS4 位置一一对应）
 * 位图顺序 bit0..3 = 下 右 上 左，两套符号只是同一位置的不同叫法。
 */
public class PadSkin {

    public static boolean isXbox(String devName) {
        if (devName == null) return false;
        String s = devName.toLowerCase();
        return s.contains("xbox") || s.contains("x-box") || s.contains("xinput");
    }

    /** bit0..3：下 右 上 左 */
    public static String[] face(String devName) {
        return isXbox(devName)
                ? new String[]{"A", "B", "Y", "X"}
                : new String[]{"✕", "○", "△", "□"};
    }

    /**
     * 框图按 上 右 下 左 画四颗面键，回来的就是这个顺序：
     * DS4 → △ ○ ✕ □，Xbox → Y B A X（同一位置换叫法，不提换位置）。
     */
    public static String[] marks(String devName) {
        String[] f = face(devName);
        return new String[]{f[2], f[1], f[0], f[3]};
    }

    /** 12 位，跟 MacroStore.KEYS / 协议位图同序。Xbox 换双套叫法：LB/RB/LT/RT/LSB/RSB/MENU/VIEW。 */
    public static String[] all(String devName) {
        String[] f = face(devName);
        if (isXbox(devName)) {
            return new String[]{f[0], f[1], f[2], f[3], "LB", "RB", "LT", "RT",
                    "LSB", "RSB", "MENU", "VIEW"};
        }
        return new String[]{f[0], f[1], f[2], f[3], "L1", "R1", "L2", "R2",
                "L3", "R3", "START", "SELECT"};
    }
}
