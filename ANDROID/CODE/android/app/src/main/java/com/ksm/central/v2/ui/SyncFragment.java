package com.ksm.central.v2.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.ksm.central.v2.KsmApp;
import com.ksm.central.v2.R;
import com.ksm.central.v2.cloud.AuthManager;
import com.ksm.central.v2.cloud.CloudClient;
import com.ksm.central.v2.cloud.ConnectionTest;
import com.ksm.central.v2.core.FirebaseConfig;
import com.ksm.central.v2.core.OwnerRules;

import java.util.List;

/** Phases A2 and A19: MOBILE SYNC panel (state, last sync, SYNC NOW, EXPORT CLOUD DATA, event log), Firebase status, sign-in, connection test. */
public class SyncFragment extends Fragment implements CloudClient.Listener {
    private static final java.util.Set<String> SYNC_TAGS = new java.util.HashSet<>(java.util.Arrays.asList(
            "Sync", "Queue", "CloudStore", "Cloud", "Chat", "ChatSync", "Record", "RecordSync", "Config", "Settings"));

    private CloudClient cloud;
    private AuthManager auth;
    private TextView config;
    private TextView user;
    private TextView link;
    private TextView result;
    private TextView stateView;
    private TextView lastView;
    private TextView msgView;
    private TextView eventsView;
    private Button exportBtn;
    private String pendingExport = "";
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 3000);
        }
    };
    private final androidx.activity.result.ActivityResultLauncher<String> exportSaver =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
                    new androidx.activity.result.ActivityResultCallback<android.net.Uri>() {
                        @Override
                        public void onActivityResult(android.net.Uri uri) {
                            if (uri == null) {
                                setMsg("Export cancelled.");
                                return;
                            }
                            try (java.io.OutputStream out = requireContext().getContentResolver().openOutputStream(uri)) {
                                out.write(pendingExport.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                setMsg("Export saved. API keys are not in it.");
                            } catch (Exception e) {
                                setMsg("Could not save the export: " + e.getMessage());
                            } finally {
                                pendingExport = "";
                            }
                        }
                    });

    private void setMsg(String t) {
        if (msgView != null) {
            msgView.setText(t);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(R.layout.fragment_sync, container, false);
        KsmApp app = KsmApp.get();
        cloud = app.cloud;
        auth = app.auth;
        config = v.findViewById(R.id.syncConfig);
        user = v.findViewById(R.id.syncUser);
        link = v.findViewById(R.id.syncLink);
        result = v.findViewById(R.id.syncResult);
        Button signIn = v.findViewById(R.id.syncSignIn);
        Button signOut = v.findViewById(R.id.syncSignOut);
        Button test = v.findViewById(R.id.syncTest);
        stateView = v.findViewById(R.id.syncState);
        lastView = v.findViewById(R.id.syncLast);
        msgView = v.findViewById(R.id.syncMsg);
        eventsView = v.findViewById(R.id.syncEvents);
        exportBtn = v.findViewById(R.id.syncExport);
        final Button now = v.findViewById(R.id.syncNow);
        now.setOnClickListener(view -> {
            if (app.syncSummary().state.equals("off")) {
                setMsg("Nothing to send: every online copy switch is off (or the phone is not signed in).");
                return;
            }
            setMsg("Starting sync...");
            app.syncNow();
            ui.postDelayed(this::refresh, 1500);
        });
        exportBtn.setOnClickListener(view -> {
            exportBtn.setEnabled(false);
            setMsg("Reading everything kept online...");
            app.exportCloudData(r -> {
                exportBtn.setEnabled(true);
                if (!r.ok) {
                    setMsg("Export failed: " + r.error);
                    return;
                }
                pendingExport = r.text;
                setMsg("Read " + r.counts + ". Choose where to save the file.");
                exportSaver.launch(r.fileName);
            });
        });

        signIn.setOnClickListener(view -> {
            result.setText("Signing in\u2026");
            auth.signIn((ok, message) -> {
                result.setText((ok ? "\u2713 " : "\u2717 ") + message);
                refresh();
            });
        });
        signOut.setOnClickListener(view -> {
            auth.signOut();
            result.setText("Signed out.");
            refresh();
        });
        test.setOnClickListener(view -> ConnectionTest.run(cloud, auth, text -> {
            result.setText(text);
            refresh();
        }));
        return v;
    }

    @Override
    public void onStart() {
        super.onStart();
        cloud.addListener(this);
        refresh();
        ui.postDelayed(tick, 3000);
    }

    @Override
    public void onStop() {
        cloud.removeListener(this);
        ui.removeCallbacks(tick);
        super.onStop();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden) {
            refresh();
        }
    }

    @Override
    public void onCloudChanged() {
        refresh();
    }

    private void refresh() {
        if (config == null || getView() == null) {
            return;
        }
        com.ksm.central.v2.core.SyncSummary sum = KsmApp.get().syncSummary();
        String dot = sum.state.equals("synced") ? "\u25CF " : sum.state.equals("off") ? "\u25CB " : "\u25D0 ";
        stateView.setText(dot + sum.label + (sum.error.isEmpty() ? "" : "\n" + sum.error));
        lastView.setText(sum.lastSyncLine());
        StringBuilder ev = new StringBuilder();
        java.util.List<com.ksm.central.v2.util.KLog.Entry> all = com.ksm.central.v2.util.KLog.snapshot();
        int shown = 0;
        for (int i = all.size() - 1; i >= 0 && shown < 40; i--) {
            com.ksm.central.v2.util.KLog.Entry e = all.get(i);
            if (SYNC_TAGS.contains(e.tag)) {
                ev.insert(0, e.format() + "\n");
                shown++;
            }
        }
        eventsView.setText(shown == 0 ? "(no sync events yet)" : ev.toString().trim());
        FirebaseConfig cfg = FirebaseConfig.from(KsmApp.get().settings);
        List<String> missing = cfg.missingAppValues();
        if (missing.isEmpty()) {
            config.setText("Firebase values: complete\nProject: " + cfg.projectId);
        } else {
            config.setText("Firebase values: missing " + String.join(", ", missing)
                    + "\nUse \"Import google-services.json\" at the top of Settings.");
        }
        if (auth.isSignedIn()) {
            String uid = auth.uid();
            user.setText("Signed in: " + auth.email() + "\nUser id: " + uid + "\n"
                    + (OwnerRules.isOwner(uid) ? "This is the owner the database rules trust."
                    : "NOT the owner the database rules trust."));
        } else {
            List<String> need = cfg.missingSignIn();
            user.setText("Not signed in." + (need.isEmpty() ? "" : "\nEnter in Settings: " + String.join(", ", need) + "."));
        }
        link.setText(cloud.isReady()
                ? (cloud.isConnected() ? "Connection: online" : "Connection: not connected")
                : "Connection: Firebase not started");
    }
}
