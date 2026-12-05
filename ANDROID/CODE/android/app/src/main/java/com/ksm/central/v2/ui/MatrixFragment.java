package com.ksm.central.v2.ui;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.ksm.central.v2.KsmApp;
import com.ksm.central.v2.R;
import com.ksm.central.v2.core.MatrixCard;
import com.ksm.central.v2.core.SyncChip;
import com.ksm.central.v2.core.TaskService;
import com.ksm.central.v2.core.TaskStoreCore;
import com.ksm.central.v2.data.TaskRepository;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Phases A4 to A6: the Matrix. A4 draws it read-only; A5 adds the ADD TASK form, long-press drag to a higher cell and Delete; A6 adds the
 * online-copy chip (Synced / Pending N / Offline / Off), changes made offline shown at once, and Warp (Days / Hours, testing). A 3x3 grid (importance across, urgency down, like the desktop), the URGENT NOW and TO-DO
 * panels, TASK DETAILS and a live clock. All rules (what is shown, remaining time, urgency colouring, which panel) come from
 * {@link TaskStoreCore#cards} and are unit tested; this class only draws them. Every change goes through {@link TaskService} (tested), on the background thread of {@code KsmApp.io}; the screen then follows the live listener.
 */
public class MatrixFragment extends Fragment implements TaskRepository.Listener {
    private static final int[] COLUMNS = {3, 2, 1};       // importance, left to right
    private static final int[] ROWS = {3, 2, 1};          // urgency, top to bottom
    private static final String QUEUED_NOTE = "Saved on this phone. It is sent when Firebase can be reached, even if the app is closed before that.";
    private static final String[] ROW_LABELS = {"Very Urgent (R1)", "Moderate (R2)", "Less Urgent (R3)"};

    private TaskRepository repo;
    private TextView chip;
    private TextView status;
    private TextView clock;
    private TextView banner;
    private LinearLayout grid;
    private LinearLayout urgentList;
    private LinearLayout todoList;
    private LinearLayout detail;
    private TextView message;
    private String chipTip = "";
    private EditText addTitle;
    private Spinner addImp;
    private Spinner addUrg;
    private Button addDate;
    private Button addTime;
    private Button addButton;
    private EditText warpDays;
    private EditText warpHours;
    private Button warpApply;
    private TextView warpNote;
    private String pickedDate = LocalDate.now().toString();     // yyyy-MM-dd, the phone's local date
    private String pickedTime = TaskService.DEFAULT_TIME;
    private boolean dragging = false;                           // never rebuild the cards under the user's finger
    private boolean dirtyWhileDragging = false;
    private boolean busy = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat clockFormat = new SimpleDateFormat("EEE dd MMM yyyy HH:mm:ss", Locale.getDefault());
    private String selectedId = null;
    private long lastMinute = -1;
    private boolean running = false;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            clock.setText(clockFormat.format(new Date(KsmApp.get().warp.now(Instant.now()).toEpochMilli())));      // the desktop clock shows the warped time too
            long minute = System.currentTimeMillis() / 60000L;
            if (minute != lastMinute) {
                render();                                // the remaining-time texts change once a minute
            }
            handler.postDelayed(this, 1000L - (System.currentTimeMillis() % 1000L));
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(R.layout.fragment_matrix, container, false);
        repo = KsmApp.get().tasks;
        chip = v.findViewById(R.id.matrixChip);
        status = v.findViewById(R.id.matrixStatus);
        clock = v.findViewById(R.id.matrixClock);
        banner = v.findViewById(R.id.matrixBanner);
        grid = v.findViewById(R.id.matrixGrid);
        urgentList = v.findViewById(R.id.matrixUrgent);
        todoList = v.findViewById(R.id.matrixTodo);
        detail = v.findViewById(R.id.matrixDetail);
        message = v.findViewById(R.id.matrixMessage);
        addTitle = v.findViewById(R.id.addTitle);
        addImp = v.findViewById(R.id.addImp);
        addUrg = v.findViewById(R.id.addUrg);
        addDate = v.findViewById(R.id.addDate);
        addTime = v.findViewById(R.id.addTime);
        addButton = v.findViewById(R.id.addButton);
        warpDays = v.findViewById(R.id.warpDays);
        warpHours = v.findViewById(R.id.warpHours);
        warpApply = v.findViewById(R.id.warpApply);
        warpNote = v.findViewById(R.id.warpNote);
        setupForm();
        setupWarpAndChip();
        return v;
    }

    @Override
    public void onResume() {
        super.onResume();
        repo.addListener(this);
        running = true;
        render();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    public void onPause() {
        running = false;
        handler.removeCallbacks(tick);
        repo.removeListener(this);
        super.onPause();
    }

    @Override
    public void onTasksChanged() {
        if (isAdded() && getView() != null) {
            render();
        }
    }

    // ---- drawing ---------------------------------------------------------------------------------------------------------

    private void render() {
        if (dragging) {
            dirtyWhileDragging = true;                   // catch up when the drag ends
            return;
        }
        dirtyWhileDragging = false;
        lastMinute = System.currentTimeMillis() / 60000L;
        List<MatrixCard> cards = repo.cards(screenNow(), KsmApp.get().taskOps);
        drawStatus(cards.size());
        showRefusals();
        drawGrid(cards);
        drawPanels(cards);
        drawDetail(cards);
    }

    /** The time the screen works with: real time plus Warp. */
    private Instant screenNow() {
        return KsmApp.get().warp.now(Instant.now());
    }

    private void drawStatus(int count) {
        SyncChip info = repo.syncChip(KsmApp.get().taskOps);
        int color;
        switch (info.state) {
            case "synced":
                color = attr(R.attr.ksmGood);
                break;
            case "pending":
                color = ContextCompat.getColor(requireContext(), R.color.ksm_warn);
                break;
            case "offline":
                color = ContextCompat.getColor(requireContext(), R.color.ksm_bad);
                break;
            default:
                color = attr(R.attr.ksmText2);
        }
        chipTip = info.tip;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(attr(R.attr.ksmBgPanel));
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), color);
        chip.setBackground(bg);
        chip.setTextColor(color);
        chip.setText(info.label);

        TaskStoreCore.Status st = repo.core().status();
        String line = "";
        if (st.ready) {
            line = (st.listening && st.seen ? "Live" : "Saved copy") + " \u00B7 " + count + (count == 1 ? " task" : " tasks");
        }
        int refused = KsmApp.get().taskOps.status().rejected - KsmApp.get().refusedAtStart;
        if (refused > 0) {
            line += (line.isEmpty() ? "" : " \u00B7 ") + refused + (refused == 1 ? " change refused" : " changes refused") + " (see Debug)";
        }
        if (!st.lastError.isEmpty()) {
            line = line.isEmpty() ? st.lastError : line + " \u00B7 " + st.lastError;
        }
        status.setText(line);
        String warpText = KsmApp.get().warp.describe();
        warpNote.setText(warpText.isEmpty() ? "" : warpText + ": nothing is escalated online while Warp is on");

        String warning = repo.core().loadWarning();
        banner.setText(warning);
        banner.setVisibility(warning.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void drawGrid(List<MatrixCard> cards) {
        grid.removeAllViews();
        for (int r = 0; r < ROWS.length; r++) {
            TextView label = new TextView(requireContext());
            label.setText(ROW_LABELS[r]);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            label.setTextColor(attr(R.attr.ksmText2));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(8);
            grid.addView(label, llp);

            LinearLayout row = new LinearLayout(requireContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < COLUMNS.length; c++) {
                LinearLayout cell = new LinearLayout(requireContext());
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_panel2));
                cell.setPadding(dp(4), dp(4), dp(4), dp(0));
                cell.setMinimumHeight(dp(72));
                cell.setOnDragListener(new CellDragListener(cell, COLUMNS[c], ROWS[r]));
                String key = COLUMNS[c] + "," + ROWS[r];
                for (MatrixCard card : cards) {
                    if (card.cellKey().equals(key)) {
                        cell.addView(buildChip(card), chipParams());
                    }
                }
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.setMargins(dp(2), 0, dp(2), 0);
                row.addView(cell, clp);
            }
            grid.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private LinearLayout.LayoutParams chipParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        return lp;
    }

    private View buildChip(final MatrixCard card) {
        boolean selected = card.id.equals(selectedId);
        LinearLayout chipView = new LinearLayout(requireContext());
        chipView.setOrientation(LinearLayout.VERTICAL);
        chipView.setPadding(dp(6), dp(4), dp(6), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(attr(R.attr.ksmBgPanel));
        bg.setCornerRadius(dp(4));
        bg.setStroke(selected ? dp(2) : dp(1), attr(selected ? R.attr.ksmAccentBright : R.attr.ksmBorder));
        chipView.setBackground(bg);

        TextView title = new TextView(requireContext());
        title.setText(card.title);
        title.setTextColor(attr(R.attr.ksmText1));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(4);
        title.setEllipsize(TextUtils.TruncateAt.END);
        chipView.addView(title);

        if (!card.remaining.isEmpty()) {
            TextView time = new TextView(requireContext());
            time.setText(card.remaining);
            time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            if (card.overdue) {
                time.setTextColor(ContextCompat.getColor(requireContext(), R.color.ksm_bad));
                time.setTypeface(Typeface.DEFAULT_BOLD);
            } else if (card.auto) {
                time.setTextColor(ContextCompat.getColor(requireContext(), R.color.ksm_warn));
            } else {
                time.setTextColor(attr(R.attr.ksmText2));
            }
            chipView.addView(time);
        }
        chipView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectedId = card.id;
                render();
            }
        });
        chipView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                selectedId = card.id;
                dragging = true;
                ClipData data = ClipData.newPlainText("task", card.id);
                if (!v.startDragAndDrop(data, new View.DragShadowBuilder(v), null, 0)) {
                    dragging = false;
                    return false;
                }
                return true;
            }
        });
        return chipView;
    }

    private void drawPanels(List<MatrixCard> cards) {
        urgentList.removeAllViews();
        todoList.removeAllViews();
        int urgent = 0;
        int todo = 0;
        for (final MatrixCard card : cards) {
            TextView item = new TextView(requireContext());
            item.setText(card.title);
            item.setTextColor(attr(R.attr.ksmText1));
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            item.setPadding(dp(4), dp(6), dp(4), dp(6));
            if (card.id.equals(selectedId)) {
                item.setTextColor(attr(R.attr.ksmAccentBright));
            }
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectedId = card.id;
                    render();
                }
            });
            if (card.urgentNow) {
                urgentList.addView(item);
                urgent++;
            } else {
                todoList.addView(item);
                todo++;
            }
        }
        if (urgent == 0) {
            urgentList.addView(hint("Nothing urgent."));
        }
        if (todo == 0) {
            todoList.addView(hint("Nothing pending."));
        }
    }

    private void drawDetail(List<MatrixCard> cards) {
        detail.removeAllViews();
        MatrixCard shown = null;
        for (MatrixCard c : cards) {
            if (c.id.equals(selectedId)) {
                shown = c;
                break;
            }
        }
        if (shown == null) {
            selectedId = null;                           // the task is gone (deleted, done or removed elsewhere)
            detail.addView(hint("Tap a task to see details."));
            return;
        }
        TextView title = new TextView(requireContext());
        title.setText(shown.title);
        title.setTextColor(attr(R.attr.ksmAccentBright));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        detail.addView(title);
        detail.addView(meta("Importance " + shown.imp + " | Urgency " + shown.urg));
        detail.addView(meta("Due: " + (shown.dueLocal.isEmpty() ? "no deadline" : shown.dueLocal)));
        for (String line : shown.history) {
            TextView h = new TextView(requireContext());
            h.setText(line);
            h.setTextColor(attr(R.attr.ksmText1));
            h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            h.setPadding(0, dp(4), 0, 0);
            detail.addView(h);
        }
        final MatrixCard target = shown;
        Button delete = (Button) LayoutInflater.from(requireContext()).inflate(R.layout.button_delete, detail, false);
        delete.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDelete(target);
            }
        });
        detail.addView(delete);
    }

    private TextView meta(String text) {
        TextView t = new TextView(requireContext());
        t.setText(text);
        t.setTextColor(attr(R.attr.ksmText2));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setPadding(0, dp(4), 0, 0);
        return t;
    }

    private TextView hint(String text) {
        TextView t = new TextView(requireContext());
        t.setText(text);
        t.setTextColor(attr(R.attr.ksmText2));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setGravity(Gravity.START);
        return t;
    }

    // ---- changes: add, move, delete (all through TaskService, off the main thread) --------------------------------------------------

    private void setupForm() {
        String[] levels = {"3 \u2014 High", "2", "1 \u2014 Low"};          // the desktop's order: 3, 2, 1
        ArrayAdapter<String> impAdapter = new ArrayAdapter<>(requireContext(), R.layout.spinner_item, levels);
        impAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        addImp.setAdapter(impAdapter);
        ArrayAdapter<String> urgAdapter = new ArrayAdapter<>(requireContext(), R.layout.spinner_item, levels);
        urgAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        addUrg.setAdapter(urgAdapter);
        addImp.setSelection(0);
        addUrg.setSelection(0);
        showPicked();
        addDate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LocalDate d = LocalDate.parse(pickedDate);
                new DatePickerDialog(requireContext(), new DatePickerDialog.OnDateSetListener() {
                    @Override
                    public void onDateSet(android.widget.DatePicker view, int year, int month, int day) {
                        pickedDate = LocalDate.of(year, month + 1, day).toString();
                        showPicked();
                    }
                }, d.getYear(), d.getMonthValue() - 1, d.getDayOfMonth()).show();
            }
        });
        addTime.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int h = Integer.parseInt(pickedTime.substring(0, 2));
                int m = Integer.parseInt(pickedTime.substring(3, 5));
                new TimePickerDialog(requireContext(), new TimePickerDialog.OnTimeSetListener() {
                    @Override
                    public void onTimeSet(android.widget.TimePicker view, int hour, int minute) {
                        pickedTime = String.format(Locale.ROOT, "%02d:%02d:00", hour, minute);
                        showPicked();
                    }
                }, h, m, true).show();
            }
        });
        addTime.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                pickedTime = TaskService.DEFAULT_TIME;                    // long press: back to the end of the day
                showPicked();
                return true;
            }
        });
        addButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addTask();
            }
        });
    }

    private void showPicked() {
        addDate.setText(pickedDate);
        addTime.setText(pickedTime);
    }

    private static int level(Spinner s) {
        return 3 - s.getSelectedItemPosition();                            // position 0 is 3, 1 is 2, 2 is 1
    }

    private void addTask() {
        if (busy) {
            return;
        }
        final String title = addTitle.getText().toString().trim();
        final int imp = level(addImp);
        final int urg = level(addUrg);
        final String date = pickedDate;
        final String time = pickedTime;
        busy = true;
        addButton.setEnabled(false);
        final TaskService service = KsmApp.get().taskService;
        KsmApp.get().io.execute(new Runnable() {
            @Override
            public void run() {
                final TaskService.Result r = service.addTask(title, imp, urg, date, time);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        if (!isAdded()) {
                            return;
                        }
                        addButton.setEnabled(true);
                        if (r.ok) {
                            addTitle.setText("");
                            render();                              // a queued task is not in the live list yet: show it from the queue
                            if (r.isQueued()) {
                                showMessage(QUEUED_NOTE);
                            }
                        } else {
                            showMessage(r.message.isEmpty() ? "Could not add task." : r.message);
                        }
                    }
                });
            }
        });
    }

    private void moveTask(final String taskId, final int imp, final int urg) {
        final TaskService service = KsmApp.get().taskService;
        KsmApp.get().io.execute(new Runnable() {
            @Override
            public void run() {
                final TaskService.Result r = service.moveTask(taskId, imp, urg, screenNow());
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAdded()) {
                            return;
                        }
                        if (!r.ok) {
                            showMessage(r.message);
                        } else {
                            render();
                            if (r.isQueued()) {
                                showMessage(QUEUED_NOTE);
                            }
                        }
                    }
                });
            }
        });
    }

    private void confirmDelete(final MatrixCard card) {
        new AlertDialog.Builder(requireContext())
                .setTitle("Delete this task?")
                .setMessage(card.title + "\n\nIt disappears on every device and cannot be brought back from the app.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        deleteTask(card.id);
                    }
                })
                .show();
    }

    private void deleteTask(final String taskId) {
        final TaskService service = KsmApp.get().taskService;
        KsmApp.get().io.execute(new Runnable() {
            @Override
            public void run() {
                final TaskService.Result r = service.deleteTask(taskId);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAdded()) {
                            return;
                        }
                        if (r.ok) {
                            selectedId = null;                    // clear the panel so it does not keep showing the deleted task
                            render();
                            if (r.isQueued()) {
                                showMessage(QUEUED_NOTE);
                            }
                        } else {
                            showMessage(r.message);
                        }
                    }
                });
            }
        });
    }

    private void setupWarpAndChip() {
        warpApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String problem = KsmApp.get().warp.apply(warpDays.getText().toString(), warpHours.getText().toString());
                if (problem != null) {
                    showMessage(problem);
                    return;
                }
                render();
                KsmApp.get().runHousekeeping();                    // Warp back to 0: escalation may have something to save
            }
        });
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMessage(chipTip.isEmpty() ? "Not synced yet." : chipTip);
                KsmApp.get().runHousekeeping();                    // a tap also tries to send what waits
            }
        });
    }

    /** Changes that Firebase's rules refused while the waiting queue was sent: shown once, each, in the red note. */
    private void showRefusals() {
        List<String> notes = KsmApp.get().taskOps.drainRejectionNotes();
        if (!notes.isEmpty()) {
            showMessage(TextUtils.join("\n", notes));
        }
    }

    private final Runnable hideMessage = new Runnable() {
        @Override
        public void run() {
            if (message != null) {
                message.setVisibility(View.GONE);
            }
        }
    };

    /** A short red note under the status line; it goes away by itself after 6 seconds (the desktop's note stays 4). Several lines stay 12. */
    private void showMessage(String text) {
        message.setText(text);
        message.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideMessage);
        handler.postDelayed(hideMessage, text.indexOf('\n') >= 0 ? 12000L : 6000L);
    }

    /** One grid cell as a drop target. A drop is only a request: the rules of the move are checked in {@link TaskService}. */
    private final class CellDragListener implements View.OnDragListener {
        private final LinearLayout cell;
        private final int imp;
        private final int urg;

        CellDragListener(LinearLayout cell, int imp, int urg) {
            this.cell = cell;
            this.imp = imp;
            this.urg = urg;
        }

        private void highlight(boolean on) {
            if (on) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(attr(R.attr.ksmBgPanel2));
                bg.setCornerRadius(dp(4));
                bg.setStroke(dp(2), attr(R.attr.ksmAccentBright));
                cell.setBackground(bg);
            } else {
                cell.setBackground(ContextCompat.getDrawable(requireContext(), R.drawable.bg_panel2));
            }
        }

        @Override
        public boolean onDrag(View v, DragEvent ev) {
            switch (ev.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return true;
                case DragEvent.ACTION_DRAG_ENTERED:
                    highlight(true);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    highlight(false);
                    return true;
                case DragEvent.ACTION_DROP: {
                    highlight(false);
                    ClipData clip = ev.getClipData();
                    if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                        moveTask(clip.getItemAt(0).getText().toString(), imp, urg);
                    }
                    return true;
                }
                case DragEvent.ACTION_DRAG_ENDED:
                    highlight(false);
                    if (dragging) {
                        dragging = false;
                        if (dirtyWhileDragging) {
                            render();                              // catch up with anything that changed during the drag
                        }
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    private int attr(int attrId) {
        TypedValue tv = new TypedValue();
        requireContext().getTheme().resolveAttribute(attrId, tv, true);
        return tv.data;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
