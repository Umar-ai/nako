package com.umar.nako.data;

import androidx.annotation.NonNull;

import com.umar.nako.data.model.PronunciationResult;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses the FastAPI pronunciation + fluency backend JSON response.
 */
public final class PronunciationJsonParser {

    private PronunciationJsonParser() {
    }

    @NonNull
    public static PronunciationResult parse(@NonNull String rawJson) throws JSONException {
        JSONObject root = new JSONObject(rawJson.trim());
        double pronunciationScore = root.getDouble("pronunciation_score");

        List<PronunciationResult.WordError> wordErrors = new ArrayList<>();
        JSONArray errorsArr = root.optJSONArray("word_errors");
        if (errorsArr != null) {
            for (int i = 0; i < errorsArr.length(); i++) {
                JSONObject item = errorsArr.getJSONObject(i);
                wordErrors.add(new PronunciationResult.WordError(
                        item.optString("word", ""),
                        item.optString("expected_phonemes", ""),
                        item.optString("heard_phonemes", ""),
                        item.optString("tip", ""),
                        item.optDouble("confidence", 1.0)
                ));
            }
        }

        List<String> problemSounds = new ArrayList<>();
        JSONArray soundsArr = root.optJSONArray("problem_sounds");
        if (soundsArr != null) {
            for (int i = 0; i < soundsArr.length(); i++) {
                String sound = soundsArr.optString(i, "").trim();
                if (!sound.isEmpty()) {
                    problemSounds.add(sound);
                }
            }
        }

        JSONObject fluencyObj = root.getJSONObject("fluency");
        Map<String, Integer> fillerWords = new LinkedHashMap<>();
        JSONObject fillersObj = fluencyObj.optJSONObject("filler_words");
        if (fillersObj != null) {
            Iterator<String> keys = fillersObj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                fillerWords.put(key, Math.max(0, fillersObj.optInt(key, 0)));
            }
        }

        PronunciationResult.FluencyMetrics fluency = new PronunciationResult.FluencyMetrics(
                fluencyObj.optDouble("words_per_minute", 0.0),
                fluencyObj.optInt("pause_count", 0),
                fluencyObj.optDouble("avg_pause_sec", 0.0),
                fluencyObj.optInt("long_pauses", 0),
                fillerWords,
                fluencyObj.optDouble("speaking_time_sec", 0.0)
        );

        return PronunciationResult.available(
                pronunciationScore,
                wordErrors,
                problemSounds,
                fluency
        );
    }
}
