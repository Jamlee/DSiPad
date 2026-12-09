package com.jamlee.ds4ipad.core;

import java.util.List;

/**
 * Which controller gets the hero card.
 *
 * The screen shows one drawn card and a row per remaining controller, and tapping a row promotes
 * it. That means the choice has to survive rebuilds: the user's pick stays until it is gone, and
 * only then does the list fall back to its first entry. Plain logic, no Android types, so the
 * rule can be tested without a device.
 */
public final class CardPick {

    private CardPick() {
    }

    /**
     * Identity of one card.
     *
     * The display name cannot be it: two pads of one model are both "Wireless Controller", so a
     * name key made every one of them equal to the hero and each drew the big card — four pads
     * showed one drawing and one row. The device id is unique; name plus port is the fallback for
     * an entry that never reached the bus. The "hw:" prefix is dropped because the same pad is
     * reported bare by the owner table and prefixed by the bus: keeping them apart would move the
     * hero card back to the first entry for the second a restore takes.
     */
    public static String key(String id, boolean virt, String name, int port) {
        if (id != null && id.length() > 0) {
            return id.startsWith("hw:") ? id.substring(3) : id;
        }
        return virt ? "virt:" + port : "phys:" + name + "#" + port;
    }

    /**
     * @param keys current controllers, in display order
     * @param sel  the controller the user picked last, possibly stale or null
     * @return index of the hero card, or -1 when there is nothing to show
     */
    public static int heroIndex(List<String> keys, String sel) {
        if (keys == null || keys.isEmpty()) return -1;
        if (sel != null) {
            for (int i = 0; i < keys.size(); i++) {
                if (sel.equals(keys.get(i))) return i;
            }
        }
        return 0;
    }
}
