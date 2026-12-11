package com.umar.nako.ui;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.data.model.ConversationStats;
import com.umar.nako.data.model.EvaluationReport;

/**
 * Immutable UI state for {@link EvaluatingActivity}.
 */
public final class EvaluatingUiState {

    public enum Status {
        EVALUATING,
        TOO_SHORT,
        ERROR,
        READY
    }

    @NonNull
    private final Status status;
    private final boolean statsDone;
    private final boolean pronunciationDone;
    private final boolean languageDone;
    @Nullable
    private final ConversationStats stats;
    @Nullable
    private final EvaluationReport report;
    @Nullable
    private final String errorMessage;

    public EvaluatingUiState(
            @NonNull Status status,
            boolean statsDone,
            boolean pronunciationDone,
            boolean languageDone,
            @Nullable ConversationStats stats,
            @Nullable EvaluationReport report,
            @Nullable String errorMessage
    ) {
        this.status = status;
        this.statsDone = statsDone;
        this.pronunciationDone = pronunciationDone;
        this.languageDone = languageDone;
        this.stats = stats;
        this.report = report;
        this.errorMessage = errorMessage;
    }

    @NonNull
    public static EvaluatingUiState initial() {
        return new EvaluatingUiState(Status.EVALUATING, false, false, false, null, null, null);
    }

    @NonNull
    public Status getStatus() {
        return status;
    }

    public boolean isStatsDone() {
        return statsDone;
    }

    public boolean isPronunciationDone() {
        return pronunciationDone;
    }

    public boolean isLanguageDone() {
        return languageDone;
    }

    @Nullable
    public ConversationStats getStats() {
        return stats;
    }

    @Nullable
    public EvaluationReport getReport() {
        return report;
    }

    @Nullable
    public String getErrorMessage() {
        return errorMessage;
    }
}
