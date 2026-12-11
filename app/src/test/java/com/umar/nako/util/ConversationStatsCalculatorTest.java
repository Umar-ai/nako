package com.umar.nako.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.umar.nako.data.model.ConversationStats;
import com.umar.nako.data.model.TranscriptTurn;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class ConversationStatsCalculatorTest {

    @Test
    public void calculatesWordCountsTtrAndTalkShare() {
        List<TranscriptTurn> turns = Arrays.asList(
                new TranscriptTurn(TranscriptTurn.SPEAKER_AI, "Hi there! How is your day going?", 0L, 4000L),
                new TranscriptTurn(TranscriptTurn.SPEAKER_USER, "My day is good, I went to work and work was busy.", 4500L, 10500L),
                new TranscriptTurn(TranscriptTurn.SPEAKER_AI, "What made work busy today?", 11000L, 15000L),
                new TranscriptTurn(TranscriptTurn.SPEAKER_USER, "We had a big meeting about our new project plan.", 15500L, 21500L)
        );

        ConversationStats stats = ConversationStatsCalculator.calculate(turns);

        assertEquals(22, stats.getUserWordCount());
        assertEquals(12, stats.getAiWordCount());
        assertEquals(2, stats.getUserTurnCount());
        assertEquals(2, stats.getAiTurnCount());
        assertEquals(11.0, stats.getAvgWordsPerUserTurn(), 0.01);
        // "work" repeats once -> 21 unique / 22 total
        assertEquals(21.0 / 22.0, stats.getTypeTokenRatio(), 0.001);
        assertEquals(12000L, stats.getUserSpeakingMs());
        assertEquals(8000L, stats.getAiSpeakingMs());
        assertEquals(60.0, stats.getUserTalkSharePercent(), 0.01);
        assertEquals(40.0, stats.getAiTalkSharePercent(), 0.01);
        assertFalse(ConversationStatsCalculator.isTooShort(stats));
    }

    @Test
    public void flagsShortConversationUnderTwentyWords() {
        List<TranscriptTurn> turns = Arrays.asList(
                new TranscriptTurn(TranscriptTurn.SPEAKER_AI, "Hello! How are you today?", 0L, 3000L),
                new TranscriptTurn(TranscriptTurn.SPEAKER_USER, "I am fine thank you.", 3500L, 5500L)
        );

        ConversationStats stats = ConversationStatsCalculator.calculate(turns);

        assertEquals(5, stats.getUserWordCount());
        assertTrue(ConversationStatsCalculator.isTooShort(stats));
    }
}
