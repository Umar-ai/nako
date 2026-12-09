package com.umar.nako.util;

import android.util.Patterns;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.umar.nako.R;

import java.util.regex.Pattern;

/** Input validation for the auth forms. Each method returns 0 if valid, else an error string id. */
public final class Validators {

    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9_]{3,20}$");
    private static final int MIN_PASSWORD = 8;
    private static final int MAX_PASSWORD = 64;

    private Validators() {
        // Utility class.
    }

    @StringRes
    public static int validateEmail(@NonNull String email) {
        if (email.isEmpty()) {
            return R.string.error_email_required;
        }
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            return R.string.error_email_invalid;
        }
        return 0;
    }

    @StringRes
    public static int validateUsername(@NonNull String username) {
        if (username.isEmpty()) {
            return R.string.error_username_required;
        }
        if (!USERNAME.matcher(username).matches()) {
            return R.string.error_username_invalid;
        }
        return 0;
    }

    /** Rules for creating a password. */
    @StringRes
    public static int validateNewPassword(@NonNull String password) {
        if (password.isEmpty()) {
            return R.string.error_password_required;
        }
        if (password.length() > MAX_PASSWORD) {
            return R.string.error_password_too_long;
        }
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (Character.isLetter(c)) {
                hasLetter = true;
            } else if (Character.isDigit(c)) {
                hasDigit = true;
            }
        }
        if (password.length() < MIN_PASSWORD || !hasLetter || !hasDigit) {
            return R.string.error_password_weak;
        }
        return 0;
    }

    /** At login we only require a value, so accounts with older rules can still sign in. */
    @StringRes
    public static int validateLoginPassword(@NonNull String password) {
        return password.isEmpty() ? R.string.error_password_required : 0;
    }
}
