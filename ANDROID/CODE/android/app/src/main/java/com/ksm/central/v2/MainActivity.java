package com.ksm.central.v2;

import android.os.Bundle;
import android.view.MenuItem;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.ksm.central.v2.core.SettingDefs;
import com.ksm.central.v2.ui.DebugFragment;
import com.ksm.central.v2.ui.MatrixFragment;
import com.ksm.central.v2.ui.PlaceholderFragment;
import com.ksm.central.v2.ui.SettingsFragment;
import com.ksm.central.v2.ui.SyncFragment;
import com.ksm.central.v2.util.KLog;
import com.ksm.central.v2.util.Themes;

/** One activity, one fragment per screen (shown or hidden), bottom navigation for the five main tabs. */
public class MainActivity extends AppCompatActivity {
    public static final String TAB_MATRIX = "matrix";
    public static final String TAB_CHAT = "chat";
    public static final String TAB_STRATEGY = "strategy";
    public static final String TAB_SCAN = "scan";
    public static final String TAB_SYNC = "sync";
    public static final String TAB_PROMPTS = "prompts";
    public static final String TAB_SETTINGS = "settings";
    public static final String TAB_DEBUG = "debug";
    private static final String[] ALL_TABS = {TAB_MATRIX, TAB_CHAT, TAB_STRATEGY, TAB_SCAN, TAB_SYNC,
            TAB_PROMPTS, TAB_SETTINGS, TAB_DEBUG};

    private KsmApp app;
    private MaterialToolbar toolbar;
    private BottomNavigationView bottom;
    private String current = TAB_MATRIX;
    private String lastMain = TAB_MATRIX;
    private boolean updatingNav = false;
    private android.widget.TextView topClock;
    private android.widget.TextView topChip;
    private android.widget.TextView banner;
    private final android.os.Handler topHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private int topTicks = 0;
    private final Runnable topTick = new Runnable() {
        @Override
        public void run() {
            refreshTop(topTicks++ % 3 == 0);
            topHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        app = KsmApp.get();
        setTheme(Themes.styleFor(app.settings.get(SettingDefs.THEME)));
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        toolbar = findViewById(R.id.toolbar);
        bottom = findViewById(R.id.bottomNav);
        topClock = findViewById(R.id.topClock);
        topChip = findViewById(R.id.topChip);
        banner = findViewById(R.id.banner);
        topChip.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                showTab(TAB_SYNC);
            }
        });
        banner.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                showTab(TAB_SETTINGS);
            }
        });

        toolbar.inflateMenu(R.menu.top_menu);
        toolbar.setOnMenuItemClickListener(new MaterialToolbar.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                int id = item.getItemId();
                if (id == R.id.action_theme) {
                    showThemePicker();
                } else if (id == R.id.action_settings) {
                    showTab(TAB_SETTINGS);
                } else if (id == R.id.action_debug) {
                    showTab(TAB_DEBUG);
                } else if (id == R.id.action_prompts) {
                    showTab(TAB_PROMPTS);
                }
                return true;
            }
        });
        toolbar.setNavigationOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                showTab(lastMain);
            }
        });

        if (savedInstanceState != null) {
            current = savedInstanceState.getString("tab", TAB_MATRIX);
            lastMain = savedInstanceState.getString("lastMain", TAB_MATRIX);
        }
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction ft = fm.beginTransaction();
        for (String tag : ALL_TABS) {
            if (fm.findFragmentByTag(tag) == null) {
                ft.add(R.id.container, create(tag), tag);
            }
        }
        ft.commitNow();

        bottom.setOnItemSelectedListener(new BottomNavigationView.OnItemSelectedListener() {
            @Override
            public boolean onNavigationItemSelected(@NonNull MenuItem item) {
                if (updatingNav) {
                    return true;
                }
                int id = item.getItemId();
                if (id == R.id.nav_matrix) {
                    showTab(TAB_MATRIX);
                } else if (id == R.id.nav_chat) {
                    showTab(TAB_CHAT);
                } else if (id == R.id.nav_strategy) {
                    showTab(TAB_STRATEGY);
                } else if (id == R.id.nav_scan) {
                    showTab(TAB_SCAN);
                } else if (id == R.id.nav_sync) {
                    showTab(TAB_SYNC);
                }
                return true;
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!isMainTab(current)) {
                    showTab(lastMain);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        handleShare(getIntent());
        showTab(current);
    }

    @Override
    protected void onStart() {
        super.onStart();
        topTicks = 0;
        topHandler.post(topTick);
    }

    @Override
    protected void onStop() {
        topHandler.removeCallbacks(topTick);
        super.onStop();
    }

    /** A19: the clock every second; the online-copy chip and the notices banner every third second. */
    private void refreshTop(boolean full) {
        topClock.setText(new java.text.SimpleDateFormat("EEE d MMM  HH:mm:ss", java.util.Locale.getDefault()).format(new java.util.Date()));
        if (!full) {
            return;
        }
        com.ksm.central.v2.core.SyncSummary sum = app.syncSummary();
        topChip.setText(sum.label);
        topChip.setAlpha(sum.state.equals("synced") ? 1f : sum.state.equals("off") ? 0.5f : 0.85f);
        String text = "";
        if (app.sharedSettings != null) {
            int n = app.sharedSettings.notices().size();
            if (n > 0) {
                text = n + " setting change(s) of yours lost to another device. Tap to review in Settings.";
            }
        }
        if (text.isEmpty() && sum.state.equals("offline") && !sum.error.isEmpty()) {
            text = sum.error;
        }
        banner.setText(text);
        banner.setVisibility(text.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (handleShare(intent)) {
            showTab(app.pendingChatText != null ? TAB_CHAT : TAB_SCAN);
        }
    }

    /** An image shared to the app (A12): park it for the SCREEN SCAN tab and open that tab. */
    private boolean handleShare(android.content.Intent intent) {
        if (intent != null && android.content.Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
            CharSequence t = intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT);
            intent.setAction(null);
            if (t == null || t.length() == 0) {
                return false;
            }
            app.pendingChatText = t.length() > 20000 ? t.subSequence(0, 20000).toString() : t.toString();   // text shared to the app goes to the chat box (A20)
            current = TAB_CHAT;
            return true;
        }
        if (intent == null || !android.content.Intent.ACTION_SEND.equals(intent.getAction())
                || intent.getType() == null || !intent.getType().startsWith("image/")) {
            return false;
        }
        android.net.Uri u = intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM);
        if (u == null) {
            return false;
        }
        app.pendingScanUri = u;
        current = TAB_SCAN;
        intent.setAction(null);   // a rotation must not take the same share twice
        return true;
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("tab", current);
        out.putString("lastMain", lastMain);
    }

    private Fragment create(String tag) {
        switch (tag) {
            case TAB_MATRIX:
                return new MatrixFragment();
            case TAB_CHAT:
                return new com.ksm.central.v2.ui.ChatFragment();
            case TAB_STRATEGY:
                return new com.ksm.central.v2.ui.StrategyFragment();
            case TAB_SCAN:
                return new com.ksm.central.v2.ui.ScanFragment();
            case TAB_SYNC:
                return new SyncFragment();
            case TAB_PROMPTS:
                return new com.ksm.central.v2.ui.PromptsFragment();
            case TAB_SETTINGS:
                return new SettingsFragment();
            default:
                return new DebugFragment();
        }
    }

    private static boolean isMainTab(String tag) {
        return TAB_MATRIX.equals(tag) || TAB_CHAT.equals(tag) || TAB_STRATEGY.equals(tag)
                || TAB_SCAN.equals(tag) || TAB_SYNC.equals(tag);
    }

    private void showTab(String tag) {
        current = tag;
        if (isMainTab(tag)) {
            lastMain = tag;
        }
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction ft = fm.beginTransaction();
        for (String t : ALL_TABS) {
            Fragment f = fm.findFragmentByTag(t);
            if (f == null) {
                continue;
            }
            if (t.equals(tag)) {
                ft.show(f);
            } else {
                ft.hide(f);
            }
        }
        ft.commitNowAllowingStateLoss();

        updatingNav = true;
        int navId = tag.equals(TAB_CHAT) ? R.id.nav_chat : tag.equals(TAB_STRATEGY) ? R.id.nav_strategy
                : tag.equals(TAB_SCAN) ? R.id.nav_scan : tag.equals(TAB_SYNC) ? R.id.nav_sync : R.id.nav_matrix;
        if (isMainTab(tag)) {
            bottom.setSelectedItemId(navId);
        }
        updatingNav = false;

        if (isMainTab(tag)) {
            toolbar.setNavigationIcon(null);
            toolbar.setSubtitle(null);
        } else {
            toolbar.setNavigationIcon(R.drawable.ic_back);
            toolbar.setSubtitle(tag.equals(TAB_SETTINGS) ? getString(R.string.title_settings)
                    : tag.equals(TAB_DEBUG) ? getString(R.string.title_debug) : getString(R.string.tab_prompts));
        }
    }

    private void showThemePicker() {
        int checked = Themes.indexOf(app.settings.get(SettingDefs.THEME));
        new AlertDialog.Builder(this)
                .setTitle(R.string.menu_theme)
                .setSingleChoiceItems(Themes.LABELS, checked, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        dialog.dismiss();
                        app.settings.set(SettingDefs.THEME, Themes.NAMES[which]);
                        KLog.i("Theme", "Theme set to " + Themes.NAMES[which]);
                        recreate();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
