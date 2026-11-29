package com.mcosu.core.parser;

import com.mcosu.core.model.DifficultySettings;
import com.mcosu.core.model.HitObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Deterministic osu!-inspired strain star rating estimator combining Aim strain
 * (jump distance/time + slider travel weighted by Circle Size radius) and Speed/Tap strain
 * (note density, burst/stream bonus, and spacing).
 * <p>
 * Calibrated so typical beatmaps land around:
 * Easy ~1.0-1.5★, Normal ~2.0-2.6★, Hard ~3.3-4.0★, Insane ~4.5-5.3★, Expert ~5.6★+.
 */
public final class StarRatingCalculator {
    private static final double NORMALIZED_RADIUS = 50.0;
    private static final double SECTION_LENGTH_MS = 400.0;
    private static final double DECAY_WEIGHT = 0.9;

    private static final double AIM_DECAY_BASE = 0.15;
    private static final double SPEED_DECAY_BASE = 0.30;

    private static final double AIM_SKILL_MULTIPLIER = 26.25;
    private static final double SPEED_SKILL_MULTIPLIER = 1400.0;

    private static final double SINGLE_SPACING_THRESHOLD = 125.0;
    private static final double SPEED_BONUS_THRESHOLD_MS = 125.0;

    private static final double STAR_SCALING_FACTOR = 0.0715;
    private static final double EXTREME_SCALING_FACTOR = 0.5;

    private StarRatingCalculator() {}

    public record Breakdown(double starRating, double aimRating, double speedRating) {}

    public static double calculate(DifficultySettings difficulty, List<HitObject> hitObjects) {
        return calculateBreakdown(difficulty, hitObjects).starRating();
    }

    public static Breakdown calculateBreakdown(DifficultySettings difficulty, List<HitObject> hitObjects) {
        if (hitObjects == null || hitObjects.size() < 2) {
            return new Breakdown(0.0, 0.0, 0.0);
        }

        DifficultySettings diff = difficulty == null ? DifficultySettings.DEFAULT : difficulty;
        double circleRadius = Math.max(10.0, 54.4 - 4.48 * diff.circleSize());
        double radiusScaling = NORMALIZED_RADIUS / circleRadius;
        if (circleRadius < 30.0) {
            double smallCircleBonus = Math.min(30.0 - circleRadius, 5.0) / 50.0;
            radiusScaling *= (1.0 + smallCircleBonus);
        }

        List<HitObject> playable = new ArrayList<>(hitObjects.size());
        for (HitObject obj : hitObjects) {
            if (!(obj instanceof HitObject.SpinnerObject)) {
                playable.add(obj);
            }
        }
        if (playable.size() < 2) {
            return new Breakdown(0.0, 0.0, 0.0);
        }

        double aimDifficulty = computeSkillDifficulty(playable, radiusScaling, true);
        double speedDifficulty = computeSkillDifficulty(playable, radiusScaling, false);

        double aimStars = Math.sqrt(Math.max(0.0, aimDifficulty)) * STAR_SCALING_FACTOR;
        double speedStars = Math.sqrt(Math.max(0.0, speedDifficulty)) * STAR_SCALING_FACTOR;
        double totalStars = aimStars + speedStars + Math.abs(aimStars - speedStars) * EXTREME_SCALING_FACTOR;

        if (!Double.isFinite(totalStars) || totalStars < 0.0) {
            return new Breakdown(0.0, 0.0, 0.0);
        }
        return new Breakdown(totalStars, aimStars, speedStars);
    }

    private static double computeSkillDifficulty(List<HitObject> objects, double radiusScaling, boolean isAim) {
        double decayBase = isAim ? AIM_DECAY_BASE : SPEED_DECAY_BASE;
        List<Double> sectionPeaks = new ArrayList<>();

        HitObject prev = objects.get(0);
        double currentSectionEnd = prev.startTimeMs() + SECTION_LENGTH_MS;
        double currentStrain = 0.0;
        double currentSectionPeak = 0.0;

        for (int i = 1; i < objects.size(); i++) {
            HitObject curr = objects.get(i);
            double currTime = curr.startTimeMs();
            double prevTime = prev.startTimeMs();
            double rawDeltaMs = Math.max(0.0, currTime - prevTime);

            // Advance 400ms strain sections, skipping empty zero-strain breaks safely
            if (currTime > currentSectionEnd) {
                sectionPeaks.add(currentSectionPeak);
                double decayed = decayStrain(currentStrain, currentSectionEnd - prevTime, decayBase);
                currentSectionPeak = decayed;
                currentSectionEnd += SECTION_LENGTH_MS;

                while (currTime > currentSectionEnd) {
                    if (currentSectionPeak < 1e-6) {
                        long skipped = (long) Math.floor((currTime - currentSectionEnd) / SECTION_LENGTH_MS);
                        currentSectionEnd += (skipped + 1L) * SECTION_LENGTH_MS;
                        currentSectionPeak = 0.0;
                        break;
                    }
                    sectionPeaks.add(currentSectionPeak);
                    currentSectionPeak = decayStrain(currentStrain, currentSectionEnd - prevTime, decayBase);
                    currentSectionEnd += SECTION_LENGTH_MS;
                }
            }

            currentStrain = decayStrain(currentStrain, rawDeltaMs, decayBase);
            double strainDelta = isAim
                ? aimStrainDelta(prev, curr, rawDeltaMs, radiusScaling)
                : speedStrainDelta(prev, curr, rawDeltaMs, radiusScaling);
            currentStrain += strainDelta;

            if (currentStrain > currentSectionPeak) {
                currentSectionPeak = currentStrain;
            }
            prev = curr;
        }
        sectionPeaks.add(currentSectionPeak);

        sectionPeaks.sort(Comparator.reverseOrder());
        double difficulty = 0.0;
        double weight = 1.0;
        for (double peak : sectionPeaks) {
            if (peak <= 1e-9 || weight <= 1e-9) {
                break;
            }
            difficulty += peak * weight;
            weight *= DECAY_WEIGHT;
        }
        return difficulty;
    }

    private static double aimStrainDelta(HitObject prev, HitObject curr, double rawDeltaMs, double radiusScaling) {
        double strainTimeMs = Math.max(50.0, rawDeltaMs);
        double jumpDist = prev.endPos().dist(curr.startPos()) * radiusScaling;

        double sliderTravel = 0.0;
        if (prev instanceof HitObject.SliderObject slider) {
            double repeatFactor = 1.0 + 0.35 * Math.max(0, slider.slides() - 1);
            sliderTravel = slider.pixelLength() * repeatFactor * 0.65 * radiusScaling;
        }

        double effectiveDist = jumpDist + sliderTravel;
        if (effectiveDist <= 1e-9) {
            return 0.0;
        }
        return AIM_SKILL_MULTIPLIER * Math.pow(effectiveDist, 0.99) / strainTimeMs;
    }

    private static double speedStrainDelta(HitObject prev, HitObject curr, double rawDeltaMs, double radiusScaling) {
        double strainTimeMs = Math.max(50.0, rawDeltaMs);
        double jumpDist = prev.endPos().dist(curr.startPos()) * radiusScaling;
        double cappedDist = Math.min(jumpDist, SINGLE_SPACING_THRESHOLD);

        double spacingWeight = 1.0 + 0.35 * (cappedDist / SINGLE_SPACING_THRESHOLD);
        double speedBonus = 1.0;
        if (strainTimeMs < SPEED_BONUS_THRESHOLD_MS) {
            double excess = (SPEED_BONUS_THRESHOLD_MS - strainTimeMs) / 50.0;
            speedBonus += 0.45 * excess * excess;
        }

        return SPEED_SKILL_MULTIPLIER * spacingWeight * speedBonus / strainTimeMs;
    }

    private static double decayStrain(double strain, double deltaTimeMs, double decayBase) {
        if (strain <= 1e-12 || deltaTimeMs <= 0.0) {
            return Math.max(0.0, strain);
        }
        return strain * Math.pow(decayBase, deltaTimeMs / 1000.0);
    }
}
