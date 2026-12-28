package com.jamlee.ds4ipad.core;

/**
 * The build line the board ends with, e.g. {@code v0.3.1 (14)}.
 *
 * <p>Nothing else in the UI states which build is installed, so a phone with three APKs flashed
 * over a week looks exactly the same. The name comes from the manifest, the code from
 * {@code versionCode}; both are needed — the name says which release, the code says whether the
 * package on disk can be installed over the one already there.
 */
public final class VersionTag {

    private VersionTag() {
    }

    /**
     * @param name the manifest {@code versionName}, may be null or blank when the package cannot
     *             be read
     * @param code the manifest {@code versionCode}, 0 when unknown
     * @return {@code v<name> (<code>)}; the code is dropped when it is unknown, and a missing name
     *         shows as {@code v?} rather than a bare {@code v}
     */
    public static String text(String name, int code) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) n = "?";
        return "v" + n + (code > 0 ? " (" + code + ")" : "");
    }
}