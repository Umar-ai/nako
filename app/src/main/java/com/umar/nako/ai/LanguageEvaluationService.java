package com.umar.nako.ai;

import androidx.annotation.NonNull;

import com.umar.nako.data.model.LanguageEvaluation;
import com.umar.nako.data.model.TranscriptTurn;

import java.io.IOException;
import java.util.List;

/**
 * Contract for post-session grammar, vocabulary, coherence, and relevance evaluation.
 */
public interface LanguageEvaluationService {

    /**
     * Evaluates the learner's turns from the conversation transcript.
     *
     * @throws IOException if the AI call or response parsing fails
     */
    @NonNull
    LanguageEvaluation evaluate(@NonNull List<TranscriptTurn> turns) throws IOException;
}
