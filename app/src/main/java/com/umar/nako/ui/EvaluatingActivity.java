package com.umar.nako.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import com.umar.nako.R;
import com.umar.nako.data.model.ConversationStats;
import com.umar.nako.data.model.EvaluationReport;
import com.umar.nako.data.model.LanguageEvaluation;
import com.umar.nako.data.model.PronunciationResult;
import com.umar.nako.databinding.ActivityEvaluatingBinding;
import com.umar.nako.ui.widget.VoiceOrbView;
import com.umar.nako.util.ConversationStatsCalculator;

import java.util.Locale;

/**
 * Phase 3 post-conversation evaluation screen.
 * Runs speaking stats, pronunciation/fluency analysis, and Gemini language evaluation
 * in parallel off the main thread.
 */
public class EvaluatingActivity extends AppCompatActivity {

    private ActivityEvaluatingBinding binding;
    private EvaluatingViewModel viewModel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        binding = ActivityEvaluatingBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        viewModel = new ViewModelProvider(this).get(EvaluatingViewModel.class);

        binding.toolbar.setNavigationOnClickListener(v -> cancelAndGoHome());
        binding.buttonRetry.setOnClickListener(v -> viewModel.retryEvaluation());
        binding.buttonPracticeAgain.setOnClickListener(v -> practiceAgain());
        binding.buttonBackHome.setOnClickListener(v -> cancelAndGoHome());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                cancelAndGoHome();
            }
        });

        viewModel.getUiState().observe(this, this::renderState);
        viewModel.startEvaluationIfNeeded();
    }

    @Override
    protected void onStart() {
        super.onStart();
        binding.orb.start();
    }

    @Override
    protected void onStop() {
        binding.orb.stop();
        super.onStop();
    }

    private void renderState(@NonNull EvaluatingUiState state) {
        renderChecklist(state);

        switch (state.getStatus()) {
            case EVALUATING:
                binding.orb.setMode(VoiceOrbView.Mode.CONNECTING);
                binding.textTitle.setText(R.string.evaluating_title);
                binding.textSubtitle.setText(R.string.evaluating_subtitle);
                binding.cardProgress.setVisibility(View.VISIBLE);
                binding.cardMessage.setVisibility(View.GONE);
                binding.cardSummaryPreview.setVisibility(View.GONE);
                binding.layoutActions.setVisibility(View.GONE);
                break;

            case TOO_SHORT:
                binding.orb.setMode(VoiceOrbView.Mode.PAUSED);
                binding.textTitle.setText(R.string.evaluating_too_short_title);
                binding.textSubtitle.setText(R.string.evaluating_too_short_subtitle);
                binding.cardProgress.setVisibility(View.GONE);
                binding.cardSummaryPreview.setVisibility(View.GONE);
                binding.cardMessage.setVisibility(View.VISIBLE);
                binding.textMessageTitle.setText(R.string.evaluating_too_short_title);
                int wordCount = state.getStats() != null ? state.getStats().getUserWordCount() : 0;
                binding.textMessageBody.setText(getString(
                        R.string.evaluating_too_short_body,
                        wordCount,
                        ConversationStatsCalculator.MIN_EVALUATION_WORDS
                ));
                binding.buttonRetry.setVisibility(View.GONE);
                binding.layoutActions.setVisibility(View.VISIBLE);
                break;

            case ERROR:
                binding.orb.setMode(VoiceOrbView.Mode.PAUSED);
                binding.textTitle.setText(R.string.evaluating_error_title);
                binding.textSubtitle.setText(R.string.evaluating_error_subtitle);
                binding.cardProgress.setVisibility(View.GONE);
                binding.cardSummaryPreview.setVisibility(View.GONE);
                binding.cardMessage.setVisibility(View.VISIBLE);
                binding.textMessageTitle.setText(R.string.evaluating_error_title);
                binding.textMessageBody.setText(state.getErrorMessage() != null
                        ? state.getErrorMessage()
                        : getString(R.string.error_generic));
                binding.buttonRetry.setVisibility(View.VISIBLE);
                binding.layoutActions.setVisibility(View.VISIBLE);
                break;

            case READY:
                binding.orb.setMode(VoiceOrbView.Mode.PAUSED);
                binding.textTitle.setText(R.string.evaluating_ready_title);
                binding.textSubtitle.setText(R.string.evaluating_ready_subtitle);
                binding.cardProgress.setVisibility(View.VISIBLE);
                binding.cardMessage.setVisibility(View.GONE);
                binding.layoutActions.setVisibility(View.VISIBLE);
                if (state.getReport() != null) {
                    renderPhase3Preview(state.getReport());
                }
                break;
        }
    }

    private void renderChecklist(@NonNull EvaluatingUiState state) {
        updateStepRow(binding.progressStats, binding.checkStats, state.isStatsDone());
        updateStepRow(binding.progressPronunciation, binding.checkPronunciation, state.isPronunciationDone());
        updateStepRow(binding.progressLanguage, binding.checkLanguage, state.isLanguageDone());
    }

    private static void updateStepRow(
            @NonNull View spinner,
            @NonNull View checkIcon,
            boolean done
    ) {
        spinner.setVisibility(done ? View.GONE : View.VISIBLE);
        checkIcon.setVisibility(done ? View.VISIBLE : View.GONE);
    }

    /**
     * Phase 3 preview of the computed {@link EvaluationReport}.
     * Phase 4 replaces this with a direct transition to {@code ReportActivity}.
     */
    private void renderPhase3Preview(@NonNull EvaluationReport report) {
        binding.cardSummaryPreview.setVisibility(View.VISIBLE);

        LanguageEvaluation lang = report.getLanguageEvaluation();
        PronunciationResult pron = report.getPronunciation();
        ConversationStats stats = report.getStats();

        binding.textSessionTitle.setText(lang != null
                ? lang.getSessionTitle()
                : getString(R.string.evaluating_ready_title));

        binding.textOverallScore.setText(getString(
                R.string.evaluating_preview_overall,
                Math.round(report.getOverallScore())
        ));

        String pronText = (pron != null && pron.isAvailable())
                ? String.format(Locale.US, "%.0f / 100 (WPM %.0f)",
                pron.getPronunciationScore(),
                pron.getFluency() != null ? pron.getFluency().getWordsPerMinute() : 0.0)
                : getString(R.string.evaluating_pronunciation_unavailable);

        String grammarText = lang != null
                ? String.format(Locale.US, "%.1f / 10 (%d notes)",
                lang.getGrammar().getScore(),
                lang.getGrammar().getErrors().size())
                : "N/A";

        String vocabText = lang != null
                ? String.format(Locale.US, "%.1f / 10", lang.getVocabulary().getScore())
                : "N/A";

        String summary = lang != null ? lang.getOverallSummary() : "";

        binding.textPreviewDetails.setText(String.format(
                Locale.US,
                "Your words: %d across %d turns (TTR %.2f)\n"
                        + "Pronunciation: %s\n"
                        + "Grammar: %s  •  Vocabulary: %s\n\n%s\n\n"
                        + "(Full scrollable report card arrives in Phase 4.)",
                stats.getUserWordCount(),
                stats.getUserTurnCount(),
                stats.getTypeTokenRatio(),
                pronText,
                grammarText,
                vocabText,
                summary
        ));
    }

    private void practiceAgain() {
        viewModel.cancelEvaluation();
        Intent intent = new Intent(this, ConversationStartActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    private void cancelAndGoHome() {
        viewModel.cancelEvaluation();
        Intent intent = new Intent(this, HomeActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }
}
