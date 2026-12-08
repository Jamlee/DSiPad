package com.jamlee.ds4ipad.core;

/**
 * 一帧手柄状态的正文：{@code <按键位十六进制> <左上> ... <右下> <十字x> <十字y>}。
 *
 * <p>这一行是手机与 iPad 之间真正传的东西，之前长在 {@code PadBus.send} 里，只有插上
 * 手柄、iPad 在线、总线线程跑起来才写得出一个字符。现在它是纯函数：给同样的按下状态，
 * 永远给同一行字，可以对着一行字符串断言。
 */
public final class PadState {

    /**
     * 4..7 位是手机上的组合键（L1+R1 之类），不是游戏看得到的按键。
     * 发之前按这层掩码抹掉，否则手机上按组合键会让游戏以为肩键被按。
     */
    public static final int COMBO_MASK = 0xF0;

    private PadState() {
    }

    /**
     * 拼一行状态。
     *
     * @param bits  按键位，肩键位会被抹掉
     * @param lx ly 左摇杆，-1..1
     * @param rx ry 右摇杆，-1..1
     * @param l2 r2 两个扳机，0..1
     * @param hatX hatY 十字键，-1/0/1
     */
    public static String of(int bits, float lx, float ly, float rx, float ry,
                            float l2, float r2, int hatX, int hatY) {
        StringBuilder sb = new StringBuilder(48);
        sb.append(Integer.toHexString(bits & ~COMBO_MASK)).append(' ');
        sb.append(fixed3(lx)).append(' ');
        sb.append(fixed3(ly)).append(' ');
        sb.append(fixed3(rx)).append(' ');
        sb.append(fixed3(ry)).append(' ');
        sb.append(fixed3(l2)).append(' ');
        sb.append(fixed3(r2)).append(' ');
        sb.append(hatX).append(' ').append(hatY);
        return sb.toString();
    }

    /** 三位定点：{@code 1 -> "1.000"}，{@code -0.5 -> "-0.500"}，四舍五入。 */
    public static String fixed3(float v) {
        int q = (int) (v * 1000f + (v >= 0 ? 0.5f : -0.5f));
        StringBuilder sb = new StringBuilder(6);
        if (q < 0) {
            sb.append('-');
            q = -q;
        }
        sb.append(q / 1000).append('.');
        int r = q % 1000;
        if (r < 100) sb.append('0');
        if (r < 10) sb.append('0');
        return sb.append(r).toString();
    }

    /** 报给 iPad 的名字：没名字的退回 {@code "Pad"}，不能发空串。 */
    public static String label(String name) {
        return name == null || name.length() == 0 ? "Pad" : name;
    }

    /**
     * 稳定 id：{@code 名字#设备号}。iPad 靠它认「还是那只手柄」，
     * 换个 USB 口也不会重建卡片。
     */
    public static String stableId(String name, int deviceId) {
        return label(name) + "#" + deviceId;
    }
}
