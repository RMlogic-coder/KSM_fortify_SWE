package com.ksm.central.v2.cloud;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.tasks.Task;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.Transaction;
import com.ksm.central.v2.core.CloudErrors;
import com.ksm.central.v2.core.CloudException;
import com.ksm.central.v2.core.CloudStore;
import com.ksm.central.v2.core.FirebaseValues;
import com.ksm.central.v2.core.TransactionAbort;
import com.ksm.central.v2.util.KLog;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The real {@link CloudStore}: Firebase Realtime Database, one blocking call at a time. {@code TaskOps} was written and tested against
 * this interface, so this class stays thin (value conversion and error sorting are unit tested in {@code core/}).
 * <p>
 * Every method BLOCKS until Firebase answers or {@link #TIMEOUT_S} seconds pass, so it must be called from a background thread, never
 * from the main thread. A timeout throws {@link CloudException} (UNREACHABLE): the operation layer then queues the change.
 * <p>
 * Behaviour to verify on a phone (phase A6): when the phone is offline the SDK may keep a write or transaction and send it later, even
 * after this class has given up waiting. That is safe for the operations {@code TaskOps} makes (add, move, delete, history entries are
 * idempotent, and the app's own queue replays them), and this class RECORDS in the log what really happens: a give-up is logged, and so
 * is a late answer from the SDK for a write that was given up on (\"late answer\"). The Debug tab shows both.
 */
public final class FirebaseCloudStore implements CloudStore {
    public static final long TIMEOUT_S = 15;
    private static final String TAG = "CloudStore";

    private final CloudClient cloud;

    public FirebaseCloudStore(CloudClient cloud) {
        this.cloud = cloud;
    }

    private DatabaseReference ref(String path) {
        String problem = cloud.ensure();
        if (!problem.isEmpty()) {
            throw new CloudException(problem);
        }
        FirebaseDatabase db = cloud.database();
        if (db == null) {
            throw new CloudException("Firebase is not set up.");
        }
        return db.getReference(path);
    }

    private static CloudException timeout() {
        return new CloudException("Firebase did not answer in time. The phone may be offline.");
    }

    /** Waits for the answer; on a time-out marks the call as given up (so a late answer can be logged) and throws. */
    private static void await(CountDownLatch latch, AtomicBoolean gaveUp, String what) {
        try {
            if (!latch.await(TIMEOUT_S, TimeUnit.SECONDS)) {
                gaveUp.set(true);
                KLog.w(TAG, what + ": no answer in " + TIMEOUT_S + " s (offline?). The change is kept in the queue; the SDK may still send its own copy later.");
                throw timeout();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CloudException("The change was interrupted.");
        }
    }

    private static void late(String what, long startedMs, String outcome) {
        KLog.i(TAG, "Late answer for " + what + " after " + (System.currentTimeMillis() - startedMs) / 1000 + " s: " + outcome
                + " (the SDK delivered it after the app gave up; the queued copy will find it already done)");
    }

    @Override
    public Object get(String path) {
        DatabaseReference r = ref(path);
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Task<DataSnapshot>> out = new AtomicReference<>();
        r.get().addOnCompleteListener(new com.google.android.gms.tasks.OnCompleteListener<DataSnapshot>() {
            @Override
            public void onComplete(@NonNull Task<DataSnapshot> task) {
                out.set(task);
                latch.countDown();
            }
        });
        await(latch, new AtomicBoolean(false), "read " + path);
        Task<DataSnapshot> t = out.get();
        if (!t.isSuccessful()) {
            Exception e = t.getException();
            String msg = e == null ? "" : String.valueOf(e.getMessage());
            CloudException.Kind kind = CloudErrors.kindForMessage(msg);
            throw new CloudException(kind, kind == CloudException.Kind.REJECTED
                    ? CloudErrors.messageFor(CloudErrors.PERMISSION_DENIED)
                    : "Could not read from Firebase. Check your internet connection.");
        }
        return FirebaseValues.fromFirebase(t.getResult().getValue());
    }

    @Override
    public void update(String path, Map<String, Object> mapping) {
        DatabaseReference r = ref(path);
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<DatabaseError> err = new AtomicReference<>();
        final AtomicBoolean gaveUp = new AtomicBoolean(false);
        final long started = System.currentTimeMillis();
        final String what = "write " + path;
        r.updateChildren(FirebaseValues.toFirebaseMap(mapping), new DatabaseReference.CompletionListener() {
            @Override
            public void onComplete(@Nullable DatabaseError error, @NonNull DatabaseReference ref) {
                err.set(error);
                if (gaveUp.get()) {
                    late(what, started, error == null ? "accepted" : "refused, code " + error.getCode());
                }
                latch.countDown();
            }
        });
        await(latch, gaveUp, what);
        DatabaseError e = err.get();
        if (e != null) {
            throw CloudErrors.exceptionFor(e.getCode());
        }
    }

    @Override
    public TxResult transaction(String path, final TxFunction fn) {
        DatabaseReference r = ref(path);
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<DatabaseError> err = new AtomicReference<>();
        final AtomicReference<RuntimeException> thrown = new AtomicReference<>();
        final AtomicReference<Object> value = new AtomicReference<>();
        final boolean[] committed = {false};
        final AtomicBoolean gaveUp = new AtomicBoolean(false);
        final long started = System.currentTimeMillis();
        final String what = "transaction " + path;
        r.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData data) {
                try {
                    Object next = fn.apply(FirebaseValues.fromFirebase(data.getValue()));
                    data.setValue(FirebaseValues.toFirebase(next));
                    return Transaction.success(data);
                } catch (TransactionAbort abort) {
                    return Transaction.abort();
                } catch (RuntimeException bug) {
                    thrown.set(bug);                     // a bug in our own function: report it, do not retry it as a network problem
                    return Transaction.abort();
                }
            }

            @Override
            public void onComplete(@Nullable DatabaseError error, boolean wasCommitted, @Nullable DataSnapshot snapshot) {
                err.set(error);
                committed[0] = wasCommitted;
                value.set(snapshot == null ? null : FirebaseValues.fromFirebase(snapshot.getValue()));
                if (gaveUp.get()) {
                    late(what, started, error != null ? "refused, code " + error.getCode() : wasCommitted ? "committed" : "not needed (already there or already higher)");
                }
                latch.countDown();
            }
        }, true);
        await(latch, gaveUp, what);
        if (thrown.get() != null) {
            throw thrown.get();
        }
        DatabaseError e = err.get();
        if (e != null) {
            throw CloudErrors.exceptionFor(e.getCode());
        }
        return new TxResult(committed[0], value.get());
    }
}
