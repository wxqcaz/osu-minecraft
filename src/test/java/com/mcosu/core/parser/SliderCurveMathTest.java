package com.mcosu.core.parser;

import com.mcosu.core.curve.SliderCurveMath;
import com.mcosu.core.curve.StandardSliderPath;
import com.mcosu.core.model.CurveType;
import com.mcosu.core.model.SliderPath;
import com.mcosu.core.model.Vec2;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SliderCurveMathTest {
    private static final double EPS = 1e-3;

    @Test
    void linearPiecewisePathExactLengthAndPositions() {
        List<Vec2> pts = List.of(
            new Vec2(0, 0),
            new Vec2(100, 0),
            new Vec2(100, 100)
        );
        StandardSliderPath path = SliderCurveMath.buildPath(CurveType.LINEAR, pts, 200.0);

        assertEquals(200.0, path.pixelLength(), EPS);
        assertVecEquals(new Vec2(0, 0), path.positionAt(0.0), EPS);
        assertVecEquals(new Vec2(50, 0), path.positionAt(0.25), EPS);
        assertVecEquals(new Vec2(100, 0), path.positionAt(0.5), EPS);
        assertVecEquals(new Vec2(100, 50), path.positionAt(0.75), EPS);
        assertVecEquals(new Vec2(100, 100), path.positionAt(1.0), EPS);
    }

    @Test
    void linearTrimmingAndExtrapolationToExactPixelLength() {
        List<Vec2> pts = List.of(new Vec2(10, 20), new Vec2(110, 20));

        // Trim shorter than control span (100 -> 60)
        StandardSliderPath trimmed = SliderCurveMath.buildPath(CurveType.LINEAR, pts, 60.0);
        assertEquals(60.0, trimmed.pixelLength(), EPS);
        assertVecEquals(new Vec2(70, 20), trimmed.endPos(), EPS);

        // Extrapolate longer than control span (100 -> 175)
        StandardSliderPath extended = SliderCurveMath.buildPath(CurveType.LINEAR, pts, 175.0);
        assertEquals(175.0, extended.pixelLength(), EPS);
        assertVecEquals(new Vec2(185, 20), extended.endPos(), EPS);
        assertVecEquals(new Vec2(97.5, 20), extended.positionAt(0.5), EPS);
    }

    @Test
    void bezierSmoothQuadraticCurve() {
        // Quadratic Bezier: B(0.5) = 0.25*(0,0) + 0.5*(100,100) + 0.25*(200,0) = (100, 50)
        List<Vec2> pts = List.of(
            new Vec2(0, 0),
            new Vec2(100, 100),
            new Vec2(200, 0)
        );
        List<Vec2> raw = SliderCurveMath.approximateBezier(pts);
        assertTrue(raw.size() > 8, "Bezier should subdivide smoothly");

        StandardSliderPath rawPath = new StandardSliderPath(raw);
        assertVecEquals(new Vec2(0, 0), rawPath.startPos(), EPS);
        assertVecEquals(new Vec2(200, 0), rawPath.endPos(), EPS);
        assertVecEquals(new Vec2(100, 50), rawPath.positionAt(0.5), 0.5);
    }

    @Test
    void bezierRedAnchorSplitsIntoIndependentSubCurves() {
        // Repeated control point at (100, 100) acts as a sharp red anchor
        Vec2 anchor = new Vec2(100, 100);
        List<Vec2> pts = List.of(
            new Vec2(0, 0),
            anchor,
            anchor,
            new Vec2(200, 0)
        );
        double expectedLength = 2.0 * Math.hypot(100, 100);
        StandardSliderPath path = SliderCurveMath.buildPath(CurveType.BEZIER, pts, expectedLength);

        assertEquals(expectedLength, path.pixelLength(), 0.05);
        // Must pass sharply through the exact red anchor at t = 0.5
        assertVecEquals(anchor, path.positionAt(0.5), 0.1);
        assertVecEquals(new Vec2(50, 50), path.positionAt(0.25), 0.1);
        assertVecEquals(new Vec2(150, 50), path.positionAt(0.75), 0.1);
    }

    @Test
    void perfectCircleSemicircleArcAccuracy() {
        // Semicircle centered at (100, 0) with radius 100: (0,0) -> (100,100) -> (200,0)
        List<Vec2> pts = List.of(
            new Vec2(0, 0),
            new Vec2(100, 100),
            new Vec2(200, 0)
        );
        double expectedArcLen = Math.PI * 100.0;
        StandardSliderPath path = SliderCurveMath.buildPath(CurveType.PERFECT, pts, expectedArcLen);

        assertEquals(expectedArcLen, path.pixelLength(), 0.2);
        assertVecEquals(new Vec2(0, 0), path.positionAt(0.0), 0.1);
        assertVecEquals(new Vec2(100, 100), path.positionAt(0.5), 0.25);
        assertVecEquals(new Vec2(200, 0), path.positionAt(1.0), 0.25);

        // Every sampled point must lie on the circle of radius 100 around (100, 0)
        Vec2 center = new Vec2(100, 0);
        for (Vec2 p : path.sampledPoints()) {
            assertEquals(100.0, p.dist(center), 0.35);
        }

        // At apex (100, 100), forward tangent should point right (angle 0)
        assertEquals(0.0, path.tangentAngleAt(0.5), 0.02);
    }

    @Test
    void perfectCircleReflexArcPassesThroughMiddlePoint() {
        // Reflex 270-degree arc on circle centered at (100, 0), radius 100:
        // (0, 0) -> (200, 0) [top/right via -Y] -> (100, 100)
        List<Vec2> pts = List.of(
            new Vec2(0, 0),
            new Vec2(200, 0),
            new Vec2(100, 100)
        );
        double expectedArcLen = 1.5 * Math.PI * 100.0;
        StandardSliderPath path = SliderCurveMath.buildPath(CurveType.PERFECT, pts, expectedArcLen);

        assertEquals(expectedArcLen, path.pixelLength(), 0.5);
        // At 2/3 along the 270-degree arc (180 degrees from start), it must pass through (200, 0)
        assertVecEquals(new Vec2(200, 0), path.positionAt(2.0 / 3.0), 0.5);
        assertVecEquals(new Vec2(100, 100), path.positionAt(1.0), 0.5);
    }

    @Test
    void perfectCircleFallsBackToBezierWhenCollinearOrWrongPointCount() {
        // Collinear 3 points -> fallback to Bezier (straight line)
        List<Vec2> collinear = List.of(
            new Vec2(0, 50),
            new Vec2(100, 50),
            new Vec2(200, 50)
        );
        StandardSliderPath collinearPath = SliderCurveMath.buildPath(CurveType.PERFECT, collinear, 200.0);
        assertEquals(200.0, collinearPath.pixelLength(), EPS);
        assertVecEquals(new Vec2(100, 50), collinearPath.positionAt(0.5), EPS);

        // 4 points passed as PERFECT -> fallback to Bezier
        List<Vec2> fourPts = List.of(
            new Vec2(0, 0),
            new Vec2(50, 100),
            new Vec2(150, 100),
            new Vec2(200, 0)
        );
        StandardSliderPath fallbackPath = SliderCurveMath.buildPath(CurveType.PERFECT, fourPts, 200.0);
        assertEquals(200.0, fallbackPath.pixelLength(), 0.1);
        assertFalse(Double.isNaN(fallbackPath.positionAt(0.5).x()));
        assertFalse(Double.isNaN(fallbackPath.positionAt(0.5).y()));
    }

    @Test
    void catmullSplinePassesThroughControlPoints() {
        List<Vec2> pts = List.of(
            new Vec2(50, 100),
            new Vec2(150, 50),
            new Vec2(250, 150),
            new Vec2(350, 100)
        );
        List<Vec2> raw = SliderCurveMath.approximateCatmull(pts);
        assertTrue(raw.size() > 100);
        assertVecEquals(pts.get(0), raw.get(0), EPS);
        assertVecEquals(pts.get(pts.size() - 1), raw.get(raw.size() - 1), EPS);

        // Interior control points must lie on the sampled Catmull polyline
        for (Vec2 cp : pts) {
            double minDist = raw.stream().mapToDouble(p -> p.dist(cp)).min().orElse(Double.MAX_VALUE);
            assertTrue(minDist < 0.01, "Catmull curve should pass through control point " + cp);
        }
    }

    @Test
    void reverseSpanMirroringAndTangentAngles() {
        List<Vec2> pts = List.of(new Vec2(0, 0), new Vec2(100, 0), new Vec2(100, 100));
        StandardSliderPath path = SliderCurveMath.buildPath(CurveType.LINEAR, pts, 200.0);

        // Even span (0) goes forward, odd span (1) mirrors backwards
        assertVecEquals(new Vec2(50, 0), path.positionAtSpan(0, 0.25), EPS);
        assertVecEquals(new Vec2(100, 50), path.positionAtSpan(1, 0.25), EPS);
        assertVecEquals(new Vec2(50, 0), path.positionAtSpan(1, 0.75), EPS);
        assertVecEquals(new Vec2(0, 0), path.positionAtSpan(1, 1.0), EPS);
        assertVecEquals(new Vec2(100, 100), path.positionAtSpan(2, 1.0), EPS);

        // Tangents along first horizontal leg and second vertical leg
        assertEquals(0.0, path.tangentAngleAt(0.25), 1e-3);
        assertEquals(Math.PI / 2.0, path.tangentAngleAt(0.75), 1e-3);

        // Reverse span tangent is flipped by PI
        double forwardStartAngle = path.tangentAngleAtSpan(0, 0.25);
        double reverseEndAngle = path.tangentAngleAtSpan(1, 0.75);
        assertEquals(Math.PI, Math.abs(reverseEndAngle - forwardStartAngle), 1e-3);

        // HardRock vertical flip view
        SliderPath flipped = path.flippedY();
        assertVecEquals(new Vec2(100, 384 - 100), flipped.endPos(), EPS);
    }

    @Test
    void zeroLengthAndDegenerateSlidersDoNotProduceNaN() {
        StandardSliderPath zeroLen = SliderCurveMath.buildPath(
            CurveType.LINEAR,
            List.of(new Vec2(128, 96), new Vec2(256, 192)),
            0.0
        );
        assertEquals(0.0, zeroLen.pixelLength(), EPS);
        assertVecEquals(new Vec2(128, 96), zeroLen.positionAt(0.0), EPS);
        assertVecEquals(new Vec2(128, 96), zeroLen.positionAt(0.5), EPS);
        assertVecEquals(new Vec2(128, 96), zeroLen.positionAt(1.0), EPS);
        assertEquals(0.0, zeroLen.tangentAngleAt(0.5), EPS);

        StandardSliderPath identicalPts = SliderCurveMath.buildPath(
            CurveType.BEZIER,
            List.of(new Vec2(200, 150), new Vec2(200, 150)),
            120.0
        );
        assertEquals(0.0, identicalPts.pixelLength(), EPS);
        assertVecEquals(new Vec2(200, 150), identicalPts.positionAt(0.5), EPS);
        assertFalse(Double.isNaN(identicalPts.tangentAngleAt(0.5)));

        StandardSliderPath emptyPts = SliderCurveMath.buildPath(CurveType.PERFECT, List.of(), 100.0);
        assertVecEquals(Vec2.ZERO, emptyPts.positionAt(0.5), EPS);
        assertFalse(Double.isNaN(emptyPts.positionAt(Double.NaN).x()));
    }

    private static void assertVecEquals(Vec2 expected, Vec2 actual, double delta) {
        assertEquals(expected.x(), actual.x(), delta, "X mismatch");
        assertEquals(expected.y(), actual.y(), delta, "Y mismatch");
    }
}
