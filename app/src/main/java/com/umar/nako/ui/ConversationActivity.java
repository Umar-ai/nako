package com.umar.nako.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.ai.type.PublicPreviewAPI;
import com.umar.nako.R;
import com.umar.nako.data.ConversationSessionStore;
import com.umar.nako.data.model.TranscriptTurn;
import com.umar.nako.databinding.ActivityConversationBinding;
import com.umar.nako.ui.widget.VoiceOrbView;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * Phase 2 live voice conversation screen.
 *
 * <p>Requests {@code RECORD_AUDIO} with a friendly explanation, connects to the Gemini Live
 * teacher via {@link ConversationViewModel}, displays the reactive voice orb, running timer,
 * optional live transcript, error/retry banner, and prominent End button.
 */
@PublicPreviewAPI
public class ConversationActivity extends AppCompatActivity {

    private static final String KEY_PERMISSION_PROMPTED = "permission_prompted";
    private static final String KEY_PERMISSION_DENIED_ONCE = "permission_denied_once";

    private ActivityConversationBinding binding;
    private ConversationViewModel viewModel;

    private boolean permissionPrompted = false;
    private boolean permissionDeniedOnce = false;
    private boolean completionHandled = false;
    private String lastRenderedTranscriptKey = "";

    private final ActivityResultLauncher<String> micPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    showConversationPanelAndStart();
                } else {
                    permissionDeniedOnce = true;
                    showPermissionPanel(true);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        binding = ActivityConversationBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        if (savedInstanceState != null) {
            permissionPrompted = savedInstanceState.getBoolean(KEY_PERMISSION_PROMPTED, false);
            permissionDeniedOnce = savedInstanceState.getBoolean(KEY_PERMISSION_DENIED_ONCE, false);
        }

        // Keep content clear of the system bars.
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);
        viewModel = new ViewModelProvider(this).get(ConversationViewModel.class);

        setupClicksAndBackNavigation();
        observeUiState();
        checkOrRequestMicPermission();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(KEY_PERMISSION_PROMPTED, permissionPrompted);
        outState.putBoolean(KEY_PERMISSION_DENIED_ONCE, permissionDeniedOnce);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // If the user enabled microphone access in system Settings and came back, start immediately.
        if (binding.layoutPermission.getVisibility() == View.VISIBLE && hasMicPermission()) {
            showConversationPanelAndStart();
        }
    }

    @Override
    protected void onStop() {
        if (!isChangingConfigurations()) {
            // Required lifecycle cleanup: stop mic, close Live session, release AudioRecord/AudioTrack.
            viewModel.onAppBackgrounded();
        }
        super.onStop();
    }

    private void setupClicksAndBackNavigation() {
        binding.toolbar.setNavigationOnClickListener(v -> handleLeaveAttempt());
        binding.buttonPermissionBack.setOnClickListener(v -> {
            viewModel.cancelAndReleaseAll();
            finish();
        });
        binding.buttonToggleTranscript.setOnClickListener(v -> viewModel.toggleTranscriptVisibility());
        binding.buttonRetry.setOnClickListener(v -> viewModel.retryConnection());
        binding.buttonEndConversation.setOnClickListener(v -> viewModel.endConversation());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleLeaveAttempt();
            }
        });
    }

    private void checkOrRequestMicPermission() {
        if (hasMicPermission()) {
            showConversationPanelAndStart();
            return;
        }

        boolean showRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                this, Manifest.permission.RECORD_AUDIO);
        showPermissionPanel(permissionDeniedOnce);

        if (!permissionPrompted && !showRationale) {
            permissionPrompted = true;
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
        }
    }

    private boolean hasMicPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void showPermissionPanel(boolean denied) {
        binding.layoutConversation.setVisibility(View.GONE);
        binding.buttonToggleTranscript.setVisibility(View.GONE);
        binding.textTimer.setVisibility(View.INVISIBLE);
        binding.layoutPermission.setVisibility(View.VISIBLE);

        binding.textPermissionBody.setText(denied
                ? R.string.conversation_mic_denied_body
                : R.string.conversation_mic_permission_body);

        boolean permanentlyDenied = denied && !ActivityCompat.shouldShowRequestPermissionRationale(
                this, Manifest.permission.RECORD_AUDIO);

        if (permanentlyDenied) {
            binding.buttonGrantMic.setText(R.string.conversation_mic_permission_settings);
            binding.buttonGrantMic.setOnClickListener(v -> openAppSettings());
        } else {
            binding.buttonGrantMic.setText(R.string.conversation_mic_permission_allow);
            binding.buttonGrantMic.setOnClickListener(v -> {
                permissionPrompted = true;
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
            });
        }
    }

    private void openAppSettings() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.fromParts("package", getPackageName(), null));
        startActivity(intent);
    }

    private void showConversationPanelAndStart() {
        binding.layoutPermission.setVisibility(View.GONE);
        binding.layoutConversation.setVisibility(View.VISIBLE);
        binding.buttonToggleTranscript.setVisibility(View.VISIBLE);
        binding.textTimer.setVisibility(View.VISIBLE);

        viewModel.startSessionIfNeeded();
    }

    private void observeUiState() {
        viewModel.getUiState().observe(this, state -> {
            if (state == null) {
                return;
            }
            binding.textTimer.setText(formatDuration(state.getElapsedSeconds()));
            renderStatusAndOrb(state);
            renderErrorCard(state);
            renderTranscript(state);

            binding.buttonEndConversation.setEnabled(
                    state.getStatus() != ConversationUiState.Status.ENDING);

            ConversationSessionStore.SessionRecord completed = state.getCompletedRecord();
            if (completed != null && !completionHandled) {
                completionHandled = true;
                onConversationCompleted(completed);
            }
        });
    }

    private void renderStatusAndOrb(@NonNull ConversationUiState state) {
        switch (state.getStatus()) {
            case CONNECTING:
                binding.orb.setMode(VoiceOrbView.Mode.CONNECTING);
                binding.textStatus.setText(R.string.conversation_state_connecting);
                binding.textStatusHint.setText(R.string.conversation_hint_connecting);
                break;
            case LISTENING:
                binding.orb.setMode(VoiceOrbView.Mode.LISTENING);
                binding.orb.setVoiceLevel(state.getVoiceLevel());
                binding.textStatus.setText(R.string.conversation_state_listening);
                binding.textStatusHint.setText(R.string.conversation_hint_listening);
                break;
            case AI_SPEAKING:
                binding.orb.setMode(VoiceOrbView.Mode.AI_SPEAKING);
                binding.textStatus.setText(R.string.conversation_state_ai_speaking);
                binding.textStatusHint.setText(R.string.conversation_hint_ai_speaking);
                break;
            case ERROR:
                binding.orb.setMode(VoiceOrbView.Mode.PAUSED);
                binding.textStatus.setText(R.string.conversation_state_error);
                binding.textStatusHint.setText(R.string.conversation_hint_error);
                break;
            case ENDING:
                binding.orb.setMode(VoiceOrbView.Mode.PAUSED);
                binding.textStatus.setText(R.string.conversation_state_ending);
                binding.textStatusHint.setText(R.string.conversation_hint_ending);
                break;
        }
    }

    private void renderErrorCard(@NonNull ConversationUiState state) {
        if (state.getStatus() == ConversationUiState.Status.ERROR
                && state.getErrorMessage() != null) {
            binding.cardError.setVisibility(View.VISIBLE);
            binding.textError.setText(state.getErrorMessage());
        } else {
            binding.cardError.setVisibility(View.GONE);
        }
    }

    private void renderTranscript(@NonNull ConversationUiState state) {
        boolean visible = state.isTranscriptVisible();
        binding.cardTranscript.setVisibility(visible ? View.VISIBLE : View.GONE);
        binding.spaceTranscriptCollapsed.setVisibility(visible ? View.GONE : View.VISIBLE);
        binding.buttonToggleTranscript.setText(visible
                ? R.string.conversation_toggle_transcript_hide
                : R.string.conversation_toggle_transcript_show);

        if (!visible) {
            return;
        }

        List<TranscriptTurn> turns = state.getTurns();
        String liveUser = state.getLiveUserText();
        String liveAi = state.getLiveAiText();

        if (turns.isEmpty() && liveUser == null && liveAi == null) {
            if (!lastRenderedTranscriptKey.isEmpty()) {
                lastRenderedTranscriptKey = "";
                binding.textTranscript.setText(R.string.conversation_transcript_placeholder);
                binding.textTranscript.setTextColor(MaterialColors.getColor(
                        binding.textTranscript,
                        com.google.android.material.R.attr.colorOnSurfaceVariant));
            }
            return;
        }

        String snapshotKey = turns.size() + "|"
                + (liveUser != null ? liveUser : "") + "|"
                + (liveAi != null ? liveAi : "");
        if (snapshotKey.equals(lastRenderedTranscriptKey)) {
            return;
        }
        lastRenderedTranscriptKey = snapshotKey;

        int accentColor = MaterialColors.getColor(
                binding.textTranscript, com.google.android.material.R.attr.colorTertiary);
        int bodyColor = MaterialColors.getColor(
                binding.textTranscript, com.google.android.material.R.attr.colorOnSurface);
        int draftColor = MaterialColors.getColor(
                binding.textTranscript, com.google.android.material.R.attr.colorOnSurfaceVariant);

        String youLabel = getString(R.string.conversation_speaker_you) + ": ";
        String teacherLabel = getString(R.string.conversation_speaker_teacher) + ": ";

        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (TranscriptTurn turn : turns) {
            appendStyledTurn(
                    sb,
                    turn.isUser() ? youLabel : teacherLabel,
                    turn.getText(),
                    turn.isUser() ? accentColor : bodyColor,
                    bodyColor
            );
        }
        if (liveUser != null) {
            appendStyledTurn(sb, youLabel, liveUser + " …", accentColor, draftColor);
        }
        if (liveAi != null) {
            appendStyledTurn(sb, teacherLabel, liveAi + " …", bodyColor, draftColor);
        }

        binding.textTranscript.setTextColor(bodyColor);
        binding.textTranscript.setText(sb);
        binding.scrollTranscript.post(() -> binding.scrollTranscript.fullScroll(View.FOCUS_DOWN));
    }

    private static void appendStyledTurn(
            @NonNull SpannableStringBuilder sb,
            @NonNull String label,
            @NonNull String body,
            int labelColor,
            int textColor
    ) {
        if (sb.length() > 0) {
            sb.append("\n\n");
        }
        int labelStart = sb.length();
        sb.append(label);
        int labelEnd = sb.length();
        sb.setSpan(new StyleSpan(Typeface.BOLD), labelStart, labelEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(labelColor), labelStart, labelEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int textStart = sb.length();
        sb.append(body);
        int textEnd = sb.length();
        sb.setSpan(new ForegroundColorSpan(textColor), textStart, textEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void handleLeaveAttempt() {
        if (!hasMicPermission()) {
            viewModel.cancelAndReleaseAll();
            finish();
            return;
        }
        ConversationUiState current = viewModel.getUiState().getValue();
        if (current != null && current.getStatus() == ConversationUiState.Status.ENDING) {
            return;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.conversation_leave_title)
                .setMessage(R.string.conversation_leave_message)
                .setPositiveButton(R.string.conversation_leave_end, (d, w) -> viewModel.endConversation())
                .setNegativeButton(R.string.conversation_leave_discard, (d, w) -> {
                    viewModel.cancelAndReleaseAll();
                    finish();
                })
                .setNeutralButton(R.string.conversation_leave_cancel, null)
                .show();
    }

    /**
     * Phase 2 handoff: confirms the WAV file and ordered transcript were saved cleanly.
     * In Phase 3, this transitions directly to EvaluatingActivity.
     */
    private void onConversationCompleted(@NonNull ConversationSessionStore.SessionRecord record) {
        String wavName = new File(record.getWavFilePath()).getName();
        String message = getString(
                R.string.conversation_ended_summary,
                formatDuration(record.getDurationSec()),
                record.getTurns().size(),
                wavName
        );

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.conversation_ended_title)
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton(R.string.conversation_ended_done, (d, w) -> finish())
                .show();
    }

    @NonNull
    private static String formatDuration(long totalSeconds) {
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }
}
