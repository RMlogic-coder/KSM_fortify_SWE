package com.ksm.central.v2.cloud;

import com.google.firebase.FirebaseNetworkException;
import com.google.firebase.FirebaseTooManyRequestsException;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException;
import com.google.firebase.auth.FirebaseAuthInvalidUserException;
import com.google.firebase.auth.FirebaseUser;
import com.ksm.central.v2.core.FirebaseConfig;
import com.ksm.central.v2.core.SettingDefs;
import com.ksm.central.v2.core.SettingsRepository;
import com.ksm.central.v2.util.KLog;

/** Email and password sign-in as the owner. The saved email and password come from Settings; the session is kept by Firebase. */
public final class AuthManager {
    private static final String TAG = "Auth";

    private final CloudClient cloud;
    private final SettingsRepository settings;

    public AuthManager(CloudClient cloud, SettingsRepository settings) {
        this.cloud = cloud;
        this.settings = settings;
    }

    public FirebaseUser user() {
        if (!cloud.isReady()) {
            return null;
        }
        return cloud.auth().getCurrentUser();
    }

    public boolean isSignedIn() {
        return user() != null;
    }

    public String uid() {
        FirebaseUser u = user();
        return u == null ? "" : u.getUid();
    }

    public String email() {
        FirebaseUser u = user();
        return u == null || u.getEmail() == null ? "" : u.getEmail();
    }

    public void signIn(final CloudClient.Callback cb) {
        String problem = cloud.ensure();
        if (!problem.isEmpty()) {
            cb.done(false, problem);
            return;
        }
        FirebaseConfig cfg = FirebaseConfig.from(settings);
        if (!cfg.missingSignIn().isEmpty()) {
            cb.done(false, "Enter these in Settings first: " + String.join(", ", cfg.missingSignIn()) + ".");
            return;
        }
        KLog.i(TAG, "Signing in as " + cfg.email);
        cloud.auth().signInWithEmailAndPassword(cfg.email, cfg.password).addOnCompleteListener(task -> {
            if (task.isSuccessful()) {
                if (!settings.getBool(SettingDefs.ENABLE_FIREBASE)) {
                    settings.set(SettingDefs.ENABLE_FIREBASE, "true");
                }
                String uid = uid();
                KLog.i(TAG, "Signed in as " + email() + " (uid " + uid + ")");
                cb.done(true, "Signed in as " + email() + ".");
            } else {
                String text = friendly(task.getException());
                KLog.w(TAG, "Sign-in failed: " + text);
                cb.done(false, text);
            }
        });
    }

    public void signOut() {
        if (cloud.isReady()) {
            cloud.auth().signOut();
            KLog.i(TAG, "Signed out");
        }
    }

    static String friendly(Exception e) {
        if (e instanceof FirebaseAuthInvalidUserException) {
            return "No account with this email. Check the email in Settings.";
        }
        if (e instanceof FirebaseAuthInvalidCredentialsException) {
            return "Wrong email or password. Check them in Settings.";
        }
        if (e instanceof FirebaseNetworkException) {
            return "No internet connection (or Firebase cannot be reached).";
        }
        if (e instanceof FirebaseTooManyRequestsException) {
            return "Too many attempts. Wait a few minutes and try again.";
        }
        if (e instanceof FirebaseAuthException) {
            String code = ((FirebaseAuthException) e).getErrorCode();
            if ("ERROR_OPERATION_NOT_ALLOWED".equals(code)) {
                return "Email/Password sign-in is not enabled in the Firebase console (Authentication, Sign-in method).";
            }
            return "Sign-in failed (" + code + ").";
        }
        return e == null ? "Sign-in failed." : "Sign-in failed: " + e.getMessage();
    }
}
