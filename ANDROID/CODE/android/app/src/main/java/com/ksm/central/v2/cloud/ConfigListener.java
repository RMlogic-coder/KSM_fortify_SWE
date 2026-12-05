package com.ksm.central.v2.cloud;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;
import com.ksm.central.v2.core.ConfigSync;
import com.ksm.central.v2.core.FirebaseValues;
import com.ksm.central.v2.core.PromptStore;
import com.ksm.central.v2.util.KLog;

import java.util.concurrent.Executor;

/**
 * Phase A8: the ONE live listener on {@code ksm/config}. Thin: it opens and closes the Firebase listener, hands each full snapshot to
 * {@link ConfigSync} (tested in core/) and, once per connection, runs the seed (writes only what does not exist) on the io thread.
 * {@link #kick()} is safe to call often (switch changes, connection changes, the 30 s timer): it does nothing when already attached,
 * and reattaches after a cancelled listener or a rebuilt Firebase app.
 */
public final class ConfigListener {
    private static final String TAG = "Config";

    private final CloudClient cloud;
    private final ConfigSync hub;
    private final ConfigSync.Gate gate;
    private final com.ksm.central.v2.core.CloudStore store;
    private final Executor io;
    private final String who;
    private DatabaseReference ref;
    private ValueEventListener listener;
    private FirebaseDatabase attachedDb;
    private String lastProblem = "";

    public ConfigListener(CloudClient cloud, ConfigSync hub, ConfigSync.Gate gate, com.ksm.central.v2.core.CloudStore store, Executor io, String who) {
        this.cloud = cloud;
        this.hub = hub;
        this.gate = gate;
        this.store = store;
        this.io = io;
        this.who = who;
    }

    public synchronized boolean isListening() {
        return listener != null;
    }

    public synchronized String problem() {
        return lastProblem;
    }

    /** Brings the connection in line with the switches and the sign-in state. */
    public synchronized void kick() {
        if (!gate.promptsOn() && !gate.settingsOn()) {
            detach();
            lastProblem = "";
            return;
        }
        String problem = cloud.ensure();
        if (!problem.isEmpty()) {
            detach();
            lastProblem = problem;
            return;
        }
        if (cloud.auth() == null || cloud.auth().getCurrentUser() == null) {
            detach();
            lastProblem = "Not signed in.";
            return;
        }
        FirebaseDatabase db = cloud.database();
        if (listener != null && attachedDb == db) {
            return;
        }
        attach(db);
    }

    private void attach(FirebaseDatabase db) {
        detach();
        ref = db.getReference(PromptStore.CONFIG_ROOT);
        listener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                hub.onTree(FirebaseValues.fromFirebase(snapshot.getValue()));
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                KLog.w(TAG, "Live configuration stopped: " + error.getMessage());
                synchronized (ConfigListener.this) {
                    lastProblem = "Live configuration stopped: " + error.getMessage();
                    detach();                                  // the next kick() opens it again
                }
            }
        };
        attachedDb = db;
        lastProblem = "";
        hub.forgetLast();
        ref.addValueEventListener(listener);
        KLog.i(TAG, "Live configuration listener attached");
        io.execute(new Runnable() {
            @Override
            public void run() {
                String problem = hub.seedAll(store, who);
                if (!problem.isEmpty()) {
                    KLog.w(TAG, "Seeding the shared configuration: " + problem);
                }
            }
        });
    }

    private void detach() {
        if (ref != null && listener != null) {
            try {
                ref.removeEventListener(listener);
            } catch (RuntimeException ignored) {
                // the old Firebase app may already be gone
            }
        }
        ref = null;
        listener = null;
        attachedDb = null;
    }
}
