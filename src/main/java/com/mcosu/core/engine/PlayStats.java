package com.mcosu.core.engine;

/**
 * End-of-play timing statistics for the osu! Results screen:
 * Unstable Rate (10 * population stdev in ms), average timing offset,
 * early/late extremes, and up to 160 chronological error samples for the timing graph.
 */
public record PlayStats(
    double unstableRate,
    double avgErrorMs,
    double maxEarlyMs,
    double maxLateMs,
    int judgedObjectCount,
    double[] errorSamplesMs
) {
    public static final int MAX_GRAPH_SAMPLES = 160;
    private static final PlayStats EMPTY = new PlayStats(0.0, 0.0, 0.0, 0.0, 0, new double[0]);

    public PlayStats {
        unstableRate = Double.isFinite(unstableRate) ? Math.max(0.0, unstableRate) : 0.0;
        avgErrorMs = Double.isFinite(avgErrorMs) ? avgErrorMs : 0.0;
        maxEarlyMs = Double.isFinite(maxEarlyMs) ? Math.min(0.0, maxEarlyMs) : 0.0;
        maxLateMs = Double.isFinite(maxLateMs) ? Math.max(0.0, maxLateMs) : 0.0;
        judgedObjectCount = Math.max(0, judgedObjectCount);
        errorSamplesMs = errorSamplesMs == null ? new double[0] : errorSamplesMs.clone();
    }

    public static PlayStats empty() {
        return EMPTY;
    }

    public boolean hasTimingData() {
        return errorSamplesMs.length > 0;
    }
}
