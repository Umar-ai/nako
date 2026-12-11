package com.umar.nako.ui;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.umar.nako.ai.GeminiLanguageEvaluator;
import com.umar.nako.ai.LanguageEvaluationService;
import com.umar.nako.data.BackendConfig;
import com.umar.nako.data.ConversationSessionStore;
import com.umar.nako.data.MockPronunciationRepository;
import com.umar.nako.data.PronunciationRepository;
import com.umar.nako.data.RemotePronunciationRepository;
import com.umar.nako.data.model.ConversationStats;
import com.umar.nako.data.model.EvaluationReport;
import com.umar.nako.data.model.LanguageEvaluation;
import com.umar.nako.data.model.PronunciationResult;
import com.umar.nako.data.model.TranscriptTurn;
import com.umar.nako.util.ConversationStatsCalculator;
import com.umar.nako.util.LiveDebugLogger;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Coordinates post-conversation evaluation in parallel off the main thread:
 * <ol>
 *     <li>Deterministic speaking stats in plain Java (with &lt; 20 words short-circuit)</li>
 *     <li>Pronunciation + fluency repository (mock or FastAPI OkHttp, degrading gracefully to "unavailable")</li>
 *     <li>Non-live Gemini examiner JSON call via {@link LanguageEvaluationService}</li>
 * </ol>
 */
public class EvaluatingViewModel extends AndroidViewModel {

    private static final String TAG = "EvaluatingViewModel";

    private final MutableLiveData<EvaluatingUiState> uiState =
            new MutableLiveData<>(EvaluatingUiState.initial());

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService evalExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "nako-evaluator");
        t.setDaemon(true);
        return t;
    });

    private final PronunciationRepository pronunciationRepository;
    private final LanguageEvaluationService languageEvaluationService;
    private final AtomicInteger runGeneration = new AtomicInteger(0);

    @Nullable
    private Future<?> pronunciationFuture;
    @Nullable
    private Future<?> languageFuture;
    @Nullable
    private volatile String cachedPronunciationSessionId;
    @Nullable
    private volatile PronunciationResult cachedPronunciationResult;

    private boolean startedOnce = false;
    private volatile boolean cancelled = false;

    public EvaluatingViewModel(@NonNull Application application) {
        this(
                application,
                BackendConfig.USE_MOCK_BACKEND
                        ? new MockPronunciationRepository()
                        : new RemotePronunciationRepository(),
                new GeminiLanguageEvaluator()
        );
    }

    EvaluatingViewModel(
            @NonNull Application application,
            @NonNull PronunciationRepository pronunciationRepository,
            @NonNull LanguageEvaluationService languageEvaluationService
    ) {
        super(application);
        this.pronunciationRepository = pronunciationRepository;
        this.languageEvaluationService = languageEvaluationService;
    }

    @NonNull
    public LiveData<EvaluatingUiState> getUiState() {
        return uiState;
    }

    @MainThread
    public void startEvaluationIfNeeded() {
        if (startedOnce || cancelled) {
            return;
        }
        startedOnce = true;
        runEvaluation();
    }

    @MainThread
    public void retryEvaluation() {
        if (cancelled) {
            return;
        }
        startedOnce = true;
        runEvaluation();
    }

    @MainThread
    public void cancelEvaluation() {
        cancelled = true;
        runGeneration.incrementAndGet();
        cancelFutures();
    }

    @MainThread
    private void runEvaluation() {
        cancelFutures();
        final int gen = runGeneration.incrementAndGet();

        ConversationSessionStore.SessionRecord session =
                ConversationSessionStore.getInstance().getLatestSession();
        if (session == null) {
            uiState.setValue(new EvaluatingUiState(
                    EvaluatingUiState.Status.ERROR,
                    false,
                    false,
                    false,
                    null,
                    null,
                    "No conversation data was found to evaluate. Start a new session to try again."
            ));
            return;
        }

        uiState.setValue(EvaluatingUiState.initial());

        evalExecutor.execute(() -> {
            if (isStale(gen)) {
                return;
            }

            List<TranscriptTurn> turns = session.getTurns();
            ConversationStats stats = ConversationStatsCalculator.calculate(turns);
            LiveDebugLogger.d("Evaluation stats: userWords=" + stats.getUserWordCount()
                    + ", userTurns=" + stats.getUserTurnCount()
                    + ", aiTurns=" + stats.getAiTurnCount());

            // Short-circuit if the learner spoke fewer than 20 words total.
            if (ConversationStatsCalculator.isTooShort(stats)) {
                EvaluationReport shortReport = new EvaluationReport(
                        session.getSessionId(),
                        session.getDurationSec(),
                        session.getCreatedAtEpochMs(),
                        turns,
                        true,
                        stats,
                        null,
                        null,
                        null
                );
                ConversationSessionStore.getInstance().setLatestReport(shortReport);
                mainHandler.post(() -> {
                    if (isStale(gen)) {
                        return;
                    }
                    uiState.setValue(new EvaluatingUiState(
                            EvaluatingUiState.Status.TOO_SHORT,
                            true,
                            true,
                            true,
                            stats,
                            shortReport,
                            null
                    ));
                });
                return;
            }

            mainHandler.post(() -> {
                if (isStale(gen)) {
                    return;
                }
                uiState.setValue(new EvaluatingUiState(
                        EvaluatingUiState.Status.EVALUATING,
                        true,
                        false,
                        false,
                        stats,
                        null,
                        null
                ));
            });

            runParallelEvaluators(gen, session, stats);
        });
    }

    private void runParallelEvaluators(
            int gen,
            @NonNull ConversationSessionStore.SessionRecord session,
            @NonNull ConversationStats stats
    ) {
        final Object lock = new Object();
        final PronunciationResult cachedPron =
                session.getSessionId().equals(cachedPronunciationSessionId)
                        ? cachedPronunciationResult
                        : null;
        final boolean[] pronDone = {cachedPron != null};
        final boolean[] langDone = {false};
        final PronunciationResult[] pronHolder = {cachedPron};
        final LanguageEvaluation[] langHolder = {null};
        final String[] langErrorHolder = {null};

        if (cachedPron != null) {
            publishParallelProgress(gen, session, stats, true, false, cachedPron, null, null);
        } else {
            cachedPronunciationSessionId = null;
            cachedPronunciationResult = null;
            pronunciationFuture = evalExecutor.submit(() -> {
                PronunciationResult result = runPronunciationSafely(session);
                synchronized (lock) {
                    if (isStale(gen)) {
                        return;
                    }
                    cachedPronunciationSessionId = session.getSessionId();
                    cachedPronunciationResult = result;
                    pronHolder[0] = result;
                    pronDone[0] = true;
                    publishParallelProgress(gen, session, stats, true, langDone[0],
                            pronHolder[0], langHolder[0], langErrorHolder[0]);
                }
            });
        }

        languageFuture = evalExecutor.submit(() -> {
            LanguageEvaluation result = null;
            String errorMsg = null;
            try {
                result = languageEvaluationService.evaluate(session.getTurns());
            } catch (Exception e) {
                Log.w(TAG, "Language evaluation failed", e);
                errorMsg = e.getMessage() != null && !e.getMessage().trim().isEmpty()
                        ? e.getMessage()
                        : "Could not complete language evaluation. Tap Retry to try again.";
            }
            synchronized (lock) {
                if (isStale(gen)) {
                    return;
                }
                langHolder[0] = result;
                langErrorHolder[0] = errorMsg;
                langDone[0] = true;
                publishParallelProgress(gen, session, stats, pronDone[0], true,
                        pronHolder[0], langHolder[0], langErrorHolder[0]);
            }
        });
    }

    @NonNull
    private PronunciationResult runPronunciationSafely(
            @NonNull ConversationSessionStore.SessionRecord session
    ) {
        try {
            File wavFile = new File(session.getWavFilePath());
            return pronunciationRepository.evaluate(wavFile, session.getTurns());
        } catch (Exception e) {
            Log.w(TAG, "Pronunciation backend failed; marking unavailable", e);
            LiveDebugLogger.w("Pronunciation backend unavailable", e);
            return PronunciationResult.unavailable("Pronunciation analysis is unavailable right now.");
        }
    }

    private void publishParallelProgress(
            int gen,
            @NonNull ConversationSessionStore.SessionRecord session,
            @NonNull ConversationStats stats,
            boolean pronDone,
            boolean langDone,
            @Nullable PronunciationResult pronResult,
            @Nullable LanguageEvaluation langResult,
            @Nullable String langError
    ) {
        final boolean bothDone = pronDone && langDone;
        final EvaluationReport report;
        final EvaluatingUiState.Status nextStatus;

        if (!bothDone) {
            report = null;
            nextStatus = EvaluatingUiState.Status.EVALUATING;
        } else if (langResult == null) {
            report = null;
            nextStatus = EvaluatingUiState.Status.ERROR;
        } else {
            report = new EvaluationReport(
                    session.getSessionId(),
                    session.getDurationSec(),
                    session.getCreatedAtEpochMs(),
                    session.getTurns(),
                    false,
                    stats,
                    pronResult,
                    langResult,
                    null
            );
            ConversationSessionStore.getInstance().setLatestReport(report);
            nextStatus = EvaluatingUiState.Status.READY;
        }

        mainHandler.post(() -> {
            if (isStale(gen)) {
                return;
            }
            uiState.setValue(new EvaluatingUiState(
                    nextStatus,
                    true,
                    pronDone,
                    langDone,
                    stats,
                    report,
                    langError
            ));
        });
    }

    private boolean isStale(int gen) {
        return cancelled || gen != runGeneration.get();
    }

    private void cancelFutures() {
        Future<?> p = pronunciationFuture;
        pronunciationFuture = null;
        if (p != null) {
            p.cancel(true);
        }
        Future<?> l = languageFuture;
        languageFuture = null;
        if (l != null) {
            l.cancel(true);
        }
    }

    @Override
    protected void onCleared() {
        cancelEvaluation();
        evalExecutor.shutdownNow();
        super.onCleared();
    }
}
