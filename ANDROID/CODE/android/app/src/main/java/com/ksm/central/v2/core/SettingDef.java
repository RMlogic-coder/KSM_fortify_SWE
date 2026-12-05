package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * One setting: the Java twin of the desktop's {@code SettingDef} in settings_store.py. Immutable.
 * Extra flags (not in Python): {@code desktopOnly} = configures desktop machinery, not shown on the phone;
 * {@code androidOnly} = exists only here (the Firebase sign-in values).
 */
public final class SettingDef {
    public static final String KIND_TEXT = "text";
    public static final String KIND_SECRET = "secret";
    public static final String KIND_BOOL = "bool";
    public static final String KIND_INT = "int";
    public static final String KIND_FLOAT = "float";
    public static final String KIND_CHOICE = "choice";
    public static final String KIND_URL = "url";
    public static final String KIND_PATH = "path";

    public static final String SCOPE_COMMON = "common";
    public static final String SCOPE_PER_DEVICE = "per_device";
    public static final String SCOPE_LOCAL = "local_only";
    public static final String SCOPE_SECRET = "secret";

    public final String key;
    public final String label;
    public final String group;
    public final String kind;
    public final String defaultValue;
    public final String help;
    public final boolean restart;
    public final List<String> choices;
    public final Double minimum;
    public final Double maximum;
    public final String link;
    public final String service;
    public final String placeholder;
    public final String scope;
    public final boolean hidden;
    public final boolean desktopOnly;
    public final boolean androidOnly;

    private SettingDef(Builder b) {
        this.key = b.key;
        this.label = b.label;
        this.group = b.group;
        this.kind = b.kind;
        this.defaultValue = b.defaultValue;
        this.help = b.help;
        this.restart = b.restart;
        this.choices = Collections.unmodifiableList(new ArrayList<>(b.choices));
        this.minimum = b.minimum;
        this.maximum = b.maximum;
        this.link = b.link;
        this.service = b.service;
        this.placeholder = b.placeholder;
        this.scope = b.scope;
        this.hidden = b.hidden;
        this.desktopOnly = b.desktopOnly;
        this.androidOnly = b.androidOnly;
    }

    public boolean isSecret() {
        return KIND_SECRET.equals(kind);
    }

    /** True when this setting is listed in the phone's Settings screen. */
    public boolean visibleOnPhone() {
        return !hidden && !desktopOnly;
    }

    public static Builder of(String key, String label, String group) {
        return new Builder(key, label, group);
    }

    public static final class Builder {
        private final String key;
        private final String label;
        private final String group;
        private String kind = KIND_TEXT;
        private String defaultValue = "";
        private String help = "";
        private boolean restart = false;
        private List<String> choices = new ArrayList<>();
        private Double minimum = null;
        private Double maximum = null;
        private String link = "";
        private String service = "";
        private String placeholder = "";
        private String scope = "";
        private boolean hidden = false;
        private boolean desktopOnly = false;
        private boolean androidOnly = false;

        private Builder(String key, String label, String group) {
            this.key = key;
            this.label = label;
            this.group = group;
        }

        public Builder kind(String v) {
            kind = v;
            return this;
        }

        public Builder defaultValue(String v) {
            defaultValue = v;
            return this;
        }

        public Builder help(String v) {
            help = v;
            return this;
        }

        public Builder restart(boolean v) {
            restart = v;
            return this;
        }

        public Builder choices(String... v) {
            choices = new ArrayList<>(Arrays.asList(v));
            return this;
        }

        public Builder minimum(double v) {
            minimum = v;
            return this;
        }

        public Builder maximum(double v) {
            maximum = v;
            return this;
        }

        public Builder link(String v) {
            link = v;
            return this;
        }

        public Builder service(String v) {
            service = v;
            return this;
        }

        public Builder placeholder(String v) {
            placeholder = v;
            return this;
        }

        public Builder scope(String v) {
            scope = v;
            return this;
        }

        public Builder hidden(boolean v) {
            hidden = v;
            return this;
        }

        public Builder desktopOnly(boolean v) {
            desktopOnly = v;
            return this;
        }

        public Builder androidOnly(boolean v) {
            androidOnly = v;
            return this;
        }

        public SettingDef build() {
            return new SettingDef(this);
        }
    }
}
