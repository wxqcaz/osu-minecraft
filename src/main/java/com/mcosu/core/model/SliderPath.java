package com.mcosu.core.model;

import java.util.List;

/**
 * Precomputed arc-length parameterized slider path in osu! playfield coordinates.
 */
public interface SliderPath {
    /**
     * Polyline vertices trimmed/extended to exact {@link #pixelLength()}.
     */
    List<Vec2> sampledPoints();

    /**
     * Exact slider length in osu! pixels.
     */
    double pixelLength();

    /**
     * Position along the forward path for progress in [0.0, 1.0].
     */
    Vec2 positionAt(double progress01);

    /**
     * Position along a specific span (0-based), mirroring odd reverse spans.
     */
    default Vec2 positionAtSpan(int spanIndex, double spanProgress01) {
        double p = Math.clamp(spanProgress01, 0.0, 1.0);
        return (spanIndex % 2 == 0) ? positionAt(p) : positionAt(1.0 - p);
    }

    /**
     * Forward travel tangent angle (radians, atan2(dy, dx)) at progress in [0.0, 1.0].
     */
    double tangentAngleAt(double progress01);

    /**
     * Travel tangent angle (radians) for a specific span, reversed by PI on odd spans.
     */
    default double tangentAngleAtSpan(int spanIndex, double spanProgress01) {
        double p = Math.clamp(spanProgress01, 0.0, 1.0);
        if (spanIndex % 2 == 0) {
            return tangentAngleAt(p);
        }
        return tangentAngleAt(1.0 - p) + Math.PI;
    }

    default Vec2 startPos() {
        return positionAt(0.0);
    }

    default Vec2 endPos() {
        return positionAt(1.0);
    }

    /**
     * Returns a vertically flipped view of this path across y = 192 (for HardRock).
     */
    default SliderPath flippedY() {
        SliderPath base = this;
        List<Vec2> flippedPoints = sampledPoints().stream().map(Vec2::flipY).toList();
        return new SliderPath() {
            @Override
            public List<Vec2> sampledPoints() {
                return flippedPoints;
            }

            @Override
            public double pixelLength() {
                return base.pixelLength();
            }

            @Override
            public Vec2 positionAt(double progress01) {
                return base.positionAt(progress01).flipY();
            }

            @Override
            public double tangentAngleAt(double progress01) {
                return -base.tangentAngleAt(progress01);
            }
        };
    }
}
