package com.umar.nako.ui;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.data.ConversationSessionStore;
import com.umar.nako.data.model.TranscriptTurn;

import java.util.Collections;
import java.util.List;

/**
 * Immutable UI snapshot exposed by {@link ConversationViewModel} for the live conversation screen.
 */
public final class ConversationUiState {

    public enum Status {
        CONNECTING,
        LISTENING,
        AI_SPEAKING,
        ERROR,
        ENDING
    }

    @NonNull
    private final Status status;
    private final long elapsedSeconds;
    private final float voiceLevel;
    private final boolean transcriptVisible;
    @NonNull
    private final List<TranscriptTurn> turns;
    @Nullable
    private final String liveUserText;
    @Nullable
    private final String liveAiText;
    @Nullable
    private final String errorMessage;
    @Nullable
    private final ConversationSessionStore.SessionRecord completedRecord;

    public ConversationUiState(
            @NonNull Status status,
            long elapsedSeconds,
            float voiceLevel,
            boolean transcriptVisible,
            @NonNull List<TranscriptTurn> turns,
            @Nullable String liveUserText,
            @Nullable String liveAiText,
            @Nullable String errorMessage,
            @Nullable ConversationSessionStore.SessionRecord completedRecord
    ) {
        this.status = status;
        this.elapsedSeconds = Math.max(0L, elapsedSeconds);
        this.voiceLevel = voiceLevel;
        this.transcriptVisible = transcriptVisible;
        this.turns = Collections.unmodifiableList(turns);
        this.liveUserText = liveUserText;
        this.liveAiText = liveAiText;
        this.errorMessage = errorMessage;
        this.completedRecord = completedRecord;
    }

    @NonNull
    public static ConversationUiState initial() {
        return new ConversationUiState(
                Status.CONNECTING,
                0L,
                0f,
                true,
                Collections.emptyList(),
                null,
                null,
                null,
                null
        );
    }

    @NonNull
    public Status getStatus() {
        return status;
    }

    public long getElapsedSeconds() {
        return elapsedSeconds;
    }

    public float getVoiceLevel() {
        return voiceLevel;
    }

    public boolean isTranscriptVisible() {
        return transcriptVisible;
    }

    @NonNull
    public List<TranscriptTurn> getTurns() {
        return turns;
    }

    @Nullable
    public String getLiveUserText() {
        return liveUserText;
    }

    @Nullable
    public String getLiveAiText() {
        return liveAiText;
    }

    @Nullable
    public String getErrorMessage() {
        return errorMessage;
    }

    @Nullable
    public ConversationSessionStore.SessionRecord getCompletedRecord() {
        return completedRecord;
    }
}
