package com.umar.nako.ai;

import static org.junit.Assert.assertEquals;

import com.umar.nako.data.model.LanguageEvaluation;

import org.junit.Test;

public class LanguageEvaluationJsonParserTest {

    @Test
    public void parsesMarkdownFencedExaminerJsonAndCapsGrammarErrors() throws Exception {
        String fencedJson = "```json\n"
                + "{\n"
                + "  \"session_title\": \"Weekend Study Plans\",\n"
                + "  \"topics_discussed\": [\"studying\", \"weekend plans\"],\n"
                + "  \"grammar\": {\n"
                + "    \"score\": 7.5,\n"
                + "    \"errors\": [\n"
                + "      {\"original\": \"I go yesterday\", \"corrected\": \"I went yesterday\", \"category\": \"verb tense\", \"explanation\": \"Use past tense 'went' for yesterday.\"}\n"
                + "    ],\n"
                + "    \"most_common_category\": \"verb tense\"\n"
                + "  },\n"
                + "  \"vocabulary\": {\n"
                + "    \"score\": 7.0,\n"
                + "    \"range_comment\": \"Clear everyday words like 'weekend' and 'library'.\",\n"
                + "    \"repeated_words\": [\"good\", \"nice\"],\n"
                + "    \"suggested_upgrades\": [{\"used\": \"good\", \"better\": \"productive\"}]\n"
                + "  },\n"
                + "  \"coherence\": {\"score\": 8.0, \"comment\": \"Logical flow\", \"evidence\": \"'After lunch I studied at home'\"},\n"
                + "  \"relevance\": {\"score\": 8.5, \"comment\": \"Directly answered with 'I want to finish my project'.\"},\n"
                + "  \"sentence_complexity\": {\"score\": 6.5, \"comment\": \"Used simple sentences like 'I like coffee'.\"},\n"
                + "  \"interaction\": {\"score\": 8.0, \"comment\": \"Friendly reply when you said 'What about you?'.\"},\n"
                + "  \"overall_summary\": \"Great momentum! You stayed on topic when saying 'I want to finish my project'.\",\n"
                + "  \"top_3_to_practice\": [\"Past tense irregular verbs\", \"Joining ideas with 'because'\", \"Replacing 'good' with specific adjectives\"]\n"
                + "}\n"
                + "```";

        LanguageEvaluation eval = LanguageEvaluationJsonParser.parse(fencedJson);

        assertEquals("Weekend Study Plans", eval.getSessionTitle());
        assertEquals(2, eval.getTopicsDiscussed().size());
        assertEquals(7.5, eval.getGrammar().getScore(), 0.01);
        assertEquals(1, eval.getGrammar().getErrors().size());
        assertEquals("verb tense", eval.getGrammar().getMostCommonCategory());
        assertEquals("productive", eval.getVocabulary().getSuggestedUpgrades().get(0).getBetter());
        assertEquals(8.0, eval.getCoherence().getScore(), 0.01);
        assertEquals(8.5, eval.getRelevance().getScore(), 0.01);
        assertEquals(3, eval.getTop3ToPractice().size());
    }
}
