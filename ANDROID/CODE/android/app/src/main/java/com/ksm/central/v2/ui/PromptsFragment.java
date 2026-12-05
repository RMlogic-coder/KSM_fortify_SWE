package com.ksm.central.v2.ui;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.Toast;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.ksm.central.v2.KsmApp;
import com.ksm.central.v2.core.PromptContext;
import com.ksm.central.v2.core.PromptStore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase A16: the PROMPTS tab (read only; editing is A17). Role buttons, status line, warnings, the prompts of the chosen role
 * with IN USE / BUILT-IN / EDITED markers, a read view of the blocks (locked ones marked), Preview and "Set in use".
 * All data comes from {@link PromptStore} (tested in core/); this class only draws it.
 */
public class PromptsFragment extends Fragment {
    private static final String[][] ROLES = {
            {"chat", "AI chat"}, {"task_extraction", "Task extraction"}, {"audit", "Strategy audit"}, {"screen_scan", "Screen scan"}};
    private static final Map<String, String> STATE = new java.util.HashMap<>();

    static {
        STATE.put("off", "Prompts are not kept online.");
        STATE.put("no_firebase", "No Firebase set up: this phone's copy is used.");
        STATE.put("starting", "Connecting...");
        STATE.put("synced", "Synced with Firebase.");
        STATE.put("pending", "Waiting to send changes.");
        STATE.put("offline", "Offline: changes wait on this phone.");
        STATE.put("conflict", "A prompt was changed on another device.");
    }

    private String role = "chat";
    private String promptId = "";
    private LinearLayout root;
    private long seenRev = -1;
    /** Unsaved edits of the open prompt: block id -> {text?, enabled?, title?, order?} (a null value removes an own block). */
    private final Map<String, Object> edits = new LinkedHashMap<>();
    private long openVersion = -1;
    private TextView problems;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        ScrollView sv = new ScrollView(requireContext());
        root = new LinearLayout(requireContext());
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(8);
        root.setPadding(p, p, p, p);
        sv.addView(root);
        return sv;
    }

    @Override
    public void onStart() {
        super.onStart();
        redraw();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden) {
            redraw();
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(requireContext());
        t.setText(s);
        t.setTextSize(sp);
        t.setPadding(0, dp(3), 0, dp(3));
        if (bold) {
            t.setTypeface(null, Typeface.BOLD);
        }
        t.setTextIsSelectable(true);
        return t;
    }

    private void redraw() {
        if (root == null) {
            return;
        }
        root.removeAllViews();
        final PromptStore ps = KsmApp.get().promptStore;
        if (ps == null) {
            root.addView(text("The prompts are not available (prompt templates could not be loaded).", 14, false));
            return;
        }
        seenRev = ps.revision();
        LinearLayout roleRow = new LinearLayout(requireContext());
        roleRow.setOrientation(LinearLayout.HORIZONTAL);
        for (final String[] r : ROLES) {
            Button b = new Button(requireContext());
            b.setText(r[1]);
            b.setAllCaps(false);
            b.setTextSize(11);
            b.setEnabled(!r[0].equals(role));
            b.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    role = r[0];
                    promptId = "";
                    redraw();
                }
            });
            roleRow.addView(b);
        }
        root.addView(roleRow);
        Map<String, Object> st = ps.status();
        String line = STATE.get(String.valueOf(st.get("state")));
        long pending = (Long) st.get("pending");
        root.addView(text((line == null ? "" : line) + (pending > 0 ? " (" + pending + " waiting)" : ""), 12, false));
        @SuppressWarnings("unchecked")
        List<Object> warns = (List<Object>) st.get("warnings");
        for (Object w : warns) {
            root.addView(text("! " + w, 12, false));
        }
        if (promptId.isEmpty() || !role.equals(roleOf(ps, promptId))) {
            promptId = ps.activeId(role);
        }
        for (final Map<String, Object> pr : ps.listPrompts()) {
            if (!role.equals(pr.get("role"))) {
                continue;
            }
            final String id = (String) pr.get("id");
            StringBuilder sb = new StringBuilder(String.valueOf(pr.get("name")));
            if (Boolean.TRUE.equals(pr.get("active"))) {
                sb.append("  [IN USE]");
            }
            if (Boolean.TRUE.equals(pr.get("builtin"))) {
                sb.append("  [BUILT-IN]");
            }
            if (Boolean.TRUE.equals(pr.get("modified"))) {
                sb.append("  [EDITED]");
            }
            if (Boolean.TRUE.equals(pr.get("pending"))) {
                sb.append("  [WAITING]");
            }
            if (Boolean.TRUE.equals(pr.get("conflict"))) {
                sb.append("  [CHANGED ELSEWHERE]");
            }
            Button b = new Button(requireContext());
            b.setText(sb.toString());
            b.setAllCaps(false);
            b.setEnabled(!id.equals(promptId));
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    promptId = id;
                    redraw();
                }
            });
            root.addView(b);
        }
        drawDetail(ps);
    }

    private static String roleOf(PromptStore ps, String id) {
        for (Map<String, Object> m : ps.listPrompts()) {
            if (id.equals(m.get("id"))) {
                return (String) m.get("role");
            }
        }
        return "";
    }

    private static int toInt(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> spec(String id) {
        Object o = edits.get(id);
        if (o instanceof Map) {
            return (Map<String, Object>) o;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        edits.put(id, m);
        return m;
    }

    /** Runs a blocking store call off the main thread, then {@code done} on it. */
    private void background(final java.util.concurrent.Callable<Map<String, Object>> call, final String what) {
        KsmApp.get().io.execute(new Runnable() {
            @Override
            public void run() {
                Map<String, Object> r;
                try {
                    r = call.call();
                } catch (Exception e) {
                    r = new LinkedHashMap<>();
                    r.put("ok", false);
                    r.put("message", what + " failed (" + e.getClass().getSimpleName() + ").");
                }
                final Map<String, Object> res = r;
                View v = getView();
                if (v == null) {
                    return;
                }
                v.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAdded()) {
                            return;
                        }
                        Toast.makeText(requireContext(), String.valueOf(res.get("message")), Toast.LENGTH_LONG).show();
                        if (Boolean.TRUE.equals(res.get("ok"))) {
                            edits.clear();
                            if (res.get("prompt_id") instanceof String && !((String) res.get("prompt_id")).isEmpty()
                                    && KsmApp.get().promptStore.getPrompt((String) res.get("prompt_id")).get("ok").equals(Boolean.TRUE)) {
                                promptId = (String) res.get("prompt_id");
                            }
                            redraw();
                        } else {
                            refreshProblems();
                        }
                    }
                });
            }
        });
    }

    private void refreshProblems() {
        PromptStore ps = KsmApp.get().promptStore;
        if (problems == null || ps == null) {
            return;
        }
        Map<String, Object> v = ps.validate(promptId, edits);
        StringBuilder sb = new StringBuilder();
        for (Object e : (List<?>) v.get("errors")) {
            sb.append("X ").append(e).append('\n');
        }
        for (Object w : (List<?>) v.get("warnings")) {
            sb.append("! ").append(w).append('\n');
        }
        problems.setText(sb.length() == 0 ? (edits.isEmpty() ? "" : "No problems.") : sb.toString().trim());
    }

    @SuppressWarnings("unchecked")
    private void drawDetail(final PromptStore ps) {
        Map<String, Object> d = ps.getPrompt(promptId);
        if (!Boolean.TRUE.equals(d.get("ok"))) {
            root.addView(text(String.valueOf(d.get("message")), 14, false));
            return;
        }
        final long version = toInt(d.get("version"));
        if (openVersion != version) {
            edits.clear();
            openVersion = version;
        }
        root.addView(text(d.get("name") + "   version " + d.get("version")
                + (Boolean.TRUE.equals(d.get("active")) ? "   IN USE" : ""), 16, true));
        if (Boolean.TRUE.equals(d.get("conflict"))) {
            root.addView(text("This prompt was changed elsewhere while your save waited.", 13, true));
            LinearLayout cr = new LinearLayout(requireContext());
            cr.addView(button("Keep mine", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    background(() -> ps.resolveConflict(promptId, "mine"), "Keep mine");
                }
            }));
            cr.addView(button("Take theirs", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    background(() -> ps.resolveConflict(promptId, "theirs"), "Take theirs");
                }
            }));
            root.addView(cr);
        } else if (Boolean.TRUE.equals(d.get("pending"))) {
            root.addView(text("Waiting to be sent to the online copy.", 12, false));
        }
        final List<Map<String, Object>> blocks = (List<Map<String, Object>>) d.get("blocks");
        for (final Map<String, Object> b : blocks) {
            final String bid = String.valueOf(b.get("id"));
            final boolean locked = Boolean.TRUE.equals(b.get("locked"));
            boolean custom = "custom".equals(b.get("kind"));
            Map<String, Object> e = edits.get(bid) instanceof Map ? (Map<String, Object>) edits.get(bid) : null;
            String shownText = e != null && e.get("text") instanceof String ? (String) e.get("text") : String.valueOf(b.get("text"));
            boolean shownOn = e != null && e.get("enabled") instanceof Boolean ? (Boolean) e.get("enabled") : Boolean.TRUE.equals(b.get("enabled"));
            if (edits.containsKey(bid) && edits.get(bid) == null) {
                continue;                                              // an own block marked for removal
            }
            root.addView(text(b.get("title") + (locked ? "  (locked: changes only with a program upgrade)" : "")
                    + (Boolean.TRUE.equals(b.get("modified")) ? "  (edited)" : ""), 13, true));
            if (locked) {
                root.addView(text(String.valueOf(b.get("text")), 12, false));
                continue;
            }
            Switch sw = new Switch(requireContext());
            sw.setText("On");
            sw.setChecked(shownOn);
            sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton v, boolean on) {
                    spec(bid).put("enabled", on);
                    refreshProblems();
                }
            });
            root.addView(sw);
            EditText et = new EditText(requireContext());
            et.setText(shownText);
            et.setTextSize(12);
            et.setMinLines(2);
            et.setGravity(android.view.Gravity.TOP);
            et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            final String original = String.valueOf(b.get("text"));
            et.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int a, int c, int n) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int c, int n) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    if (s.toString().equals(original)) {
                        Map<String, Object> m = spec(bid);
                        m.remove("text");
                        if (m.isEmpty()) {
                            edits.remove(bid);
                        }
                    } else {
                        spec(bid).put("text", s.toString());
                    }
                    refreshProblems();
                }
            });
            root.addView(et);
            LinearLayout br = new LinearLayout(requireContext());
            Button reset = new Button(requireContext());
            reset.setAllCaps(false);
            reset.setText(custom ? "Remove block" : "Reset block");
            reset.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    edits.remove(bid);
                    background(() -> ps.resetBlock(promptId, bid), "Reset");
                }
            });
            br.addView(reset);
            root.addView(br);
        }
        problems = text("", 12, false);
        root.addView(problems);
        refreshProblems();
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("Save", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final Map<String, Object> ch = new LinkedHashMap<>(edits);
                background(() -> ps.save(promptId, ch, version, ""), "Save");
            }
        }));
        row.addView(button("Save as new", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askName();
            }
        }));
        row.addView(button("Preview", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                KsmApp app = KsmApp.get();
                Map<String, Object> r = ps.preview(promptId, edits, new PromptContext(app.settings.get("USER_NAME"),
                        app.settings.get("ASSISTANT_NAME"), app.settings.get("USER_PROFILE")));
                String msg = Boolean.TRUE.equals(r.get("ok"))
                        ? "About " + r.get("tokens") + " tokens, " + r.get("chars") + " characters\n\n" + r.get("text")
                        : String.valueOf(r.get("message"));
                TextView t = text(msg, 12, false);
                t.setPadding(dp(16), dp(8), dp(16), dp(8));
                ScrollView s = new ScrollView(requireContext());
                s.addView(t);
                new AlertDialog.Builder(requireContext()).setTitle("Preview").setView(s).setPositiveButton("Close", null).show();
            }
        }));
        root.addView(row);
        LinearLayout row2 = new LinearLayout(requireContext());
        row2.setOrientation(LinearLayout.HORIZONTAL);
        Button use = button("Set in use", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ps.setActive(role, promptId);
                KsmApp.get().flushPromptChoices();
                redraw();
            }
        });
        use.setEnabled(!Boolean.TRUE.equals(d.get("active")));
        row2.addView(use);
        row2.addView(button("Add own block", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String id = ps.newBlockId();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("text", "Write your instruction here.");
                m.put("title", "My block");
                m.put("order", (long) blocks.size());
                final Map<String, Object> ch = singleChange(id, m);
                background(() -> ps.save(promptId, ch, version, "Added block"), "Add block");
            }
        }));
        root.addView(row2);
        LinearLayout row3 = new LinearLayout(requireContext());
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.addView(button("History", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showHistory();
            }
        }));
        row3.addView(button("Reset prompt", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm("Return every block of this prompt to the shipped text?", new Runnable() {
                    @Override
                    public void run() {
                        edits.clear();
                        background(() -> ps.resetPrompt(promptId), "Reset");
                    }
                });
            }
        }));
        if (!Boolean.TRUE.equals(d.get("builtin"))) {
            row3.addView(button("Delete", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirm("Delete this prompt and its history?", new Runnable() {
                        @Override
                        public void run() {
                            final String id = promptId;
                            promptId = "";
                            background(() -> ps.delete(id), "Delete");
                        }
                    });
                }
            }));
        } else {
            root.addView(text("Built-in prompts cannot be removed.", 11, false));
        }
        root.addView(row3);
    }

    private static Map<String, Object> singleChange(String id, Map<String, Object> spec) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(id, new LinkedHashMap<String, Object>(spec));
        return m;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(requireContext());
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        b.setOnClickListener(l);
        return b;
    }

    private void confirm(String question, final Runnable yes) {
        new AlertDialog.Builder(requireContext()).setMessage(question).setNegativeButton("Cancel", null)
                .setPositiveButton("Yes", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        yes.run();
                    }
                }).show();
    }

    /** Loads the saved versions (a network call), then lists them; tapping one offers to restore it as a new version. */
    @SuppressWarnings("unchecked")
    private void showHistory() {
        final String id = promptId;
        final PromptStore ps = KsmApp.get().promptStore;
        KsmApp.get().io.execute(new Runnable() {
            @Override
            public void run() {
                final Map<String, Object> h = ps.history(id);
                View v = getView();
                if (v == null) {
                    return;
                }
                v.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAdded()) {
                            return;
                        }
                        if (!Boolean.TRUE.equals(h.get("ok"))) {
                            Toast.makeText(requireContext(), String.valueOf(h.get("message")), Toast.LENGTH_LONG).show();
                            return;
                        }
                        final List<Map<String, Object>> vs = (List<Map<String, Object>>) h.get("versions");
                        if (vs.isEmpty()) {
                            Toast.makeText(requireContext(), "No saved versions yet.", Toast.LENGTH_LONG).show();
                            return;
                        }
                        String[] items = new String[vs.size()];
                        for (int i = 0; i < items.length; i++) {
                            Map<String, Object> e = vs.get(i);
                            String when = ((Long) e.get("saved_at")) > 0
                                    ? java.text.DateFormat.getDateTimeInstance().format(new java.util.Date((Long) e.get("saved_at"))) : "";
                            items[i] = "Version " + e.get("n") + "  " + when + "  " + e.get("saved_by") + "  " + e.get("chars") + " chars"
                                    + (String.valueOf(e.get("note")).isEmpty() ? "" : "\n" + e.get("note"));
                        }
                        new AlertDialog.Builder(requireContext()).setTitle("History: tap a version to restore it")
                                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface dlg, int which) {
                                        final long n = (Long) vs.get(which).get("n");
                                        confirm("Restore version " + n + " as a new version?", new Runnable() {
                                            @Override
                                            public void run() {
                                                edits.clear();
                                                background(() -> ps.restore(id, n, ""), "Restore");
                                            }
                                        });
                                    }
                                }).setNegativeButton("Close", null).show();
                    }
                });
            }
        });
    }

    private void askName() {
        final EditText name = new EditText(requireContext());
        name.setHint("Name of the new prompt");
        final String from = promptId;
        final String r = role;
        final Map<String, Object> ch = new LinkedHashMap<>(edits);
        new AlertDialog.Builder(requireContext()).setTitle("Save as new").setView(name).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        final String n = name.getText().toString();
                        background(() -> KsmApp.get().promptStore.saveAsNew(r, n, ch, "", from, ""), "Save");
                    }
                }).show();
    }
}
