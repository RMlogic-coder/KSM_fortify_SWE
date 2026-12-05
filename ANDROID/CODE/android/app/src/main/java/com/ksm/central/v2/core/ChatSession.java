package com.ksm.central.v2.core;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * The chat workflow of the desktop's {@code WebAPI} on the phone: one message at a time (the busy guard), chat reply, and when the reply
 * holds the trigger phrase the strict second pass whose tasks are added through {@link TaskService} (origin: the add operation of A5).
 * A failing task does not block the others; a failing call shows "AI error: ...". Keeps the messages the screen shows (role "user",
 * "assistant", "system", "helper"). Runs the work on the given executor; pure Java.
 */
public final class ChatSession {
    public static final int HISTORY_LIMIT = 60;
    public static final String AUTO_LINE = "[AUTO] Created.";

    /** Called (from any thread) after the messages or the busy state changed. */
    public interface Listener {
        void onChatChanged();
    }

    private final ChatEngine engine;
    private final TaskService tasks;
    private final Supplier<String> matrixJson;
    private final SettingsRepository settings;
    private final Executor executor;
    private final Clock clock;
    private final ZoneId zone;
    private final Redactor redactor;
    private final Object lock = new Object();
    private final List<Map<String, String>> messages = new ArrayList<>();
    private final List<String> history = new ArrayList<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private boolean busy;
    private ChatSync sync;                 // the online copy (A10); null = chat stays in memory only
    private int epoch;                     // bumped by clear(), so a history load that finishes late is dropped

    public ChatSession(ChatEngine engine, TaskService tasks, Supplier<String> matrixJson, SettingsRepository settings,
                       Executor executor, Clock clock, ZoneId zone, Redactor redactor) {
        this.engine = engine;
        this.tasks = tasks;
        this.matrixJson = matrixJson;
        this.settings = settings;
        this.executor = executor;
        this.clock = clock;
        this.zone = zone;
        this.redactor = redactor;
    }

    /** Hooks in the online copy of the chat (A10). Call once at start-up, before {@link #restoreHistory()}. */
    public void attachSync(ChatSync s) {
        this.sync = s;
    }

    private void record(String role, String text) {
        ChatSync s = sync;
        if (s == null) {
            return;
        }
        try {
            s.record(role, text);
        } catch (RuntimeException e) {
            // the online copy must never break the chat
        }
    }

    /**
     * Background: brings back the last messages of the online copy so the AI remembers earlier sessions (like the desktop's
     * _restore_chat_history). Dropped when the owner cleared the context while it loaded.
     */
    public void restoreHistory() {
        final ChatSync s = sync;
        if (s == null) {
            return;
        }
        final int started;
        synchronized (lock) {
            started = epoch;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                ChatSync.Loaded got;
                try {
                    got = s.loadRecent();
                } catch (RuntimeException e) {
                    return;
                }
                if (!got.error.isEmpty() || got.lines.isEmpty()) {
                    return;
                }
                synchronized (lock) {
                    if (started != epoch) {
                        return;
                    }
                    history.addAll(0, got.lines);
                }
                trim();
                add("system", "Loaded " + got.lines.size() + " earlier messages from your online chat history.");
            }
        });
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        for (Listener l : listeners) {
            l.onChatChanged();
        }
    }

    private void add(String role, String text) {
        synchronized (lock) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("role", role);
            m.put("text", text);
            messages.add(m);
        }
        changed();
    }

    public boolean available() {
        return engine.available();
    }

    public boolean isBusy() {
        synchronized (lock) {
            return busy;
        }
    }

    /** The messages from index {@code since} on. */
    public List<Map<String, String>> messagesFrom(int since) {
        synchronized (lock) {
            List<Map<String, String>> out = new ArrayList<>();
            for (int i = Math.max(0, since); i < messages.size(); i++) {
                out.add(new LinkedHashMap<>(messages.get(i)));
            }
            return out;
        }
    }

    public int count() {
        synchronized (lock) {
            return messages.size();
        }
    }

    /** SEND: false when the text is empty, the AI is not set up, or another message is still running (nothing is queued). */
    public boolean send(final String text) {
        final String t = text == null ? "" : PyValue.strip(text);
        if (t.isEmpty() || !engine.available()) {
            return false;
        }
        synchronized (lock) {
            if (busy) {
                return false;
            }
            busy = true;
        }
        add("user", "You: " + t);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                runWorkflow(t);
            }
        });
        return true;
    }

    public void clear() {
        synchronized (lock) {
            history.clear();
            epoch++;
        }
        add("system", "Context cleared: starting a fresh session.");
        ChatSync s = sync;
        if (s != null) {
            try {
                s.recordClear();
            } catch (RuntimeException e) {
                // the online copy must never break the chat
            }
        }
    }

    private void trim() {
        synchronized (lock) {
            int extra = history.size() - HISTORY_LIMIT;
            if (extra > 0) {
                history.subList(0, extra).clear();
            }
        }
    }

    private List<String> historyCopy() {
        synchronized (lock) {
            return new ArrayList<>(history);
        }
    }

    private void runWorkflow(String userText) {
        try {
            synchronized (lock) {
                history.add("User: " + userText);
            }
            record("user", userText);
            trim();
            String reply = engine.chat(historyCopy(), matrixJson.get());
            synchronized (lock) {
                history.add("AI: " + reply);
            }
            record("assistant", reply);
            trim();
            add("assistant", settings.get("ASSISTANT_NAME") + ": " + reply);
            if (engine.replyContainsTrigger(reply)) {
                add("system", "Running strategic validation...");
                runValidation();
            }
        } catch (RuntimeException e) {
            add("system", "AI error: " + redactor.redact(String.valueOf(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())));
        } finally {
            synchronized (lock) {
                busy = false;
            }
            changed();
        }
    }

    private void runValidation() {
        try {
            String context = String.join("\n", historyCopy());
            LocalDateTime now = LocalDateTime.now(clock.withZone(zone));
            String structured = engine.validateAndExtract(context, matrixJson.get(), now);
            add("helper", structured);
            for (ParsedTask pt : TaskParser.parse(structured)) {
                String msg;
                try {
                    LocalDateTime due = TaskParser.toDateTime(pt.expectedAt);
                    String date = String.format("%04d-%02d-%02d", due.getYear(), due.getMonthValue(), due.getDayOfMonth());
                    String time = String.format("%02d:%02d:%02d", due.getHour(), due.getMinute(), due.getSecond());
                    TaskService.Result r = tasks.addTask(pt.title, pt.importance, pt.urgency, date, time, AUTO_LINE);
                    msg = r.ok ? "SUCCESS: '" + pt.title + "' added to matrix." + (r.isQueued() ? " It waits on the phone and goes online when connected." : "")
                            : "Could not add '" + pt.title + "': " + r.message;
                } catch (RuntimeException e) {
                    msg = "Could not add '" + pt.title + "': " + e.getMessage();
                }
                add("system", msg);
            }
        } catch (RuntimeException e) {
            add("system", "Validation error: " + redactor.redact(String.valueOf(e.getMessage())));
        }
    }
}
