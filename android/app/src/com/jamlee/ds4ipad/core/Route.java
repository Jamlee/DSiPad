package com.jamlee.ds4ipad.core;

/**
 * 发包前的最后一道闸。
 *
 * 规矩只有一条：**没有绑定 iPad，一个包都不能离开手机**。扫描中、还没选设备、重设过，这三种状态
 * 在数据上是一回事——没有认下来的目标——所以判断是三个条件同时成立，不留「地址还在就发」的灰区。
 * 重设只清名字不清地址，正是这条闸最容易被绕开的地方。
 *
 * 放在 core 里是为了能脱开 Android 跑用例：这条规矩一旦破了，表现是别人的 iPad 上凭空动一下，
 * 或者路由器上多出一串没人认领的 UDP，现场极难复现。
 */
public final class Route {

    private Route() {
    }

    /** socket 建好、目标地址在、这台机确实被认下来，三条同时成立才允许发。 */
    public static boolean bound(boolean hasSocket, boolean hasTarget, boolean paired) {
        return hasSocket && hasTarget && paired;
    }
}