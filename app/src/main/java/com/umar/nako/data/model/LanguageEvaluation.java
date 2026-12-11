package com.umar.nako.data.model;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Structured language feedback returned by the non-live Gemini examiner call.
 * All rubric scores use a 0–10 scale.
 */
public final class LanguageEvaluation {

    public static final class GrammarError {
        @NonNull
        private final String original;
        @NonNull
        private final String corrected;
        @NonNull
        private final String category;
        @NonNull
        private final String explanation;

        public GrammarError(
                @NonNull String original,
                @NonNull String corrected,
                @NonNull String category,
                @NonNull String explanation
        ) {
            this.original = original;
            this.corrected = corrected;
            this.category = category;
            this.explanation = explanation;
        }

        @NonNull
        public String getOriginal() {
            return original;
        }

        @NonNull
        public String getCorrected() {
            return corrected;
        }

        @NonNull
        public String getCategory() {
            return category;
        }

        @NonNull
        public String getExplanation() {
            return explanation;
        }
    }

    public static final class GrammarFeedback {
        private final double score;
        @NonNull
        private final List<GrammarError> errors;
        @NonNull
        private final String mostCommonCategory;

        public GrammarFeedback(
                double score,
                @NonNull List<GrammarError> errors,
                @NonNull String mostCommonCategory
        ) {
            this.score = clampScore10(score);
            this.errors = Collections.unmodifiableList(new ArrayList<>(errors));
            this.mostCommonCategory = mostCommonCategory;
        }

        public double getScore() {
            return score;
        }

        @NonNull
        public List<GrammarError> getErrors() {
            return errors;
        }

        @NonNull
        public String getMostCommonCategory() {
            return mostCommonCategory;
        }
    }

    public static final class VocabularyUpgrade {
        @NonNull
        private final String used;
        @NonNull
        private final String better;

        public VocabularyUpgrade(@NonNull String used, @NonNull String better) {
            this.used = used;
            this.better = better;
        }

        @NonNull
        public String getUsed() {
            return used;
        }

        @NonNull
        public String getBetter() {
            return better;
        }
    }

    public static final class VocabularyFeedback {
        private final double score;
        @NonNull
        private final String rangeComment;
        @NonNull
        private final List<String> repeatedWords;
        @NonNull
        private final List<VocabularyUpgrade> suggestedUpgrades;

        public VocabularyFeedback(
                double score,
                @NonNull String rangeComment,
                @NonNull List<String> repeatedWords,
                @NonNull List<VocabularyUpgrade> suggestedUpgrades
        ) {
            this.score = clampScore10(score);
            this.rangeComment = rangeComment;
            this.repeatedWords = Collections.unmodifiableList(new ArrayList<>(repeatedWords));
            this.suggestedUpgrades = Collections.unmodifiableList(new ArrayList<>(suggestedUpgrades));
        }

        public double getScore() {
            return score;
        }

        @NonNull
        public String getRangeComment() {
            return rangeComment;
        }

        @NonNull
        public List<String> getRepeatedWords() {
            return repeatedWords;
        }

        @NonNull
        public List<VocabularyUpgrade> getSuggestedUpgrades() {
            return suggestedUpgrades;
        }
    }

    public static final class CoherenceFeedback {
        private final double score;
        @NonNull
        private final String comment;
        @NonNull
        private final String evidence;

        public CoherenceFeedback(double score, @NonNull String comment, @NonNull String evidence) {
            this.score = clampScore10(score);
            this.comment = comment;
            this.evidence = evidence;
        }

        public double getScore() {
            return score;
        }

        @NonNull
        public String getComment() {
            return comment;
        }

        @NonNull
        public String getEvidence() {
            return evidence;
        }
    }

    public static final class SimpleDimensionFeedback {
        private final double score;
        @NonNull
        private final String comment;

        public SimpleDimensionFeedback(double score, @NonNull String comment) {
            this.score = clampScore10(score);
            this.comment = comment;
        }

        public double getScore() {
            return score;
        }

        @NonNull
        public String getComment() {
            return comment;
        }
    }

    @NonNull
    private final String sessionTitle;
    @NonNull
    private final List<String> topicsDiscussed;
    @NonNull
    private final GrammarFeedback grammar;
    @NonNull
    private final VocabularyFeedback vocabulary;
    @NonNull
    private final CoherenceFeedback coherence;
    @NonNull
    private final SimpleDimensionFeedback relevance;
    @NonNull
    private final SimpleDimensionFeedback sentenceComplexity;
    @NonNull
    private final SimpleDimensionFeedback interaction;
    @NonNull
    private final String overallSummary;
    @NonNull
    private final List<String> top3ToPractice;

    public LanguageEvaluation(
            @NonNull String sessionTitle,
            @NonNull List<String> topicsDiscussed,
            @NonNull GrammarFeedback grammar,
            @NonNull VocabularyFeedback vocabulary,
            @NonNull CoherenceFeedback coherence,
            @NonNull SimpleDimensionFeedback relevance,
            @NonNull SimpleDimensionFeedback sentenceComplexity,
            @NonNull SimpleDimensionFeedback interaction,
            @NonNull String overallSummary,
            @NonNull List<String> top3ToPractice
    ) {
        this.sessionTitle = sessionTitle;
        this.topicsDiscussed = Collections.unmodifiableList(new ArrayList<>(topicsDiscussed));
        this.grammar = grammar;
        this.vocabulary = vocabulary;
        this.coherence = coherence;
        this.relevance = relevance;
        this.sentenceComplexity = sentenceComplexity;
        this.interaction = interaction;
        this.overallSummary = overallSummary;
        this.top3ToPractice = Collections.unmodifiableList(new ArrayList<>(top3ToPractice));
    }

    @NonNull
    public String getSessionTitle() {
        return sessionTitle;
    }

    @NonNull
    public List<String> getTopicsDiscussed() {
        return topicsDiscussed;
    }

    @NonNull
    public GrammarFeedback getGrammar() {
        return grammar;
    }

    @NonNull
    public VocabularyFeedback getVocabulary() {
        return vocabulary;
    }

    @NonNull
    public CoherenceFeedback getCoherence() {
        return coherence;
    }

    @NonNull
    public SimpleDimensionFeedback getRelevance() {
        return relevance;
    }

    @NonNull
    public SimpleDimensionFeedback getSentenceComplexity() {
        return sentenceComplexity;
    }

    @NonNull
    public SimpleDimensionFeedback getInteraction() {
        return interaction;
    }

    @NonNull
    public String getOverallSummary() {
        return overallSummary;
    }

    @NonNull
    public List<String> getTop3ToPractice() {
        return top3ToPractice;
    }

    private static double clampScore10(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(10.0, raw));
    }
}
