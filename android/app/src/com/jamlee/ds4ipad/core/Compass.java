package com.jamlee.ds4ipad.core;

/**
 * 八向读数：屏幕坐标 y 向下为正，所以 90° 是「南」不是「北」。
 *
 * 索引按角度递增排：0 东 1 东南 2 南 3 西南 4 西 5 西北 6 北 7 东北。
 * 早先把表按「北上」写，结果上斜读成下斜；这条规则放进 core 是为了能在 PC 上挡住再犯。
 */
public final class Compass {

    public static final int N = 8;

    private Compass() { }

    /** @return 0..7，见类注释 */
    public static int sector(float x, float y) {
        double a = (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
        return (int) Math.round(a / 45) % N;
    }
}
