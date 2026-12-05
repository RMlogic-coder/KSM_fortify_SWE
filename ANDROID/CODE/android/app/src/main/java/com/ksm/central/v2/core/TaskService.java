package com.ksm.central.v2.core;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;

/**
 * What the screen's buttons do: add a task, drag it to a higher cell, delete it. The Java twin of {@code TaskStore.add_task},
 * {@code delete_task} and {@code migrate_task} in {@code data_store.py} plus the form rules of {@code app.js} and {@code web_api.py}.
 * Every rule and every message is the desktop's. Nothing here throws: the answer is a {@link Result}.
 * <p>
 * It blocks while it talks to Firebase, so the app calls it from a background thread, never from the main thread.
 */
public final class TaskService {
    public static final String NOT_ALLOWED_MESSAGE =
            "You can only move a task to an equal-or-higher priority cell, one importance step at a time.";
    public static final String NOT_CONNECTED_MESSAGE = "Not connected to Firebase yet, so tasks cannot be changed.";
    public static final String TITLE_AND_DATE_MESSAGE = "Title and deadline date are required.";
    public static final String BAD_DEADLINE_MESSAGE = "The deadline is not a valid date and time (use YYYY-MM-DD and HH:MM:SS).";
    public static final String DEFAULT_TIME = "23:59:59";
    public static final String CREATED_LINE = "[MANUAL] Created.";

    private static final DateTimeFormatter FORM_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);

    /** The outcome of one button press. {@code message} is for the person when {@code ok} is false (or when something needs a note). */
    public static final class Result {
        public final boolean ok;
        public final String message;
        /** The {@link OpResult} state: sent | queued | noop | ... or "" when nothing was tried. */
        public final String state;
        public final String taskId;

        Result(boolean ok, String message, String state, String taskId) {
            this.ok = ok;
            this.message = message == null ? "" : message;
            this.state = state == null ? "" : state;
            this.taskId = taskId == null ? "" : taskId;
        }

        static Result fail(String message) {
            return new Result(false, message, "", "");
        }

        /** True when the change is only saved on this phone for now (the cloud could not be reached). */
        public boolean isQueued() {
            return "queued".equals(state);
        }

        @Override
        public String toString() {
            return "Result{" + (ok ? "ok" : "fail") + ", " + state + ", " + taskId + ", " + message + "}";
        }
    }

    private final TaskStoreCore store;
    private final TaskOps ops;
    private final ZoneId zone;

    public TaskService(TaskStoreCore store, TaskOps ops, ZoneId zone) {
        this.store = store;
        this.ops = ops;
        this.zone = zone;
    }

    private String notReady() {
        if (store.isReady()) {
            return null;
        }
        return store.status().migrationNeeded ? TaskStoreCore.MIGRATION_TEXT : NOT_CONNECTED_MESSAGE;
    }

    /**
     * The ADD TASK form. {@code date} is {@code YYYY-MM-DD} (required), {@code time} is {@code HH:MM:SS} or {@code HH:MM} (empty means
     * 23:59:59), both in the phone's local time; they are stored as UTC.
     */
    public Result addTask(String title, int importance, int urgency, String date, String time) {
        return addTask(title, importance, urgency, date, time, CREATED_LINE);
    }

    /** Same, with the first history line given (the chat adds tasks with {@code [AUTO] Created.}). */
    public Result addTask(String title, int importance, int urgency, String date, String time, String firstLine) {
        try {
            String t = title == null ? "" : PyValue.strip(title);
            String d = date == null ? "" : PyValue.strip(date);
            if (t.isEmpty() || d.isEmpty()) {
                return Result.fail(TITLE_AND_DATE_MESSAGE);
            }
            String clock = time == null || PyValue.strip(time).isEmpty() ? DEFAULT_TIME : PyValue.strip(time);
            if (clock.length() == 5) {
                clock += ":00";
            }
            LocalDateTime due;
            try {
                due = LocalDateTime.parse(d + " " + clock, FORM_FORMAT);
            } catch (DateTimeParseException e) {
                return Result.fail(BAD_DEADLINE_MESSAGE);
            }
            String problem = notReady();
            if (problem != null) {
                return Result.fail(problem);
            }
            String dueUtc = TimeUtil.utcText(due, zone);
            OpResult res = ops.addTask(t, importance, urgency, dueUtc, null, firstLine, null);
            if (!res.ok) {
                return Result.fail(res.message.isEmpty() ? "The task could not be added." : res.message);
            }
            return new Result(true, res.message, res.state, res.taskId);
        } catch (RuntimeException e) {
            return Result.fail("The task could not be added.");
        }
    }

    /** Marks the task deleted. A task that is already gone is not an error (like the desktop). */
    public Result deleteTask(String taskId) {
        try {
            String problem = notReady();
            if (problem != null) {
                return Result.fail(problem);
            }
            OpResult res = ops.deleteTask(String.valueOf(taskId));
            if (!res.ok && !"missing".equals(res.state)) {
                return Result.fail(res.message.isEmpty() ? "The task could not be deleted." : res.message);
            }
            return new Result(true, res.message, res.state, String.valueOf(taskId));
        } catch (RuntimeException e) {
            return Result.fail("The task could not be deleted.");
        }
    }

    /**
     * Drag and drop: move to an equal-or-higher cell, at most one importance step. The rule is checked against what the screen shows
     * (including a computed urgency), exactly like {@code migrate_task}. A task that is gone, or deleted on another device, gives the same
     * "not allowed" answer as the desktop. Moving to the cell the task is already in is accepted and changes nothing.
     */
    public Result moveTask(String taskId, int newImp, int newUrg, Instant now) {
        try {
            String problem = notReady();
            if (problem != null) {
                return Result.fail(problem);
            }
            MatrixCard card = null;
            List<MatrixCard> cards = store.cards(now, ops.queuedOps());      // what the screen shows, waiting changes included
            for (MatrixCard c : cards) {
                if (c.id.equals(taskId)) {
                    card = c;
                    break;
                }
            }
            if (card == null || !isMoveAllowed(card.imp, card.urg, newImp, newUrg)) {
                return Result.fail(NOT_ALLOWED_MESSAGE);
            }
            String line = "[MANUAL] Migrated: " + card.imp + "," + card.urg + " -> " + newImp + "," + newUrg;
            OpResult res = ops.moveTask(taskId, newImp, newUrg, line);
            if ("missing".equals(res.state) || "deleted".equals(res.state)) {
                return Result.fail(NOT_ALLOWED_MESSAGE);
            }
            if (!res.ok) {
                return Result.fail(res.message.isEmpty() ? "The task could not be moved." : res.message);
            }
            return new Result(true, res.message, res.state, taskId);
        } catch (RuntimeException e) {
            return Result.fail("The task could not be moved.");
        }
    }

    /** The desktop's drag rule: never down, at most one importance step (urgency may jump). */
    public static boolean isMoveAllowed(int imp, int urg, int newImp, int newUrg) {
        return !(newImp < imp || newUrg < urg || Math.abs(newImp - imp) > 1);
    }
}
