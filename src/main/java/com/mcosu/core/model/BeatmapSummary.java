package com.mcosu.core.model;

import java.nio.file.Path;

/**
 * Lightweight beatmap metadata & stats displayed in Song Select before full slider parsing.
 */
public record BeatmapSummary(
    String id,
    BeatmapMetadata metadata,
    DifficultySettings difficulty,
    double starRating,
    double dominantBpm,
    double minBpm,
    double maxBpm,
    long lengthMs,
    int previewTimeMs,
    int objectCount,
    int circleCount,
    int sliderCount,
    int spinnerCount,
    boolean builtin,
    AudioSourceRef audioRef,
    Path sourcePath,
    String zipEntryName,
    String videoFilename,
    int videoOffsetMs
) {
    public BeatmapSummary {
        videoFilename = videoFilename == null ? "" : videoFilename;
    }

    /**
     * Backward-compatible constructor without video background fields.
     */
    public BeatmapSummary(
        String id,
        BeatmapMetadata metadata,
        DifficultySettings difficulty,
        double starRating,
        double dominantBpm,
        double minBpm,
        double maxBpm,
        long lengthMs,
        int previewTimeMs,
        int objectCount,
        int circleCount,
        int sliderCount,
        int spinnerCount,
        boolean builtin,
        AudioSourceRef audioRef,
        Path sourcePath,
        String zipEntryName
    ) {
        this(
            id, metadata, difficulty, starRating, dominantBpm, minBpm, maxBpm,
            lengthMs, previewTimeMs, objectCount, circleCount, sliderCount, spinnerCount,
            builtin, audioRef, sourcePath, zipEntryName, "", 0
        );
    }

    public boolean hasVideo() {
        return !videoFilename.isBlank();
    }
    public String formattedLength() {
        long totalSec = Math.max(0L, lengthMs / 1000L);
        long min = totalSec / 60L;
        long sec = totalSec % 60L;
        return String.format("%d:%02d", min, sec);
    }

    public String formattedBpm() {
        long dom = Math.round(dominantBpm);
        long min = Math.round(minBpm);
        long max = Math.round(maxBpm);
        if (min == max || min <= 0 || max <= 0) {
            return Long.toString(dom);
        }
        return String.format("%d-%d (%d)", min, max, dom);
    }
}
