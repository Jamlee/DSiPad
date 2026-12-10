package com.jamlee.ds4ipad.core;

/**
 * 摇杆 → 8 方向。纯计算，不碰 Android，可以在 PC 上跑用例。
 *
 * 为什么是 8 向而不是模拟量：RetroArch 那边是数字柄，缓动量只会让斜向和直向
 * 的边界变得含糊，玩家推杆手感反而"粘"。所以这里只输出 {-1,0,1}。
 *
 * 死区不在这里：RetroArch 有自己的死区设置，同一份漂移过滤两遍，玩家会觉得
 * 杆要推很深才动。这里只把「手柄自己声明的静止带」当原点，见 {@link #map(float, float, float, float, float[])}。
 */
public final class Stick8 {

    /** 分界角 22.5°：tan(67.5°)。落在任一轴 ±22.5° 内就只给那一轴，其余给对角 */
    public static final float RATIO = 2.4142f;

    /** One raw step of a 0..255 axis after normalisation: 2/255, so half of it is 1/128. */
    public static final float RAW_STEP = 1f / 128f;

    private Stick8() { }

    /**
     * The neutral band actually worth using: the device's declared {@code flat}, padded by one raw
     * step.
     *
     * <p>The padding exists because the centre is off by a step once normalised. A device that
     * declares {@code flat} as 0 — or a ROM such as ColorOS that does not filter for us — would
     * otherwise be back to "at rest reads as full deflection". One raw step is smaller than a hand
     * can push on purpose, so padding costs nothing and stops a resting pad from reporting a
     * direction.
     */
    public static float neutral(float declaredFlat) {
        return declaredFlat > RAW_STEP ? declaredFlat : RAW_STEP;
    }

    /**
     * Eight directions, with the neutral band taken from what the pad itself declares.
     *
     * <p>The centre is not zero in floating point: a 0..255 axis rests at 128, which normalises to
     * +0.0039. Treating only a literal 0 as neutral means such a pad reads as "pushed down-right"
     * the moment it is plugged in, and the character walks on its own. Each axis therefore carries
     * its own declared band: inside it the value is 0, outside it is unchanged. {@code flat} comes
     * from {@code InputDevice.MotionRange.getFlat()} — the hardware jitter the device declares, not
     * a dead zone decided here.
     *
     * @param fx   neutral band of the horizontal axis (absolute), 0 means literal zero only
     * @param fy   neutral band of the vertical axis (absolute), 0 means literal zero only
     * @param out  output array of length >= 2, cleared before writing, safe to reuse
     */
    public static void map(float x, float y, float fx, float fy, float[] out) {
        out[0] = 0f;
        out[1] = 0f;

        if (x > 1f) x = 1f;
        if (x < -1f) x = -1f;
        if (y > 1f) y = 1f;
        if (y < -1f) y = -1f;

        if (fx > 0f && Math.abs(x) <= fx) x = 0f;
        if (fy > 0f && Math.abs(y) <= fy) y = 0f;

        if (x == 0f && y == 0f) return;

        float ax = Math.abs(x), ay = Math.abs(y);
        float ux = 0f, uy = 0f;
        if (ax > ay * RATIO)        ux = 1f;
        else if (ay > ax * RATIO)   uy = 1f;
        else                      { ux = 1f; uy = 1f; }

        out[0] = x < 0 ? -ux : ux;
        out[1] = y < 0 ? -uy : uy;
    }

    /** No neutral band: for values already at ±1 that cannot come back (the mapping page preview). */
    public static void map(float x, float y, float[] out) {
        map(x, y, 0f, 0f, out);
    }

    /** 十字键 HAT 轴也走这里：-1 / 0 / +1 */
    public static int hat(float v) {
        return v > 0.5f ? 1 : (v < -0.5f ? -1 : 0);
    }

    public static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
