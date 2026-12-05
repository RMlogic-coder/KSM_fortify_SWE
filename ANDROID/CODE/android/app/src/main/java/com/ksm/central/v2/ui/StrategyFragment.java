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
import com.ksm.central.v2.core.AuditSession;

/** Phase A11: the STRATEGY tab. Draws what {@link AuditSession} (tested in core/) holds; the session lives in {@link KsmApp}, so a running audit survives leaving the tab. */
public class StrategyFragment extends Fragment implements AuditSession.Listener {
    static final String NO_KEY = "GEMINI_API_KEY is not configured — add it in Settings to enable audits.";
    private Button run;
    private TextView display;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(R.layout.fragment_strategy, container, false);
        run = v.findViewById(R.id.auditRun);
        display = v.findViewById(R.id.auditDisplay);
        run.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                AuditSession s = KsmApp.get().audit;
                if (s == null) {
                    return;
                }
                if (s.start()) {
                    display.setText("[SYSTEM]: Reading current matrix data...");
                } else if (!s.available()) {
                    display.setText(NO_KEY);
                } else if (s.isRunning()) {
                    display.setText("An audit is already running, please wait...");
                }
            }
        });
        return v;
    }

    @Override
    public void onStart() {
        super.onStart();
        AuditSession s = KsmApp.get().audit;
        if (s != null) {
            s.addListener(this);
        }
        refresh();
    }

    @Override
    public void onStop() {
        AuditSession s = KsmApp.get().audit;
        if (s != null) {
            s.removeListener(this);
        }
        super.onStop();
    }

    @Override
    public void onAuditChanged() {
        View v = getView();
        if (v != null) {
            v.post(new Runnable() {
                @Override
                public void run() {
                    refresh();
                }
            });
        }
    }

    private void refresh() {
        if (run == null) {
            return;
        }
        AuditSession s = KsmApp.get().audit;
        if (s == null) {
            display.setText("The strategy audit is not available (prompt templates could not be loaded).");
            run.setEnabled(false);
            return;
        }
        String t = s.text();
        if (!t.isEmpty()) {
            display.setText(t.startsWith("[ERROR]") ? t : "--- AUDIT RESULT ---\n\n" + t);
        } else if (!s.available()) {
            display.setText(NO_KEY);
        }
        run.setEnabled(!s.isRunning() && s.available());
        run.setText(s.isRunning() ? "ANALYZING..." : "RUN FULL MATRIX AUDIT");
    }
}
