package com.umar.nako.ai;

import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.firebase.ai.FirebaseAI;
import com.google.firebase.ai.LiveGenerativeModel;
import com.google.firebase.ai.java.LiveModelFutures;
import com.google.firebase.ai.java.LiveSessionFutures;
import com.google.firebase.ai.type.AudioTranscriptionConfig;
import com.google.firebase.ai.type.Content;
import com.google.firebase.ai.type.ContextWindowCompressionConfig;
import com.google.firebase.ai.type.GenerativeBackend;
import com.google.firebase.ai.type.InlineData;
import com.google.firebase.ai.type.InlineDataPart;
import com.google.firebase.ai.type.LiveGenerationConfig;
import com.google.firebase.ai.type.LiveServerContent;
import com.google.firebase.ai.type.LiveServerGoAway;
import com.google.firebase.ai.type.LiveServerMessage;
import com.google.firebase.ai.type.LiveServerSetupComplete;
import com.google.firebase.ai.type.LiveServerToolCall;
import com.google.firebase.ai.type.LiveServerToolCallCancellation;
import com.google.firebase.ai.type.LiveServerVoiceActivity;
import com.google.firebase.ai.type.LiveSessionResumptionUpdate;
import com.google.firebase.ai.type.Part;
import com.google.firebase.ai.type.PublicPreviewAPI;
import com.google.firebase.ai.type.ResponseModality;
import com.google.firebase.ai.type.ServiceConnectionHandshakeFailedException;
import com.google.firebase.ai.type.SlidingWindow;
import com.google.firebase.ai.type.SpeechConfig;
import com.google.firebase.ai.type.TextPart;
import com.google.firebase.ai.type.Transcription;
import com.google.firebase.ai.type.Voice;
import com.umar.nako.util.LiveDebugLogger;

import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import kotlin.Unit;

/**
 * Gemini Live API implementation backed by the Firebase AI Logic SDK (Gemini Developer API).
 *
 * <p>Uses {@code google-services.json} via {@link GenerativeBackend#googleAI()} — no API key is
 * embedded in the app. Streams 16 kHz PCM16 mono little-endian input audio
 * ({@code audio/pcm;rate=16000}) and receives 24 kHz PCM16 mono output audio alongside
 * input/output transcriptions and real-time interruption signals.
 */
@PublicPreviewAPI
public class GeminiLiveTeacherSession implements LiveTeacherSession {

    private static final String TAG = "GeminiLiveSession";

    /** Official current Gemini Developer API Live 3.x model (supported on free tier). */
    public static final String PRIMARY_LIVE_MODEL = "gemini-3.1-flash-live-preview";

    /** Official Gemini Developer API Live 2.5 native-audio fallback model. */
    public static final String FALLBACK_LIVE_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025";

    /** Friendly male HD voice ("Achird"); American English is steered via system instruction. */
    private static final String MALE_VOICE_NAME = "Achird";

    /** Exact MIME type conveying 16 kHz raw 16-bit PCM little-endian mono audio per Live API docs. */
    private static final String INPUT_PCM_MIME = "audio/pcm;rate=16000";

    /** Opening text prompt sent after session setup because the Live API waits for a client turn. */
    private static final String OPENING_TURN_PROMPT = "Please greet me and start the conversation";

    /** Context window compression keeps long conversations well below the 128k-token ceiling. */
    private static final int COMPRESSION_TRIGGER_TOKENS = 32_000;
    private static final int COMPRESSION_TARGET_TOKENS = 16_000;

    /** Verbatim teacher persona required by Feature 1 specification. */
    public static final String TEACHER_SYSTEM_INSTRUCTION =
            "You are a friendly, patient English speaking teacher having a natural spoken "
                    + "conversation with a learner. There is no fixed topic: let the learner talk "
                    + "about anything they like, and follow their interests. Start by greeting the "
                    + "learner warmly and asking an easy open question such as how their day is "
                    + "going. Quickly judge the learner's English level from how they speak and "
                    + "adapt: use simpler words and shorter sentences if they struggle, and richer "
                    + "vocabulary and deeper questions if they are fluent. Keep your turns short "
                    + "(1-3 sentences) so the learner does most of the talking. Always ask "
                    + "follow-up questions that invite longer answers. If the conversation stalls, "
                    + "suggest a new subject naturally. Do NOT correct the learner's grammar or "
                    + "pronunciation during the conversation; just keep it flowing naturally. If "
                    + "the learner is silent for a while, gently encourage them. Be warm, curious, "
                    + "and never judgmental.\n\n"
                    + "Always speak in natural American English. Transcribe and interpret the "
                    + "learner's spoken English verbatim without silently rewriting mistakes.";

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nako-live-io");
        t.setDaemon(true);
        return t;
    });

    @Nullable
    private final ScheduledExecutorService debugTelemetryScheduler = LiveDebugLogger.isEnabled()
            ? Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "nako-live-debug-telemetry");
                t.setDaemon(true);
                return t;
            })
            : null;

    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean closingIntentionally = new AtomicBoolean(false);
    private final AtomicInteger connectionAttemptId = new AtomicInteger(0);
    private final AtomicLong receivedMessageSeq = new AtomicLong(0L);

    // 1-second audio uplink debug telemetry counters
    private final AtomicLong totalAudioBytesSent = new AtomicLong(0L);
    private final AtomicLong windowAudioBytesSent = new AtomicLong(0L);
    private final AtomicInteger windowAudioChunksSent = new AtomicInteger(0);
    private final AtomicInteger windowAudioDropped = new AtomicInteger(0);
    private final AtomicReference<Double> lastChunkRms = new AtomicReference<>(0.0);
    private final AtomicReference<Double> windowPeakRms = new AtomicReference<>(0.0);
    private final AtomicLong lastSendErrorLogMs = new AtomicLong(0L);

    @Nullable
    private volatile ScheduledFuture<?> telemetryTask;
    @Nullable
    private volatile LiveSessionFutures activeSession;
    @Nullable
    private volatile String activeModelName;
    @Nullable
    private volatile Subscription activeSubscription;
    @Nullable
    private volatile ListenableFuture<LiveSessionFutures> pendingConnectFuture;

    @Override
    public void connect(@Nullable String conversationRecap, @NonNull Listener listener) {
        final int attemptId = connectionAttemptId.incrementAndGet();
        final long connectOverallStartMs = SystemClock.elapsedRealtime();
        closingIntentionally.set(false);
        closeActiveSessionQuietly("reset-before-connect-#" + attemptId);

        totalAudioBytesSent.set(0L);
        windowAudioBytesSent.set(0L);
        windowAudioChunksSent.set(0);
        windowAudioDropped.set(0);
        lastChunkRms.set(0.0);
        windowPeakRms.set(0.0);
        receivedMessageSeq.set(0L);

        LiveDebugLogger.d("connect() invoked: attempt=#" + attemptId
                + ", hasRecap=" + (conversationRecap != null && !conversationRecap.trim().isEmpty()));

        connectWithModel(
                PRIMARY_LIVE_MODEL,
                true,
                conversationRecap,
                attemptId,
                1,
                connectOverallStartMs,
                listener
        );
    }

    private void connectWithModel(
            @NonNull String modelName,
            boolean allowFallback,
            @Nullable String conversationRecap,
            int attemptId,
            int subAttempt,
            long connectOverallStartMs,
            @NonNull Listener listener
    ) {
        final boolean isReconnect = conversationRecap != null && !conversationRecap.trim().isEmpty();
        final long subAttemptStartMs = SystemClock.elapsedRealtime();

        try {
            LiveGenerationConfig generationConfig = new LiveGenerationConfig.Builder()
                    .setResponseModality(ResponseModality.AUDIO)
                    .setSpeechConfig(new SpeechConfig(new Voice(MALE_VOICE_NAME)))
                    .setInputAudioTranscription(new AudioTranscriptionConfig())
                    .setOutputAudioTranscription(new AudioTranscriptionConfig())
                    .setContextWindowCompression(new ContextWindowCompressionConfig(
                            COMPRESSION_TRIGGER_TOKENS,
                            new SlidingWindow(COMPRESSION_TARGET_TOKENS)
                    ))
                    .build();

            String instructionText = buildSystemInstruction(conversationRecap);
            Content systemInstruction = new Content.Builder()
                    .addText(instructionText)
                    .build();

            // (3) Log model name and full session config being used.
            LiveDebugLogger.d("Session config [attempt=#" + attemptId + "." + subAttempt + "]: "
                    + "backend=GenerativeBackend.googleAI(), "
                    + "model=\"" + modelName + "\", "
                    + "allowFallback=" + allowFallback + ", "
                    + "isReconnect=" + isReconnect + ", "
                    + "responseModality=AUDIO, "
                    + "speechConfig={voice=\"" + MALE_VOICE_NAME + "\", languageCode=null(auto)}, "
                    + "inputAudioTranscription=enabled, "
                    + "outputAudioTranscription=enabled, "
                    + "contextWindowCompression={triggerTokens=" + COMPRESSION_TRIGGER_TOKENS
                    + ", slidingWindowTargetTokens=" + COMPRESSION_TARGET_TOKENS + "}, "
                    + "realtimeInputConfig=default(auto-VAD+interrupt), "
                    + "tools=null, "
                    + "inputAudioMime=\"" + INPUT_PCM_MIME + "\", "
                    + "systemInstructionChars=" + instructionText.length()
                    + ", systemInstruction=\"" + instructionText.replace('\n', ' ') + "\"");

            LiveGenerativeModel liveModel = FirebaseAI.getInstance(GenerativeBackend.googleAI())
                    .liveModel(
                            modelName,
                            generationConfig,
                            null,
                            systemInstruction
                    );

            LiveDebugLogger.d("Calling LiveModelFutures.connect() [attempt=#" + attemptId + "."
                    + subAttempt + ", model=" + modelName + "]...");

            ListenableFuture<LiveSessionFutures> connectFuture = LiveModelFutures.from(liveModel).connect();
            this.pendingConnectFuture = connectFuture;

            connectFuture.addListener(() -> {
                long subElapsedMs = SystemClock.elapsedRealtime() - subAttemptStartMs;
                long totalElapsedMs = SystemClock.elapsedRealtime() - connectOverallStartMs;

                if (attemptId != connectionAttemptId.get() || closingIntentionally.get()) {
                    LiveDebugLogger.w("Connect future completed after " + subElapsedMs
                            + " ms, but session attempt=#" + attemptId + " was superseded or closed");
                    cancelOrCloseAbandonedFuture(connectFuture);
                    return;
                }
                try {
                    LiveSessionFutures session = connectFuture.get();
                    LiveDebugLogger.d("WebSocket handshake + setupComplete succeeded in "
                            + subElapsedMs + " ms (totalConnectMs=" + totalElapsedMs
                            + ", attempt=#" + attemptId + "." + subAttempt
                            + ", model=" + modelName + ")");
                    onSessionEstablished(
                            session,
                            modelName,
                            isReconnect,
                            attemptId,
                            connectOverallStartMs,
                            listener
                    );
                } catch (CancellationException ce) {
                    LiveDebugLogger.w("Connect future cancelled after " + subElapsedMs
                            + " ms [attempt=#" + attemptId + "." + subAttempt + "]", ce);
                } catch (ExecutionException | InterruptedException e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    // (2) & (6) Log full exception chain during connect.
                    LiveDebugLogger.e("Connect attempt=#" + attemptId + "." + subAttempt
                            + " FAILED after " + subElapsedMs + " ms (total=" + totalElapsedMs
                            + " ms, model=" + modelName + ") | "
                            + LiveDebugLogger.inspectCloseDetails(null, cause), cause);

                    if (allowFallback && shouldTryFallbackModel(cause)) {
                        Log.w(TAG, "Primary Live model failed (" + modelName
                                + "), retrying with fallback " + FALLBACK_LIVE_MODEL, cause);
                        LiveDebugLogger.w("Retrying connect with fallback model=\""
                                + FALLBACK_LIVE_MODEL + "\" [attempt=#" + attemptId + "."
                                + (subAttempt + 1) + "]");
                        connectWithModel(
                                FALLBACK_LIVE_MODEL,
                                false,
                                conversationRecap,
                                attemptId,
                                subAttempt + 1,
                                connectOverallStartMs,
                                listener
                        );
                        return;
                    }
                    Log.e(TAG, "Failed connecting to Gemini Live session", cause);
                    connected.set(false);
                    listener.onError(mapFriendlyError(cause), cause);
                }
            }, ioExecutor);
        } catch (Exception e) {
            Log.e(TAG, "Failed configuring Gemini Live model", e);
            LiveDebugLogger.e("Synchronous exception configuring LiveGenerativeModel (model="
                    + modelName + ")", e);
            connected.set(false);
            listener.onError(mapFriendlyError(e), e);
        }
    }

    private void onSessionEstablished(
            @NonNull LiveSessionFutures session,
            @NonNull String modelName,
            boolean isReconnect,
            int attemptId,
            long connectOverallStartMs,
            @NonNull Listener listener
    ) {
        if (attemptId != connectionAttemptId.get() || closingIntentionally.get()) {
            try {
                session.close();
            } catch (Exception ignored) {
            }
            return;
        }

        this.activeSession = session;
        this.activeModelName = modelName;
        this.connected.set(true);

        /*
         * CRITICAL SDK WORKAROUND (firebase-ai 18.2.0):
         * LiveSessionFutures.receive() wraps LiveSession.receive() using Flow.asPublisher() with
         * NO CoroutineContext, which defaults to Dispatchers.Unconfined. Meanwhile,
         * LiveSession.receive() runs a non-suspending `while (true) { tryReceive(); delay(0); }`
         * loop (`delay(0)` returns immediately without suspending). Calling
         * `Subscription.request(Long.MAX_VALUE)` synchronously inside `onSubscribe()` would trap
         * `ioExecutor` inside that infinite loop until the server idle-closes the WebSocket (~45s)!
         *
         * Running `s.request(Long.MAX_VALUE)` on its own dedicated background daemon thread keeps
         * `ioExecutor` non-blocking so `onConnected()` and the opening turn fire immediately.
         */
        final CountDownLatch receiveStartedLatch = new CountDownLatch(1);
        final long receiveLoopStartMs = SystemClock.elapsedRealtime();

        LiveDebugLogger.d("Subscribing to session.receive() [attempt=#" + attemptId
                + ", model=" + modelName + "]");

        Publisher<LiveServerMessage> publisher;
        try {
            publisher = session.receive();
        } catch (Exception e) {
            LiveDebugLogger.e("session.receive() threw synchronously", e);
            connected.set(false);
            listener.onError(mapFriendlyError(e), e);
            return;
        }

        publisher.subscribe(new Subscriber<LiveServerMessage>() {
            @Override
            public void onSubscribe(Subscription s) {
                activeSubscription = s;
                Thread receiveThread = new Thread(() -> {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    long pumpEnteredMs = SystemClock.elapsedRealtime();
                    LiveDebugLogger.d("Receive loop STARTED on thread="
                            + Thread.currentThread().getName()
                            + " [attempt=#" + attemptId + ", model=" + modelName + "]");
                    receiveStartedLatch.countDown();
                    try {
                        s.request(Long.MAX_VALUE);
                        LiveDebugLogger.d("Receive loop thread exited normally after "
                                + (SystemClock.elapsedRealtime() - pumpEnteredMs)
                                + " ms (messagesReceived=" + receivedMessageSeq.get()
                                + ", attempt=#" + attemptId + ")");
                    } catch (Throwable t) {
                        LiveDebugLogger.e("Receive loop thread threw uncaught throwable after "
                                + (SystemClock.elapsedRealtime() - pumpEnteredMs) + " ms", t);
                    }
                }, "nako-live-receive-" + attemptId);
                receiveThread.setDaemon(true);
                receiveThread.start();
            }

            @Override
            public void onNext(LiveServerMessage message) {
                if (attemptId != connectionAttemptId.get() || closingIntentionally.get()) {
                    return;
                }
                long seq = receivedMessageSeq.incrementAndGet();
                logIncomingServerMessage(seq, message);
                handleServerMessage(message, listener);
            }

            @Override
            public void onError(Throwable t) {
                if (attemptId != connectionAttemptId.get() || closingIntentionally.get()) {
                    LiveDebugLogger.d("Receive loop onError after intentional close [attempt=#"
                            + attemptId + "]: " + LiveDebugLogger.formatThrowableChain(t));
                    return;
                }
                long aliveMs = SystemClock.elapsedRealtime() - receiveLoopStartMs;
                Log.e(TAG, "Live receive stream error", t);
                LiveDebugLogger.e("Receive loop THREW (onError) after " + aliveMs
                        + " ms, messagesReceived=" + receivedMessageSeq.get() + " | "
                        + LiveDebugLogger.inspectCloseDetails(session, t), t);
                connected.set(false);
                stopDebugTelemetry();
                listener.onError(mapFriendlyError(t), t);
            }

            @Override
            public void onComplete() {
                long aliveMs = SystemClock.elapsedRealtime() - receiveLoopStartMs;
                if (attemptId != connectionAttemptId.get() || closingIntentionally.get()) {
                    LiveDebugLogger.d("Receive loop ENDED (onComplete) after intentional close ("
                            + aliveMs + " ms, messagesReceived=" + receivedMessageSeq.get()
                            + ") | " + LiveDebugLogger.inspectCloseDetails(session, null));
                    return;
                }
                Log.i(TAG, "Live receive stream completed by server");
                LiveDebugLogger.w("Receive loop ENDED unexpectedly (server closed stream after "
                        + aliveMs + " ms, messagesReceived=" + receivedMessageSeq.get() + ") | "
                        + LiveDebugLogger.inspectCloseDetails(session, null));
                connected.set(false);
                stopDebugTelemetry();
                listener.onError("Connection to the AI teacher closed. Tap Retry to continue.", null);
            }
        });

        try {
            boolean started = receiveStartedLatch.await(500L, TimeUnit.MILLISECONDS);
            if (!started) {
                LiveDebugLogger.w("Timed out (500 ms) waiting for receive thread startup latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // Guard against firing onConnected if the session already closed or errored immediately.
        if (!connected.get() || closingIntentionally.get() || attemptId != connectionAttemptId.get()) {
            LiveDebugLogger.w("Aborting post-connect setup because session is no longer active");
            return;
        }

        // (1) Log exact total ms from connect() call to session ready.
        long readyElapsedMs = SystemClock.elapsedRealtime() - connectOverallStartMs;
        LiveDebugLogger.d("SESSION READY in " + readyElapsedMs + " ms [attempt=#" + attemptId
                + ", model=" + modelName + ", isReconnect=" + isReconnect + "]");

        startDebugTelemetryIfEnabled(attemptId, modelName);
        listener.onConnected(isReconnect);

        // (7) & (a) Send opening text turn after session is ready because the Live API does not speak first.
        if (!isReconnect) {
            sendOpeningGreetingTurn(session, modelName, attemptId);
        }
    }

    private void sendOpeningGreetingTurn(
            @NonNull LiveSessionFutures session,
            @NonNull String modelName,
            int attemptId
    ) {
        final boolean useRealtimeText = modelName.startsWith("gemini-3");
        final String methodUsed = useRealtimeText ? "sendTextRealtime" : "send(turnComplete=true)";
        final long sendStartMs = SystemClock.elapsedRealtime();

        LiveDebugLogger.d("Sending opening message [attempt=#" + attemptId
                + ", model=" + modelName + ", method=" + methodUsed + "]: \""
                + OPENING_TURN_PROMPT + "\"");

        try {
            ListenableFuture<Unit> sendFuture = useRealtimeText
                    ? session.sendTextRealtime(OPENING_TURN_PROMPT)
                    : session.send(OPENING_TURN_PROMPT);

            sendFuture.addListener(() -> {
                long sendMs = SystemClock.elapsedRealtime() - sendStartMs;
                try {
                    sendFuture.get();
                    LiveDebugLogger.d("Opening message SENT successfully in " + sendMs
                            + " ms [method=" + methodUsed + ", attempt=#" + attemptId + "]");
                } catch (Exception e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    LiveDebugLogger.e("Opening message FAILED after " + sendMs
                            + " ms [method=" + methodUsed + ", attempt=#" + attemptId + "] | "
                            + LiveDebugLogger.inspectCloseDetails(session, cause), cause);

                    // If sendTextRealtime failed and session is still open, try session.send() once.
                    if (useRealtimeText && connected.get() && !closingIntentionally.get()
                            && attemptId == connectionAttemptId.get()) {
                        LiveDebugLogger.w("Retrying opening message via session.send() fallback...");
                        try {
                            ListenableFuture<Unit> fallbackSend = session.send(OPENING_TURN_PROMPT);
                            fallbackSend.addListener(() -> {
                                try {
                                    fallbackSend.get();
                                    LiveDebugLogger.d("Fallback opening message via session.send() succeeded");
                                } catch (Exception ex) {
                                    LiveDebugLogger.e("Fallback opening message via session.send() failed", ex);
                                }
                            }, ioExecutor);
                        } catch (Exception ex) {
                            LiveDebugLogger.e("Synchronous failure in fallback session.send()", ex);
                        }
                    }
                }
            }, ioExecutor);
        } catch (Exception e) {
            Log.w(TAG, "Could not send opening message", e);
            LiveDebugLogger.e("Synchronous exception sending opening message", e);
        }
    }

    /**
     * (4) Logs EVERY message or event received from the server (type + transcription text + audio bytes).
     */
    private static void logIncomingServerMessage(long seq, @NonNull LiveServerMessage message) {
        if (!LiveDebugLogger.isEnabled()) {
            return;
        }
        if (message instanceof LiveServerContent) {
            LiveServerContent sc = (LiveServerContent) message;
            int audioParts = 0;
            int audioBytes = 0;
            String audioMime = "none";
            StringBuilder textParts = new StringBuilder();

            Content content = sc.getContent();
            if (content != null) {
                for (Part part : content.getParts()) {
                    if (part instanceof InlineDataPart) {
                        InlineDataPart idp = (InlineDataPart) part;
                        audioParts++;
                        audioBytes += idp.getInlineData().length;
                        audioMime = idp.getMimeType();
                    } else if (part instanceof TextPart) {
                        if (textParts.length() > 0) {
                            textParts.append(" | ");
                        }
                        textParts.append(((TextPart) part).getText());
                    }
                }
            }

            Transcription inTx = sc.getInputTranscription();
            Transcription outTx = sc.getOutputTranscription();
            String inText = (inTx != null && inTx.getText() != null) ? inTx.getText() : null;
            String outText = (outTx != null && outTx.getText() != null) ? outTx.getText() : null;

            StringBuilder logLine = new StringBuilder();
            logLine.append("ServerMsg #").append(seq).append(" [LiveServerContent]: ")
                    .append("audioParts=").append(audioParts)
                    .append(" (").append(audioBytes).append(" B, mime=").append(audioMime).append(")")
                    .append(", interrupted=").append(sc.getInterrupted())
                    .append(", generationComplete=").append(sc.getGenerationComplete())
                    .append(", turnComplete=").append(sc.getTurnComplete());
            if (inText != null) {
                logLine.append(", inputTranscription=\"").append(inText).append("\"");
            }
            if (outText != null) {
                logLine.append(", outputTranscription=\"").append(outText).append("\"");
            }
            if (textParts.length() > 0) {
                logLine.append(", modelTextPart=\"").append(textParts).append("\"");
            }
            LiveDebugLogger.d(logLine.toString());
        } else if (message instanceof LiveServerSetupComplete) {
            LiveDebugLogger.d("ServerMsg #" + seq + " [LiveServerSetupComplete]");
        } else if (message instanceof LiveServerGoAway) {
            LiveDebugLogger.w("ServerMsg #" + seq + " [LiveServerGoAway]: server will close WebSocket soon");
        } else if (message instanceof LiveServerVoiceActivity) {
            LiveServerVoiceActivity va = (LiveServerVoiceActivity) message;
            LiveDebugLogger.d("ServerMsg #" + seq + " [LiveServerVoiceActivity]: type=" + va.getType());
        } else if (message instanceof LiveSessionResumptionUpdate) {
            LiveSessionResumptionUpdate sru = (LiveSessionResumptionUpdate) message;
            LiveDebugLogger.d("ServerMsg #" + seq + " [LiveSessionResumptionUpdate]: resumable="
                    + sru.getResumable() + ", hasHandle="
                    + (sru.getNewHandle() != null && !sru.getNewHandle().isEmpty()));
        } else if (message instanceof LiveServerToolCall) {
            LiveServerToolCall tc = (LiveServerToolCall) message;
            LiveDebugLogger.d("ServerMsg #" + seq + " [LiveServerToolCall]: calls="
                    + tc.getFunctionCalls().size());
        } else if (message instanceof LiveServerToolCallCancellation) {
            LiveServerToolCallCancellation tcc = (LiveServerToolCallCancellation) message;
            LiveDebugLogger.d("ServerMsg #" + seq + " [LiveServerToolCallCancellation]: ids="
                    + tcc.getFunctionIds());
        } else {
            LiveDebugLogger.d("ServerMsg #" + seq + " [" + message.getClass().getSimpleName() + "]");
        }
    }

    private void handleServerMessage(@NonNull LiveServerMessage message, @NonNull Listener listener) {
        if (message instanceof LiveServerContent) {
            LiveServerContent serverContent = (LiveServerContent) message;

            Transcription inputTx = serverContent.getInputTranscription();
            if (inputTx != null && inputTx.getText() != null && !inputTx.getText().isEmpty()) {
                listener.onInputTranscription(inputTx.getText());
            }

            Transcription outputTx = serverContent.getOutputTranscription();
            if (outputTx != null && outputTx.getText() != null && !outputTx.getText().isEmpty()) {
                listener.onOutputTranscription(outputTx.getText());
            }

            if (serverContent.getInterrupted()) {
                // Model turn was interrupted by the learner speaking: cut playback immediately
                // and skip any leftover audio frames attached to this message.
                listener.onInterrupted();
            } else {
                Content modelTurn = serverContent.getContent();
                if (modelTurn != null) {
                    List<Part> parts = modelTurn.getParts();
                    for (Part part : parts) {
                        if (part instanceof InlineDataPart) {
                            InlineDataPart audioPart = (InlineDataPart) part;
                            String mime = audioPart.getMimeType();
                            if (mime.startsWith("audio/pcm")) {
                                byte[] pcmBytes = audioPart.getInlineData();
                                if (pcmBytes.length > 0) {
                                    listener.onAiAudioChunk(pcmBytes);
                                }
                            }
                        }
                    }
                }
            }

            if (serverContent.getTurnComplete()) {
                listener.onTurnComplete();
            }
        } else if (message instanceof LiveServerGoAway) {
            Log.i(TAG, "Received LiveServerGoAway (~60s left on WebSocket); triggering seamless reconnect");
            listener.onGoingAway();
        }
    }

    @Override
    public void sendAudioChunk(@NonNull byte[] pcm16kLe) {
        if (pcm16kLe.length == 0) {
            return;
        }

        if (LiveDebugLogger.isEnabled()) {
            double rms = computeRawRms(pcm16kLe);
            lastChunkRms.set(rms);
            windowPeakRms.accumulateAndGet(rms, Math::max);
        }

        LiveSessionFutures session = this.activeSession;
        if (session == null || !connected.get() || closingIntentionally.get()) {
            windowAudioDropped.incrementAndGet();
            return;
        }

        try {
            ListenableFuture<Unit> sendFuture =
                    session.sendAudioRealtime(new InlineData(pcm16kLe, INPUT_PCM_MIME));
            totalAudioBytesSent.addAndGet(pcm16kLe.length);
            windowAudioBytesSent.addAndGet(pcm16kLe.length);
            windowAudioChunksSent.incrementAndGet();

            if (LiveDebugLogger.isEnabled()) {
                sendFuture.addListener(() -> {
                    try {
                        sendFuture.get();
                    } catch (Exception e) {
                        long now = SystemClock.elapsedRealtime();
                        long prev = lastSendErrorLogMs.get();
                        if (now - prev >= 1000L && lastSendErrorLogMs.compareAndSet(prev, now)) {
                            Throwable cause = e.getCause() != null ? e.getCause() : e;
                            LiveDebugLogger.e("sendAudioRealtime() async failure | "
                                    + LiveDebugLogger.inspectCloseDetails(session, cause), cause);
                        }
                    }
                }, ioExecutor);
            }
        } catch (Exception e) {
            windowAudioDropped.incrementAndGet();
            Log.w(TAG, "Dropping audio chunk due to send error", e);
            LiveDebugLogger.e("sendAudioRealtime() synchronous exception", e);
        }
    }

    /**
     * (5) Every second, logs cumulative audio bytes sent to the Live session and chunk RMS levels.
     */
    private void startDebugTelemetryIfEnabled(int attemptId, @NonNull String modelName) {
        if (!LiveDebugLogger.isEnabled() || debugTelemetryScheduler == null) {
            return;
        }
        stopDebugTelemetry();
        telemetryTask = debugTelemetryScheduler.scheduleWithFixedDelay(() -> {
            if (!connected.get() || closingIntentionally.get() || attemptId != connectionAttemptId.get()) {
                return;
            }
            long totalBytes = totalAudioBytesSent.get();
            long deltaBytes = windowAudioBytesSent.getAndSet(0L);
            int deltaChunks = windowAudioChunksSent.getAndSet(0);
            int droppedChunks = windowAudioDropped.getAndSet(0);
            double lastRms = lastChunkRms.get();
            double peakRms = windowPeakRms.getAndSet(0.0);
            double lastDbfs = lastRms > 1e-6 ? (20.0 * Math.log10(lastRms)) : -120.0;

            LiveDebugLogger.d(String.format(
                    Locale.US,
                    "Audio uplink [1s] (attempt=#%d, model=%s): totalBytesSent=%d (+%d B in %d chunks, dropped=%d, mime=%s), lastChunkRms=%.4f (%.1f dBFS), peakChunkRms=%.4f",
                    attemptId,
                    modelName,
                    totalBytes,
                    deltaBytes,
                    deltaChunks,
                    droppedChunks,
                    INPUT_PCM_MIME,
                    lastRms,
                    lastDbfs,
                    peakRms
            ));
        }, 1000L, 1000L, TimeUnit.MILLISECONDS);
    }

    private void stopDebugTelemetry() {
        ScheduledFuture<?> task = this.telemetryTask;
        this.telemetryTask = null;
        if (task != null) {
            task.cancel(false);
        }
    }

    private static double computeRawRms(@NonNull byte[] pcm16Le) {
        int sampleCount = pcm16Le.length / 2;
        if (sampleCount == 0) {
            return 0.0;
        }
        double sumSquares = 0.0;
        for (int i = 0; i < pcm16Le.length - 1; i += 2) {
            short sample = (short) ((pcm16Le[i] & 0xFF) | (pcm16Le[i + 1] << 8));
            double norm = sample / 32768.0;
            sumSquares += norm * norm;
        }
        return Math.sqrt(sumSquares / sampleCount);
    }

    @Override
    public boolean isConnected() {
        return connected.get();
    }

    @Override
    public void close() {
        close("unspecified-close");
    }

    @Override
    public void close(@NonNull String reason) {
        closingIntentionally.set(true);
        connectionAttemptId.incrementAndGet();
        closeActiveSessionQuietly(reason);
    }

    private void closeActiveSessionQuietly(@NonNull String reason) {
        boolean wasConnected = connected.getAndSet(false);
        stopDebugTelemetry();

        ListenableFuture<LiveSessionFutures> connectFuture = this.pendingConnectFuture;
        this.pendingConnectFuture = null;
        if (connectFuture != null && !connectFuture.isDone()) {
            LiveDebugLogger.d("Cancelling in-flight connectFuture (reason=" + reason + ")");
            connectFuture.cancel(true);
        }

        LiveSessionFutures session = this.activeSession;
        this.activeSession = null;

        // Stop the LiveSession.receive() loop first so `startedReceiving` flips to false
        // and the dedicated receive thread breaks out of its polling loop immediately.
        if (session != null) {
            try {
                session.stopReceiving();
            } catch (Exception ignored) {
            }
        }

        Subscription sub = this.activeSubscription;
        this.activeSubscription = null;
        if (sub != null) {
            try {
                sub.cancel();
            } catch (Exception ignored) {
            }
        }

        if (session != null) {
            String preCloseDetails = LiveDebugLogger.inspectCloseDetails(session, null);
            LiveDebugLogger.d("Closing LiveSession (reason=\"" + reason
                    + "\", model=" + activeModelName
                    + ", wasConnected=" + wasConnected
                    + ", totalAudioBytesSent=" + totalAudioBytesSent.get()
                    + ", totalServerMsgs=" + receivedMessageSeq.get()
                    + ") | " + preCloseDetails);
            try {
                ListenableFuture<Unit> closeFuture = session.close();
                if (LiveDebugLogger.isEnabled()) {
                    closeFuture.addListener(() -> {
                        try {
                            closeFuture.get();
                            LiveDebugLogger.d("LiveSession.close() completed (reason=\"" + reason
                                    + "\") | " + LiveDebugLogger.inspectCloseDetails(session, null));
                        } catch (Exception e) {
                            LiveDebugLogger.w("LiveSession.close() threw (reason=\"" + reason
                                    + "\") | " + LiveDebugLogger.inspectCloseDetails(session, e), e);
                        }
                    }, ioExecutor);
                }
            } catch (Exception e) {
                LiveDebugLogger.w("Synchronous exception in LiveSession.close()", e);
            }
        }
    }

    private static void cancelOrCloseAbandonedFuture(@NonNull ListenableFuture<LiveSessionFutures> future) {
        try {
            if (future.isDone() && !future.isCancelled()) {
                LiveSessionFutures abandoned = future.get();
                if (abandoned != null) {
                    abandoned.stopReceiving();
                    abandoned.close();
                }
            } else {
                future.cancel(true);
            }
        } catch (Exception ignored) {
        }
    }

    @NonNull
    private static String buildSystemInstruction(@Nullable String conversationRecap) {
        if (conversationRecap == null || conversationRecap.trim().isEmpty()) {
            return TEACHER_SYSTEM_INSTRUCTION;
        }
        return TEACHER_SYSTEM_INSTRUCTION
                + "\n\nThe live audio connection just refreshed mid-conversation. Do NOT re-greet "
                + "the learner from scratch; continue the ongoing conversation naturally from this "
                + "recent transcript context:\n"
                + conversationRecap.trim();
    }

    private static boolean shouldTryFallbackModel(@NonNull Throwable cause) {
        String chain = LiveDebugLogger.formatThrowableChain(cause).toLowerCase(Locale.US);
        // Never fallback on clear auth / App Check / network / quota errors where any model will fail.
        if (chain.contains("unable to resolve host")
                || chain.contains("unresolvedaddress")
                || chain.contains("api key not valid")
                || chain.contains("genai config not found")
                || chain.contains("appcheck")
                || chain.contains("quota")
                || chain.contains("403")) {
            return false;
        }
        return cause instanceof ServiceConnectionHandshakeFailedException
                || chain.contains("not found")
                || chain.contains("not supported")
                || chain.contains("404")
                || chain.contains("invalid model")
                || chain.contains("1007")
                || chain.contains("1008");
    }

    @NonNull
    private static String mapFriendlyError(@NonNull Throwable t) {
        String raw = LiveDebugLogger.formatThrowableChain(t).toLowerCase(Locale.US);
        if (raw.contains("unable to resolve host")
                || raw.contains("network")
                || raw.contains("timeout")
                || raw.contains("socket")
                || raw.contains("connection reset")
                || raw.contains("unresolvedaddress")
                || raw.contains("eof")) {
            return "Network connection problem. Check your internet and tap Retry.";
        }
        if (raw.contains("appcheck") || raw.contains("attestation")) {
            return "App Check debug token is not registered yet. Copy the DebugAppCheckProvider token from Logcat into Firebase Console -> App Check -> Manage debug tokens, then tap Retry.";
        }
        if (raw.contains("firebaseai") || raw.contains("api has not been used")
                || raw.contains("genai config not found")
                || raw.contains("permission_denied") || raw.contains("403")) {
            return "Firebase AI Logic or App Check rejected the request. Check Gemini Developer API & App Check debug token in Firebase Console, then tap Retry.";
        }
        if (raw.contains("quota") || raw.contains("429") || raw.contains("resource_exhausted")) {
            return "The AI service is busy right now (rate limit reached). Wait a moment and tap Retry.";
        }
        return "Lost connection to your AI teacher. Tap Retry to reconnect.";
    }
}
