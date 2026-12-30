package com.jamlee.ds4ipad.core;

/**
 * 卡片上点「关闭」时，哪一只槽是那只手柄。
 *
 * <p>认稳定的 id（`PadKey` 那串，带描述符，重连也不变）优先；老调用点只给名字时按名字兜底。
 * 认错槽就等于关了别人：两只同型号手柄名字一模一样，只有 id 分得开。
 */
public final class PadClose {

    private PadClose() { }

    /**
     * @param id        关闭名单里的那把 id 或名字，空串表示什么也不认
     * @param slotKey   槽里记的稳定 id，空表示这只槽没有 id
     * @param slotName  槽里记的显示名
     */
    public static boolean matches(String id, String slotKey, String slotName) {
        if (id == null || id.length() == 0) return false;
        if (slotKey != null && id.equals(slotKey)) return true;
        /* 名字兜底只走老调用点；稳定 id 那条已经在上面判过了，同名的手柄靠它分不开 */
        return slotName != null && slotName.length() > 0 && id.equals(slotName);
    }
}
