package com.jamlee.ds4ipad.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What the main screen shows, and in which order.
 *
 * Three sources feed the card list: the saved slot owners, the live slots on the bus, and the
 * closed list. They disagree for a moment every time the user closes or restores a controller
 * (the bus needs up to a second to let go or grab the device again), and merging them naively
 * produced two visible bugs: a closed pad showed up twice and then one card vanished, and a
 * restored pad disappeared for a moment. The rule lives here, without Android types, so both
 * can be tested on the desktop.
 */
public final class Cards {

    private Cards() {
    }

    /** One card. {@code port} is 1..4, or 0 for a closed pad that has given its slot back. */
    public static final class Row {
        public final String id;
        public final String name;
        public final int port;
        public final boolean off;

        public Row(String id, String name, int port, boolean off) {
            this.id = id;
            this.name = name;
            this.port = port;
            this.off = off;
        }
    }

    /**
     * @param owned  saved owners, including a pad that was just restored and is not back yet
     * @param bus    slots the bus currently holds
     * @param closed closed list, id to display name
     * @return rows in display order: owned first, then the rest of the bus, then closed pads
     */
    public static List<Row> compose(List<Row> owned, List<Row> bus, Map<String, String> closed) {
        List<Row> out = new ArrayList<>();
        if (owned != null) {
            for (Row r : owned) {
                if (isClosed(r, closed) || hasId(out, r.id)) continue;
                out.add(r);
            }
        }
        if (bus != null) {
            for (Row r : bus) {
                /* The closed pad keeps its slot for a beat after the tap; without this the screen
                   grew a second, live card next to the closed one, and that card then vanished. */
                if (isClosed(r, closed) || hasId(out, r.id) || hasPort(out, r.port)) continue;
                out.add(r);
            }
        }
        if (closed != null) {
            for (Map.Entry<String, String> e : closed.entrySet()) {
                /* No hasId guard here: a row whose id is in this map was already dropped by the
                   isClosed check in the two loops above, so the guard could never fire. */
                out.add(new Row(e.getKey(), e.getValue(), 0, true));
            }
        }
        return out;
    }

    private static boolean isClosed(Row r, Map<String, String> closed) {
        if (closed == null || closed.isEmpty()) return false;
        if (r.id != null && closed.containsKey(r.id)) return true;
        /* Old records were keyed by the display name, and a pad can be renamed after the fact:
           matching the name as well keeps one closed record from spawning a second card. */
        return r.name != null && closed.containsValue(r.name);
    }

    private static boolean hasId(List<Row> rows, String id) {
        if (id == null) return false;
        for (Row r : rows) if (id.equals(r.id)) return true;
        return false;
    }

    private static boolean hasPort(List<Row> rows, int port) {
        if (port <= 0) return false;
        for (Row r : rows) if (r.port == port) return true;
        return false;
    }
}
