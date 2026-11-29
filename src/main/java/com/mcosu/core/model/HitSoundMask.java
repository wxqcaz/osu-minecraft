package com.mcosu.core.model;

/**
 * Standard osu! hitSound bitflags.
 */
public final class HitSoundMask {
    public static final int NONE = 0;
    public static final int NORMAL = 1;
    public static final int WHISTLE = 2;
    public static final int FINISH = 4;
    public static final int CLAP = 8;

    private HitSoundMask() {}

    public static boolean hasNormal(int mask) {
        return mask == 0 || (mask & NORMAL) != 0;
    }

    public static boolean hasWhistle(int mask) {
        return (mask & WHISTLE) != 0;
    }

    public static boolean hasFinish(int mask) {
        return (mask & FINISH) != 0;
    }

    public static boolean hasClap(int mask) {
        return (mask & CLAP) != 0;
    }
}
