package com.umar.nako.data;

import androidx.annotation.NonNull;

import com.umar.nako.data.model.PronunciationResult;
import com.umar.nako.data.model.TranscriptTurn;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Evaluates pronunciation and fluency from the learner's recorded 16 kHz PCM16 mono WAV file
 * and spoken transcript turns.
 */
public interface PronunciationRepository {

    /**
     * Evaluates pronunciation and fluency synchronously on a background thread.
     *
     * @throws IOException if the backend request fails or returns an invalid payload
     */
    @NonNull
    PronunciationResult evaluate(@NonNull File wavFile, @NonNull List<TranscriptTurn> turns)
            throws IOException;
}
