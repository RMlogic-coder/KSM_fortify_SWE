package com.ksm.central.v2.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.ksm.central.v2.R;
import com.ksm.central.v2.core.LogLevel;
import com.ksm.central.v2.util.KLog;

import java.util.List;

/** Phases A1 and A19: live log with the level filter, Clear view, Auto-scroll, the log file name and Share log (keys scrubbed). */
public class DebugFragment extends Fragment implements KLog.Listener {
    private TextView text;
    private ScrollView scroll;
    private Spinner level;
    private android.widget.CheckBox follow;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(R.layout.fragment_debug, container, false);
        text = v.findViewById(R.id.debugText);
        scroll = v.findViewById(R.id.debugScroll);
        level = v.findViewById(R.id.debugLevel);
        Button clear = v.findViewById(R.id.debugClear);
        follow = v.findViewById(R.id.debugFollow);
        java.io.File lf = KLog.getLogFile();
        ((TextView) v.findViewById(R.id.debugFile)).setText("Log file: " + (lf == null ? "(none)" : lf.getName()));
        v.findViewById(R.id.debugShare).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                shareLog();
            }
        });
        v.findViewById(R.id.debugPrompt).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showPrompt();
            }
        });
        level.setAdapter(new ArrayAdapter<>(requireContext(), android.R.layout.simple_spinner_dropdown_item,
                new String[]{"All", "Info+", "Warnings+", "Errors"}));
        level.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                refresh();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                KLog.clearBuffer();
            }
        });
        return v;
    }

    /** A19: the visible log lines as text through the share sheet (already scrubbed; capped so the sheet never fails). */
    private void shareLog() {
        StringBuilder sb = new StringBuilder();
        for (KLog.Entry e : KLog.snapshot()) {
            sb.append(e.format()).append('\n');
        }
        String out = sb.toString();
        if (out.length() > 200_000) {
            out = out.substring(out.length() - 200_000);
        }
        out = KLog.redact(out);                                   // keys never leave the phone, not even through Share
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(android.content.Intent.EXTRA_SUBJECT, "KSM log");
        i.putExtra(android.content.Intent.EXTRA_TEXT, out.isEmpty() ? "(empty log)" : out);
        startActivity(android.content.Intent.createChooser(i, "Share log"));
    }

    /** Phase A8: pick a role and read the prompt exactly as the phone would send it now (compare it with the desktop's Preview). */
    private void showPrompt() {
        final java.util.List<String> roles = com.ksm.central.v2.core.PromptStore.roles();
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle("Show the prompt of a role")
                .setItems(roles.toArray(new String[0]), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String role = roles.get(which);
                        String out = com.ksm.central.v2.KsmApp.get().assembledPrompt(role);
                        KLog.i("Config", "Assembled prompt requested for " + role + " (" + out.length() + " chars)");
                        text.setText(out);
                    }
                }).show();
    }

    @Override
    public void onStart() {
        super.onStart();
        KLog.addListener(this);
        refresh();
    }

    @Override
    public void onStop() {
        KLog.removeListener(this);
        super.onStop();
    }

    @Override
    public void onLogChanged() {
        refresh();
    }

    private void refresh() {
        if (text == null) {
            return;
        }
        LogLevel[] min = {LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARNING, LogLevel.ERROR};
        LogLevel floor = min[Math.max(0, Math.min(level.getSelectedItemPosition(), 3))];
        StringBuilder sb = new StringBuilder();
        List<KLog.Entry> entries = KLog.snapshot();
        for (KLog.Entry e : entries) {
            if (e.level.rank >= floor.rank) {
                sb.append(e.format()).append('\n');
            }
        }
        text.setText(sb.length() == 0 ? "(nothing to show)" : sb.toString());
        if (!follow.isChecked()) {
            return;
        }
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }
}
