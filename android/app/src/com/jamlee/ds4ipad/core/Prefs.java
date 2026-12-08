package com.jamlee.ds4ipad.core;

import java.util.Set;

/**
 * The four settings types this app stores, behind an interface so the rules in {@code Cfg} can run
 * without an Android {@code Context}.
 *
 * <p>Shape follows {@code SharedPreferences} on purpose: reads return a default, writes go through a
 * {@link Batch} that {@code apply()}s as one unit. That keeps "bind moves two slots at once" atomic,
 * which per-key writes would not.
 *
 * <p>A batch must not be reused after {@code apply()}.
 */
public interface Prefs {

    String getString(String key, String def);

    int getInt(String key, int def);

    boolean getBoolean(String key, boolean def);

    Set<String> getStringSet(String key, Set<String> def);

    Batch edit();

    interface Batch {
        Batch putString(String key, String value);

        Batch putInt(String key, int value);

        Batch putBoolean(String key, boolean value);

        Batch putStringSet(String key, Set<String> value);

        Batch remove(String key);

        void apply();
    }
}
