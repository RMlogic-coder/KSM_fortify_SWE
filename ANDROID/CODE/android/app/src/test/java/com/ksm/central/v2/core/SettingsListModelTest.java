package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

/** Phase A13.2: the grouping and filter of the Settings screen. */
public class SettingsListModelTest {
    private static List<SettingsListModel.Row> rows(String f) {
        return SettingsListModel.build(SettingDefs.visibleOnPhone(), SettingDefs.GROUPS, f);
    }

    @Test
    public void everyPhoneSettingAppearsOnceUnderItsGroupHeader() {
        List<SettingsListModel.Row> all = rows("");
        int settings = 0;
        String group = null;
        for (SettingsListModel.Row r : all) {
            if (r.isHeader()) {
                group = r.group.id;
            } else {
                settings++;
                assertEquals(group, r.def.group);
            }
        }
        assertEquals(SettingDefs.visibleOnPhone().size(), settings);
        assertTrue(all.get(0).isHeader());
    }

    @Test
    public void theFilterMatchesLabelKeyHelpAndGroupAndDropsEmptyGroups() {
        List<SettingsListModel.Row> r = rows("  groq_api_key ");
        assertEquals(2, r.size());
        assertTrue(r.get(0).isHeader());
        assertEquals("GROQ_API_KEY", r.get(1).def.key);
        assertEquals(r.size(), rows("GROQ_API_KEY").size());
        assertTrue(rows("zzzz-no-such").isEmpty());
        for (SettingsListModel.Row x : rows("gemini")) {
            assertFalse(x.def == null && x.group == null);
        }
    }

    @Test
    public void storageLine() {
        assertEquals("Saved on this phone only; keys are encrypted with the Android Keystore. 1 value saved.", SettingsListModel.storageLine(1, ""));
        assertTrue(SettingsListModel.storageLine(3, "A key could not be read.").endsWith("\nA key could not be read."));
        assertTrue(SettingsListModel.storageLine(0, null).contains("0 values saved."));
    }
}
