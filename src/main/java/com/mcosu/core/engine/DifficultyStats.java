package com.mcosu.core.engine;

import com.mcosu.core.model.DifficultySettings;
import com.mcosu.core.model.Judgement;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.SliderPath;
import com.mcosu.core.model.Vec2;

/**
 * Exact osu!standard mod-adjusted difficulty formulas (CS, AR, OD, HP, hit windows,
 * approach timing, spinner requirement, and HardRock Y-flip helpers).
 */
public final class DifficultyStats {
    public static final double MISS_WINDOW_MS = 400.0;
    public static final double SLIDER_FOLLOW_EXPAND_RATIO = 2.4;
    public static final double SLIDER_TAIL_LENIENCY_MS = 36.0;

    private final double effectiveCS;
    private final double effectiveAR;
    private final double effectiveOD;
    private final double effectiveHP;
    private final boolean hardRock;

    private final double circleRadius;
    private final double preemptMs;
    private final double fadeInMs;
    private final double hitWindow300Ms;
    private final double hitWindow100Ms;
    private final double hitWindow50Ms;
    private final double hpDrainPerSec;
    private final double spinnerFullRotationsPerSec;
    private final double difficultyMultiplier;

    public DifficultyStats(DifficultySettings raw, ModSet mods, int objectCount, double drainTimeSec) {
        DifficultySettings base = raw != null ? raw : DifficultySettings.DEFAULT;
        ModSet activeMods = mods != null ? mods : ModSet.empty();
        boolean ez = activeMods.has(Mod.EASY);
        boolean hr = activeMods.has(Mod.HARD_ROCK);
        this.hardRock = hr;

        this.effectiveCS = Math.clamp(
            ez ? base.circleSize() * 0.5 : (hr ? base.circleSize() * 1.3 : base.circleSize()),
            0.0, 10.0
        );
        this.effectiveAR = Math.clamp(
            ez ? base.approachRate() * 0.5 : (hr ? base.approachRate() * 1.4 : base.approachRate()),
            0.0, 10.0
        );
        this.effectiveOD = Math.clamp(
            ez ? base.overallDifficulty() * 0.5 : (hr ? base.overallDifficulty() * 1.4 : base.overallDifficulty()),
            0.0, 10.0
        );
        this.effectiveHP = Math.clamp(
            ez ? base.hpDrainRate() * 0.5 : (hr ? base.hpDrainRate() * 1.4 : base.hpDrainRate()),
            0.0, 10.0
        );

        this.circleRadius = 54.4 - 4.48 * this.effectiveCS;

        if (this.effectiveAR < 5.0) {
            this.preemptMs = 1200.0 + 600.0 * (5.0 - this.effectiveAR) / 5.0;
            this.fadeInMs = 800.0 + 400.0 * (5.0 - this.effectiveAR) / 5.0;
        } else if (this.effectiveAR == 5.0) {
            this.preemptMs = 1200.0;
            this.fadeInMs = 800.0;
        } else {
            this.preemptMs = 1200.0 - 750.0 * (this.effectiveAR - 5.0) / 5.0;
            this.fadeInMs = 800.0 - 500.0 * (this.effectiveAR - 5.0) / 5.0;
        }

        this.hitWindow300Ms = 80.0 - 6.0 * this.effectiveOD;
        this.hitWindow100Ms = 140.0 - 8.0 * this.effectiveOD;
        this.hitWindow50Ms = 200.0 - 10.0 * this.effectiveOD;

        this.hpDrainPerSec = 0.012 + 0.008 * this.effectiveHP;

        double halfSpinsPerSec = this.effectiveOD < 5.0
            ? (3.0 + 2.0 * this.effectiveOD / 5.0)
            : (5.0 + 2.5 * (this.effectiveOD - 5.0) / 5.0);
        this.spinnerFullRotationsPerSec = halfSpinsPerSec * 0.5;

        double density = Math.clamp((objectCount / Math.max(1.0, drainTimeSec)) * 8.0, 0.0, 16.0);
        double rawMult = Math.round((base.hpDrainRate() + base.circleSize() + base.overallDifficulty() + density) / 38.0 * 5.0);
        this.difficultyMultiplier = Math.clamp(rawMult, 2.0, 6.0);
    }

    public static DifficultyStats from(DifficultySettings raw, ModSet mods) {
        return new DifficultyStats(raw, mods, 100, 60.0);
    }

    public Judgement evaluateTiming(double absDeltaMs) {
        if (absDeltaMs <= hitWindow300Ms) {
            return Judgement.HIT_300;
        }
        if (absDeltaMs <= hitWindow100Ms) {
            return Judgement.HIT_100;
        }
        if (absDeltaMs <= hitWindow50Ms) {
            return Judgement.HIT_50;
        }
        return Judgement.MISS;
    }

    public double hpDeltaFor(Judgement judgement) {
        return switch (judgement) {
            case HIT_300 -> 0.06;
            case HIT_100 -> 0.025;
            case HIT_50 -> 0.005;
            case MISS -> -(0.05 + 0.012 * effectiveHP);
        };
    }

    public double hpTickGain() {
        return 0.015;
    }

    public double hpRepeatGain() {
        return 0.02;
    }

    public double hpSpinnerSpinGain() {
        return 0.004;
    }

    public double requiredSpinnerRotations(double durationMs) {
        return Math.max(1.0, spinnerFullRotationsPerSec * (Math.max(0.0, durationMs) / 1000.0));
    }

    public Vec2 transformPos(Vec2 pos) {
        return hardRock ? pos.flipY() : pos;
    }

    public SliderPath transformPath(SliderPath path) {
        return hardRock ? path.flippedY() : path;
    }

    public double effectiveCS() { return effectiveCS; }
    public double effectiveAR() { return effectiveAR; }
    public double effectiveOD() { return effectiveOD; }
    public double effectiveHP() { return effectiveHP; }
    public boolean isHardRock() { return hardRock; }
    public double circleRadius() { return circleRadius; }
    public double preemptMs() { return preemptMs; }
    public double fadeInMs() { return fadeInMs; }
    public double hitWindow300Ms() { return hitWindow300Ms; }
    public double hitWindow100Ms() { return hitWindow100Ms; }
    public double hitWindow50Ms() { return hitWindow50Ms; }
    public double missWindowMs() { return MISS_WINDOW_MS; }
    public double hpDrainPerSec() { return hpDrainPerSec; }
    public double spinnerFullRotationsPerSec() { return spinnerFullRotationsPerSec; }
    public double difficultyMultiplier() { return difficultyMultiplier; }
}
