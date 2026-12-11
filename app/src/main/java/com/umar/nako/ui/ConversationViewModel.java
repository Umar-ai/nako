package com.umar.nako.ui;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.firebase.ai.type.PublicPreviewAPI;
import com.umar.nako.ai.GeminiLiveTeacherSession;
import com.umar.nako.ai.LiveTeacherSession;
import com.umar.nako.data.ConversationSessionStore;
import com.umar.nako.data.model.TranscriptTurn;
import com.umar.nako.util.LiveDebugLogger;
import com.umar.nako.voice.AndroidAudioCaptureEngine;
import com.umar.nako.voice.AndroidAudioPlaybackEngine;
import com.umar.nako.voice.AudioCaptureEngine;
import com.umar.nako.voice.AudioPlaybackEngine;
import com.umar.nako.voice.VoiceAudioSessionManager;
import com.umar.nako.voice.WavFileWriter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ViewModel driving the live English conversation screen.
 *
 * <p>Coordinates:
 * <ul>
 *     <li>Communication audio session & AEC speaker/headset routing via {@link VoiceAudioSessionManager}</li>
 *     <li>16 kHz PCM16 mono microphone capture via {@link AudioCaptureEngine}</li>
 *     <li>Simultaneous local WAV recording in {@code cacheDir/<sessionId>.wav} via {@link WavFileWriter}</li>
 *     <li>Bidirectional Gemini Live streaming via {@link LiveTeacherSession}</li>
 *     <li>24 kHz PCM16 mono AI playback with pre-buffered streaming & instant barge-in flush via {@link AudioPlaybackEngine}</li>
 *     <li>Ordered turn transcript assembly ({@code user} / {@code ai} with {@code startMs}/{@code endMs})</li>
 * </ul>
 */
@PublicPreviewAPI
public class ConversationViewModel extends AndroidViewModel {

    private static final String TAG = "ConversationViewModel";
    private static final long TIMER_INTERVAL_MS = 1000L;
    private static final int MAX_RECAP_TURNS = 10;

    private final MutableLiveData<ConversationUiState> uiState =
            new MutableLiveData<>(ConversationUiState.initial());

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService wavExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nako-wav-writer");
        t.setDaemon(true);
        return t;
    });

    private final String sessionId = "conv_" + UUID.randomUUID().toString().replace("-", "");
    private final WavFileWriter wavWriter;
    private final LiveTeacherSession liveSession;
    private final VoiceAudioSessionManager audioSessionManager;

    @Nullable
    private AudioCaptureEngine captureEngine;
    @Nullable
    private volatile AudioPlaybackEngine playbackEngine;

    private final List<TranscriptTurn> completedTurns = new ArrayList<>();
    private final StringBuilder userDraft = new StringBuilder();
    private long userDraftStartMs = -1L;
    private long userDraftEndMs = 0L;

    private final StringBuilder aiDraft = new StringBuilder();
    private long aiDraftStartMs = -1L;
    private long aiDraftEndMs = 0L;

    private volatile ConversationUiState.Status status = ConversationUiState.Status.CONNECTING;
    private boolean transcriptVisible = true;
    private float currentVoiceLevel = 0f;
    @Nullable
    private String errorMessage = null;
    @Nullable
    private ConversationSessionStore.SessionRecord completedRecord = null;

    private boolean sessionStartedOnce = false;
    private volatile boolean endingOrClosed = false;
    private boolean reconnectingGoAway = false;

    private long accumulatedActiveMs = 0L;
    private long currentRunStartUptimeMs = 0L;

    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            if (endingOrClosed || status == ConversationUiState.Status.ERROR) {
                return;
            }
            publishState();
            mainHandler.postDelayed(this, TIMER_INTERVAL_MS);
        }
    };

    public ConversationViewModel(@NonNull Application application) {
        super(application);
        this.wavWriter = new WavFileWriter(application.getCacheDir(), sessionId);
        this.liveSession = new GeminiLiveTeacherSession();
        this.audioSessionManager = new VoiceAudioSessionManager(application);
    }

    @NonNull
    public LiveData<ConversationUiState> getUiState() {
        return uiState;
    }

    @NonNull
    public String getSessionId() {
        return sessionId;
    }

    /**
     * Starts the conversation once {@code RECORD_AUDIO} permission has been granted.
     * Safe to call across configuration changes; no-ops if already running.
     */
    @MainThread
    public void startSessionIfNeeded() {
        if (sessionStartedOnce || endingOrClosed) {
            return;
        }
        sessionStartedOnce = true;
        connectAndStartAudio(null);
    }

    /**
     * Retries connecting after a network drop or after returning from the background,
     * preserving the accumulated transcript turns, timer, and session WAV file.
     */
    @MainThread
    public void retryConnection() {
        if (endingOrClosed) {
            return;
        }
        if (status != ConversationUiState.Status.ERROR && sessionStartedOnce) {
            return;
        }
        sessionStartedOnce = true;
        errorMessage = null;
        LiveDebugLogger.d("User tapped Retry (completedTurns=" + completedTurns.size() + ")");
        connectAndStartAudio(buildConversationRecap());
    }

    @MainThread
    public void toggleTranscriptVisibility() {
        transcriptVisible = !transcriptVisible;
        publishState();
    }

    /**
     * Stops microphone capture, closes the Live session, and releases AudioRecord/AudioTrack
     * when the app moves to the background, while keeping the session recoverable on return.
     */
    @MainThread
    public void onAppBackgrounded() {
        if (endingOrClosed || !sessionStartedOnce || status == ConversationUiState.Status.ERROR) {
            return;
        }
        LiveDebugLogger.d("App moved to background; stopping mic and closing Live session");
        pauseClockAndReleaseLiveAudio("app-backgrounded");
        commitDraftsInChronologicalOrder(true);
        wavExecutor.execute(wavWriter::flush);

        status = ConversationUiState.Status.ERROR;
        currentVoiceLevel = 0f;
        errorMessage = "Conversation paused while NAKO was in the background. Tap Retry to continue, or End conversation.";
        publishState();
    }

    /**
     * User tapped "End conversation": stops mic & playback, closes Live session, patches WAV
     * header on disk, finalizes the ordered transcript, and stores the session record.
     */
    @MainThread
    public void endConversation() {
        if (endingOrClosed) {
            return;
        }
        endingOrClosed = true;
        status = ConversationUiState.Status.ENDING;
        errorMessage = null;
        currentVoiceLevel = 0f;

        // Snapshot played vs queued AI audio BEFORE flushing so an interrupted final turn is trimmed.
        AudioPlaybackEngine player = this.playbackEngine;
        long playedBytes = player != null ? player.getTurnPlayedBytes() : 0L;
        long queuedBytes = player != null ? player.getTurnQueuedBytes() : 0L;

        LiveDebugLogger.d("User tapped End conversation (sessionId=" + sessionId + ")");
        pauseClockAndReleaseLiveAudio("user-end-conversation");
        commitDraftsBeforeEnd(playedBytes, queuedBytes);
        publishState();

        final long finalDurationSec = Math.max(1L, getCurrentElapsedMs() / 1000L);
        final List<TranscriptTurn> finalTurnsSnapshot = new ArrayList<>(completedTurns);
        final long finishedAtEpochMs = System.currentTimeMillis();

        wavExecutor.execute(() -> {
            wavWriter.close();
            ConversationSessionStore.SessionRecord record = new ConversationSessionStore.SessionRecord(
                    sessionId,
                    wavWriter.getOutputFile().getAbsolutePath(),
                    finalDurationSec,
                    finishedAtEpochMs,
                    finalTurnsSnapshot
            );
            ConversationSessionStore.getInstance().setLatestSession(record);
            mainHandler.post(() -> {
                completedRecord = record;
                publishState();
            });
        });
    }

    /**
     * Immediate teardown when leaving via Back / Discard without proceeding to evaluation.
     */
    @MainThread
    public void cancelAndReleaseAll() {
        if (endingOrClosed) {
            return;
        }
        endingOrClosed = true;
        LiveDebugLogger.d("Conversation cancelled/discarded (sessionId=" + sessionId + ")");
        pauseClockAndReleaseLiveAudio("user-discard");
        wavExecutor.execute(wavWriter::close);
    }

    @MainThread
    private void connectAndStartAudio(@Nullable String recap) {
        pauseClockAndReleaseLiveAudio("prepare-connect");

        status = ConversationUiState.Status.CONNECTING;
        errorMessage = null;
        currentVoiceLevel = 0f;
        publishState();

        // Activate communication mode & speaker/headset routing before opening AudioTrack/AudioRecord
        // so hardware AEC binds cleanly to the far-end voice output path.
        audioSessionManager.activate();

        // Open (or reopen for append) the local 16 kHz PCM16 mono WAV file off the main thread.
        wavExecutor.execute(() -> {
            try {
                wavWriter.open();
            } catch (IOException e) {
                Log.e(TAG, "Failed opening session WAV file", e);
                mainHandler.post(() -> enterErrorState("Could not create local audio file for pronunciation analysis."));
            }
        });

        AudioPlaybackEngine player = new AndroidAudioPlaybackEngine();
        player.start(new AudioPlaybackEngine.Listener() {
            @Override
            public void onSpeakingStateChanged(boolean speaking) {
                mainHandler.post(() -> {
                    if (endingOrClosed || status == ConversationUiState.Status.ERROR) {
                        return;
                    }
                    if (speaking) {
                        status = ConversationUiState.Status.AI_SPEAKING;
                        currentVoiceLevel = 0f;
                    } else if (status == ConversationUiState.Status.AI_SPEAKING) {
                        status = ConversationUiState.Status.LISTENING;
                        AudioPlaybackEngine currentPlayer = playbackEngine;
                        if (currentPlayer != null) {
                            currentPlayer.resetTurnCounters();
                        }
                    }
                    publishState();
                });
            }

            @Override
            public void onPlaybackError(@NonNull String message) {
                mainHandler.post(() -> enterErrorState(message));
            }
        });
        this.playbackEngine = player;

        liveSession.connect(recap, liveListener);
    }

    private final LiveTeacherSession.Listener liveListener = new LiveTeacherSession.Listener() {
        @Override
        public void onConnected(boolean isReconnect) {
            mainHandler.post(() -> {
                if (endingOrClosed) {
                    return;
                }
                reconnectingGoAway = false;
                if (currentRunStartUptimeMs == 0L) {
                    currentRunStartUptimeMs = SystemClock.elapsedRealtime();
                }
                mainHandler.removeCallbacks(timerRunnable);
                mainHandler.postDelayed(timerRunnable, TIMER_INTERVAL_MS);

                AudioPlaybackEngine player = playbackEngine;
                status = (player != null && player.isSpeaking())
                        ? ConversationUiState.Status.AI_SPEAKING
                        : ConversationUiState.Status.LISTENING;
                publishState();

                startMicrophoneCaptureIfNeeded();
            });
        }

        @Override
        public void onAiAudioChunk(@NonNull byte[] pcm24kLe) {
            // Enqueue directly from the receive thread so main-thread UI renders never stall audio!
            AudioPlaybackEngine player = playbackEngine;
            if (player != null && !endingOrClosed && status != ConversationUiState.Status.ERROR) {
                player.enqueuePcmChunk(pcm24kLe);
            }
            mainHandler.post(() -> {
                if (endingOrClosed || status == ConversationUiState.Status.ERROR) {
                    return;
                }
                // Only finalize a pending user turn when transitioning into a fresh AI turn.
                if (aiDraft.length() == 0) {
                    commitUserDraftIfPresent();
                }
                if (status != ConversationUiState.Status.AI_SPEAKING) {
                    status = ConversationUiState.Status.AI_SPEAKING;
                    currentVoiceLevel = 0f;
                    publishState();
                }
            });
        }

        @Override
        public void onInputTranscription(@NonNull String textChunk) {
            mainHandler.post(() -> {
                if (endingOrClosed) {
                    return;
                }
                AudioPlaybackEngine player = playbackEngine;
                boolean aiAudioActive = status == ConversationUiState.Status.AI_SPEAKING
                        || (player != null && player.isSpeaking());
                if (aiDraft.length() > 0 && !aiAudioActive) {
                    commitAiDraftIfPresent(false);
                }

                long nowMs = getCurrentElapsedMs();
                if (userDraft.length() == 0) {
                    userDraftStartMs = nowMs;
                }
                userDraft.append(textChunk);
                userDraftEndMs = nowMs;
                publishState();
            });
        }

        @Override
        public void onOutputTranscription(@NonNull String textChunk) {
            mainHandler.post(() -> {
                if (endingOrClosed) {
                    return;
                }
                // Only commit userDraft before starting a NEW AI turn. Never flush userDraft
                // mid-sentence if aiDraft is already underway, as that swaps/splits AI turns.
                if (aiDraft.length() == 0) {
                    commitUserDraftIfPresent();
                }
                long nowMs = getCurrentElapsedMs();
                if (aiDraft.length() == 0) {
                    aiDraftStartMs = nowMs;
                }
                aiDraft.append(textChunk);
                aiDraftEndMs = nowMs;
                publishState();
            });
        }

        @Override
        public void onInterrupted() {
            // Cut audio immediately on the receive thread (<5 ms) before posting UI cleanup.
            AudioPlaybackEngine player = playbackEngine;
            final long playedBytes;
            final long queuedBytes;
            if (player != null) {
                playedBytes = player.getTurnPlayedBytes();
                queuedBytes = player.getTurnQueuedBytes();
                player.stopAndFlush();
                player.resetTurnCounters();
            } else {
                playedBytes = 0L;
                queuedBytes = 0L;
            }

            mainHandler.post(() -> {
                if (endingOrClosed) {
                    return;
                }
                // Record the AI turn trimmed to what was actually heard before barge-in,
                // leaving any active userDraft intact as the interrupting learner turn.
                commitAiDraftWithRatio(playedBytes, queuedBytes);

                status = ConversationUiState.Status.LISTENING;
                publishState();
            });
        }

        @Override
        public void onTurnComplete() {
            AudioPlaybackEngine player = playbackEngine;
            if (player != null) {
                player.onServerTurnComplete();
            }

            mainHandler.post(() -> {
                if (endingOrClosed) {
                    return;
                }
                commitDraftsInChronologicalOrder(false);
                AudioPlaybackEngine currentPlayer = playbackEngine;
                if (currentPlayer == null || !currentPlayer.isSpeaking()) {
                    status = ConversationUiState.Status.LISTENING;
                    if (currentPlayer != null) {
                        currentPlayer.resetTurnCounters();
                    }
                }
                publishState();
            });
        }

        @Override
        public void onGoingAway() {
            mainHandler.post(() -> {
                if (endingOrClosed || reconnectingGoAway) {
                    return;
                }
                // WebSocket ~10-min limit approaching: refresh the Live session seamlessly
                // with a recent transcript recap while keeping mic & WAV file continuous.
                reconnectingGoAway = true;
                commitDraftsInChronologicalOrder(false);
                liveSession.connect(buildConversationRecap(), liveListener);
            });
        }

        @Override
        public void onError(@NonNull String userMessage, @Nullable Throwable cause) {
            mainHandler.post(() -> enterErrorState(userMessage));
        }
    };

    @MainThread
    private void startMicrophoneCaptureIfNeeded() {
        if (captureEngine != null && captureEngine.isCapturing()) {
            return;
        }
        AudioCaptureEngine recorder = new AndroidAudioCaptureEngine();
        this.captureEngine = recorder;
        recorder.start(new AudioCaptureEngine.Listener() {
            @Override
            public void onAudioChunk(@NonNull byte[] pcm16Data, int length) {
                // Stream raw 16 kHz PCM16 mono simultaneously to Gemini Live and local WAV file.
                liveSession.sendAudioChunk(pcm16Data);
                wavExecutor.execute(() -> wavWriter.writePcmChunk(pcm16Data, length));
            }

            @Override
            public void onAudioLevel(float normalizedLevel) {
                mainHandler.post(() -> {
                    if (endingOrClosed || status != ConversationUiState.Status.LISTENING) {
                        return;
                    }
                    currentVoiceLevel = normalizedLevel;
                    publishState();
                });
            }

            @Override
            public void onCaptureError(@NonNull String message) {
                mainHandler.post(() -> enterErrorState(message));
            }
        });
    }

    @MainThread
    private void enterErrorState(@NonNull String message) {
        if (endingOrClosed) {
            return;
        }
        LiveDebugLogger.w("Entering ERROR UI state: " + message);
        pauseClockAndReleaseLiveAudio("error-state");
        commitDraftsInChronologicalOrder(true);
        wavExecutor.execute(wavWriter::flush);

        status = ConversationUiState.Status.ERROR;
        currentVoiceLevel = 0f;
        errorMessage = message;
        publishState();
    }

    @MainThread
    private void pauseClockAndReleaseLiveAudio(@NonNull String closeReason) {
        mainHandler.removeCallbacks(timerRunnable);
        if (currentRunStartUptimeMs > 0L) {
            accumulatedActiveMs += Math.max(0L, SystemClock.elapsedRealtime() - currentRunStartUptimeMs);
            currentRunStartUptimeMs = 0L;
        }

        liveSession.close(closeReason);

        if (captureEngine != null) {
            captureEngine.stop();
            captureEngine = null;
        }
        AudioPlaybackEngine player = this.playbackEngine;
        this.playbackEngine = null;
        if (player != null) {
            player.stopAndFlush();
            player.release();
        }
        audioSessionManager.deactivate();
    }

    @MainThread
    private void commitDraftsInChronologicalOrder(boolean aiCutShort) {
        boolean hasUser = userDraft.length() > 0;
        boolean hasAi = aiDraft.length() > 0;
        if (hasUser && hasAi && aiDraftStartMs >= 0L && userDraftStartMs >= 0L
                && aiDraftStartMs <= userDraftStartMs) {
            commitAiDraftIfPresent(aiCutShort);
            commitUserDraftIfPresent();
        } else {
            commitUserDraftIfPresent();
            commitAiDraftIfPresent(aiCutShort);
        }
    }

    @MainThread
    private void commitDraftsBeforeEnd(long playedBytes, long queuedBytes) {
        boolean hasUser = userDraft.length() > 0;
        boolean hasAi = aiDraft.length() > 0;
        if (hasUser && hasAi && aiDraftStartMs >= 0L && userDraftStartMs >= 0L
                && aiDraftStartMs <= userDraftStartMs) {
            commitAiDraftWithRatio(playedBytes, queuedBytes);
            commitUserDraftIfPresent();
        } else {
            commitUserDraftIfPresent();
            commitAiDraftWithRatio(playedBytes, queuedBytes);
        }
    }

    @MainThread
    private void commitUserDraftIfPresent() {
        String text = normalizeSpaces(userDraft.toString());
        userDraft.setLength(0);
        long start = userDraftStartMs >= 0L ? userDraftStartMs : getCurrentElapsedMs();
        long end = Math.max(start, userDraftEndMs);
        userDraftStartMs = -1L;
        userDraftEndMs = 0L;
        if (!text.isEmpty()) {
            addOrMergeCompletedTurn(TranscriptTurn.SPEAKER_USER, text, start, end);
        }
    }

    @MainThread
    private void commitAiDraftIfPresent(boolean wasCutShort) {
        String text = normalizeSpaces(aiDraft.toString());
        aiDraft.setLength(0);
        long start = aiDraftStartMs >= 0L ? aiDraftStartMs : getCurrentElapsedMs();
        long end = wasCutShort ? getCurrentElapsedMs() : Math.max(start, aiDraftEndMs);
        aiDraftStartMs = -1L;
        aiDraftEndMs = 0L;
        if (!text.isEmpty()) {
            addOrMergeCompletedTurn(TranscriptTurn.SPEAKER_AI, text, start, end);
        }
    }

    /**
     * Commits the AI turn trimmed proportionally to the fraction of generated audio that actually
     * played out of the speaker before the learner interrupted.
     */
    @MainThread
    private void commitAiDraftWithRatio(long playedBytes, long queuedBytes) {
        String fullText = normalizeSpaces(aiDraft.toString());
        aiDraft.setLength(0);
        long start = aiDraftStartMs >= 0L ? aiDraftStartMs : getCurrentElapsedMs();
        long nowMs = getCurrentElapsedMs();
        aiDraftStartMs = -1L;
        aiDraftEndMs = 0L;

        if (fullText.isEmpty()) {
            return;
        }

        String spokenText = fullText;
        if (queuedBytes > 0L && playedBytes < queuedBytes) {
            if (playedBytes <= 0L) {
                // Audio had not reached the speaker yet when interrupted.
                return;
            }
            double ratio = Math.max(0.0, Math.min(1.0, (double) playedBytes / (double) queuedBytes));
            String[] words = fullText.split("\\s+");
            int keepWords = Math.max(1, (int) Math.ceil(words.length * ratio));
            if (keepWords < words.length) {
                StringBuilder trimmed = new StringBuilder();
                for (int i = 0; i < keepWords; i++) {
                    if (i > 0) {
                        trimmed.append(' ');
                    }
                    trimmed.append(words[i]);
                }
                trimmed.append('…');
                spokenText = trimmed.toString();
            }
        }

        addOrMergeCompletedTurn(TranscriptTurn.SPEAKER_AI, spokenText, start, Math.max(start, nowMs));
    }

    @MainThread
    private void addOrMergeCompletedTurn(
            @NonNull String speaker,
            @NonNull String text,
            long startMs,
            long endMs
    ) {
        if (!completedTurns.isEmpty()) {
            int lastIdx = completedTurns.size() - 1;
            TranscriptTurn last = completedTurns.get(lastIdx);
            if (speaker.equals(last.getSpeaker())) {
                String merged = mergeTurnText(last.getText(), text);
                completedTurns.set(lastIdx, new TranscriptTurn(
                        speaker,
                        merged,
                        last.getStartMs(),
                        Math.max(last.getEndMs(), endMs)
                ));
                return;
            }
        }
        completedTurns.add(new TranscriptTurn(speaker, text, startMs, Math.max(startMs, endMs)));
    }

    @NonNull
    private static String mergeTurnText(@NonNull String first, @NonNull String second) {
        if (first.isEmpty()) {
            return second;
        }
        if (second.isEmpty()) {
            return first;
        }
        char firstLast = first.charAt(first.length() - 1);
        char secondFirst = second.charAt(0);
        boolean needsSpace = !Character.isWhitespace(firstLast)
                && !Character.isWhitespace(secondFirst)
                && ".,!?;:'\")]}…".indexOf(secondFirst) < 0;
        return needsSpace ? (first + " " + second) : (first + second);
    }

    @MainThread
    @Nullable
    private String buildConversationRecap() {
        if (completedTurns.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int fromIndex = Math.max(0, completedTurns.size() - MAX_RECAP_TURNS);
        for (int i = fromIndex; i < completedTurns.size(); i++) {
            TranscriptTurn turn = completedTurns.get(i);
            sb.append(turn.isUser() ? "Learner: " : "Teacher: ")
                    .append(turn.getText())
                    .append('\n');
        }
        return sb.toString().trim();
    }

    @MainThread
    private long getCurrentElapsedMs() {
        long runningDelta = (currentRunStartUptimeMs > 0L)
                ? Math.max(0L, SystemClock.elapsedRealtime() - currentRunStartUptimeMs)
                : 0L;
        return accumulatedActiveMs + runningDelta;
    }

    @NonNull
    private static String normalizeSpaces(@NonNull String raw) {
        return raw.replaceAll("\\s+", " ").trim();
    }

    @MainThread
    private void publishState() {
        String liveUser = normalizeSpaces(userDraft.toString());
        String liveAi = normalizeSpaces(aiDraft.toString());
        uiState.setValue(new ConversationUiState(
                status,
                getCurrentElapsedMs() / 1000L,
                currentVoiceLevel,
                transcriptVisible,
                new ArrayList<>(completedTurns),
                liveUser.isEmpty() ? null : liveUser,
                liveAi.isEmpty() ? null : liveAi,
                errorMessage,
                completedRecord
        ));
    }

    @Override
    protected void onCleared() {
        endingOrClosed = true;
        pauseClockAndReleaseLiveAudio("viewModel-cleared");
        wavExecutor.execute(wavWriter::close);
        wavExecutor.shutdown();
        super.onCleared();
    }
}
