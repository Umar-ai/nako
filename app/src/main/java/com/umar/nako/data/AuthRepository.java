package com.umar.nako.data;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.google.firebase.FirebaseNetworkException;
import com.google.firebase.FirebaseTooManyRequestsException;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException;
import com.google.firebase.auth.FirebaseAuthInvalidUserException;
import com.google.firebase.auth.FirebaseAuthUserCollisionException;
import com.google.firebase.auth.FirebaseAuthWeakPasswordException;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.UserProfileChangeRequest;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.umar.nako.R;

import java.util.HashMap;
import java.util.Map;

/**
 * Sign up, log in and sign out with Firebase Authentication.
 * <p>
 * Passwords are handled only by Firebase Auth (stored hashed on Google's servers). They are
 * never written to Firestore. Firestore only keeps the public profile in {@code users/{uid}}.
 * All callbacks run on the main thread.
 */
public class AuthRepository {

    private static final String TAG = "AuthRepository";
    private static final String USERS_COLLECTION = "users";

    /** Result callback. Error messages are string resources so the UI can show them directly. */
    public interface Callback {
        void onSuccess();

        void onError(@StringRes int messageRes);
    }

    /** Creates the account, sets the display name, then saves the profile document. */
    public void signUp(@NonNull String email, @NonNull String username,
                       @NonNull String password, @NonNull Callback callback) {
        FirebaseAuth auth = auth();
        if (auth == null) {
            callback.onError(R.string.error_firebase_not_configured);
            return;
        }

        auth.createUserWithEmailAndPassword(email, password).addOnCompleteListener(createTask -> {
            if (!createTask.isSuccessful()) {
                callback.onError(mapError(createTask.getException()));
                return;
            }
            FirebaseUser user = auth.getCurrentUser();
            if (user == null) {
                callback.onError(R.string.error_generic);
                return;
            }

            UserProfileChangeRequest request = new UserProfileChangeRequest.Builder()
                    .setDisplayName(username)
                    .build();
            user.updateProfile(request).addOnCompleteListener(profileTask -> {
                if (!profileTask.isSuccessful()) {
                    Log.w(TAG, "Could not set display name", profileTask.getException());
                }
                saveProfile(user.getUid(), username, email, callback);
            });
        });
    }

    /** Signs in with email and password. */
    public void login(@NonNull String email, @NonNull String password, @NonNull Callback callback) {
        FirebaseAuth auth = auth();
        if (auth == null) {
            callback.onError(R.string.error_firebase_not_configured);
            return;
        }
        auth.signInWithEmailAndPassword(email, password).addOnCompleteListener(task -> {
            if (task.isSuccessful()) {
                callback.onSuccess();
            } else {
                callback.onError(mapError(task.getException()));
            }
        });
    }

    /** Signs the current user out. Safe to call when Firebase is not configured. */
    public void signOut() {
        FirebaseAuth auth = auth();
        if (auth != null) {
            auth.signOut();
        }
    }

    /** Returns the signed-in user's username, or null if unavailable. */
    @Nullable
    public String getDisplayName() {
        FirebaseAuth auth = auth();
        FirebaseUser user = auth == null ? null : auth.getCurrentUser();
        if (user == null || user.getDisplayName() == null || user.getDisplayName().isEmpty()) {
            return null;
        }
        return user.getDisplayName();
    }

    private void saveProfile(String uid, String username, String email, Callback callback) {
        Map<String, Object> profile = new HashMap<>();
        profile.put("username", username);
        profile.put("email", email);
        profile.put("level", 1);
        profile.put("createdAt", FieldValue.serverTimestamp());

        FirebaseFirestore.getInstance()
                .collection(USERS_COLLECTION)
                .document(uid)
                .set(profile)
                .addOnCompleteListener(task -> {
                    if (!task.isSuccessful()) {
                        // The account itself exists, so do not block the user. Usually this means
                        // Firestore is not created yet or the security rules reject the write.
                        Log.w(TAG, "Could not save profile document", task.getException());
                    }
                    callback.onSuccess();
                });
    }

    @Nullable
    private FirebaseAuth auth() {
        try {
            return FirebaseAuth.getInstance();
        } catch (IllegalStateException e) {
            // Default FirebaseApp is missing (no google-services.json).
            return null;
        }
    }

    @StringRes
    private int mapError(@Nullable Exception e) {
        if (e instanceof FirebaseAuthUserCollisionException) {
            return R.string.error_email_in_use;
        }
        if (e instanceof FirebaseAuthWeakPasswordException) {
            return R.string.error_weak_password_server;
        }
        // Wrong password and unknown email both land here (Firebase hides which one on purpose).
        if (e instanceof FirebaseAuthInvalidCredentialsException) {
            return R.string.error_invalid_credentials;
        }
        if (e instanceof FirebaseAuthInvalidUserException) {
            String code = ((FirebaseAuthInvalidUserException) e).getErrorCode();
            return "ERROR_USER_DISABLED".equals(code)
                    ? R.string.error_user_disabled
                    : R.string.error_invalid_credentials;
        }
        if (e instanceof FirebaseNetworkException) {
            return R.string.error_network;
        }
        if (e instanceof FirebaseTooManyRequestsException) {
            return R.string.error_too_many_requests;
        }
        Log.w(TAG, "Unmapped auth error", e);
        return R.string.error_generic;
    }
}
