package com.mcosu.core.model;

/**
 * Immutable 2D coordinate in osu!standard playfield space (512 x 384).
 */
public record Vec2(double x, double y) {
    public static final double PLAYFIELD_WIDTH = 512.0;
    public static final double PLAYFIELD_HEIGHT = 384.0;
    public static final Vec2 ZERO = new Vec2(0.0, 0.0);
    public static final Vec2 PLAYFIELD_CENTER = new Vec2(PLAYFIELD_WIDTH / 2.0, PLAYFIELD_HEIGHT / 2.0);

    public double distSq(Vec2 other) {
        double dx = this.x - other.x;
        double dy = this.y - other.y;
        return dx * dx + dy * dy;
    }

    public double dist(Vec2 other) {
        return Math.hypot(this.x - other.x, this.y - other.y);
    }

    public Vec2 add(Vec2 other) {
        return new Vec2(this.x + other.x, this.y + other.y);
    }

    public Vec2 add(double dx, double dy) {
        return new Vec2(this.x + dx, this.y + dy);
    }

    public Vec2 sub(Vec2 other) {
        return new Vec2(this.x - other.x, this.y - other.y);
    }

    public Vec2 scale(double factor) {
        return new Vec2(this.x * factor, this.y * factor);
    }

    public Vec2 lerp(Vec2 other, double t) {
        return new Vec2(
            this.x + (other.x - this.x) * t,
            this.y + (other.y - this.y) * t
        );
    }

    public double dot(Vec2 other) {
        return this.x * other.x + this.y * other.y;
    }

    /**
     * 2D scalar cross product (z-component of 3D cross).
     */
    public double cross(Vec2 other) {
        return this.x * other.y - this.y * other.x;
    }

    public double lengthSq() {
        return this.x * this.x + this.y * this.y;
    }

    public double length() {
        return Math.hypot(this.x, this.y);
    }

    public Vec2 normalized() {
        double len = length();
        if (len < 1e-9) {
            return ZERO;
        }
        return new Vec2(this.x / len, this.y / len);
    }

    /**
     * Vertically flips this position across the osu! playfield (used by HardRock).
     */
    public Vec2 flipY() {
        return new Vec2(this.x, PLAYFIELD_HEIGHT - this.y);
    }

    public boolean approxEquals(Vec2 other, double epsilon) {
        return Math.abs(this.x - other.x) <= epsilon && Math.abs(this.y - other.y) <= epsilon;
    }
}
