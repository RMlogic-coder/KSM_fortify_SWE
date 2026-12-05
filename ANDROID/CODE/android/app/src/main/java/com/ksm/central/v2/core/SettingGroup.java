package com.ksm.central.v2.core;

/** One heading of the Settings screen (same ids and titles as the desktop's GROUPS). */
public final class SettingGroup {
    public final String id;
    public final String title;
    public final String description;

    public SettingGroup(String id, String title, String description) {
        this.id = id;
        this.title = title;
        this.description = description;
    }
}
