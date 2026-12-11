package com.umar.nako.data.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Combined post-session evaluation report consumed by Phase 4 ({@code ReportActivity})
 * and persisted to Firestore in Phase 5.
 */
public final class EvaluationReport {

    @NonNull
    private final String sessionId;
    private final long durationSec;
    private final long createdAtEpochMs;
    @NonNull
    private final List<TranscriptTurn> turns;
    private final boolean tooShort;
    @NonNull
    private final ConversationStats stats;
    @Nullable
    private final PronunciationResult pronunciation;
    @Nullable
    private final LanguageEvaluation languageEvaluation;
    @Nullable
    private final String languageErrorMessage;
    private final double overallScore;

    public EvaluationReport(
            @NonNull String sessionId,
            long durationSec,
            long createdAtEpochMs,
            @NonNull List<TranscriptTurn> turns,
            boolean tooShort,
            @NonNull ConversationStats stats,
            @Nullable PronunciationResult pronunciation,
            @Nullable LanguageEvaluation languageEvaluation,
            @Nullable String languageErrorMessage
    ) {
        this.sessionId = sessionId;
        this.durationSec = Math.max(0L, durationSec);
        this.createdAtEpochMs = createdAtEpochMs;
        this.turns = Collections.unmodifiableList(new ArrayList<>(turns));
        this.tooShort = tooShort;
        this.stats = stats;
        this.pronunciation = pronunciation;
        this.languageEvaluation = languageEvaluation;
        this.languageErrorMessage = languageErrorMessage;
        this.overallScore = computeOverallScore(tooShort, pronunciation, languageEvaluation);
    }

    @NonNull
    public String getSessionId() {
        return sessionId;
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

    public boolean isTooShort() {
        return tooShort;
    }

    @NonNull
    public ConversationStats getStats() {
        return stats;
    }

    @Nullable
    public PronunciationResult getPronunciation() {
        return pronunciation;
    }

    @Nullable
    public LanguageEvaluation getLanguageEvaluation() {
        return languageEvaluation;
    }

    @Nullable
    public String getLanguageErrorMessage() {
        return languageErrorMessage;
    }

    /**
     * Normalized 0–100 overall score computed as the mean of all available category scores
     * (Pronunciation, Fluency, Grammar, Vocabulary, Coherence, Relevance).
     */
    public double getOverallScore() {
        return overallScore;
    }

    private static double computeOverallScore(
            boolean tooShort,
            @Nullable PronunciationResult pronunciation,
            @Nullable LanguageEvaluation language
    ) {
        if (tooShort) {
            return 0.0;
        }
        double sum = 0.0;
        int count = 0;

        if (pronunciation != null && pronunciation.isAvailable()) {
            sum += pronunciation.getPronunciationScore();
            count++;
            if (pronunciation.getFluency() != null) {
                sum += pronunciation.getFluency().computeNormalizedScore();
                count++;
            }
        }
        if (language != null) {
            sum += language.getGrammar().getScore() * 10.0;
            sum += language.getVocabulary().getScore() * 10.0;
            sum += language.getCoherence().getScore() * 10.0;
            sum += language.getRelevance().getScore() * 10.0;
            count += 4;
        }
        if (count == 0) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(100.0, sum / count));
    }
}
