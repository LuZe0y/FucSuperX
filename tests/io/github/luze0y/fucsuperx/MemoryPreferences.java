package io.github.luze0y.fucsuperx;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Transactional host fake. All values change before listeners receive any changed key. */
final class MemoryPreferences implements SharedPreferences {
    private final Map<String, Object> values = new LinkedHashMap<>();
    private final Set<OnSharedPreferenceChangeListener> listeners = new LinkedHashSet<>();
    int notificationOrder;
    boolean commitSupported = true;
    boolean failNextCommit;

    void seed(Map<String, String> initial) {
        values.clear();
        values.putAll(initial);
        commitSupported = true;
        failNextCommit = false;
    }

    void emit(String key) {
        for (OnSharedPreferenceChangeListener listener : new ArrayList<>(listeners)) {
            listener.onSharedPreferenceChanged(this, key);
        }
    }

    @Override public Map<String, ?> getAll() { return new LinkedHashMap<>(values); }
    @Override public String getString(String key, String fallback) {
        Object value = values.get(key);
        return value == null ? fallback : (String) value;
    }
    @SuppressWarnings("unchecked")
    @Override public Set<String> getStringSet(String key, Set<String> fallback) {
        Object value = values.get(key);
        return value == null ? fallback : new HashSet<>((Set<String>) value);
    }
    @Override public int getInt(String key, int fallback) { return values.containsKey(key) ? (Integer) values.get(key) : fallback; }
    @Override public long getLong(String key, long fallback) { return values.containsKey(key) ? (Long) values.get(key) : fallback; }
    @Override public float getFloat(String key, float fallback) { return values.containsKey(key) ? (Float) values.get(key) : fallback; }
    @Override public boolean getBoolean(String key, boolean fallback) { return values.containsKey(key) ? (Boolean) values.get(key) : fallback; }
    @Override public boolean contains(String key) { return values.containsKey(key); }
    @Override public Editor edit() { return new Transaction(); }
    @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { listeners.add(listener); }
    @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { listeners.remove(listener); }

    private final class Transaction implements Editor {
        private final Map<String, Object> updates = new LinkedHashMap<>();
        private final Set<String> removals = new LinkedHashSet<>();
        private boolean clear;

        private Editor put(String key, Object value) {
            if (value == null) return remove(key);
            removals.remove(key);
            updates.put(key, value);
            return this;
        }

        @Override public Editor putString(String key, String value) { return put(key, value); }
        @Override public Editor putStringSet(String key, Set<String> value) { return put(key, value == null ? null : new HashSet<>(value)); }
        @Override public Editor putInt(String key, int value) { return put(key, value); }
        @Override public Editor putLong(String key, long value) { return put(key, value); }
        @Override public Editor putFloat(String key, float value) { return put(key, value); }
        @Override public Editor putBoolean(String key, boolean value) { return put(key, value); }
        @Override public Editor remove(String key) { updates.remove(key); removals.add(key); return this; }
        @Override public Editor clear() { clear = true; return this; }

        @Override public boolean commit() {
            if (!commitSupported) throw new UnsupportedOperationException("Remote service supports apply only");
            if (failNextCommit) { failNextCommit = false; return false; }
            apply();
            return true;
        }

        @Override public void apply() {
            Map<String, Object> before = new HashMap<>(values);
            if (clear) values.clear();
            for (String key : removals) values.remove(key);
            values.putAll(updates);
            Set<String> possible = new LinkedHashSet<>(before.keySet());
            possible.addAll(values.keySet());
            List<String> changed = new ArrayList<>();
            for (String key : possible) {
                if (!Objects.equals(before.get(key), values.get(key))) changed.add(key);
            }
            Collections.sort(changed);
            if (notificationOrder == 1) Collections.reverse(changed);
            if (notificationOrder == 2) Collections.shuffle(changed, new java.util.Random(4325));
            for (String key : changed) emit(key);
        }
    }
}
