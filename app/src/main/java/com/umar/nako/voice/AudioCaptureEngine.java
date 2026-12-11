package com.umar.nako.voice;

import androidx.annotation.NonNull;

/**
 * Abstraction for real-time microphone audio capture so capture engines can be swapped or mocked.
 * Outputs 16 kHz, 16-bit signed PCM, mono, little-endian chunks required by Gemini Live API
 * and the wav2vec2 pronunciation backend.
 */
public interface AudioCaptureEngine {

    /** 16 kHz sample rate expected by both Gemini Live input and wav2vec2. */
    int SAMPLE_RATE_HZ = 16_000;
    int CHANNELS = 1;
    int BITS_PER_SAMPLE = 16;
    int BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8;

    interface Listener {
        /**
         * Called on a background capture thread for each recorded PCM16 little-endian chunk.
         *
         * @param pcm16Data byte array of length {@code length} containing raw PCM16 mono samples
         * @param length    number of valid bytes in {@code pcm16Data}
         */
        void onAudioChunk(@NonNull byte[] pcm16Data, int length);

        /**
         * Normalized RMS speech level in [0.0, 1.0] for driving visual voice indicators.
         */
        void onAudioLevel(float normalizedLevel);

        /**
         * Called if microphone initialization or reading fails.
         */
        void onCaptureError(@NonNull String message);
    }

    /**
     * Starts capturing microphone audio. Caller must hold {@code RECORD_AUDIO} permission.
     */
    void start(@NonNull Listener listener);

    /**
     * Stops capturing and releases hardware microphone and audio-effect resources.
     * Safe to call multiple times.
     */
    void stop();

    boolean isCapturing();
}
