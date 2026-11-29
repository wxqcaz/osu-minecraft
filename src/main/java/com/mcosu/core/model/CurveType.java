package com.mcosu.core.model;

/**
 * osu! slider curve types found in .osu HitObjects.
 */
public enum CurveType {
    LINEAR('L'),
    BEZIER('B'),
    PERFECT('P'),
    CATMULL('C');

    private final char code;

    CurveType(char code) {
        this.code = code;
    }

    public char code() {
        return code;
    }

    public static CurveType fromCode(char c) {
        return switch (Character.toUpperCase(c)) {
            case 'L' -> LINEAR;
            case 'P' -> PERFECT;
            case 'C' -> CATMULL;
            default -> BEZIER;
        };
    }

    public static CurveType fromToken(String token) {
        if (token == null || token.isBlank()) {
            return BEZIER;
        }
        return fromCode(token.trim().charAt(0));
    }
}
