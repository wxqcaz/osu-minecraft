package com.mcosu.core.parser;

import java.util.Locale;

/**
 * osu! Song Select beatmapset sorting modes.
 */
public enum BeatmapSortMode {
    TITLE("Title"),
    ARTIST("Artist"),
    CREATOR("Creator"),
    DIFFICULTY("Difficulty"),
    BPM("BPM"),
    LENGTH("Length"),
    DATE_ADDED("Date Added"),
    RANK_ACHIEVED("Rank Achieved");

    private final String displayName;

    BeatmapSortMode(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public static BeatmapSortMode fromNameOrDefault(String name, BeatmapSortMode fallback) {
        BeatmapSortMode safeFallback = fallback == null ? DIFFICULTY : fallback;
        if (name == null || name.isBlank()) {
            return safeFallback;
        }
        String trimmed = name.trim();
        for (BeatmapSortMode mode : values()) {
            if (mode.name().equalsIgnoreCase(trimmed)
                || mode.displayName.equalsIgnoreCase(trimmed)) {
                return mode;
            }
        }
        String normalized = trimmed.toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        for (BeatmapSortMode mode : values()) {
            if (mode.name().equals(normalized)) {
                return mode;
            }
        }
        return safeFallback;
    }
}
