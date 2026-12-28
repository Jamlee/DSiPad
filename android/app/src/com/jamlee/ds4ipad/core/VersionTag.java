package com.jamlee.ds4ipad.core;

/**
 * The build line the board ends with, e.g. {@code v0.3.1}.
 *
 * <p>Nothing else in the UI states which build is installed, so a phone with three APKs flashed
 * over a week looks exactly the same. The name comes from the manifest, never from a constant, so a
 * bump moves it and a stale build says so.
 */
public final class VersionTag {

    private VersionTag() {
    }

    /**
     * @param name the manifest {@code versionName}, may be null or blank when the package cannot
     *             be read
     * @return {@code v<name>}; a missing name shows as {@code v?} rather than a bare {@code v}
     */
    public static String text(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) n = "?";
        return "v" + n;
    }
}