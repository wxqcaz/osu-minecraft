package com.mcosu.core.curve;

import com.mcosu.core.model.SliderPath;
import com.mcosu.core.model.Vec2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Arc-length parameterized {@link SliderPath} backed by a precomputed cumulative length table
 * for O(log n) lookup along forward and mirrored reverse spans.
 */
public final class StandardSliderPath implements SliderPath {
    private static final double EPS = 1e-9;

    private final List<Vec2> sampledPoints;
    private final double[] cumulativeLengths;
    private final double pixelLength;

    public StandardSliderPath(List<Vec2> points) {
        if (points == null || points.isEmpty()) {
            this.sampledPoints = List.of(Vec2.ZERO);
            this.cumulativeLengths = new double[]{0.0};
            this.pixelLength = 0.0;
            return;
        }

        List<Vec2> cleaned = new ArrayList<>(points.size());
        for (Vec2 pt : points) {
            if (pt == null || !Double.isFinite(pt.x()) || !Double.isFinite(pt.y())) {
                continue;
            }
            if (cleaned.isEmpty() || cleaned.get(cleaned.size() - 1).distSq(pt) > EPS * EPS) {
                cleaned.add(pt);
            }
        }
        if (cleaned.isEmpty()) {
            this.sampledPoints = List.of(Vec2.ZERO);
            this.cumulativeLengths = new double[]{0.0};
            this.pixelLength = 0.0;
            return;
        }

        this.sampledPoints = List.copyOf(cleaned);
        int n = this.sampledPoints.size();
        this.cumulativeLengths = new double[n];
        double total = 0.0;
        this.cumulativeLengths[0] = 0.0;
        for (int i = 1; i < n; i++) {
            total += this.sampledPoints.get(i - 1).dist(this.sampledPoints.get(i));
            this.cumulativeLengths[i] = total;
        }
        this.pixelLength = total;
    }

    private StandardSliderPath(List<Vec2> sampledPoints, double[] cumulativeLengths, double pixelLength) {
        this.sampledPoints = sampledPoints;
        this.cumulativeLengths = cumulativeLengths;
        this.pixelLength = pixelLength;
    }

    @Override
    public List<Vec2> sampledPoints() {
        return sampledPoints;
    }

    @Override
    public double pixelLength() {
        return pixelLength;
    }

    @Override
    public Vec2 positionAt(double progress01) {
        int n = sampledPoints.size();
        if (n <= 1 || pixelLength <= EPS || !Double.isFinite(progress01)) {
            return sampledPoints.get(0);
        }
        if (progress01 <= 0.0) {
            return sampledPoints.get(0);
        }
        if (progress01 >= 1.0) {
            return sampledPoints.get(n - 1);
        }

        double targetDist = progress01 * pixelLength;
        return positionAtDistance(targetDist);
    }

    @Override
    public Vec2 positionAtSpan(int spanIndex, double spanProgress01) {
        double p = Double.isFinite(spanProgress01) ? Math.clamp(spanProgress01, 0.0, 1.0) : 0.0;
        return ((spanIndex & 1) == 0) ? positionAt(p) : positionAt(1.0 - p);
    }

    @Override
    public double tangentAngleAt(double progress01) {
        int n = sampledPoints.size();
        if (n <= 1 || pixelLength <= EPS) {
            return 0.0;
        }
        double p = Double.isFinite(progress01) ? Math.clamp(progress01, 0.0, 1.0) : 0.0;
        double d = p * pixelLength;
        double delta = Math.min(0.25, pixelLength * 0.002);
        if (delta <= EPS) {
            delta = pixelLength * 0.5;
        }

        double d0 = Math.max(0.0, d - delta);
        double d1 = Math.min(pixelLength, d + delta);
        Vec2 p0 = positionAtDistance(d0);
        Vec2 p1 = positionAtDistance(d1);
        double dx = p1.x() - p0.x();
        double dy = p1.y() - p0.y();
        if (dx * dx + dy * dy > 1e-12) {
            return Math.atan2(dy, dx);
        }

        // Fallback to local segment vector (e.g. exact 180-degree fold right at d)
        int segIdx = findSegmentIndex(d);
        Vec2 a = sampledPoints.get(segIdx);
        Vec2 b = sampledPoints.get(segIdx + 1);
        return Math.atan2(b.y() - a.y(), b.x() - a.x());
    }

    @Override
    public double tangentAngleAtSpan(int spanIndex, double spanProgress01) {
        double p = Double.isFinite(spanProgress01) ? Math.clamp(spanProgress01, 0.0, 1.0) : 0.0;
        if ((spanIndex & 1) == 0) {
            return tangentAngleAt(p);
        }
        return tangentAngleAt(1.0 - p) + Math.PI;
    }

    /**
     * Returns a new path translated by {@code offset}, preserving exact arc lengths.
     * Used during stack-leniency shifting.
     */
    public StandardSliderPath translated(Vec2 offset) {
        if (offset == null || (Math.abs(offset.x()) <= EPS && Math.abs(offset.y()) <= EPS)) {
            return this;
        }
        List<Vec2> shifted = new ArrayList<>(sampledPoints.size());
        for (Vec2 pt : sampledPoints) {
            shifted.add(pt.add(offset));
        }
        return new StandardSliderPath(List.copyOf(shifted), cumulativeLengths, pixelLength);
    }

    private Vec2 positionAtDistance(double targetDist) {
        int n = sampledPoints.size();
        if (targetDist <= 0.0) {
            return sampledPoints.get(0);
        }
        if (targetDist >= pixelLength) {
            return sampledPoints.get(n - 1);
        }

        int idx = Arrays.binarySearch(cumulativeLengths, targetDist);
        if (idx >= 0) {
            return sampledPoints.get(idx);
        }

        int hi = -idx - 1;
        if (hi <= 0) {
            return sampledPoints.get(0);
        }
        if (hi >= n) {
            return sampledPoints.get(n - 1);
        }

        int lo = hi - 1;
        double startDist = cumulativeLengths[lo];
        double segLen = cumulativeLengths[hi] - startDist;
        if (segLen <= 1e-12) {
            return sampledPoints.get(lo);
        }
        double t = (targetDist - startDist) / segLen;
        return sampledPoints.get(lo).lerp(sampledPoints.get(hi), t);
    }

    private int findSegmentIndex(double targetDist) {
        int n = sampledPoints.size();
        int idx = Arrays.binarySearch(cumulativeLengths, targetDist);
        if (idx >= 0) {
            return Math.min(idx, n - 2);
        }
        int hi = -idx - 1;
        return Math.clamp(hi - 1, 0, n - 2);
    }
}
