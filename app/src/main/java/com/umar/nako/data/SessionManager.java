package com.umar.nako.data;

import com.google.firebase.auth.FirebaseAuth;

/** Answers "is a user signed in?" for routing decisions. */
public final class SessionManager {

    private SessionManager() {
        // Utility class.
    }

    /**
     * Returns true if a Firebase user is currently signed in. Returns false (never throws) if
     * Firebase is not configured yet, for example when google-services.json is missing.
     */
    public static boolean isLoggedIn() {
        try {
            return FirebaseAuth.getInstance().getCurrentUser() != null;
        } catch (IllegalStateException e) {
            // Default FirebaseApp is not initialized.
            return false;
        }
    }
}
