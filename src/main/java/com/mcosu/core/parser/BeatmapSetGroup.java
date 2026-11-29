package com.mcosu.core.parser;

import com.mcosu.core.model.BeatmapSummary;

import java.util.List;

/**
 * Collapsible Song Select beatmapset grouping one or more difficulties of the same song.
 */
public record BeatmapSetGroup(
    String setId,
    String title,
    String artist,
    String creator,
    boolean builtin,
    double minStars,
    double maxStars,
    double minBpm,
    double maxBpm,
    long maxLengthMs,
    BeatmapSummary representative,
    List<BeatmapSummary> difficulties,
    long dateAddedEpochMs
) {
    public BeatmapSetGroup {
        setId = setId == null ? "" : setId;
        title = title == null ? "" : title;
        artist = artist == null ? "" : artist;
        creator = creator == null ? "" : creator;
        difficulties = difficulties == null ? List.of() : List.copyOf(difficulties);
        dateAddedEpochMs = Math.max(0L, dateAddedEpochMs);
    }

    /**
     * Backward-compatible 12-argument constructor defaulting {@code dateAddedEpochMs} to {@code 0L}.
     */
    public BeatmapSetGroup(
        String setId,
        String title,
        String artist,
        String creator,
        boolean builtin,
        double minStars,
        double maxStars,
        double minBpm,
        double maxBpm,
        long maxLengthMs,
        BeatmapSummary representative,
        List<BeatmapSummary> difficulties
    ) {
        this(
            setId,
            title,
            artist,
            creator,
            builtin,
            minStars,
            maxStars,
            minBpm,
            maxBpm,
            maxLengthMs,
            representative,
            difficulties,
            0L
        );
    }
}
