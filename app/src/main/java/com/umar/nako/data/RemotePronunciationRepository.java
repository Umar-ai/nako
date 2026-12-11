package com.umar.nako.data;

import androidx.annotation.NonNull;

import com.umar.nako.data.model.PronunciationResult;
import com.umar.nako.data.model.TranscriptTurn;
import com.umar.nako.util.ConversationStatsCalculator;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * OkHttp implementation posting the 16 kHz PCM16 mono WAV file and user-turn transcript text
 * to the FastAPI wav2vec2 pronunciation + fluency endpoint ({@code POST /evaluate}).
 */
public class RemotePronunciationRepository implements PronunciationRepository {

    private static final MediaType MEDIA_TYPE_WAV = MediaType.get("audio/wav");
    private static final long TIMEOUT_SECONDS = 60L;

    private final OkHttpClient client;
    private final String baseUrl;

    public RemotePronunciationRepository() {
        this(BackendConfig.PRONUNCIATION_BASE_URL);
    }

    public RemotePronunciationRepository(@NonNull String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl : (baseUrl + "/");
        this.client = new OkHttpClient.Builder()
                .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build();
    }

    @NonNull
    @Override
    public PronunciationResult evaluate(@NonNull File wavFile, @NonNull List<TranscriptTurn> turns)
            throws IOException {
        if (!wavFile.exists() || !wavFile.isFile() || wavFile.length() <= 44L) {
            throw new IOException("Recorded audio file is missing or empty.");
        }

        String userTranscript = ConversationStatsCalculator.extractUserTranscriptText(turns);

        MultipartBody body = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                        "audio",
                        wavFile.getName(),
                        RequestBody.create(wavFile, MEDIA_TYPE_WAV)
                )
                .addFormDataPart("transcript", userTranscript)
                .build();

        Request request = new Request.Builder()
                .url(baseUrl + BackendConfig.EVALUATE_PATH)
                .post(body)
                .build();

        try (Response response = client.newCall(request).execute()) {
            ResponseBody responseBody = response.body();
            String jsonText = responseBody != null ? responseBody.string() : "";
            if (!response.isSuccessful()) {
                throw new IOException("Pronunciation server returned HTTP " + response.code());
            }
            if (jsonText.trim().isEmpty()) {
                throw new IOException("Pronunciation server returned an empty response.");
            }
            return PronunciationJsonParser.parse(jsonText);
        } catch (JSONException e) {
            throw new IOException("Invalid pronunciation response format.", e);
        }
    }
}
