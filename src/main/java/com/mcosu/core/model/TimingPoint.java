package com.mcosu.core.model;

/**
 * Uninherited (red) or inherited (green) timing point from a .osu beatmap.
 */
public record TimingPoint(
    double timeMs,
    double beatLengthMs,
    int meter,
    int sampleSet,
    int sampleIndex,
    int volume,
    boolean uninherited,
    int effects
) {
    public static final TimingPoint DEFAULT = new TimingPoint(0.0, 500.0, 4, 1, 0, 100, true, 0);

    /**
     * Slider velocity multiplier (1.0 for uninherited red lines; clamped to [0.1, 10.0] for inherited green lines).
     */
    public double svMultiplier() {
        if (uninherited || beatLengthMs >= 0.0) {
            return 1.0;
        }
        double raw = -100.0 / beatLengthMs;
        return Math.clamp(raw, 0.1, 10.0);
    }

    /**
     * BPM for uninherited timing points, or 0.0 if inherited.
     */
    public double bpm() {
        if (!uninherited || beatLengthMs <= 0.0) {
            return 0.0;
        }
        return 60000.0 / beatLengthMs;
    }

    public boolean isKiai() {
        return (effects & 1) != 0;
    }

    public boolean omitFirstBarLine() {
        return (effects & 8) != 0;
    }
}
