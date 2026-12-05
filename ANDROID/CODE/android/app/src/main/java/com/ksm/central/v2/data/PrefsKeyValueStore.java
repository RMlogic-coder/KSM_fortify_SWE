package com.ksm.central.v2.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.ksm.central.v2.core.KeyValueStore;

/** The settings' storage on the phone: one private SharedPreferences file. */
public final class PrefsKeyValueStore implements KeyValueStore {
    private final SharedPreferences prefs;

    public PrefsKeyValueStore(Context context, String fileName) {
        this.prefs = context.getSharedPreferences(fileName, Context.MODE_PRIVATE);
    }

    @Override
    public String get(String key) {
        return prefs.getString(key, null);
    }

    @Override
    public void put(String key, String value) {
        // commit() (not apply()) so a save is on disk before the app can be closed
        prefs.edit().putString(key, value).commit();
    }

    @Override
    public void remove(String key) {
        prefs.edit().remove(key).commit();
    }
}
