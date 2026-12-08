package com.jamlee.ds4ipad;

import com.jamlee.ds4ipad.core.Prefs;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/**
 * The phone's settings file, seen through {@link Prefs}.
 *
 * <p>Only this adapter knows about {@code SharedPreferences}; everything in {@link Cfg} is plain
 * read/write logic and runs in a JVM test with an in-memory {@code Prefs}.
 */
final class SpPrefs implements Prefs {

    private final SharedPreferences sp;

    SpPrefs(Context c, String name) {
        sp = c.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    public String getString(String k, String d) { return sp.getString(k, d); }

    public int getInt(String k, int d) { return sp.getInt(k, d); }

    public boolean getBoolean(String k, boolean d) { return sp.getBoolean(k, d); }

    public Set<String> getStringSet(String k, Set<String> d) {
        /* SharedPreferences hands back its own live set; copying keeps callers from editing the
           store by accident, which the old code relied on without saying so. */
        /* SharedPreferences 缺键时返回的就是传进去的默认值，不必再判 null */
        return new HashSet<>(sp.getStringSet(k, d));
    }

    public Batch edit() {
        return new SpBatch(sp.edit());
    }

    private static final class SpBatch implements Batch {
        private final SharedPreferences.Editor e;

        SpBatch(SharedPreferences.Editor e) { this.e = e; }

        public Batch putString(String k, String v) { e.putString(k, v); return this; }

        public Batch putInt(String k, int v) { e.putInt(k, v); return this; }

        public Batch putBoolean(String k, boolean v) { e.putBoolean(k, v); return this; }

        public Batch putStringSet(String k, Set<String> v) {
            e.putStringSet(k, new HashSet<>(v));
            return this;
        }

        public Batch remove(String k) { e.remove(k); return this; }

        public void apply() { e.apply(); }
    }
}
