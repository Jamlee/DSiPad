package com.jamlee.ds4ipad.core;

/**
 * 摇杆 → 8 方向。纯计算，不碰 Android，可以在 PC 上跑用例。
 *
 * 为什么是 8 向而不是模拟量：RetroArch 那边是数字柄，缓动量只会让斜向和直向
 * 的边界变得含糊，玩家推杆手感反而"粘"。所以这里只输出 {-1,0,1}。
 */
public final class Stick8 {

    /** 半径 0.35 的径向死区（平方值）。DS4 用久了静止漂 0.1~0.3，0.1 那种会判成推到底 */
    public static final float DEAD_R2 = 0.1225f;

    /** 分界角 22.5°：tan(67.5°)。落在任一轴 ±22.5° 内就只给那一轴，其余给对角 */
    public static final float RATIO = 2.4142f;

    private Stick8() { }

    /**
     * @param out 长度 >= 2 的输出数组，先清空再写，可以反复复用同一个
     */
    public static void map(float x, float y, float[] out) {
        out[0] = 0f;
        out[1] = 0f;

        if (x > 1f) x = 1f;
        if (x < -1f) x = -1f;
        if (y > 1f) y = 1f;
        if (y < -1f) y = -1f;

        if (x * x + y * y < DEAD_R2) return;

        float ax = Math.abs(x), ay = Math.abs(y);
        float ux = 0f, uy = 0f;
        if (ax > ay * RATIO)        ux = 1f;
        else if (ay > ax * RATIO)   uy = 1f;
        else                      { ux = 1f; uy = 1f; }

        out[0] = x < 0 ? -ux : ux;
        out[1] = y < 0 ? -uy : uy;
    }

    /** 十字键 HAT 轴也走这里：-1 / 0 / +1 */
    public static int hat(float v) {
        return v > 0.5f ? 1 : (v < -0.5f ? -1 : 0);
    }

    public static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
