package com.umar.nako.voice;

import androidx.annotation.NonNull;

/**
 * Abstraction for streaming PCM audio playback of the AI teacher's voice with instant
 * interruption support.
 *
 * <p>Gemini Live outputs raw 24 kHz, 16-bit signed PCM, mono, little-endian audio chunks.
 */
public interface AudioPlaybackEngine {

    /** Gemini Live API output audio sample rate (24 kHz PCM16 mono). */
    int SAMPLE_RATE_HZ = 24_000;
    int CHANNELS = 1;
    int BITS_PER_SAMPLE = 16;
    int BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8;

    interface Listener {
        /**
         * Invoked when actual audio output starts or finishes draining/flushing.
         */
        void onSpeakingStateChanged(boolean speaking);

        void onPlaybackError(@NonNull String message);
    }

    /**
     * Initializes the underlying audio output stream and background queue worker.
     */
    void start(@NonNull Listener listener);

    /**
     * Queues a raw 24 kHz PCM16 mono little-endian chunk for gapless playback.
     */
    void enqueuePcmChunk(@NonNull byte[] pcm16Data);

    /**
     * Hints that the server has finished sending chunks for the current turn, so any
     * short utterance pre-buffer wait can start playing immediately and end-of-turn drain
     * can complete cleanly without extra idle waiting.
     */
    default void onServerTurnComplete() {
    }

    /**
     * Immediately stops audible playback, clears queued chunks, and flushes the hardware track.
     * Used when the learner interrupts the AI mid-sentence.
     */
    void stopAndFlush();

    /**
     * Resets per-turn byte counters at the start or end of an AI turn.
     */
    void resetTurnCounters();

    /**
     * Total PCM bytes queued for the current AI turn so far.
     */
    long getTurnQueuedBytes();

    /**
     * Estimated PCM bytes actually heard out of the speaker for the current AI turn so far.
     * Used on interruption to trim the AI transcript to what was actually spoken.
     */
    long getTurnPlayedBytes();

    boolean isSpeaking();

    /**
     * Stops playback and releases all hardware audio track resources.
     */
    void release();
}
