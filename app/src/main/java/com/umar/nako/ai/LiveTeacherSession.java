package com.umar.nako.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Contract for a bidirectional real-time voice conversation session with the AI English teacher.
 */
public interface LiveTeacherSession {

    interface Listener {
        /** WebSocket session is connected and subscribed to model events. */
        void onConnected(boolean isReconnect);

        /** Received a 24 kHz 16-bit PCM mono audio chunk from the AI teacher. */
        void onAiAudioChunk(@NonNull byte[] pcm24kLe);

        /** Incremental transcription chunk of what the learner said. */
        void onInputTranscription(@NonNull String textChunk);

        /** Incremental transcription chunk of what the AI teacher said. */
        void onOutputTranscription(@NonNull String textChunk);

        /** Server detected learner barge-in and interrupted the AI's ongoing response. */
        void onInterrupted();

        /** Current model turn finished generating. */
        void onTurnComplete();

        /** Server notified that the WebSocket connection will expire soon (~60s warning). */
        void onGoingAway();

        /** Connection failed or dropped unexpectedly. */
        void onError(@NonNull String userMessage, @Nullable Throwable cause);
    }

    /**
     * Connects to the live AI model.
     *
     * @param conversationRecap optional summary of prior turns when reconnecting mid-conversation,
     *                          or {@code null} for a fresh conversation that starts with a greeting
     */
    void connect(@Nullable String conversationRecap, @NonNull Listener listener);

    /**
     * Streams a raw 16 kHz, 16-bit PCM, mono little-endian microphone chunk to the live session.
     */
    void sendAudioChunk(@NonNull byte[] pcm16kLe);

    boolean isConnected();

    /**
     * Gracefully closes the active live session and stops receiving server messages.
     */
    void close();

    /**
     * Gracefully closes the active live session, recording a diagnostic reason in debug logs.
     */
    default void close(@NonNull String reason) {
        close();
    }
}
