package com.ksm.central.v2.ui;

import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ksm.central.v2.BuildConfig;
import com.ksm.central.v2.KsmApp;
import com.ksm.central.v2.R;
import com.ksm.central.v2.core.GoogleServicesImport;
import com.ksm.central.v2.core.SettingDef;
import com.ksm.central.v2.core.ServiceTests;
import com.ksm.central.v2.core.SettingDefs;
import com.ksm.central.v2.core.SettingsListModel;
import com.ksm.central.v2.core.SettingsPorter;
import com.ksm.central.v2.core.SettingsRepository;
import com.ksm.central.v2.core.Validation;
import com.ksm.central.v2.util.KLog;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import java.util.List;

/**
 * Phases A1 and A13.2: every setting shown on the phone under group headers, a filter box, an edit dialog (secrets: replace, reveal, delete),
 * Test buttons for Groq, Gemini and Firebase, the restart notice, the local history and the storage line. Import and backup of whole files: A14, A15.
 */
public class SettingsFragment extends Fragment implements SettingsRepository.Listener {
    private SettingsRepository repo;
    private Adapter adapter;
    private TextView note;
    private TextView restartNotice;
    private TextView conflictNotice;
    private TextView testResult;
    private EditText filter;
    private boolean restartNeeded;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable pollTests = new Runnable() {
        @Override
        public void run() {
            if (showTests()) {
                ui.postDelayed(this, 500);
            }
        }
    };

    private final ActivityResultLauncher<String[]> googleServicesPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), new androidx.activity.result.ActivityResultCallback<Uri>() {
                @Override
                public void onActivityResult(Uri uri) {
                    importGoogleServices(uri);
                }
            });

    private EditText envBox;
    private final ActivityResultLauncher<String[]> envPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), new androidx.activity.result.ActivityResultCallback<Uri>() {
                @Override
                public void onActivityResult(Uri uri) {
                    String text = readText(uri);
                    if (text != null && envBox != null) {
                        envBox.setText(text);
                    }
                }
            });
    private final ActivityResultLauncher<String[]> restorePicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), new androidx.activity.result.ActivityResultCallback<Uri>() {
                @Override
                public void onActivityResult(Uri uri) {
                    String text = readText(uri);
                    if (text != null) {
                        runPorter(text, false, true);
                    }
                }
            });
    private final ActivityResultLauncher<String> backupSaver =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), new androidx.activity.result.ActivityResultCallback<Uri>() {
                @Override
                public void onActivityResult(Uri uri) {
                    if (uri == null) {
                        return;
                    }
                    try (java.io.OutputStream out = requireContext().getContentResolver().openOutputStream(uri)) {
                        out.write(porter().exportJson().getBytes(StandardCharsets.UTF_8));
                        toast("Backup saved. API keys are not in it.");
                    } catch (Exception e) {
                        toast("Could not save the backup: " + e.getMessage());
                    }
                }
            });

    private SettingsPorter porter() {
        return new SettingsPorter(repo, java.time.Clock.systemDefaultZone());
    }

    private String readText(Uri uri) {
        if (uri == null) {
            return null;
        }
        try (InputStream in = requireContext().getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            toast("Could not read that file: " + e.getMessage());
            return null;
        }
    }

    /** Runs an .env import or a restore and shows the same report as the desktop (imported, skipped, problems). */
    private void runPorter(String text, boolean replace, boolean restore) {
        String msg;
        try {
            SettingsPorter.Report r = restore ? porter().importJson(text, true) : porter().importEnvText(text, replace);
            if (!r.restart.isEmpty()) {
                restartNeeded = true;
            }
            msg = r.imported.size() + " imported, " + r.skipped.size() + " skipped (already saved)" + ", " + r.problems.size() + " problems."
                    + (r.problems.isEmpty() ? "" : "\n" + android.text.TextUtils.join("\n", r.problems));
            adapter.rebuild();
            drawNote();
        } catch (SettingsPorter.PorterException e) {
            msg = e.getMessage();
        }
        track(new AlertDialog.Builder(requireContext()).setTitle(restore ? "Restore" : "Import .env").setMessage(msg).setPositiveButton("Close", null).show());
    }

    private void showEnvDialog() {
        LinearLayout box = new LinearLayout(requireContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(40, 10, 40, 0);
        envBox = new EditText(requireContext());
        envBox.setHint("Paste the lines of your .env here");
        envBox.setMinLines(5);
        envBox.setGravity(android.view.Gravity.TOP);
        final android.widget.CheckBox replace = new android.widget.CheckBox(requireContext());
        replace.setText("Replace values I already saved");
        Button choose = new Button(requireContext());
        choose.setText("Choose a file instead");
        choose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                envPicker.launch(new String[]{"*/*"});
            }
        });
        box.addView(envBox);
        box.addView(replace);
        box.addView(choose);
        track(new AlertDialog.Builder(requireContext()).setTitle("Import .env").setView(box)
                .setPositiveButton("Import", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        runPorter(envBox.getText().toString(), replace.isChecked(), false);
                    }
                }).setNegativeButton("Cancel", null).show());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(R.layout.fragment_settings, container, false);
        repo = KsmApp.get().settings;
        Button importButton = v.findViewById(R.id.settingsImportFirebase);
        importButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                googleServicesPicker.launch(new String[]{"*/*"});
            }
        });
        v.findViewById(R.id.settingsImportEnv).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showEnvDialog();
            }
        });
        v.findViewById(R.id.settingsBackup).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                backupSaver.launch("ksm_settings_backup.json");
            }
        });
        v.findViewById(R.id.settingsRestore).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                restorePicker.launch(new String[]{"*/*"});
            }
        });
        note = v.findViewById(R.id.settingsNote);
        restartNotice = v.findViewById(R.id.settingsRestart);
        conflictNotice = v.findViewById(R.id.settingsNotice);
        conflictNotice.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                KsmApp.get().sharedSettings.dismissNotices();      // tap to dismiss
                drawNote();
            }
        });
        testResult = v.findViewById(R.id.settingsTestResult);
        filter = v.findViewById(R.id.settingsFilter);
        RecyclerView list = v.findViewById(R.id.settingsList);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        adapter = new Adapter();
        list.setAdapter(adapter);
        filter.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {
            }

            @Override
            public void onTextChanged(CharSequence c, int a, int b, int d) {
                adapter.rebuild();
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
            }
        });
        bindTest(v, R.id.settingsTestGroq, "groq");
        bindTest(v, R.id.settingsTestGemini, "gemini");
        bindTest(v, R.id.settingsTestFirebase, "firebase");
        v.findViewById(R.id.settingsHistory).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                List<String> h = repo.history(50);
                track(new AlertDialog.Builder(requireContext()).setTitle("Settings history (this phone)")
                        .setMessage(h.isEmpty() ? "Nothing yet." : android.text.TextUtils.join("\n", h))
                        .setPositiveButton("Close", null).show());
            }
        });
        return v;
    }

    private void bindTest(View v, int id, final String service) {
        v.findViewById(id).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                String problem = KsmApp.get().serviceTests.start(service, null);   // the saved values
                if (!problem.isEmpty()) {
                    toast(problem);
                }
                ui.removeCallbacks(pollTests);
                ui.post(pollTests);
            }
        });
    }

    /** Draws the running or last test results; true while any test still runs. */
    private boolean showTests() {
        ServiceTests t = KsmApp.get().serviceTests;
        StringBuilder sb = new StringBuilder();
        boolean running = false;
        for (String svc : ServiceTests.SERVICES) {
            if (t.isRunning(svc)) {
                running = true;
                sb.append("\u2026 ").append(svc).append(": testing\n");
            } else if (t.last(svc) != null) {
                ServiceTests.Result r = t.last(svc);
                String icon = "pass".equals(r.status) ? "\u2713 " : "warn".equals(r.status) ? "! " : "skip".equals(r.status) ? "- " : "\u2717 ";
                sb.append(icon).append(svc).append(": ").append(r.message);
                if (!r.detail.isEmpty()) {
                    sb.append("\n   ").append(r.detail);
                }
                sb.append(r.ms > 0 ? "  (" + r.ms + " ms)" : "").append('\n');
            }
        }
        testResult.setText(sb.toString().trim());
        return running;
    }

    private void drawNote() {
        int saved = 0;
        for (SettingDef d : SettingDefs.visibleOnPhone()) {
            if (repo.hasStored(d.key)) {
                saved++;
            }
        }
        note.setText(SettingsListModel.storageLine(saved, repo.problem()));
        restartNotice.setVisibility(restartNeeded ? View.VISIBLE : View.GONE);
        String notes = KsmApp.get().sharedSettings == null ? "" : KsmApp.get().sharedSettings.noticeText();
        conflictNotice.setText(notes.isEmpty() ? "" : notes + "\n(tap to dismiss)");
        conflictNotice.setVisibility(notes.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    public void onStart() {
        super.onStart();
        repo.addListener(this);
        adapter.rebuild();
        drawNote();
        if (showTests()) {
            ui.post(pollTests);
        }
    }

    private final java.util.List<AlertDialog> openDialogs = new java.util.ArrayList<>();

    /** A rotation or leaving the screen must close open dialogs, or Android logs a leaked window. */
    private AlertDialog track(AlertDialog d) {
        openDialogs.add(d);
        return d;
    }

    @Override
    public void onDestroyView() {
        for (AlertDialog d : openDialogs) {
            if (d.isShowing()) {
                d.dismiss();
            }
        }
        openDialogs.clear();
        super.onDestroyView();
    }

    @Override
    public void onStop() {
        ui.removeCallbacks(pollTests);
        repo.removeListener(this);
        super.onStop();
    }

    @Override
    public void onSettingsChanged(final List<String> keys) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    for (String k : keys) {
                        SettingDef d = SettingDefs.find(k);
                        if (d != null && d.restart && !"firebase".equals(d.service)) {
                            restartNeeded = true;
                        }
                    }
                    adapter.rebuild();
                    drawNote();
                }
            });
        }
    }

    private void edit(final SettingDef d) {
        final SettingsRepository.Entry e = repo.resolve(d.key);
        AlertDialog.Builder b = new AlertDialog.Builder(requireContext());
        b.setTitle(d.label);

        if (SettingDef.KIND_BOOL.equals(d.kind) || SettingDef.KIND_CHOICE.equals(d.kind)) {
            final String[] options = SettingDef.KIND_BOOL.equals(d.kind)
                    ? new String[]{"true", "false"} : d.choices.toArray(new String[0]);
            int checked = 0;
            for (int i = 0; i < options.length; i++) {
                if (options[i].equalsIgnoreCase(e.value)) {
                    checked = i;
                }
            }
            b.setSingleChoiceItems(options, checked, new android.content.DialogInterface.OnClickListener() {
                @Override
                public void onClick(android.content.DialogInterface dialog, int which) {
                    save(d, options[which]);
                    dialog.dismiss();
                }
            });
        } else {
            final EditText input = new EditText(requireContext());
            if (d.isSecret()) {
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                input.setHint(d.placeholder.isEmpty() ? "Paste new value" : d.placeholder);
            } else {
                input.setInputType(SettingDef.KIND_INT.equals(d.kind) || SettingDef.KIND_FLOAT.equals(d.kind)
                        ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED
                        : InputType.TYPE_CLASS_TEXT);
                input.setText(e.value);
                input.setSelection(input.getText().length());
                input.setHint(d.placeholder);
            }
            b.setView(input);
            if (d.isSecret()) {
                b.setMessage(e.value.isEmpty() ? "Not set. Paste the key and press Save." : "Saved: " + e.shown + "\nPaste a new value to replace it.");
            }
            b.setPositiveButton("Save", new android.content.DialogInterface.OnClickListener() {
                @Override
                public void onClick(android.content.DialogInterface dialog, int which) {
                    save(d, input.getText().toString());
                }
            });
        }
        b.setNeutralButton(d.isSecret() ? "Delete" : "Reset", new android.content.DialogInterface.OnClickListener() {
            @Override
            public void onClick(android.content.DialogInterface dialog, int which) {
                repo.delete(d.key);
                toast(d.isSecret() ? "Removed." : "Back to the default.");
            }
        });
        if (d.isSecret() && !e.value.isEmpty()) {
            b.setNegativeButton("Reveal", null);   // set below so the dialog stays open
        } else {
            b.setNegativeButton("Cancel", null);
        }
        final AlertDialog dlg = track(b.show());
        if (d.isSecret() && !e.value.isEmpty()) {
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    android.view.View content = dlg.findViewById(android.R.id.content);
                    EditText box = findEdit(content);
                    if (box != null) {
                        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                        box.setText(repo.reveal(d.key));
                    }
                    dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                }
            });
        }
    }

    private static EditText findEdit(View v) {
        if (v instanceof EditText) {
            return (EditText) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                EditText e = findEdit(g.getChildAt(i));
                if (e != null) {
                    return e;
                }
            }
        }
        return null;
    }

    private void save(SettingDef d, String raw) {
        Validation v = repo.set(d.key, raw);
        if (!v.ok) {
            toast(v.error);
        } else if (!v.warning.isEmpty()) {
            toast(v.warning);
        } else {
            toast(d.restart && !"firebase".equals(d.service) ? "Saved. Restart the app to apply." : "Saved.");
        }
    }

    /** Reads google-services.json and saves the four Firebase values (API key, app id, project id, database URL). */
    private void importGoogleServices(Uri uri) {
        if (uri == null) {
            return;
        }
        String text;
        try (InputStream in = requireContext().getContentResolver().openInputStream(uri)) {
            if (in == null) {
                toast("Could not open the file.");
                return;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 1_000_000) {
                    toast("That file is too big to be a google-services.json.");
                    return;
                }
                out.write(buf, 0, n);
            }
            text = new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            toast("Could not read the file: " + e.getMessage());
            return;
        }
        GoogleServicesImport.Result r = GoogleServicesImport.parse(text, BuildConfig.APPLICATION_ID);
        if (!r.ok) {
            toast(r.error);
            return;
        }
        String[][] pairs = {
                {SettingDefs.FIREBASE_API_KEY, r.apiKey},
                {SettingDefs.FIREBASE_APP_ID, r.appId},
                {SettingDefs.FIREBASE_PROJECT_ID, r.projectId},
                {SettingDefs.FIREBASE_DATABASE_URL, r.databaseUrl},
        };
        int saved = 0;
        for (String[] p : pairs) {
            if (p[1].isEmpty()) {
                continue;
            }
            Validation v = repo.set(p[0], p[1]);
            if (!v.ok) {
                toast("Could not save " + p[0] + ": " + v.error);
                return;
            }
            saved++;
        }
        KLog.i("Settings", "Firebase values imported for project " + r.projectId + " (" + saved + " values)");
        toast("Imported " + saved + " Firebase values for project " + r.projectId + "."
                + (r.warning.isEmpty() ? "" : "\n" + r.warning));
    }

    private void toast(String msg) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show();
    }

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private List<SettingsListModel.Row> rows = new java.util.ArrayList<>();

        void rebuild() {
            rows = SettingsListModel.build(SettingDefs.visibleOnPhone(), SettingDefs.GROUPS, filter == null ? "" : filter.getText().toString());
            notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).isHeader() ? 0 : 1;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater li = LayoutInflater.from(parent.getContext());
            return viewType == 0 ? new GroupHolder(li.inflate(R.layout.item_setting_group, parent, false))
                    : new Holder(li.inflate(R.layout.item_setting, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder vh, int position) {
            SettingsListModel.Row row = rows.get(position);
            if (row.isHeader()) {
                GroupHolder g = (GroupHolder) vh;
                g.title.setText(row.group.title);
                g.desc.setText(row.group.description);
                return;
            }
            Holder h = (Holder) vh;
            final SettingDef d = row.def;
            SettingsRepository.Entry e = repo.resolve(d.key);
            h.label.setText(d.label);
            String shown;
            if (d.isSecret()) {
                shown = e.value.isEmpty() ? "(not set)" : e.shown;
            } else {
                shown = e.value.isEmpty() ? "(empty)" : e.value;
            }
            h.value.setText(shown);
            h.meta.setText(d.key + "  \u00b7  " + d.scope + "  \u00b7  "
                    + (e.source.equals(SettingsRepository.SOURCE_STORE) ? "saved" : "default") + (d.restart ? "  \u00b7  restart" : ""));
            h.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    edit(d);
                }
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        final class GroupHolder extends RecyclerView.ViewHolder {
            final TextView title;
            final TextView desc;

            GroupHolder(@NonNull View v) {
                super(v);
                title = v.findViewById(R.id.groupTitle);
                desc = v.findViewById(R.id.groupDesc);
            }
        }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView label;
            final TextView value;
            final TextView meta;

            Holder(@NonNull View v) {
                super(v);
                label = v.findViewById(R.id.settingLabel);
                value = v.findViewById(R.id.settingValue);
                meta = v.findViewById(R.id.settingMeta);
            }
        }
    }
}
