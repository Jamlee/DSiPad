package com.jamlee.ds4ipad.core;

/**
 * The queue every non-frame datagram waits in, sent in enqueue order by the bus thread.
 *
 * <p>These messages used to get a thread each: {@code sendMode}, {@code dropPort}, {@code sendTheme},
 * {@code sendTarget} and a macro each did `new Thread(...) { socket.send(...) }`. The order two
 * datagrams left in was then decided by the scheduler, not by the code that wanted them in order:
 * a GONE overtaking the frame of the card it is about to delete brings that card back, and MODE
 * racing the frame beside it reads on the iPad as "pressed it, nothing happened". One thread sending
 * in enqueue order makes the order the call order.
 *
 * <p>No socket, no clock, no thread spawn here: a case on the desktop can hold the order to account.
 * Callers sit on the input, UI and BLE threads while the bus thread drains, so every method is
 * synchronized; the bus takes the same monitor around peek and remove so the pair is atomic.
 */
public final class Outbox {

    /**
     * Deep enough for a whole macro table plus the control traffic of one page transition, and small
     * enough that a bus thread that stopped draining is visible as a counter rather than as growing
     * memory. Overflow drops the oldest entry: the newest state is the one worth sending.
     */
    public static final int MAX = 64;

    private final String[] msg = new String[MAX];
    private final int[] to = new int[MAX];
    private int head;
    private int count;
    private long dropped;

    /** @param message datagram body, never null; a null is ignored so a caller cannot wedge the queue */
    public synchronized void add(String message, int port) {
        if (message == null) return;
        if (count == MAX) {
            head = (head + 1) % MAX;
            count--;
            dropped++;
        }
        int i = (head + count) % MAX;
        msg[i] = message;
        to[i] = port;
        count++;
    }

    public synchronized int size() { return count; }

    public synchronized boolean isEmpty() { return count == 0; }

    /** First entry, or null when empty. Pair it with {@link #remove()}. */
    public synchronized String peekMessage() { return count == 0 ? null : msg[head]; }

    /** Destination of {@link #peekMessage()}; 0 when empty. */
    public synchronized int peekPort() { return count == 0 ? 0 : to[head]; }

    public synchronized void remove() {
        if (count == 0) return;
        msg[head] = null;
        count--;
        head = (head + 1) % MAX;
    }

    /** Entries thrown away by {@link #add} at full depth. Non-zero means nothing is draining. */
    public synchronized long dropped() { return dropped; }

    public synchronized void clear() {
        for (int k = 0; k < count; k++) msg[(head + k) % MAX] = null;
        count = 0;
        head = 0;
    }
}
