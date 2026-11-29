package com.mcosu.core.model;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Immutable set of active gameplay mods with osu! mutual-exclusion rules:
 * DT <-> HT, EZ <-> HR, NF <-> AUTO.
 */
public final class ModSet {
    private static final ModSet EMPTY = new ModSet(EnumSet.noneOf(Mod.class));

    private final EnumSet<Mod> mods;

    private ModSet(EnumSet<Mod> mods) {
        this.mods = mods;
    }

    public static ModSet empty() {
        return EMPTY;
    }

    public static ModSet of(Mod... mods) {
        if (mods == null || mods.length == 0) {
            return EMPTY;
        }
        ModSet result = EMPTY;
        for (Mod mod : mods) {
            if (mod != null) {
                result = result.with(mod);
            }
        }
        return result;
    }

    public static ModSet of(Collection<Mod> mods) {
        if (mods == null || mods.isEmpty()) {
            return EMPTY;
        }
        ModSet result = EMPTY;
        for (Mod mod : mods) {
            if (mod != null) {
                result = result.with(mod);
            }
        }
        return result;
    }

    /**
     * Parses concatenated 2-letter mod codes such as "DTNF" or "HR,DT".
     */
    public static ModSet fromShortCode(String code) {
        if (code == null || code.isBlank() || code.equalsIgnoreCase("NM") || code.equalsIgnoreCase("NONE")) {
            return EMPTY;
        }
        String cleaned = code.replace(",", "").replace("+", "").replace(" ", "").toUpperCase();
        ModSet result = EMPTY;
        for (int i = 0; i + 1 < cleaned.length(); i += 2) {
            String pair = cleaned.substring(i, i + 2);
            Mod mod = Mod.fromShortName(pair).orElse(null);
            if (mod != null) {
                result = result.with(mod);
            }
        }
        return result;
    }

    public ModSet toggle(Mod mod) {
        Objects.requireNonNull(mod, "mod");
        return mods.contains(mod) ? without(mod) : with(mod);
    }

    public ModSet with(Mod mod) {
        Objects.requireNonNull(mod, "mod");
        EnumSet<Mod> next = EnumSet.copyOf(mods);
        switch (mod) {
            case DOUBLE_TIME -> next.remove(Mod.HALF_TIME);
            case HALF_TIME -> next.remove(Mod.DOUBLE_TIME);
            case EASY -> next.remove(Mod.HARD_ROCK);
            case HARD_ROCK -> next.remove(Mod.EASY);
            case AUTO -> next.remove(Mod.NO_FAIL);
            case NO_FAIL -> next.remove(Mod.AUTO);
        }
        next.add(mod);
        return new ModSet(next);
    }

    public ModSet without(Mod mod) {
        Objects.requireNonNull(mod, "mod");
        if (!mods.contains(mod)) {
            return this;
        }
        EnumSet<Mod> next = EnumSet.copyOf(mods);
        next.remove(mod);
        return next.isEmpty() ? EMPTY : new ModSet(next);
    }

    public boolean has(Mod mod) {
        return mods.contains(mod);
    }

    public boolean isEmpty() {
        return mods.isEmpty();
    }

    public Set<Mod> mods() {
        return Collections.unmodifiableSet(mods);
    }

    public double clockRate() {
        if (mods.contains(Mod.DOUBLE_TIME)) {
            return Mod.DOUBLE_TIME.clockRate();
        }
        if (mods.contains(Mod.HALF_TIME)) {
            return Mod.HALF_TIME.clockRate();
        }
        return 1.0;
    }

    public double scoreMultiplier() {
        double mult = 1.0;
        for (Mod mod : mods) {
            mult *= mod.scoreMultiplier();
        }
        return mult;
    }

    public boolean isUnranked() {
        for (Mod mod : mods) {
            if (mod.unranked()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Compact code such as "" (no mods), "DT", or "HRDT".
     */
    public String shortCode() {
        if (mods.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Mod mod : mods) {
            sb.append(mod.shortName());
        }
        return sb.toString();
    }

    /**
     * Human-readable mod list such as "None" or "DT + NF".
     */
    public String displayString() {
        if (mods.isEmpty()) {
            return "None";
        }
        return mods.stream().map(Mod::shortName).collect(Collectors.joining(" + "));
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof ModSet other && this.mods.equals(other.mods);
    }

    @Override
    public int hashCode() {
        return mods.hashCode();
    }

    @Override
    public String toString() {
        return mods.isEmpty() ? "NM" : shortCode();
    }
}
