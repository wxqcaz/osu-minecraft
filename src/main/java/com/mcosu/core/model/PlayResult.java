package com.mcosu.core.model;

/**
 * Completed or failed play session summary for Results screen and score storage.
 */
public record PlayResult(
    String beatmapId,
    long score,
    double accuracy,
    int maxCombo,
    int beatmapMaxCombo,
    int count300,
    int count100,
    int count50,
    int countMiss,
    Grade grade,
    ModSet mods,
    boolean passed,
    long timestampEpochMs
) {
    public boolean isFullCombo() {
        return passed && countMiss == 0 && maxCombo >= beatmapMaxCombo;
    }

    public double accuracyPercent() {
        return accuracy * 100.0;
    }
}
