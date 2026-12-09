package com.umar.nako.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.snackbar.Snackbar;
import com.umar.nako.data.AuthRepository;
import com.umar.nako.data.SessionManager;
import com.umar.nako.databinding.ActivityLoginBinding;
import com.umar.nako.util.FormUtils;
import com.umar.nako.util.Validators;

/** Log in with email and password. */
public class LoginActivity extends AppCompatActivity {

    private final AuthRepository authRepository = new AuthRepository();
    private ActivityLoginBinding binding;
    private boolean loading;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        binding = ActivityLoginBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        // Keep content clear of the system bars and the keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        FormUtils.clearErrorOnChange(binding.inputLayoutEmail, binding.editEmail);
        FormUtils.clearErrorOnChange(binding.inputLayoutPassword, binding.editPassword);

        binding.buttonLogin.setOnClickListener(v -> attemptLogin());
        binding.editPassword.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptLogin();
                return true;
            }
            return false;
        });
        binding.buttonGoSignup.setOnClickListener(v ->
                startActivity(new Intent(this, SignupActivity.class)));
    }

    @Override
    protected void onStart() {
        super.onStart();
        // Covers the case where login finished while this screen was being recreated (rotation).
        if (SessionManager.isLoggedIn()) {
            goHome();
            return;
        }
        binding.orb.start();
    }

    @Override
    protected void onStop() {
        binding.orb.stop();
        super.onStop();
    }

    private void attemptLogin() {
        if (loading) {
            return;
        }
        String email = FormUtils.trimmed(binding.editEmail);
        String password = FormUtils.raw(binding.editPassword);

        int emailError = Validators.validateEmail(email);
        int passwordError = Validators.validateLoginPassword(password);
        showFieldError(binding.inputLayoutEmail, emailError);
        showFieldError(binding.inputLayoutPassword, passwordError);
        if (emailError != 0) {
            binding.editEmail.requestFocus();
            return;
        }
        if (passwordError != 0) {
            binding.editPassword.requestFocus();
            return;
        }

        setLoading(true);
        hideKeyboard();
        authRepository.login(email, password, new AuthRepository.Callback() {
            @Override
            public void onSuccess() {
                if (isDestroyed()) {
                    return;
                }
                goHome();
            }

            @Override
            public void onError(@StringRes int messageRes) {
                if (isDestroyed()) {
                    return;
                }
                setLoading(false);
                Snackbar.make(binding.getRoot(), messageRes, Snackbar.LENGTH_LONG).show();
            }
        });
    }

    private void showFieldError(com.google.android.material.textfield.TextInputLayout layout,
                                @StringRes int errorRes) {
        layout.setError(errorRes == 0 ? null : getString(errorRes));
    }

    private void setLoading(boolean isLoading) {
        loading = isLoading;
        binding.progress.setVisibility(isLoading ? android.view.View.VISIBLE : android.view.View.GONE);
        binding.buttonLogin.setEnabled(!isLoading);
        binding.buttonGoSignup.setEnabled(!isLoading);
        binding.inputLayoutEmail.setEnabled(!isLoading);
        binding.inputLayoutPassword.setEnabled(!isLoading);
    }

    private void hideKeyboard() {
        new WindowInsetsControllerCompat(getWindow(), binding.getRoot())
                .hide(WindowInsetsCompat.Type.ime());
    }

    private void goHome() {
        Intent intent = new Intent(this, HomeActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }
}
