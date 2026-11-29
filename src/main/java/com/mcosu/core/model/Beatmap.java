package com.mcosu.core.model;

import java.util.List;

/**
 * Fully parsed osu!standard beatmap ready for gameplay.
 */
public record Beatmap(
    String id,
    BeatmapMetadata metadata,
    DifficultySettings difficulty,
    int audioLeadInMs,
    int previewTimeMs,
    double stackLeniency,
    String audioFilename,
    String backgroundFilename,
    List<Integer> comboColors,
    List<TimingPoint> timingPoints,
    List<HitObject> hitObjects,
    AudioSourceRef audioRef,
    BeatmapSummary summary,
    String videoFilename,
    int videoOffsetMs
) {
    /**
     * Default vibrant osu! combo colors (always full 0xAARRGGBB).
     */
    public static final List<Integer> DEFAULT_COMBO_COLORS = List.of(
        0xFFFF66AA,
        0xFF44DDFF,
        0xFFFFCC33,
        0xFF66EE77
    );

    public Beatmap {
        audioFilename = audioFilename == null ? "" : audioFilename;
        backgroundFilename = backgroundFilename == null ? "" : backgroundFilename;
        videoFilename = videoFilename == null ? "" : videoFilename;
        comboColors = (comboColors == null || comboColors.isEmpty())
            ? DEFAULT_COMBO_COLORS
            : comboColors.stream().map(c -> c | 0xFF000000).toList();
        timingPoints = timingPoints == null ? List.of() : List.copyOf(timingPoints);
        hitObjects = hitObjects == null ? List.of() : List.copyOf(hitObjects);
    }

    /**
     * Backward-compatible constructor without video background fields.
     */
    public Beatmap(
        String id,
        BeatmapMetadata metadata,
        DifficultySettings difficulty,
        int audioLeadInMs,
        int previewTimeMs,
        double stackLeniency,
        String audioFilename,
        String backgroundFilename,
        List<Integer> comboColors,
        List<TimingPoint> timingPoints,
        List<HitObject> hitObjects,
        AudioSourceRef audioRef,
        BeatmapSummary summary
    ) {
        this(
            id, metadata, difficulty, audioLeadInMs, previewTimeMs, stackLeniency,
            audioFilename, backgroundFilename, comboColors, timingPoints, hitObjects,
            audioRef, summary, "", 0
        );
    }

    public boolean hasVideo() {
        return !videoFilename.isBlank();
    }

    public int comboColor(int colorIndex) {
        List<Integer> palette = comboColors.isEmpty() ? DEFAULT_COMBO_COLORS : comboColors;
        int idx = Math.floorMod(colorIndex, palette.size());
        return palette.get(idx) | 0xFF000000;
    }

    /**
     * Returns the active timing point (red or green) at the given timestamp.
     */
    public TimingPoint timingPointAt(double timeMs) {
        if (timingPoints.isEmpty()) {
            return TimingPoint.DEFAULT;
        }
        TimingPoint active = timingPoints.get(0);
        for (TimingPoint tp : timingPoints) {
            if (tp.timeMs() <= timeMs) {
                active = tp;
            } else {
                break;
            }
        }
        return active;
    }

    /**
     * Returns the active uninherited (red) timing point at the given timestamp.
     */
    public TimingPoint uninheritedTimingPointAt(double timeMs) {
        TimingPoint firstUninherited = null;
        TimingPoint active = null;
        for (TimingPoint tp : timingPoints) {
            if (!tp.uninherited()) {
                continue;
            }
            if (firstUninherited == null) {
                firstUninherited = tp;
            }
            if (tp.timeMs() <= timeMs) {
                active = tp;
            } else {
                break;
            }
        }
        if (active != null) {
            return active;
        }
        return firstUninherited != null ? firstUninherited : TimingPoint.DEFAULT;
    }

    public boolean isKiaiAt(double timeMs) {
        return timingPointAt(timeMs).isKiai();
    }

    /**
     * Maximum achievable combo across all hit objects (circles, spinners, slider heads/ticks/repeats/tails).
     */
    public int maxPossibleCombo() {
        int total = 0;
        for (HitObject obj : hitObjects) {
            if (obj instanceof HitObject.SliderObject slider) {
                total += slider.totalCheckpoints();
            } else {
                total += 1;
            }
        }
        return total;
    }
}
