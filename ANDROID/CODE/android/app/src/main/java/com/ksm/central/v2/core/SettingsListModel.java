package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The rows of the Settings screen (A13.2): settings grouped under their group headers in group order, narrowed by the filter box (label, key, help, group title). Empty groups are left out. */
public final class SettingsListModel {
    /** A group header (def == null) or one setting. */
    public static final class Row {
        public final SettingGroup group;
        public final SettingDef def;

        Row(SettingGroup group, SettingDef def) {
            this.group = group;
            this.def = def;
        }

        public boolean isHeader() {
            return def == null;
        }
    }

    private SettingsListModel() {
    }

    public static List<Row> build(List<SettingDef> defs, List<SettingGroup> groups, String filter) {
        String f = filter == null ? "" : PyValue.strip(filter).toLowerCase(Locale.ROOT);
        List<Row> rows = new ArrayList<>();
        for (SettingGroup g : groups) {
            List<Row> mine = new ArrayList<>();
            for (SettingDef d : defs) {
                if (d.group.equals(g.id) && matches(d, g, f)) {
                    mine.add(new Row(null, d));
                }
            }
            if (!mine.isEmpty()) {
                rows.add(new Row(g, null));
                rows.addAll(mine);
            }
        }
        return rows;
    }

    private static boolean matches(SettingDef d, SettingGroup g, String f) {
        if (f.isEmpty()) {
            return true;
        }
        return d.label.toLowerCase(Locale.ROOT).contains(f) || d.key.toLowerCase(Locale.ROOT).contains(f)
                || d.help.toLowerCase(Locale.ROOT).contains(f) || g.title.toLowerCase(Locale.ROOT).contains(f);
    }

    /** The one-line storage statement: how many values are saved here, and a warning when a secret could not be read. */
    public static String storageLine(int savedCount, String problem) {
        String base = "Saved on this phone only; keys are encrypted with the Android Keystore. " + savedCount + " value"
                + (savedCount == 1 ? "" : "s") + " saved.";
        return problem == null || problem.isEmpty() ? base : base + "\n" + problem;
    }
}
