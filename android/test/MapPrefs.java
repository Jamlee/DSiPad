import com.jamlee.ds4ipad.core.Prefs;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * An in-memory {@link Prefs} so the settings rules can be asserted without an Android device.
 *
 * <p>{@link #edit()} is a copy-on-write batch, like SharedPreferences: values only land when the
 * batch is applied, so a test can prove that "bind moves two slots at once" and not one at a time.
 */
public class MapPrefs implements Prefs {

    private final Map<String, Object> store = new HashMap<>();

    public String getString(String k, String d) {
        Object v = store.get(k);
        return v instanceof String ? (String) v : d;
    }

    public int getInt(String k, int d) {
        Object v = store.get(k);
        return v instanceof Integer ? (Integer) v : d;
    }

    public boolean getBoolean(String k, boolean d) {
        Object v = store.get(k);
        return v instanceof Boolean ? (Boolean) v : d;
    }

    @SuppressWarnings("unchecked")
    public Set<String> getStringSet(String k, Set<String> d) {
        Object v = store.get(k);
        return v instanceof Set ? new HashSet<>((Set<String>) v) : new HashSet<>(d);
    }

    public Batch edit() {
        return new Batch() {
            private final Map<String, Object> pending = new HashMap<>();
            private final Set<String> removed = new HashSet<>();

            public Batch putString(String k, String v) { pending.put(k, v); return this; }

            public Batch putInt(String k, int v) { pending.put(k, v); return this; }

            public Batch putBoolean(String k, boolean v) { pending.put(k, v); return this; }

            public Batch putStringSet(String k, Set<String> v) {
                pending.put(k, new HashSet<>(v));
                return this;
            }

            public Batch remove(String k) { removed.add(k); return this; }

            public void apply() {
                for (String k : removed) store.remove(k);
                store.putAll(pending);
            }
        };
    }
}
