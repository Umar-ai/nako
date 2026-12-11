package com.umar.nako.data.model;

/**
 * Deterministic speaking metrics computed in plain Java from the ordered transcript turns.
 */
public final class ConversationStats {

    private final int userWordCount;
    private final int aiWordCount;
    private final int userTurnCount;
    private final int aiTurnCount;
    private final double avgWordsPerUserTurn;
    private final double typeTokenRatio;
    private final long userSpeakingMs;
    private final long aiSpeakingMs;
    private final double userTalkSharePercent;
    private final double aiTalkSharePercent;

    public ConversationStats(
            int userWordCount,
            int aiWordCount,
            int userTurnCount,
            int aiTurnCount,
            double avgWordsPerUserTurn,
            double typeTokenRatio,
            long userSpeakingMs,
            long aiSpeakingMs,
            double userTalkSharePercent,
            double aiTalkSharePercent
    ) {
        this.userWordCount = Math.max(0, userWordCount);
        this.aiWordCount = Math.max(0, aiWordCount);
        this.userTurnCount = Math.max(0, userTurnCount);
        this.aiTurnCount = Math.max(0, aiTurnCount);
        this.avgWordsPerUserTurn = Math.max(0.0, avgWordsPerUserTurn);
        this.typeTokenRatio = Math.max(0.0, Math.min(1.0, typeTokenRatio));
        this.userSpeakingMs = Math.max(0L, userSpeakingMs);
        this.aiSpeakingMs = Math.max(0L, aiSpeakingMs);
        this.userTalkSharePercent = Math.max(0.0, Math.min(100.0, userTalkSharePercent));
        this.aiTalkSharePercent = Math.max(0.0, Math.min(100.0, aiTalkSharePercent));
    }

    public int getUserWordCount() {
        return userWordCount;
    }

    public int getAiWordCount() {
        return aiWordCount;
    }

    public int getUserTurnCount() {
        return userTurnCount;
    }

    public int getAiTurnCount() {
        return aiTurnCount;
    }

    public double getAvgWordsPerUserTurn() {
        return avgWordsPerUserTurn;
    }

    /** Unique user words divided by total user words (0.0 – 1.0). */
    public double getTypeTokenRatio() {
        return typeTokenRatio;
    }

    public long getUserSpeakingMs() {
        return userSpeakingMs;
    }

    public long getAiSpeakingMs() {
        return aiSpeakingMs;
    }

    public double getUserTalkSharePercent() {
        return userTalkSharePercent;
    }

    public double getAiTalkSharePercent() {
        return aiTalkSharePercent;
    }
}
