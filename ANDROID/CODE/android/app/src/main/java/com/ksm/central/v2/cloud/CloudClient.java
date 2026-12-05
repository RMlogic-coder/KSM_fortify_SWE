package com.ksm.central.v2.cloud;

import android.content.Context;

import androidx.annotation.NonNull;

import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;
import com.ksm.central.v2.core.FirebaseConfig;
import com.ksm.central.v2.core.SettingsRepository;
import com.ksm.central.v2.util.KLog;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The phone's one connection to Firebase. The Firebase app is built at run time from the saved values (no
 * google-services plugin), under the name "ksm". When the saved values change, the old app is deleted and rebuilt, so no
 * restart is needed.
 */
public final class CloudClient {
    private static final String TAG = "Cloud";
    private static final String APP_NAME = "ksm";

    /** Told when the connection state or the sign-in state changes. Called on the main thread. */
    public interface Listener {
        void onCloudChanged();
    }

    /** Result of an asynchronous step. Called on the main thread. */
    public interface Callback {
        void done(boolean ok, String message);
    }

    private final Context context;
    private final SettingsRepository settings;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private FirebaseApp app;
    private FirebaseAuth auth;
    private FirebaseDatabase database;
    private String appKey = "";
    private boolean connected = false;
    private ValueEventListener connectionListener;
    private FirebaseAuth.AuthStateListener authListener;

    public CloudClient(Context context, SettingsRepository settings) {
        this.context = context.getApplicationContext();
        this.settings = settings;
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void fire() {
        for (Listener l : listeners) {
            l.onCloudChanged();
        }
    }

    /**
     * Makes sure the Firebase app exists and matches the saved values.
     * @return "" when ready, otherwise a sentence that says what is missing or what went wrong
     */
    public synchronized String ensure() {
        FirebaseConfig cfg = FirebaseConfig.from(settings);
        List<String> missing = cfg.missingAppValues();
        if (!missing.isEmpty()) {
            return "Firebase is not set up yet. Missing: " + String.join(", ", missing)
                    + ". Use \"Import google-services.json\" in Settings.";
        }
        if (app != null && cfg.appKey().equals(appKey)) {
            return "";
        }
        try {
            teardown();
            for (FirebaseApp existing : FirebaseApp.getApps(context)) {
                if (APP_NAME.equals(existing.getName())) {
                    existing.delete();
                }
            }
            FirebaseOptions options = new FirebaseOptions.Builder()
                    .setApplicationId(cfg.appId)
                    .setApiKey(cfg.apiKey)
                    .setDatabaseUrl(cfg.databaseUrl)
                    .setProjectId(cfg.projectId)
                    .build();
            app = FirebaseApp.initializeApp(context, options, APP_NAME);
            auth = FirebaseAuth.getInstance(app);
            database = FirebaseDatabase.getInstance(app, cfg.databaseUrl);
            appKey = cfg.appKey();
            attachListeners();
            KLog.i(TAG, "Firebase app started for project " + cfg.projectId);
            return "";
        } catch (RuntimeException e) {
            app = null;
            auth = null;
            database = null;
            appKey = "";
            KLog.e(TAG, "Could not start Firebase", e);
            return "Could not start Firebase: " + e.getMessage();
        }
    }

    private void attachListeners() {
        connected = false;
        connectionListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                boolean now = Boolean.TRUE.equals(snapshot.getValue(Boolean.class));
                if (now != connected) {
                    connected = now;
                    KLog.i(TAG, connected ? "Connected to Firebase" : "Disconnected from Firebase");
                    fire();
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                KLog.w(TAG, "Connection watch cancelled: " + error.getMessage());
            }
        };
        database.getReference(".info/connected").addValueEventListener(connectionListener);
        authListener = new FirebaseAuth.AuthStateListener() {
            @Override
            public void onAuthStateChanged(@NonNull FirebaseAuth firebaseAuth) {
                fire();
            }
        };
        auth.addAuthStateListener(authListener);
    }

    private void teardown() {
        try {
            if (database != null && connectionListener != null) {
                database.getReference(".info/connected").removeEventListener(connectionListener);
            }
            if (auth != null && authListener != null) {
                auth.removeAuthStateListener(authListener);
            }
        } catch (RuntimeException ignored) {
            // the old app may already be gone
        }
        connectionListener = null;
        authListener = null;
        app = null;
        auth = null;
        database = null;
        appKey = "";
        connected = false;
    }

    public synchronized boolean isReady() {
        return app != null;
    }

    public synchronized boolean isConnected() {
        return connected;
    }

    /** Only valid after {@link #ensure()} returned "". */
    public synchronized FirebaseAuth auth() {
        return auth;
    }

    /** Only valid after {@link #ensure()} returned "". */
    public synchronized FirebaseDatabase database() {
        return database;
    }

    /** Reads ksm/meta/schema (the proof that sign-in works and the rules let the owner read). */
    public void readSchema(final Callback cb) {
        String problem = ensure();
        if (!problem.isEmpty()) {
            cb.done(false, problem);
            return;
        }
        database().getReference("ksm/meta/schema").get().addOnCompleteListener(task -> {
            if (task.isSuccessful()) {
                Object v = task.getResult().getValue();
                if (v == null) {
                    cb.done(false, "ksm/meta/schema is empty. Is this the right database?");
                } else {
                    cb.done(true, "ksm/meta/schema = " + v);
                }
            } else {
                cb.done(false, friendlyReadError(task.getException()));
            }
        });
    }

    static String friendlyReadError(Exception e) {
        String m = e == null ? "unknown error" : String.valueOf(e.getMessage());
        String low = m.toLowerCase();
        if (low.contains("permission")) {
            return "Firebase refused the read (permission denied). Sign in as the owner account.";
        }
        if (low.contains("offline")) {
            return "The phone is offline or Firebase cannot be reached.";
        }
        return "Read failed: " + m;
    }
}
