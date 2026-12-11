package com.umar.nako.data.model;

import androidx.annotation.NonNull;

/**
 * One spoken turn in a live conversation session.
 * Timestamps are offsets in milliseconds from the start of the session.
 */
public class TranscriptTurn {

    public static final String SPEAKER_USER = "user";
    public static final String SPEAKER_AI = "ai";

    @NonNull
    private final String speaker;
    @NonNull
    private final String text;
    private final long startMs;
    private final long endMs;

    public TranscriptTurn(@NonNull String speaker, @NonNull String text, long startMs, long endMs) {
        this.speaker = speaker;
        this.text = text;
        this.startMs = Math.max(0L, startMs);
        this.endMs = Math.max(this.startMs, endMs);
    }

    @NonNull
    public String getSpeaker() {
        return speaker;
    }

    @NonNull
    public String getText() {
        return text;
    }

    public long getStartMs() {
        return startMs;
    }

    public long getEndMs() {
        return endMs;
    }

    public boolean isUser() {
        return SPEAKER_USER.equals(speaker);
    }
}
