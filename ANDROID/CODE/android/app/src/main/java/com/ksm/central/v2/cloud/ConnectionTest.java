package com.ksm.central.v2.cloud;

import com.ksm.central.v2.core.OwnerRules;

import java.util.function.Consumer;

/** The "Test connection" button: config, sign-in, owner id, then a read of ksm/meta/schema. Reports step by step. */
public final class ConnectionTest {
    private ConnectionTest() {
    }

    public static void run(final CloudClient cloud, final AuthManager auth, final Consumer<String> report) {
        final StringBuilder out = new StringBuilder();
        String problem = cloud.ensure();
        if (!problem.isEmpty()) {
            out.append("\u2717 Setup: ").append(problem);
            report.accept(out.toString());
            return;
        }
        out.append("\u2713 Firebase values present, app started\n");
        report.accept(out + "\u2026 signing in");
        if (auth.isSignedIn()) {
            out.append("\u2713 Already signed in as ").append(auth.email()).append('\n');
            afterSignIn(cloud, auth, out, report);
            return;
        }
        auth.signIn((ok, message) -> {
            if (!ok) {
                out.append("\u2717 Sign-in: ").append(message);
                report.accept(out.toString());
                return;
            }
            out.append("\u2713 ").append(message).append('\n');
            afterSignIn(cloud, auth, out, report);
        });
    }

    private static void afterSignIn(CloudClient cloud, AuthManager auth, StringBuilder out, Consumer<String> report) {
        if (OwnerRules.isOwner(auth.uid())) {
            out.append("\u2713 This account is the user the database rules trust\n");
        } else {
            out.append("\u2717 This account (uid ").append(auth.uid())
                    .append(") is NOT the user the rules trust, so the published rules would refuse it\n");
        }
        report.accept(out + "\u2026 reading ksm/meta/schema");
        cloud.readSchema((ok, message) -> {
            out.append(ok ? "\u2713 " : "\u2717 ").append(message);
            report.accept(out.toString());
        });
    }
}
