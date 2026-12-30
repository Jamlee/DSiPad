package com.jamlee.ds4ipad.core;

/**
 * 一次按键/摇杆事件能不能进槽。
 *
 * <p>两个条件同时成立才行：设备本身是一支手柄（内核把耳机键、触摸屏也标成 GAMEPAD 源，那不是
 * 手柄），而且用户没在卡片上点过「关闭」。少了后一条就是这里出过的毛病——关闭只把卡片收起来、
 * 把槽还给别的位号，内核还在照常送这只手柄的按键，于是按键一来槽又建出来，iPad 上照样能玩。
 */
public final class PadGate {

    private PadGate() { }

    /**
     * @param admitted 设备形状够得上一支手柄（见 {@link PadKind#admits}）
     * @param closed   卡片上点过「关闭」：在关闭名单里
     * @return true 表示这条事件可以进槽
     */
    public static boolean allow(boolean admitted, boolean closed) {
        return admitted && !closed;
    }
}
