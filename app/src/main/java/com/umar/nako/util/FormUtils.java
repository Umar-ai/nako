package com.umar.nako.util;

import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;

import androidx.annotation.NonNull;

import com.google.android.material.textfield.TextInputLayout;

/** Small helpers shared by the form screens. */
public final class FormUtils {

    private FormUtils() {
        // Utility class.
    }

    /** Returns the trimmed text of a field, never null. */
    @NonNull
    public static String trimmed(@NonNull EditText field) {
        Editable text = field.getText();
        return text == null ? "" : text.toString().trim();
    }

    /** Returns the raw text of a field (used for passwords, which must not be trimmed). */
    @NonNull
    public static String raw(@NonNull EditText field) {
        Editable text = field.getText();
        return text == null ? "" : text.toString();
    }

    /** Clears the layout's error as soon as the user edits the field. */
    public static void clearErrorOnChange(@NonNull TextInputLayout layout, @NonNull EditText field) {
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (layout.getError() != null) {
                    layout.setError(null);
                }
            }
        });
    }
}
