package com.umar.nako.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.data.model.EvaluationReport;
import com.umar.nako.data.model.TranscriptTurn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Holds the most recently completed live conversation session and evaluation report in memory
 * so the evaluation and report screens (Phase 3+) can read the local WAV file path, ordered
 * transcript turns, and evaluated results without passing large objects through Intent extras.
 */
public final class ConversationSessionStore {

    public static final class SessionRecord {
        @NonNull
        private final String sessionId;
        @NonNull
        private final String wavFilePath;
        private final long durationSec;
        private final long createdAtEpochMs;
        @NonNull
        private final List<TranscriptTurn> turns;

        public SessionRecord(
                @NonNull String sessionId,
                @NonNull String wavFilePath,
                long durationSec,
                long createdAtEpochMs,
                @NonNull List<TranscriptTurn> turns
        ) {
            this.sessionId = sessionId;
            this.wavFilePath = wavFilePath;
            this.durationSec = Math.max(0L, durationSec);
            this.createdAtEpochMs = createdAtEpochMs;
            this.turns = Collections.unmodifiableList(new ArrayList<>(turns));
        }

        @NonNull
        public String getSessionId() {
            return sessionId;
        }

        @NonNull
        public String getWavFilePath() {
            return wavFilePath;
        }

        public long getDurationSec() {
            return durationSec;
        }

        public long getCreatedAtEpochMs() {
            return createdAtEpochMs;
        }

        @NonNull
        public List<TranscriptTurn> getTurns() {
            return turns;
        }
    }

    private static final ConversationSessionStore INSTANCE = new ConversationSessionStore();

    @Nullable
    private volatile SessionRecord latestSession;
    @Nullable
    private volatile EvaluationReport latestReport;

    private ConversationSessionStore() {
    }

    @NonNull
    public static ConversationSessionStore getInstance() {
        return INSTANCE;
    }

    public void setLatestSession(@Nullable SessionRecord record) {
        this.latestSession = record;
    }

    @Nullable
    public SessionRecord getLatestSession() {
        return latestSession;
    }

    public void setLatestReport(@Nullable EvaluationReport report) {
        this.latestReport = report;
    }

    @Nullable
    public EvaluationReport getLatestReport() {
        return latestReport;
    }
}
