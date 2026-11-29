package com.mcosu.core.curve;

import com.mcosu.core.model.CurveType;
import com.mcosu.core.model.Vec2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Exact osu!standard slider curve approximation and arc-length trimming/extrapolation
 * for Linear ('L'), Bezier ('B' with red-anchor segment splits), Perfect Circle ('P'
 * with automatic Bezier fallback), and legacy Catmull-Rom ('C') sliders.
 */
public final class SliderCurveMath {
    private static final double BEZIER_TOLERANCE = 0.25;
    private static final double CIRCULAR_ARC_TOLERANCE = 0.1;
    private static final int CATMULL_DETAIL = 50;
    private static final int MAX_BEZIER_DEPTH = 12;
    private static final int MAX_BEZIER_OUTPUT_POINTS = 4096;
    private static final int MAX_ARC_POINTS = 2048;
    private static final double MAX_PIXEL_LENGTH = 10_000.0;
    private static final double DUP_EPS = 1e-6;
    private static final double LEN_EPS = 1e-9;

    private SliderCurveMath() {}

    /**
     * Builds an arc-length parameterized {@link StandardSliderPath} trimmed or extrapolated
     * to the exact {@code pixelLength}.
     */
    public static StandardSliderPath buildPath(CurveType curveType, List<Vec2> controlPoints, double pixelLength) {
        List<Vec2> safePoints = sanitizeControlPoints(controlPoints);
        if (safePoints.isEmpty()) {
            return new StandardSliderPath(List.of(Vec2.ZERO));
        }
        if (!Double.isFinite(pixelLength) || pixelLength <= LEN_EPS) {
            return new StandardSliderPath(List.of(safePoints.get(0)));
        }
        double clampedLength = Math.min(pixelLength, MAX_PIXEL_LENGTH);

        List<Vec2> raw = approximateCurve(curveType == null ? CurveType.BEZIER : curveType, safePoints);
        List<Vec2> sized = trimAndExtendToLength(raw, clampedLength);
        return new StandardSliderPath(sized);
    }

    /**
     * Approximates the raw geometric polyline of the given curve type before length trimming.
     */
    public static List<Vec2> approximateCurve(CurveType curveType, List<Vec2> controlPoints) {
        List<Vec2> safePoints = sanitizeControlPoints(controlPoints);
        if (safePoints.isEmpty()) {
            return List.of();
        }
        if (safePoints.size() == 1) {
            return List.of(safePoints.get(0));
        }
        return switch (curveType == null ? CurveType.BEZIER : curveType) {
            case LINEAR -> approximateLinear(safePoints);
            case BEZIER -> approximateBezier(safePoints);
            case PERFECT -> approximatePerfectCircle(safePoints);
            case CATMULL -> approximateCatmull(safePoints);
        };
    }

    private static List<Vec2> sanitizeControlPoints(List<Vec2> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        List<Vec2> out = new ArrayList<>(points.size());
        for (Vec2 p : points) {
            if (p != null && Double.isFinite(p.x()) && Double.isFinite(p.y())) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Piecewise linear path through control points, removing zero-length consecutive duplicates.
     */
    public static List<Vec2> approximateLinear(List<Vec2> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        List<Vec2> out = new ArrayList<>(points.size());
        for (Vec2 p : points) {
            appendIfDistinct(out, p);
        }
        return out;
    }

    /**
     * Evaluates a multi-segment osu! Bezier curve, splitting into independent Bezier sub-curves
     * whenever two consecutive control points are identical (red anchor points).
     */
    public static List<Vec2> approximateBezier(List<Vec2> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        if (points.size() == 1) {
            return List.of(points.get(0));
        }

        List<Vec2> output = new ArrayList<>();
        List<Vec2> segment = new ArrayList<>();
        int n = points.size();

        for (int i = 0; i < n; i++) {
            Vec2 current = points.get(i);
            segment.add(current);

            boolean isLast = (i == n - 1);
            boolean isRedAnchor = !isLast && current.approxEquals(points.get(i + 1), DUP_EPS);

            if (isLast || isRedAnchor) {
                approximateSingleBezier(segment, output);
                segment.clear();
            }
        }

        if (output.isEmpty()) {
            output.add(points.get(0));
        }
        return output;
    }

    /**
     * Evaluates a 3-point circumcircle arc passing through {@code p0 -> p1 -> p2}.
     * Falls back to {@link #approximateBezier(List)} if {@code points.size() != 3},
     * any points coincide, points are nearly collinear, or the computed radius is degenerate.
     */
    public static List<Vec2> approximatePerfectCircle(List<Vec2> points) {
        if (points == null || points.size() != 3) {
            return approximateBezier(points);
        }

        Vec2 a = points.get(0);
        Vec2 b = points.get(1);
        Vec2 c = points.get(2);

        if (a.distSq(b) < DUP_EPS || b.distSq(c) < DUP_EPS || a.distSq(c) < DUP_EPS) {
            return approximateBezier(points);
        }

        // Translate relative to 'a' for numerical stability
        double bx = b.x() - a.x();
        double by = b.y() - a.y();
        double cx = c.x() - a.x();
        double cy = c.y() - a.y();

        double det = 2.0 * (bx * cy - by * cx);
        if (!Double.isFinite(det) || Math.abs(det) < 1e-3) {
            return approximateBezier(points);
        }

        double bLenSq = bx * bx + by * by;
        double cLenSq = cx * cx + cy * cy;
        double ux = (cy * bLenSq - by * cLenSq) / det;
        double uy = (bx * cLenSq - cx * bLenSq) / det;
        double radius = Math.hypot(ux, uy);

        if (!Double.isFinite(radius) || radius < 1e-3 || radius > 1e6) {
            return approximateBezier(points);
        }

        double centerX = a.x() + ux;
        double centerY = a.y() + uy;

        double thetaStart = Math.atan2(a.y() - centerY, a.x() - centerX);
        double thetaEnd = Math.atan2(c.y() - centerY, c.x() - centerX);

        double delta = thetaEnd - thetaStart;
        if (det > 0.0) {
            while (delta <= 0.0) {
                delta += 2.0 * Math.PI;
            }
            while (delta > 2.0 * Math.PI) {
                delta -= 2.0 * Math.PI;
            }
        } else {
            while (delta >= 0.0) {
                delta -= 2.0 * Math.PI;
            }
            while (delta < -2.0 * Math.PI) {
                delta += 2.0 * Math.PI;
            }
        }

        double absDelta = Math.abs(delta);
        int amountPoints;
        if (2.0 * radius <= CIRCULAR_ARC_TOLERANCE) {
            amountPoints = 2;
        } else {
            double cosArg = Math.clamp(1.0 - CIRCULAR_ARC_TOLERANCE / radius, -1.0, 1.0);
            double stepAngle = 2.0 * Math.acos(cosArg);
            amountPoints = stepAngle <= 1e-9
                ? MAX_ARC_POINTS
                : Math.max(2, (int) Math.ceil(absDelta / stepAngle) + 1);
        }
        int minAngularPoints = Math.max(2, (int) Math.ceil(absDelta / (Math.PI / 8.0)) + 1);
        amountPoints = Math.clamp(Math.max(amountPoints, minAngularPoints), 2, MAX_ARC_POINTS);

        List<Vec2> output = new ArrayList<>(amountPoints);
        output.add(a);
        for (int i = 1; i < amountPoints - 1; i++) {
            double frac = (double) i / (amountPoints - 1);
            double angle = thetaStart + delta * frac;
            Vec2 pt = new Vec2(
                centerX + Math.cos(angle) * radius,
                centerY + Math.sin(angle) * radius
            );
            appendIfDistinct(output, pt);
        }
        appendIfDistinct(output, c);
        return output;
    }

    /**
     * Evaluates a legacy osu! Catmull-Rom spline passing through all control points.
     */
    public static List<Vec2> approximateCatmull(List<Vec2> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        int n = points.size();
        if (n == 1) {
            return List.of(points.get(0));
        }

        List<Vec2> output = new ArrayList<>((n - 1) * CATMULL_DETAIL + 1);
        for (int i = 0; i < n - 1; i++) {
            Vec2 v1 = (i > 0) ? points.get(i - 1) : points.get(i);
            Vec2 v2 = points.get(i);
            Vec2 v3 = points.get(i + 1);
            Vec2 v4 = (i + 2 < n) ? points.get(i + 2) : v3.add(v3.sub(v2));

            for (int step = 0; step < CATMULL_DETAIL; step++) {
                double t = (double) step / CATMULL_DETAIL;
                appendIfDistinct(output, catmullPoint(v1, v2, v3, v4, t));
            }
        }
        appendIfDistinct(output, points.get(n - 1));
        return output;
    }

    /**
     * Trims or linearly extrapolates the given polyline so its total arc length equals {@code targetLength}.
     * Degenerate (zero-length or single-point) polylines return the start point without NaN or div-by-zero.
     */
    public static List<Vec2> trimAndExtendToLength(List<Vec2> polyline, double targetLength) {
        if (polyline == null || polyline.isEmpty()) {
            return List.of(Vec2.ZERO);
        }
        if (!Double.isFinite(targetLength) || targetLength <= LEN_EPS) {
            return List.of(polyline.get(0));
        }

        List<Vec2> out = new ArrayList<>(polyline.size() + 1);
        Vec2 prev = polyline.get(0);
        out.add(prev);

        double accumulated = 0.0;
        Vec2 lastDir = null;

        for (int i = 1; i < polyline.size(); i++) {
            Vec2 curr = polyline.get(i);
            double segLen = prev.dist(curr);
            if (segLen <= LEN_EPS) {
                continue;
            }
            lastDir = new Vec2((curr.x() - prev.x()) / segLen, (curr.y() - prev.y()) / segLen);

            if (accumulated + segLen >= targetLength) {
                double remaining = targetLength - accumulated;
                double t = Math.clamp(remaining / segLen, 0.0, 1.0);
                Vec2 trimmedEnd = prev.lerp(curr, t);
                appendIfDistinct(out, trimmedEnd);
                return out;
            }

            out.add(curr);
            accumulated += segLen;
            prev = curr;
        }

        // Extrapolate along final non-degenerate segment if curve was shorter than pixelLength
        double deficit = targetLength - accumulated;
        if (deficit > LEN_EPS && lastDir != null) {
            Vec2 extended = prev.add(lastDir.scale(deficit));
            appendIfDistinct(out, extended);
        }
        return out;
    }

    private static void approximateSingleBezier(List<Vec2> controlPoints, List<Vec2> output) {
        int count = controlPoints.size();
        if (count == 0) {
            return;
        }
        if (count == 1) {
            appendIfDistinct(output, controlPoints.get(0));
            return;
        }
        if (count == 2) {
            appendIfDistinct(output, controlPoints.get(0));
            appendIfDistinct(output, controlPoints.get(1));
            return;
        }

        // Guard against pathological very-high-degree Bezier control polygons (e.g. Aspire maps)
        if (count > 64) {
            int samples = Math.min(512, Math.max(64, count * 2));
            Vec2[] pts = controlPoints.toArray(Vec2[]::new);
            for (int i = 0; i <= samples; i++) {
                double t = (double) i / samples;
                appendIfDistinct(output, evaluateDeCasteljau(pts, t));
            }
            return;
        }

        appendIfDistinct(output, controlPoints.get(0));

        record Frame(Vec2[] pts, int depth) {}
        Deque<Frame> stack = new ArrayDeque<>();
        stack.push(new Frame(controlPoints.toArray(Vec2[]::new), 0));

        int emittedForSegment = 0;
        while (!stack.isEmpty()) {
            Frame frame = stack.pop();
            Vec2[] pts = frame.pts;

            if (frame.depth >= MAX_BEZIER_DEPTH
                || emittedForSegment >= MAX_BEZIER_OUTPUT_POINTS
                || isBezierFlat(pts)) {
                // Emit exact curve midpoint + endpoint for crisp smoothness even near tolerance
                Vec2 mid = evaluateDeCasteljau(pts, 0.5);
                appendIfDistinct(output, mid);
                appendIfDistinct(output, pts[pts.length - 1]);
                emittedForSegment += 2;
                continue;
            }

            Vec2[] left = new Vec2[pts.length];
            Vec2[] right = new Vec2[pts.length];
            subdivideDeCasteljau(pts, left, right);

            // Push right first so left is popped and emitted first (forward order)
            stack.push(new Frame(right, frame.depth + 1));
            stack.push(new Frame(left, frame.depth + 1));
        }
    }

    private static boolean isBezierFlat(Vec2[] pts) {
        int n = pts.length;
        double secondDiffLimitSq = 4.0 * BEZIER_TOLERANCE * BEZIER_TOLERANCE;
        double chordDistLimitSq = BEZIER_TOLERANCE * BEZIER_TOLERANCE;

        Vec2 start = pts[0];
        Vec2 end = pts[n - 1];

        for (int i = 1; i < n - 1; i++) {
            double ddx = pts[i - 1].x() - 2.0 * pts[i].x() + pts[i + 1].x();
            double ddy = pts[i - 1].y() - 2.0 * pts[i].y() + pts[i + 1].y();
            if (ddx * ddx + ddy * ddy > secondDiffLimitSq) {
                return false;
            }
            if (distToSegmentSq(pts[i], start, end) > chordDistLimitSq) {
                return false;
            }
        }
        return true;
    }

    private static double distToSegmentSq(Vec2 p, Vec2 a, Vec2 b) {
        double abx = b.x() - a.x();
        double aby = b.y() - a.y();
        double lenSq = abx * abx + aby * aby;
        if (lenSq <= 1e-12) {
            return p.distSq(a);
        }
        double t = ((p.x() - a.x()) * abx + (p.y() - a.y()) * aby) / lenSq;
        t = Math.clamp(t, 0.0, 1.0);
        double projX = a.x() + t * abx;
        double projY = a.y() + t * aby;
        double dx = p.x() - projX;
        double dy = p.y() - projY;
        return dx * dx + dy * dy;
    }

    private static void subdivideDeCasteljau(Vec2[] pts, Vec2[] leftOut, Vec2[] rightOut) {
        int n = pts.length;
        Vec2[] work = pts.clone();
        for (int i = 0; i < n; i++) {
            leftOut[i] = work[0];
            rightOut[n - 1 - i] = work[n - 1 - i];
            int limit = n - 1 - i;
            for (int j = 0; j < limit; j++) {
                work[j] = new Vec2(
                    0.5 * (work[j].x() + work[j + 1].x()),
                    0.5 * (work[j].y() + work[j + 1].y())
                );
            }
        }
    }

    private static Vec2 evaluateDeCasteljau(Vec2[] pts, double t) {
        int n = pts.length;
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = pts[i].x();
            ys[i] = pts[i].y();
        }
        double oneMinusT = 1.0 - t;
        for (int r = 1; r < n; r++) {
            int limit = n - r;
            for (int i = 0; i < limit; i++) {
                xs[i] = oneMinusT * xs[i] + t * xs[i + 1];
                ys[i] = oneMinusT * ys[i] + t * ys[i + 1];
            }
        }
        return new Vec2(xs[0], ys[0]);
    }

    private static Vec2 catmullPoint(Vec2 v1, Vec2 v2, Vec2 v3, Vec2 v4, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        double x = 0.5 * (
            2.0 * v2.x()
                + (-v1.x() + v3.x()) * t
                + (2.0 * v1.x() - 5.0 * v2.x() + 4.0 * v3.x() - v4.x()) * t2
                + (-v1.x() + 3.0 * v2.x() - 3.0 * v3.x() + v4.x()) * t3
        );
        double y = 0.5 * (
            2.0 * v2.y()
                + (-v1.y() + v3.y()) * t
                + (2.0 * v1.y() - 5.0 * v2.y() + 4.0 * v3.y() - v4.y()) * t2
                + (-v1.y() + 3.0 * v2.y() - 3.0 * v3.y() + v4.y()) * t3
        );
        return new Vec2(x, y);
    }

    private static void appendIfDistinct(List<Vec2> list, Vec2 point) {
        if (point == null) {
            return;
        }
        if (list.isEmpty() || list.get(list.size() - 1).distSq(point) > LEN_EPS * LEN_EPS) {
            list.add(point);
        }
    }
}
