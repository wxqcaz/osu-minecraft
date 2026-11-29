package com.mcosu.core.model;

/**
 * Raw beatmap difficulty attributes from the [Difficulty] section of a .osu file.
 */
public record DifficultySettings(
    double hpDrainRate,
    double circleSize,
    double overallDifficulty,
    double approachRate,
    double sliderMultiplier,
    double sliderTickRate
) {
    public static final DifficultySettings DEFAULT = new DifficultySettings(5.0, 4.0, 5.0, 5.0, 1.4, 1.0);

    public DifficultySettings {
        hpDrainRate = Math.clamp(hpDrainRate, 0.0, 10.0);
        circleSize = Math.clamp(circleSize, 0.0, 10.0);
        overallDifficulty = Math.clamp(overallDifficulty, 0.0, 10.0);
        approachRate = Math.clamp(approachRate, 0.0, 10.0);
        if (!Double.isFinite(sliderMultiplier) || sliderMultiplier <= 0.0) {
            sliderMultiplier = 1.4;
        }
        if (!Double.isFinite(sliderTickRate) || sliderTickRate <= 0.0) {
            sliderTickRate = 1.0;
        }
    }
}
