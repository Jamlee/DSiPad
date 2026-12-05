package com.jamlee.ds4ipad.core;

/**
 * 新设备落到哪个端口。
 *
 * 规则：别人（另一支手柄、屏幕手柄）名下的端口不能抢。抢了不会报错，只会让两张卡片
 * 挤同一个位号，界面把后来的那张合并掉——看上去就是「手柄插着，却没识别到」。
 *
 * 顺序：先找没人认领的端口；没有的话找自己本来就占着的；再没有就把第一个空位拿下（宁可挤，
 * 也别让手柄完全消失）。
 */
public final class PortPick {

    private PortPick() {
    }

    /** @param identity 这台设备自己的归属串，如 phys:12；空串表示没有身份 */
    public static int pick(boolean[] occupied, String[] owner, String identity) {
        int n = occupied == null ? 0 : occupied.length;
        String me = identity == null ? "" : identity;
        for (int i = 0; i < n; i++) {
            if (occupied[i]) continue;
            String own = owner != null && i < owner.length && owner[i] != null ? owner[i] : "";
            if (!me.isEmpty() && me.equals(own)) return i;
        }
        for (int i = 0; i < n; i++) {
            if (occupied[i]) continue;
            String own = owner != null && i < owner.length && owner[i] != null ? owner[i] : "";
            if (own.isEmpty()) return i;
        }
        for (int i = 0; i < n; i++) if (!occupied[i]) return i;
        return -1;
    }
}
