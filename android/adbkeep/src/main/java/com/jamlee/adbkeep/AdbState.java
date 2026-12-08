package com.jamlee.adbkeep;

/**
 * What the phone can tell about adbd on its own, from two observations it is allowed to make: the
 * {@code service.adb.tcp.port} property (readable) and whether something answers on the port
 * (connectable). Everything the app decides follows from these, so it lives here, free of Android,
 * and a JVM case can hold it still.
 */
public final class AdbState {

    /** The port adbd is supposed to answer on, and the property that makes it do so. */
    public static final int PORT = 5555;
    public static final String PROP = "service.adb.tcp.port";

    /** What the two observations add up to. */
    public enum Mode {
        /** adbd answers on the port. Nothing to do. */
        LISTENING,
        /** The property already names the port; a restart of adbd would make it listen. */
        PROP_READY,
        /** The property does not name the port; only the host can set it, a restart changes nothing. */
        HOST_ONLY
    }

    /** What this app is able to do about a {@link Mode}. */
    public enum Action {
        NONE,
        /** Flip {@code adb_enabled}: adbd stops and starts, and reads the property on the way up. */
        RESTART,
        /** Same restart, but the grant is missing; the user has to run one {@code pm grant}. */
        NEED_GRANT
    }

    private AdbState() {
    }

    public static Mode read(String propValue, boolean portOpen, int port) {
        if (portOpen) {
            return Mode.LISTENING;
        }
        if (propValue != null && propValue.trim().equals(Integer.toString(port))) {
            return Mode.PROP_READY;
        }
        return Mode.HOST_ONLY;
    }

    /**
     * {@code HOST_ONLY} is deliberately not actionable. Setting {@code service.adb.tcp.port} and
     * restarting adbd are both shell-or-root work on this device — measured, {@code ctl.*} is
     * refused to uid 2000 — so pretending to try would only fill the log with failures.
     */
    public static Action next(Mode mode, boolean hasWriteSecureSettings) {
        if (mode != Mode.PROP_READY) {
            return Action.NONE;
        }
        return hasWriteSecureSettings ? Action.RESTART : Action.NEED_GRANT;
    }
}