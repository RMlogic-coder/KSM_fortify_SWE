package com.ksm.central.v2.core;

/** One prepared phone image (A12): the JPEG sent to Gemini and a small local preview. Held in memory only; never stored or sent to Firebase. */
public final class ScanImage {
    public final byte[] jpeg;
    public final byte[] preview;
    public final int origWidth;
    public final int origHeight;
    public final int sentWidth;
    public final int sentHeight;
    public final String source;

    public ScanImage(byte[] jpeg, byte[] preview, int origWidth, int origHeight, int sentWidth, int sentHeight, String source) {
        this.jpeg = jpeg;
        this.preview = preview;
        this.origWidth = origWidth;
        this.origHeight = origHeight;
        this.sentWidth = sentWidth;
        this.sentHeight = sentHeight;
        this.source = source;
    }
}
