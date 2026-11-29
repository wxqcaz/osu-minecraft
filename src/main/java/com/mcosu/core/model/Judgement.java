package com.mcosu.core.model;

/**
 * Primary osu!standard hit object judgement.
 */
public enum Judgement {
    HIT_300(300, "300", 0xFF55DDFF),
    HIT_100(100, "100", 0xFF66EE55),
    HIT_50(50, "50", 0xFFFFBB44),
    MISS(0, "X", 0xFFFF4455);

    private final int scoreValue;
    private final String label;
    private final int argbColor;

    Judgement(int scoreValue, String label, int argbColor) {
        this.scoreValue = scoreValue;
        this.label = label;
        this.argbColor = argbColor;
    }

    public int scoreValue() {
        return scoreValue;
    }

    public String label() {
        return label;
    }

    public int argbColor() {
        return argbColor;
    }

    public boolean isHit() {
        return this != MISS;
    }
}
