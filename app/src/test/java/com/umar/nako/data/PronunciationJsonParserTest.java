package com.umar.nako.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.umar.nako.data.model.PronunciationResult;

import org.junit.Test;

public class PronunciationJsonParserTest {

    @Test
    public void parsesPronunciationAndFluencyPayload() throws Exception {
        String json = "{\n"
                + "  \"pronunciation_score\": 81.2,\n"
                + "  \"word_errors\": [\n"
                + "    {\"word\": \"think\", \"expected_phonemes\": \"TH IH NG K\", \"heard_phonemes\": \"T IH NG K\", \"tip\": \"Place tongue between teeth\", \"confidence\": 0.88},\n"
                + "    {\"word\": \"world\", \"expected_phonemes\": \"W ER L D\", \"heard_phonemes\": \"V ER L D\", \"tip\": \"Round lips for W\", \"confidence\": 0.42}\n"
                + "  ],\n"
                + "  \"problem_sounds\": [\"/θ/\", \"/w/\"],\n"
                + "  \"fluency\": {\n"
                + "    \"words_per_minute\": 124.5,\n"
                + "    \"pause_count\": 4,\n"
                + "    \"avg_pause_sec\": 0.55,\n"
                + "    \"long_pauses\": 1,\n"
                + "    \"filler_words\": {\"um\": 2, \"uh\": 0, \"like\": 1},\n"
                + "    \"speaking_time_sec\": 36.4\n"
                + "  }\n"
                + "}";

        PronunciationResult result = PronunciationJsonParser.parse(json);

        assertTrue(result.isAvailable());
        assertEquals(81.2, result.getPronunciationScore(), 0.01);
        assertEquals(2, result.getWordErrors().size());
        assertFalse(result.getWordErrors().get(0).isUncertain());
        assertTrue(result.getWordErrors().get(1).isUncertain());
        assertEquals(2, result.getProblemSounds().size());
        assertNotNull(result.getFluency());
        assertEquals(124.5, result.getFluency().getWordsPerMinute(), 0.01);
        assertEquals(3, result.getFluency().getTotalFillerCount());
    }
}
