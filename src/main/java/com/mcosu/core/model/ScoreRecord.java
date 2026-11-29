package com.mcosu.core.model;

/**
 * Persisted personal best score record for a beatmap.
 */
public record ScoreRecord(
    String beatmapId,
    long bestScore,
    double bestAccuracy,
    int bestCombo,
    Grade bestGrade,
    String modsCode,
    long achievedAtEpochMs
) {
    public static ScoreRecord fromResult(PlayResult result) {
        return new ScoreRecord(
            result.beatmapId(),
            result.score(),
            result.accuracy(),
            result.maxCombo(),
            result.grade(),
            result.mods() == null ? "" : result.mods().shortCode(),
            result.timestampEpochMs()
        );
    }
}
