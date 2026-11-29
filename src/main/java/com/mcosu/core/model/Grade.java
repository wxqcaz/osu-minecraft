package com.mcosu.core.model;

/**
 * osu!standard end-of-play letter grade.
 */
public enum Grade {
    SS("SS", 0xFFFFE46B),
    S("S", 0xFFFFCC33),
    A("A", 0xFF55EE66),
    B("B", 0xFF55AAFF),
    C("C", 0xFFCC66FF),
    D("D", 0xFFFF5555),
    F("F", 0xFFAA3333);

    private final String label;
    private final int argbColor;

    Grade(String label, int argbColor) {
        this.label = label;
        this.argbColor = argbColor;
    }

    public String label() {
        return label;
    }

    public int argbColor() {
        return argbColor;
    }

    /**
     * Standard osu! grading rules.
     */
    public static Grade compute(int count300, int count100, int count50, int countMiss, boolean passed) {
        if (!passed) {
            return F;
        }
        int total = count300 + count100 + count50 + countMiss;
        if (total <= 0) {
            return SS;
        }
        if (count100 == 0 && count50 == 0 && countMiss == 0) {
            return SS;
        }
        double pct300 = (double) count300 / total;
        double pct50 = (double) count50 / total;
        if (countMiss == 0 && pct300 > 0.90 && pct50 <= 0.01) {
            return S;
        }
        if ((countMiss == 0 && pct300 > 0.80) || pct300 > 0.90) {
            return A;
        }
        if ((countMiss == 0 && pct300 > 0.70) || pct300 > 0.80) {
            return B;
        }
        if (pct300 > 0.60) {
            return C;
        }
        return D;
    }
}
