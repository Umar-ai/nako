package com.umar.nako.data;

/**
 * Central configuration for the pronunciation + fluency FastAPI backend.
 */
public final class BackendConfig {

    /**
     * Toggle between realistic mock pronunciation/fluency data ({@code true}) and the real
     * FastAPI wav2vec2 phoneme server ({@code false}).
     */
    public static final boolean USE_MOCK_BACKEND = true;

    /**
     * Single base URL constant for the pronunciation server.
     * {@code 10.0.2.2} reaches the host machine's {@code localhost} from the Android Emulator.
     */
    public static final String PRONUNCIATION_BASE_URL = "http://10.0.2.2:8000/";

    /** Endpoint path appended to {@link #PRONUNCIATION_BASE_URL}. */
    public static final String EVALUATE_PATH = "evaluate";

    private BackendConfig() {
    }
}
