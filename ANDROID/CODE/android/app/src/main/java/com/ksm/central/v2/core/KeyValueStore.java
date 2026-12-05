package com.ksm.central.v2.core;

/** Tiny string store the settings sit on. Android uses SharedPreferences; the unit tests use a map. */
public interface KeyValueStore {
    /** The stored text, or null when nothing is stored. */
    String get(String key);

    void put(String key, String value);

    void remove(String key);
}
