package com.umar.nako.data;

import androidx.annotation.NonNull;

import com.umar.nako.data.model.ConversationStats;
import com.umar.nako.data.model.PronunciationResult;
import com.umar.nako.data.model.TranscriptTurn;
import com.umar.nako.util.ConversationStatsCalculator;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Realistic mock pronunciation + fluency repository used while the FastAPI wav2vec2 backend
 * is still under development ({@link BackendConfig#USE_MOCK_BACKEND} {@code == true}).
 */
public class MockPronunciationRepository implements PronunciationRepository {

    private static final long SIMULATED_DELAY_MS = 900L;

    @NonNull
    @Override
    public PronunciationResult evaluate(@NonNull File wavFile, @NonNull List<TranscriptTurn> turns)
            throws IOException {
        try {
            Thread.sleep(SIMULATED_DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Pronunciation analysis cancelled.", e);
        }

        ConversationStats stats = ConversationStatsCalculator.calculate(turns);
        String userTextLower = ConversationStatsCalculator.extractUserTranscriptText(turns)
                .toLowerCase(Locale.US);

        double speakingSec = stats.getUserSpeakingMs() > 0L
                ? Math.max(4.0, stats.getUserSpeakingMs() / 1000.0)
                : Math.max(8.0, stats.getUserWordCount() / 2.1);

        double wpm = stats.getUserWordCount() > 0
                ? Math.max(75.0, Math.min(180.0, (stats.getUserWordCount() * 60.0) / speakingSec))
                : 118.0;

        int pauseCount = Math.max(2, stats.getUserTurnCount() + 2);
        int longPauses = stats.getUserTurnCount() >= 3 ? 2 : 1;
        double avgPauseSec = 0.65;

        Map<String, Integer> fillers = new LinkedHashMap<>();
        int umCount = countOccurrences(userTextLower, "um");
        int uhCount = countOccurrences(userTextLower, "uh");
        int likeCount = countOccurrences(userTextLower, "like");
        if (umCount == 0 && uhCount == 0 && stats.getUserWordCount() >= 25) {
            umCount = 1;
        }
        fillers.put("um", umCount);
        fillers.put("uh", uhCount);
        fillers.put("like", likeCount);

        List<PronunciationResult.WordError> wordErrors = buildContextualWordErrors(userTextLower);
        List<String> problemSounds = Arrays.asList("/θ/ (th)", "/v/ vs /w/", "Final consonant clusters");

        PronunciationResult.FluencyMetrics fluency = new PronunciationResult.FluencyMetrics(
                round1(wpm),
                pauseCount,
                avgPauseSec,
                longPauses,
                fillers,
                round1(speakingSec)
        );

        return PronunciationResult.available(
                78.5,
                wordErrors,
                problemSounds,
                fluency
        );
    }

    @NonNull
    private static List<PronunciationResult.WordError> buildContextualWordErrors(
            @NonNull String userTextLower
    ) {
        List<PronunciationResult.WordError> errors = new ArrayList<>();

        if (userTextLower.contains("think") || userTextLower.contains("thought")) {
            String w = userTextLower.contains("think") ? "think" : "thought";
            String expected = "think".equals(w) ? "TH IH NG K" : "TH AO T";
            String heard = "think".equals(w) ? "T IH NG K" : "T AO T";
            errors.add(new PronunciationResult.WordError(
                    w,
                    expected,
                    heard,
                    "Place your tongue tip gently between your upper and lower teeth for the soft 'th' sound instead of using a hard 't'.",
                    0.86
            ));
        }

        if (userTextLower.contains("work") || userTextLower.contains("very") || userTextLower.contains("world")) {
            String w = userTextLower.contains("very") ? "very"
                    : (userTextLower.contains("world") ? "world" : "work");
            if ("very".equals(w)) {
                errors.add(new PronunciationResult.WordError(
                        "very",
                        "V EH R IY",
                        "W EH R IY",
                        "Touch your upper teeth lightly to your lower lip to buzz the 'v' sound rather than rounding your lips like 'w'.",
                        0.79
                ));
            } else {
                errors.add(new PronunciationResult.WordError(
                        w,
                        "W ER K",
                        "V ER K",
                        "Round your lips forward without biting your lower lip for 'w', and curl your tongue slightly back for the American 'r'.",
                        0.44
                ));
            }
        }

        if (errors.isEmpty()) {
            errors.add(new PronunciationResult.WordError(
                    "think",
                    "TH IH NG K",
                    "T IH NG K",
                    "Let air flow gently with your tongue tip touching your upper teeth for 'th' instead of stopping it like 't'.",
                    0.84
            ));
            errors.add(new PronunciationResult.WordError(
                    "comfortable",
                    "K AH M F ER T AH B AH L",
                    "K AH M F AO R T EY B AH L",
                    "Stress the first syllable and keep the middle syllables light: 'KUMF-ter-bul'.",
                    0.46
            ));
        } else if (errors.size() == 1) {
            errors.add(new PronunciationResult.WordError(
                    "comfortable",
                    "K AH M F ER T AH B AH L",
                    "K AH M F AO R T EY B AH L",
                    "Keep the stress on the first syllable ('KUMF-ter-bul') and soften the unstressed vowel sounds.",
                    0.45
            ));
        }

        return errors;
    }

    private static int countOccurrences(@NonNull String text, @NonNull String token) {
        if (text.isEmpty()) {
            return 0;
        }
        String padded = " " + text.replaceAll("[^a-z0-9']+", " ") + " ";
        String target = " " + token + " ";
        int count = 0;
        int idx = 0;
        while ((idx = padded.indexOf(target, idx)) != -1) {
            count++;
            idx += token.length();
        }
        return count;
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
