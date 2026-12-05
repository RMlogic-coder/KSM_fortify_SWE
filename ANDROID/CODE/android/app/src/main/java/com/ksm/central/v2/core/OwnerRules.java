package com.ksm.central.v2.core;

/**
 * The one Firebase user the database rules trust (the same id as in database.rules.json). Not a secret. Used only to tell
 * you early when the account you signed in with is not that user, because then the rules would refuse every read and write.
 */
public final class OwnerRules {
    public static final String OWNER_UID = "xrjnpc7fcCNxCKzqwdwXze94ds02";

    private OwnerRules() {
    }

    public static boolean isOwner(String uid) {
        return OWNER_UID.equals(uid);
    }
}
