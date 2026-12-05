package com.ksm.central.v2.data;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;
import com.ksm.central.v2.cloud.CloudClient;
import com.ksm.central.v2.core.MatrixCard;
import com.ksm.central.v2.core.SyncChip;
import com.ksm.central.v2.core.TaskOps;
import com.ksm.central.v2.core.TaskStoreCore;
import com.ksm.central.v2.util.KLog;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps the phone's picture of the tasks up to date, READ-ONLY (phase A4): reads the layout version, opens a live listener on
 * {@code ksm/tasks}, keeps a saved copy for airplane mode. It never writes to Firebase and never uploads the saved copy; the
 * first live snapshot replaces the copy. The rules about what to show live in {@link TaskStoreCore} (unit tested).
 * <p>
 * Everything here runs on the main thread (Firebase calls its callbacks there); only the file write uses a worker thread.
 */
public final class TaskRepository {
    private static final String TAG = "Tasks";
    private static final long RETRY_FIRST_MS = 30_000L;
    private static final long RETRY_MAX_MS = 300_000L;

    /** Told (on the main thread) when anything the Matrix shows may have changed. */
    public interface Listener {
        void onTasksChanged();
    }

    private final CloudClient cloud;
    private final TaskStoreCore core;
    private final ZoneId zone;
    private final TaskCacheFile cacheFile;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private boolean started = false;
    private FirebaseDatabase attachedDb;
    private DatabaseReference treeRef;
    private ValueEventListener treeListener;
    private boolean schemaBusy = false;
    private long retryDelayMs = 0;
    private final Runnable retry = new Runnable() {
        @Override
        public void run() {
            kick();
        }
    };

    public TaskRepository(CloudClient cloud, TaskCacheFile cacheFile, ZoneId zone) {
        this.cloud = cloud;
        this.cacheFile = cacheFile;
        this.zone = zone;
        this.core = new TaskStoreCore(zone);
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyChanged() {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) {
                    l.onTasksChanged();
                }
            }
        });
    }

    /** Loads the saved copy and starts following the cloud. Safe to call once at app start. */
    public void start() {
        if (started) {
            return;
        }
        started = true;
        String text = cacheFile.read();
        String warning = core.loadCache(text);
        if (!warning.isEmpty()) {
            KLog.w(TAG, warning);
            cacheFile.setAside();
        } else if (text != null) {
            KLog.i(TAG, "Saved copy of the tasks loaded (" + core.recordCount() + " records)");
        }
        cloud.addListener(new CloudClient.Listener() {
            @Override
            public void onCloudChanged() {
                kick();
            }
        });
        kick();
    }

    // ---- read access for the screen ------------------------------------------------------------------------------------------

    public TaskStoreCore core() {
        return core;
    }

    public List<MatrixCard> cards(Instant now) {
        return core.cards(now);
    }

    /** The tasks as the screen shows them: the last snapshot with the changes that still wait to be sent on top. */
    public List<MatrixCard> cards(Instant now, TaskOps ops) {
        return core.cards(now, ops.queuedOps());
    }

    /** True when the phone is signed in and the Firebase connection is up right now. */
    public boolean isOnline() {
        return cloud.isReady() && cloud.isConnected();
    }

    /** True when the phone is set up for Firebase and signed in (it may still be offline). */
    public boolean canTalk() {
        return cloud.isReady() && signedInUser() != null;
    }

    /**
     * Why Firebase cannot be used for a write right now, or the empty text when it can. {@code TaskOps} uses it to queue a change at
     * once instead of waiting 15 seconds for a time-out.
     */
    public String unreachableReason() {
        if (!cloud.isReady()) {
            return "Firebase is not set up yet.";
        }
        if (signedInUser() == null) {
            return "Not signed in. Sign in on the Sync tab.";
        }
        if (!cloud.isConnected()) {
            return SyncChip.OFFLINE_TEXT;
        }
        return "";
    }

    /** What the online-copy chip says: Synced / Pending N / Offline / Off (see {@link SyncChip}). */
    public SyncChip syncChip(TaskOps ops) {
        return SyncChip.compute(core.status(), ops.status(), cloud.isConnected(), canTalk(), zone);
    }

    private FirebaseUser signedInUser() {
        try {
            return cloud.auth() == null ? null : cloud.auth().getCurrentUser();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- following the cloud ---------------------------------------------------------------------------------------------------

    /** Looks again at what is possible now (set up, signed in, layout version, listener) and does the next step. */
    public void kick() {
        main.removeCallbacks(retry);
        String problem = cloud.ensure();
        if (!problem.isEmpty()) {
            detach();
            core.onError(problem);
            notifyChanged();
            return;
        }
        if (signedInUser() == null) {
            detach();
            core.onError("Not signed in. Sign in on the Sync tab to see live tasks.");
            notifyChanged();
            return;
        }
        FirebaseDatabase db = cloud.database();
        if (attachedDb != null && attachedDb != db) {
            detach();                                   // Firebase was rebuilt (new settings): the old listener is dead
        }
        if (treeListener != null) {
            notifyChanged();
            return;
        }
        readSchemaThenListen(db);
    }

    private void readSchemaThenListen(final FirebaseDatabase db) {
        if (schemaBusy) {
            return;
        }
        schemaBusy = true;
        db.getReference("ksm/meta/schema").get().addOnCompleteListener(task -> {
            schemaBusy = false;
            if (!task.isSuccessful()) {
                String msg = friendly(task.getException());
                KLog.w(TAG, "Layout version could not be read: " + msg);
                core.onError(msg);
                notifyChanged();
                scheduleRetry();
                return;
            }
            Object raw = task.getResult().getValue();
            boolean save = core.onSchema(raw);
            if (save) {
                saveCopy();
            }
            if (!core.isReady()) {
                detach();
                KLog.w(TAG, "Firebase is not on layout 2 (found " + raw + ")");
                notifyChanged();
                return;
            }
            attach(db);
            notifyChanged();
        });
    }

    private void attach(FirebaseDatabase db) {
        detach();
        treeRef = db.getReference("ksm/tasks");
        treeListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                core.onTree(snapshot.getValue());
                retryDelayMs = 0;
                saveCopy();
                notifyChanged();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                String msg = friendly(error.toException());
                KLog.w(TAG, "Live task listener stopped: " + msg);
                detach();
                core.onError(msg);
                notifyChanged();
                scheduleRetry();
            }
        };
        attachedDb = db;
        treeRef.addValueEventListener(treeListener);
        core.setListening(true);
        KLog.i(TAG, "Live task listener attached");
    }

    private void detach() {
        if (treeRef != null && treeListener != null) {
            try {
                treeRef.removeEventListener(treeListener);
            } catch (RuntimeException ignored) {
                // the old Firebase app may already be gone
            }
        }
        treeRef = null;
        treeListener = null;
        attachedDb = null;
        core.setListening(false);
    }

    private void scheduleRetry() {
        retryDelayMs = retryDelayMs <= 0 ? RETRY_FIRST_MS : Math.min(RETRY_MAX_MS, retryDelayMs * 2);
        main.removeCallbacks(retry);
        main.postDelayed(retry, retryDelayMs);
    }

    private void saveCopy() {
        final String text = core.cacheJson();
        writer.execute(new Runnable() {
            @Override
            public void run() {
                cacheFile.write(text);
            }
        });
    }

    private static String friendly(Exception e) {
        String m = e == null ? "unknown error" : String.valueOf(e.getMessage());
        String low = m.toLowerCase();
        if (low.contains("permission")) {
            return "Firebase refused the read (permission denied). Sign in as the owner account.";
        }
        if (low.contains("offline") || low.contains("network") || low.contains("unavailable")) {
            return "The phone is offline or Firebase cannot be reached.";
        }
        return "Reading the tasks failed: " + m;
    }
}
