package com.mcosu.core.model;

import java.util.Optional;

/**
 * Gameplay modifiers for osu!standard.
 */
public enum Mod {
    NO_FAIL("NF", "No Fail", 0.50, 1.0, false),
    EASY("EZ", "Easy", 0.50, 1.0, false),
    HALF_TIME("HT", "Half Time", 0.30, 0.75, false),
    HARD_ROCK("HR", "Hard Rock", 1.06, 1.0, false),
    DOUBLE_TIME("DT", "Double Time", 1.12, 1.50, false),
    AUTO("AT", "Auto", 1.00, 1.0, true);

    private final String shortName;
    private final String displayName;
    private final double scoreMultiplier;
    private final double clockRate;
    private final boolean unranked;

    Mod(String shortName, String displayName, double scoreMultiplier, double clockRate, boolean unranked) {
        this.shortName = shortName;
        this.displayName = displayName;
        this.scoreMultiplier = scoreMultiplier;
        this.clockRate = clockRate;
        this.unranked = unranked;
    }

    public String shortName() {
        return shortName;
    }

    public String displayName() {
        return displayName;
    }

    public double scoreMultiplier() {
        return scoreMultiplier;
    }

    public double clockRate() {
        return clockRate;
    }

    public boolean unranked() {
        return unranked;
    }

    public static Optional<Mod> fromShortName(String code) {
        if (code == null) {
            return Optional.empty();
        }
        String upper = code.trim().toUpperCase();
        for (Mod mod : values()) {
            if (mod.shortName.equals(upper)) {
                return Optional.of(mod);
            }
        }
        return Optional.empty();
    }
}
