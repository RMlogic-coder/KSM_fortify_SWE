package com.ksm.central.v2.util;

import com.ksm.central.v2.R;

/** The four themes of the desktop (THEME setting values: scifi, saffron, slate, forest). */
public final class Themes {
    public static final String[] NAMES = {"scifi", "saffron", "slate", "forest"};
    public static final String[] LABELS = {"Sci-Fi", "Saffron", "Slate", "Forest"};

    private Themes() {
    }

    public static int styleFor(String name) {
        if ("saffron".equals(name)) {
            return R.style.Theme_KSM_Saffron;
        }
        if ("slate".equals(name)) {
            return R.style.Theme_KSM_Slate;
        }
        if ("forest".equals(name)) {
            return R.style.Theme_KSM_Forest;
        }
        return R.style.Theme_KSM_SciFi;
    }

    public static int indexOf(String name) {
        for (int i = 0; i < NAMES.length; i++) {
            if (NAMES[i].equals(name)) {
                return i;
            }
        }
        return 0;
    }
}
