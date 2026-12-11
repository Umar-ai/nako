package com.umar.nako.data.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pronunciation and fluency analysis result from the backend (or mock backend).
 * When the backend is unreachable or returns an error, {@link #isAvailable()} is {@code false}
 * so the report screen can mark pronunciation "unavailable" while still showing all other feedback.
 */
public final class PronunciationResult {

    public static final class WordError {
        @NonNull
        private final String word;
        @NonNull
        private final String expectedPhonemes;
        @NonNull
        private final String heardPhonemes;
        @NonNull
        private final String tip;
        private final double confidence;

        public WordError(
                @NonNull String word,
                @NonNull String expectedPhonemes,
                @NonNull String heardPhonemes,
                @NonNull String tip,
                double confidence
        ) {
            this.word = word;
            this.expectedPhonemes = expectedPhonemes;
            this.heardPhonemes = heardPhonemes;
            this.tip = tip;
            this.confidence = Math.max(0.0, Math.min(1.0, confidence));
        }

        @NonNull
        public String getWord() {
            return word;
        }

        @NonNull
        public String getExpectedPhonemes() {
            return expectedPhonemes;
        }

        @NonNull
        public String getHeardPhonemes() {
            return heardPhonemes;
        }

        @NonNull
        public String getTip() {
            return tip;
        }

        public double getConfidence() {
            return confidence;
        }

        public boolean isUncertain() {
            return confidence < 0.5;
        }
    }

    public static final class FluencyMetrics {
        private final double wordsPerMinute;
        private final int pauseCount;
        private final double avgPauseSec;
        private final int longPauses;
        @NonNull
        private final Map<String, Integer> fillerWords;
        private final double speakingTimeSec;

        public FluencyMetrics(
                double wordsPerMinute,
                int pauseCount,
                double avgPauseSec,
                int longPauses,
                @NonNull Map<String, Integer> fillerWords,
                double speakingTimeSec
        ) {
            this.wordsPerMinute = Math.max(0.0, wordsPerMinute);
            this.pauseCount = Math.max(0, pauseCount);
            this.avgPauseSec = Math.max(0.0, avgPauseSec);
            this.longPauses = Math.max(0, longPauses);
            this.fillerWords = Collections.unmodifiableMap(new LinkedHashMap<>(fillerWords));
            this.speakingTimeSec = Math.max(0.0, speakingTimeSec);
        }

        public double getWordsPerMinute() {
            return wordsPerMinute;
        }

        public int getPauseCount() {
            return pauseCount;
        }

        public double getAvgPauseSec() {
            return avgPauseSec;
        }

        public int getLongPauses() {
            return longPauses;
        }

        @NonNull
        public Map<String, Integer> getFillerWords() {
            return fillerWords;
        }

        public double getSpeakingTimeSec() {
            return speakingTimeSec;
        }

        public int getTotalFillerCount() {
            int sum = 0;
            for (Integer count : fillerWords.values()) {
                if (count != null && count > 0) {
                    sum += count;
                }
            }
            return sum;
        }

        /**
         * Derives a normalized 0–100 fluency score from speaking rate, long pauses, and fillers.
         */
        public double computeNormalizedScore() {
            // Ideal conversational learner pace is ~110–155 WPM.
            double paceScore;
            if (wordsPerMinute >= 110.0 && wordsPerMinute <= 155.0) {
                paceScore = 92.0;
            } else if (wordsPerMinute < 110.0) {
                paceScore = Math.max(40.0, 92.0 - (110.0 - wordsPerMinute) * 0.75);
            } else {
                paceScore = Math.max(55.0, 92.0 - (wordsPerMinute - 155.0) * 0.4);
            }
            double pausePenalty = Math.min(22.0, longPauses * 4.5);
            double fillerPenalty = Math.min(18.0, getTotalFillerCount() * 2.5);
            return Math.max(0.0, Math.min(100.0, paceScore - pausePenalty - fillerPenalty));
        }
    }

    private final boolean available;
    @Nullable
    private final String unavailableReason;
    private final double pronunciationScore;
    @NonNull
    private final List<WordError> wordErrors;
    @NonNull
    private final List<String> problemSounds;
    @Nullable
    private final FluencyMetrics fluency;

    private PronunciationResult(
            boolean available,
            @Nullable String unavailableReason,
            double pronunciationScore,
            @NonNull List<WordError> wordErrors,
            @NonNull List<String> problemSounds,
            @Nullable FluencyMetrics fluency
    ) {
        this.available = available;
        this.unavailableReason = unavailableReason;
        this.pronunciationScore = Math.max(0.0, Math.min(100.0, pronunciationScore));
        this.wordErrors = Collections.unmodifiableList(new ArrayList<>(wordErrors));
        this.problemSounds = Collections.unmodifiableList(new ArrayList<>(problemSounds));
        this.fluency = fluency;
    }

    @NonNull
    public static PronunciationResult available(
            double pronunciationScore,
            @NonNull List<WordError> wordErrors,
            @NonNull List<String> problemSounds,
            @NonNull FluencyMetrics fluency
    ) {
        return new PronunciationResult(
                true,
                null,
                pronunciationScore,
                wordErrors,
                problemSounds,
                fluency
        );
    }

    @NonNull
    public static PronunciationResult unavailable(@NonNull String reason) {
        return new PronunciationResult(
                false,
                reason,
                0.0,
                Collections.emptyList(),
                Collections.emptyList(),
                null
        );
    }

    public boolean isAvailable() {
        return available;
    }

    @Nullable
    public String getUnavailableReason() {
        return unavailableReason;
    }

    public double getPronunciationScore() {
        return pronunciationScore;
    }

    @NonNull
    public List<WordError> getWordErrors() {
        return wordErrors;
    }

    @NonNull
    public List<String> getProblemSounds() {
        return problemSounds;
    }

    @Nullable
    public FluencyMetrics getFluency() {
        return fluency;
    }
}
