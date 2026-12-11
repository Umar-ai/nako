package com.umar.nako.ai;

import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.firebase.ai.FirebaseAI;
import com.google.firebase.ai.GenerativeModel;
import com.google.firebase.ai.java.GenerativeModelFutures;
import com.google.firebase.ai.type.Content;
import com.google.firebase.ai.type.GenerateContentResponse;
import com.google.firebase.ai.type.GenerationConfig;
import com.google.firebase.ai.type.GenerativeBackend;
import com.google.firebase.ai.type.RequestOptions;
import com.google.firebase.ai.type.Schema;
import com.google.firebase.ai.type.ThinkingConfig;
import com.google.firebase.ai.type.ThinkingLevel;
import com.umar.nako.data.model.LanguageEvaluation;
import com.umar.nako.data.model.TranscriptTurn;
import com.umar.nako.util.LiveDebugLogger;

import org.json.JSONException;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Evaluates grammar, vocabulary, coherence, relevance, sentence complexity, and interaction
 * using a non-live Gemini structured-JSON call via the Firebase AI Logic SDK.
 */
public class GeminiLanguageEvaluator implements LanguageEvaluationService {

    private static final String TAG = "GeminiLanguageEval";

    /** Fast Gemini 3.x Flash-Lite (default MINIMAL thinking -> lowest structured-JSON latency). */
    public static final String FAST_EVAL_MODEL = "gemini-3.5-flash-lite";

    /** Primary Gemini 3.8 Flash (configured with ThinkingLevel.LOW for fast JSON evaluation). */
    public static final String PRIMARY_EVAL_MODEL = "gemini-3.8-flash";

    /** Safety fallback for projects where 2.5 Flash is the active stable model. */
    public static final String LEGACY_FALLBACK_MODEL = "gemini-2.5-flash";

    private static final long PRIMARY_TIMEOUT_MS = 15_000L;
    private static final long FALLBACK_TIMEOUT_MS = 18_000L;
    private static final int MAX_OUTPUT_TOKENS = 4096;

    /** Exact examiner prompt required by Feature 1 specification. */
    public static final String EXAMINER_PROMPT =
            "You are an English examiner. Evaluate ONLY the learner's turns. Use the AI's lines "
                    + "only as context for judging whether the learner's answers fit the conversation. "
                    + "Ignore punctuation and capitalization. Return JSON matching the schema. "
                    + "Be specific and encouraging. Every judgement must include a short quote from "
                    + "the learner as evidence.";

    private static final List<String> GRAMMAR_CATEGORIES = Arrays.asList(
            "verb tense",
            "subject-verb agreement",
            "article",
            "preposition",
            "plural/singular",
            "word order",
            "pronoun",
            "modal/conditional",
            "missing or extra word",
            "other"
    );

    private static final List<String> MOST_COMMON_CATEGORIES = Arrays.asList(
            "none",
            "verb tense",
            "subject-verb agreement",
            "article",
            "preposition",
            "plural/singular",
            "word order",
            "pronoun",
            "modal/conditional",
            "missing or extra word",
            "other"
    );

    @NonNull
    @Override
    public LanguageEvaluation evaluate(@NonNull List<TranscriptTurn> turns) throws IOException {
        String transcriptBlock = formatTranscript(turns);
        if (transcriptBlock.isEmpty()) {
            throw new IOException("No spoken turns available to evaluate.");
        }

        Schema responseSchema = buildResponseSchema();

        Content systemInstruction = new Content.Builder()
                .addText(EXAMINER_PROMPT)
                .build();

        Content promptContent = new Content.Builder()
                .addText("Evaluate the learner's spoken English from this conversation transcript.\n"
                        + "Remember: judge ONLY [LEARNER] turns; use [AI TEACHER] turns only as context.\n\n"
                        + transcriptBlock)
                .build();

        // Attempt 1: gemini-3.8-flash with LOW thinking (prevents 40s+ default MEDIUM thinking stalls).
        // Attempt 2: gemini-3.5-flash-lite with MINIMAL thinking (ultra-fast structured JSON).
        // Attempt 3: gemini-2.5-flash with thinkingBudget=0 (legacy fallback if 3.x is unavailable).
        String[] modelsToTry = {PRIMARY_EVAL_MODEL, FAST_EVAL_MODEL, LEGACY_FALLBACK_MODEL};
        long[] timeoutsMs = {PRIMARY_TIMEOUT_MS, FALLBACK_TIMEOUT_MS, FALLBACK_TIMEOUT_MS};

        IOException lastFailure = new IOException("Could not evaluate your conversation. Please try again.");
        boolean skip3xLiteBecause404 = false;

        for (int i = 0; i < modelsToTry.length; i++) {
            String modelName = modelsToTry[i];
            if (i == 1 && skip3xLiteBecause404) {
                continue;
            }
            long timeoutMs = timeoutsMs[i];
            long attemptStartMs = SystemClock.elapsedRealtime();

            GenerationConfig generationConfig = buildGenerationConfig(modelName, responseSchema);
            RequestOptions requestOptions = new RequestOptions(timeoutMs);

            ListenableFuture<GenerateContentResponse> future = null;
            try {
                LiveDebugLogger.d("Language evaluation attempt #" + (i + 1)
                        + ": model=" + modelName
                        + ", timeoutMs=" + timeoutMs
                        + ", transcriptChars=" + transcriptBlock.length());

                GenerativeModel aiModel = FirebaseAI.getInstance(GenerativeBackend.googleAI())
                        .generativeModel(
                                modelName,
                                generationConfig,
                                null,
                                null,
                                null,
                                systemInstruction,
                                requestOptions
                        );
                GenerativeModelFutures futures = GenerativeModelFutures.from(aiModel);

                future = futures.generateContent(promptContent);
                GenerateContentResponse response = future.get(timeoutMs + 1500L, TimeUnit.MILLISECONDS);

                String rawText = response.getText();
                if (rawText == null || rawText.trim().isEmpty()) {
                    throw new IOException("Gemini returned an empty evaluation response.");
                }

                LanguageEvaluation parsed = LanguageEvaluationJsonParser.parse(rawText);
                LiveDebugLogger.d("Language evaluation SUCCEEDED in "
                        + (SystemClock.elapsedRealtime() - attemptStartMs)
                        + " ms (model=" + modelName + ", responseChars=" + rawText.length() + ")");
                return parsed;
            } catch (InterruptedException ie) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("Language evaluation cancelled.", ie);
            } catch (TimeoutException te) {
                future.cancel(true);
                long elapsed = SystemClock.elapsedRealtime() - attemptStartMs;
                LiveDebugLogger.w("Language evaluation attempt #" + (i + 1)
                        + " (" + modelName + ") TIMED OUT after " + elapsed + " ms", te);
                lastFailure = new IOException(
                        "Grammar evaluation timed out after trying " + modelName
                                + ". Check your internet connection and tap Retry.",
                        te
                );
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                long elapsed = SystemClock.elapsedRealtime() - attemptStartMs;
                LiveDebugLogger.e("Language evaluation attempt #" + (i + 1)
                        + " (" + modelName + ") FAILED after " + elapsed + " ms: "
                        + LiveDebugLogger.formatThrowableChain(cause), cause);

                lastFailure = new IOException(mapFriendlyError(cause), cause);
                if (isNonRetryableAuthError(cause)) {
                    throw lastFailure;
                }
                if (i == 0 && isModelNotFoundError(cause)) {
                    LiveDebugLogger.w("Primary model returned 404/unsupported; falling back");
                }
                if (i == 1 && isModelNotFoundError(cause)) {
                    skip3xLiteBecause404 = true;
                }
            } catch (JSONException je) {
                long elapsed = SystemClock.elapsedRealtime() - attemptStartMs;
                LiveDebugLogger.w("Language evaluation attempt #" + (i + 1)
                        + " (" + modelName + ") returned invalid JSON after " + elapsed + " ms", je);
                lastFailure = new IOException("Could not parse language feedback JSON.", je);
            } catch (IOException ioe) {
                lastFailure = ioe;
            } catch (Exception e) {
                LiveDebugLogger.e("Language evaluation attempt #" + (i + 1)
                        + " (" + modelName + ") unexpected error", e);
                lastFailure = new IOException(mapFriendlyError(e), e);
            }
        }

        throw lastFailure;
    }

    @NonNull
    private static GenerationConfig buildGenerationConfig(
            @NonNull String modelName,
            @NonNull Schema responseSchema
    ) {
        ThinkingConfig thinkingConfig;
        if (modelName.startsWith("gemini-3.5-flash-lite") || modelName.startsWith("gemini-3.1-flash-lite")) {
            thinkingConfig = new ThinkingConfig.Builder()
                    .setThinkingLevel(ThinkingLevel.MINIMAL)
                    .build();
        } else if (modelName.startsWith("gemini-3")) {
            // Note: gemini-3.8-flash and 3.7-flash support LOW/MEDIUM/HIGH (MINIMAL throws 400).
            thinkingConfig = new ThinkingConfig.Builder()
                    .setThinkingLevel(ThinkingLevel.LOW)
                    .build();
        } else {
            // Gemini 2.5 models support thinkingBudget = 0 to disable thinking for lowest latency.
            thinkingConfig = new ThinkingConfig.Builder()
                    .setThinkingBudget(0)
                    .build();
        }

        return new GenerationConfig.Builder()
                .setResponseMimeType("application/json")
                .setResponseSchema(responseSchema)
                .setMaxOutputTokens(MAX_OUTPUT_TOKENS)
                .setThinkingConfig(thinkingConfig)
                .build();
    }

    @NonNull
    private static Schema buildResponseSchema() {
        Schema grammarErrorSchema = Schema.obj(
                orderedMap(
                        "original", Schema.str("Short quote of the learner's phrase containing the error."),
                        "corrected", Schema.str("Natural corrected version of that phrase."),
                        "category", Schema.enumeration(
                                GRAMMAR_CATEGORIES,
                                "Grammar error category."
                        ),
                        "explanation", Schema.str("Brief, encouraging explanation of why and how to fix it.")
                ),
                Collections.emptyList(),
                "Single grammar mistake found in the learner's turns."
        );

        Schema grammarSchema = Schema.obj(
                orderedMap(
                        "score", Schema.numDouble("Grammar score from 0 to 10.", false, null, 0.0, 10.0),
                        "errors", Schema.array(
                                grammarErrorSchema,
                                "Up to 8 specific grammar mistakes from the learner's turns.",
                                false,
                                null,
                                0,
                                8
                        ),
                        "most_common_category", Schema.enumeration(
                                MOST_COMMON_CATEGORIES,
                                "Most frequent grammar error category, or 'none' if there were no errors."
                        )
                )
        );

        Schema upgradeSchema = Schema.obj(
                orderedMap(
                        "used", Schema.str("Simple or repetitive word/phrase the learner actually used."),
                        "better", Schema.str("More natural or precise alternative for the same context.")
                )
        );

        Schema vocabularySchema = Schema.obj(
                orderedMap(
                        "score", Schema.numDouble("Vocabulary score from 0 to 10.", false, null, 0.0, 10.0),
                        "range_comment", Schema.str("Specific encouraging comment on lexical range with a short learner quote."),
                        "repeated_words", Schema.array(Schema.str("Word the learner overused.")),
                        "suggested_upgrades", Schema.array(upgradeSchema, "Concrete word or phrase upgrades.")
                )
        );

        Schema coherenceSchema = Schema.obj(
                orderedMap(
                        "score", Schema.numDouble("Coherence score from 0 to 10.", false, null, 0.0, 10.0),
                        "comment", Schema.str("Feedback on how clearly and logically the learner connected ideas."),
                        "evidence", Schema.str("Short quote from the learner illustrating coherence or a gap.")
                )
        );

        Schema relevanceSchema = Schema.obj(
                orderedMap(
                        "score", Schema.numDouble("Relevance score from 0 to 10.", false, null, 0.0, 10.0),
                        "comment", Schema.str("Comment on how well the learner's replies fit the AI teacher's prompts, including a short quote.")
                )
        );

        Schema complexitySchema = Schema.obj(
                orderedMap(
                        "score", Schema.numDouble("Sentence complexity score from 0 to 10.", false, null, 0.0, 10.0),
                        "comment", Schema.str("Comment on sentence variety (simple vs compound/complex) with a short learner quote.")
                )
        );

        Schema interactionSchema = Schema.obj(
                orderedMap(
                        "score", Schema.numDouble("Interaction score from 0 to 10.", false, null, 0.0, 10.0),
                        "comment", Schema.str("Comment on conversational engagement and responsiveness with a short learner quote.")
                )
        );

        Map<String, Schema> rootProps = new LinkedHashMap<>();
        rootProps.put("session_title", Schema.str("Short descriptive 3-6 word title for this conversation."));
        rootProps.put("topics_discussed", Schema.array(Schema.str("Topic covered in the conversation.")));
        rootProps.put("grammar", grammarSchema);
        rootProps.put("vocabulary", vocabularySchema);
        rootProps.put("coherence", coherenceSchema);
        rootProps.put("relevance", relevanceSchema);
        rootProps.put("sentence_complexity", complexitySchema);
        rootProps.put("interaction", interactionSchema);
        rootProps.put("overall_summary", Schema.str("Warm, specific 2-3 sentence summary of strengths and next focus, quoting the learner."));
        rootProps.put("top_3_to_practice", Schema.array(
                Schema.str("Actionable practice focus item."),
                "Exactly 3 specific, practical things to practice next.",
                false,
                null,
                1,
                3
        ));

        return Schema.obj(rootProps);
    }

    @NonNull
    private static Map<String, Schema> orderedMap(Object... keyValues) {
        Map<String, Schema> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], (Schema) keyValues[i + 1]);
        }
        return map;
    }

    @NonNull
    static String formatTranscript(@NonNull List<TranscriptTurn> turns) {
        StringBuilder sb = new StringBuilder();
        for (TranscriptTurn turn : turns) {
            String text = turn.getText().trim();
            if (text.isEmpty()) {
                continue;
            }
            long totalSec = turn.getStartMs() / 1000L;
            String ts = String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L);
            sb.append('[').append(ts).append("] ")
                    .append(turn.isUser() ? "LEARNER" : "AI TEACHER (context only)")
                    .append(": ")
                    .append(text)
                    .append('\n');
        }
        return sb.toString().trim();
    }

    private static boolean isModelNotFoundError(@NonNull Throwable cause) {
        String chain = LiveDebugLogger.formatThrowableChain(cause).toLowerCase(Locale.US);
        return chain.contains("not found")
                || chain.contains("not supported")
                || chain.contains("404")
                || chain.contains("invalid model");
    }

    private static boolean isNonRetryableAuthError(@NonNull Throwable cause) {
        String chain = LiveDebugLogger.formatThrowableChain(cause).toLowerCase(Locale.US);
        return chain.contains("appcheck")
                || chain.contains("attestation")
                || chain.contains("api key not valid")
                || chain.contains("permission_denied")
                || chain.contains("403");
    }

    @NonNull
    private static String mapFriendlyError(@NonNull Throwable t) {
        String chain = LiveDebugLogger.formatThrowableChain(t).toLowerCase(Locale.US);
        if (chain.contains("unable to resolve host")
                || chain.contains("network")
                || chain.contains("timeout")
                || chain.contains("socket")
                || chain.contains("unresolvedaddress")) {
            return "Network connection problem while checking grammar. Check your internet and tap Retry.";
        }
        if (chain.contains("appcheck") || chain.contains("attestation")) {
            return "App Check rejected the evaluation request. Ensure your debug token is registered in Firebase Console.";
        }
        if (chain.contains("quota") || chain.contains("429") || chain.contains("resource_exhausted")) {
            return "The AI examiner is busy right now (rate limit reached). Wait a moment and tap Retry.";
        }
        Log.w(TAG, "Language evaluation failed: " + chain);
        return "Could not complete language evaluation. Tap Retry to try again.";
    }
}
