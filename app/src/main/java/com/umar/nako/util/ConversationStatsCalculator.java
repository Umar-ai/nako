package com.umar.nako.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.data.model.ConversationStats;
import com.umar.nako.data.model.TranscriptTurn;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes speaking statistics deterministically in plain Java (never delegated to an LLM).
 */
public final class ConversationStatsCalculator {

    /** Conversations with fewer than 20 learner words are marked too short to score reliably. */
    public static final int MIN_EVALUATION_WORDS = 20;

    private static final Pattern WORD_PATTERN = Pattern.compile("[\\p{L}\\p{Nd}]+(?:'[\\p{L}\\p{Nd}]+)*");

    private ConversationStatsCalculator() {
    }

    @NonNull
    public static ConversationStats calculate(@NonNull List<TranscriptTurn> turns) {
        int userWordCount = 0;
        int aiWordCount = 0;
        int userTurnCount = 0;
        int aiTurnCount = 0;
        long userSpeakingMs = 0L;
        long aiSpeakingMs = 0L;
        Set<String> uniqueUserWords = new HashSet<>();

        for (TranscriptTurn turn : turns) {
            List<String> words = extractWords(turn.getText());
            long turnDurationMs = Math.max(0L, turn.getEndMs() - turn.getStartMs());
            if (turn.isUser()) {
                userTurnCount++;
                userWordCount += words.size();
                userSpeakingMs += turnDurationMs;
                for (String w : words) {
                    uniqueUserWords.add(w.toLowerCase(Locale.US));
                }
            } else {
                aiTurnCount++;
                aiWordCount += words.size();
                aiSpeakingMs += turnDurationMs;
            }
        }

        double avgWordsPerUserTurn = userTurnCount > 0
                ? ((double) userWordCount / (double) userTurnCount)
                : 0.0;

        double typeTokenRatio = userWordCount > 0
                ? ((double) uniqueUserWords.size() / (double) userWordCount)
                : 0.0;

        long totalSpeakingMs = userSpeakingMs + aiSpeakingMs;
        double userShare;
        double aiShare;
        if (totalSpeakingMs > 0L) {
            userShare = (userSpeakingMs * 100.0) / totalSpeakingMs;
            aiShare = 100.0 - userShare;
        } else if (userWordCount + aiWordCount > 0) {
            // Fallback to word share only when all turn durations are 0 ms.
            int totalWords = userWordCount + aiWordCount;
            userShare = (userWordCount * 100.0) / totalWords;
            aiShare = 100.0 - userShare;
        } else {
            userShare = 0.0;
            aiShare = 0.0;
        }

        return new ConversationStats(
                userWordCount,
                aiWordCount,
                userTurnCount,
                aiTurnCount,
                avgWordsPerUserTurn,
                typeTokenRatio,
                userSpeakingMs,
                aiSpeakingMs,
                userShare,
                aiShare
        );
    }

    public static boolean isTooShort(@NonNull ConversationStats stats) {
        return stats.getUserWordCount() < MIN_EVALUATION_WORDS;
    }

    @NonNull
    public static List<String> extractWords(@Nullable String text) {
        if (text == null || text.trim().isEmpty()) {
            return new ArrayList<>();
        }
        List<String> words = new ArrayList<>();
        Matcher matcher = WORD_PATTERN.matcher(text);
        while (matcher.find()) {
            words.add(matcher.group());
        }
        return words;
    }

    @NonNull
    public static String extractUserTranscriptText(@NonNull List<TranscriptTurn> turns) {
        StringBuilder sb = new StringBuilder();
        for (TranscriptTurn turn : turns) {
            if (turn.isUser()) {
                String trimmed = turn.getText().trim();
                if (!trimmed.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append(trimmed);
                }
            }
        }
        return sb.toString();
    }
}
