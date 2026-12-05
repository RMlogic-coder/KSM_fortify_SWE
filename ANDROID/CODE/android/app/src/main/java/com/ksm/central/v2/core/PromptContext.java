package com.ksm.central.v2.core;

/** The three settings that fill the placeholders of a prompt (USER_NAME, ASSISTANT_NAME, USER_PROFILE); the Java side of config.USER_NAME etc. */
public final class PromptContext {
    public final String userName;
    public final String assistantName;
    public final String userProfile;

    public PromptContext(String userName, String assistantName, String userProfile) {
        this.userName = userName == null ? "" : userName;
        this.assistantName = assistantName == null ? "" : assistantName;
        this.userProfile = userProfile == null ? "" : userProfile;
    }
}
