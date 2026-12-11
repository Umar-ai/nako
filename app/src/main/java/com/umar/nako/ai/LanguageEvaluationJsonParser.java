package com.umar.nako.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.data.model.LanguageEvaluation;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Strips optional markdown code fences and parses Gemini's structured examiner JSON into
 * a validated {@link LanguageEvaluation}.
 */
public final class LanguageEvaluationJsonParser {

    private static final int MAX_GRAMMAR_ERRORS = 8;
    private static final int MAX_TOP_PRACTICE = 3;

    private LanguageEvaluationJsonParser() {
    }

    @NonNull
    public static String stripMarkdownFences(@NonNull String rawText) {
        String trimmed = rawText.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline != -1) {
                trimmed = trimmed.substring(firstNewline + 1).trim();
            } else {
                trimmed = trimmed.substring(3).trim();
            }
            int lastFence = trimmed.lastIndexOf("```");
            if (lastFence != -1) {
                trimmed = trimmed.substring(0, lastFence).trim();
            }
        }
        return trimmed;
    }

    @NonNull
    public static LanguageEvaluation parse(@NonNull String rawResponseText) throws JSONException {
        String cleaned = stripMarkdownFences(rawResponseText);
        JSONObject root = new JSONObject(cleaned);

        String sessionTitle = requireNonBlank(root, "session_title", "English Practice Session");
        List<String> topics = readStringList(root.optJSONArray("topics_discussed"), 8);

        // Grammar
        JSONObject grammarObj = root.getJSONObject("grammar");
        double grammarScore = grammarObj.getDouble("score");
        List<LanguageEvaluation.GrammarError> grammarErrors = new ArrayList<>();
        JSONArray errorsArr = grammarObj.optJSONArray("errors");
        if (errorsArr != null) {
            int limit = Math.min(MAX_GRAMMAR_ERRORS, errorsArr.length());
            for (int i = 0; i < limit; i++) {
                JSONObject err = errorsArr.getJSONObject(i);
                String original = err.optString("original", "").trim();
                String corrected = err.optString("corrected", "").trim();
                String category = err.optString("category", "other").trim();
                String explanation = err.optString("explanation", "").trim();
                if (!original.isEmpty() || !corrected.isEmpty()) {
                    grammarErrors.add(new LanguageEvaluation.GrammarError(
                            original,
                            corrected,
                            category.isEmpty() ? "other" : category,
                            explanation
                    ));
                }
            }
        }
        String mostCommonCategory = grammarObj.optString("most_common_category", "none").trim();
        if (mostCommonCategory.isEmpty()) {
            mostCommonCategory = "none";
        }
        LanguageEvaluation.GrammarFeedback grammar = new LanguageEvaluation.GrammarFeedback(
                grammarScore,
                grammarErrors,
                mostCommonCategory
        );

        // Vocabulary
        JSONObject vocabObj = root.getJSONObject("vocabulary");
        double vocabScore = vocabObj.getDouble("score");
        String rangeComment = vocabObj.optString("range_comment", "").trim();
        List<String> repeatedWords = readStringList(vocabObj.optJSONArray("repeated_words"), 10);
        List<LanguageEvaluation.VocabularyUpgrade> upgrades = new ArrayList<>();
        JSONArray upgradesArr = vocabObj.optJSONArray("suggested_upgrades");
        if (upgradesArr != null) {
            for (int i = 0; i < upgradesArr.length(); i++) {
                JSONObject u = upgradesArr.getJSONObject(i);
                String used = u.optString("used", "").trim();
                String better = u.optString("better", "").trim();
                if (!used.isEmpty() && !better.isEmpty()) {
                    upgrades.add(new LanguageEvaluation.VocabularyUpgrade(used, better));
                }
            }
        }
        LanguageEvaluation.VocabularyFeedback vocabulary = new LanguageEvaluation.VocabularyFeedback(
                vocabScore,
                rangeComment,
                repeatedWords,
                upgrades
        );

        // Coherence
        JSONObject coherenceObj = root.getJSONObject("coherence");
        LanguageEvaluation.CoherenceFeedback coherence = new LanguageEvaluation.CoherenceFeedback(
                coherenceObj.getDouble("score"),
                coherenceObj.optString("comment", "").trim(),
                coherenceObj.optString("evidence", "").trim()
        );

        // Relevance
        JSONObject relevanceObj = root.getJSONObject("relevance");
        LanguageEvaluation.SimpleDimensionFeedback relevance = new LanguageEvaluation.SimpleDimensionFeedback(
                relevanceObj.getDouble("score"),
                relevanceObj.optString("comment", "").trim()
        );

        // Sentence complexity
        JSONObject complexityObj = root.getJSONObject("sentence_complexity");
        LanguageEvaluation.SimpleDimensionFeedback sentenceComplexity = new LanguageEvaluation.SimpleDimensionFeedback(
                complexityObj.getDouble("score"),
                complexityObj.optString("comment", "").trim()
        );

        // Interaction
        JSONObject interactionObj = root.getJSONObject("interaction");
        LanguageEvaluation.SimpleDimensionFeedback interaction = new LanguageEvaluation.SimpleDimensionFeedback(
                interactionObj.getDouble("score"),
                interactionObj.optString("comment", "").trim()
        );

        String overallSummary = requireNonBlank(root, "overall_summary", "");
        List<String> top3 = readStringList(root.optJSONArray("top_3_to_practice"), MAX_TOP_PRACTICE);

        return new LanguageEvaluation(
                sessionTitle,
                topics,
                grammar,
                vocabulary,
                coherence,
                relevance,
                sentenceComplexity,
                interaction,
                overallSummary,
                top3
        );
    }

    @NonNull
    private static String requireNonBlank(
            @NonNull JSONObject obj,
            @NonNull String key,
            @NonNull String fallback
    ) throws JSONException {
        String val = obj.getString(key).trim();
        return val.isEmpty() ? fallback : val;
    }

    @NonNull
    private static List<String> readStringList(@Nullable JSONArray arr, int maxItems) {
        List<String> result = new ArrayList<>();
        if (arr == null) {
            return result;
        }
        int limit = Math.min(maxItems, arr.length());
        for (int i = 0; i < limit; i++) {
            String item = arr.optString(i, "").trim();
            if (!item.isEmpty()) {
                result.add(item);
            }
        }
        return result;
    }
}
