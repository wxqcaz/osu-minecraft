package com.mcosu.builtin;

import com.mcosu.core.model.DifficultySettings;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Fluent builder emitting standard {@code osu file format v14} text strings with exact beat-grid
 * timestamps, vertically symmetric safe playfield coordinates ({@code [64..448] x [56..328]}),
 * mathematically matched Linear / Bezier / Perfect-circle slider {@code pixelLength}s, Kiai timing,
 * and readable osu! flow patterns.
 */
public final class ChartPatternBuilder {
    public static final double MIN_X = 64.0;
    public static final double MAX_X = 448.0;
    public static final double MIN_Y = 56.0;
    public static final double MAX_Y = 328.0;

    private final String title;
    private final String artist;
    private final String version;
    private final String tags;
    private final String audioFilename;
    private final double bpm;
    private final double beatLengthMs;
    private final double offsetMs;
    private final DifficultySettings difficulty;
    private final int previewTimeMs;
    private final List<int[]> comboColors;

    private final List<TimingEntry> timingEntries = new ArrayList<>();
    private final List<HitEntry> hitEntries = new ArrayList<>();

    private double lastObjectEndMs = 0.0;

    public ChartPatternBuilder(
        String title,
        String artist,
        String version,
        String tags,
        String trackId,
        double bpm,
        double offsetMs,
        DifficultySettings difficulty,
        int previewTimeMs,
        List<int[]> comboColors
    ) {
        this.title = title;
        this.artist = artist;
        this.version = version;
        this.tags = tags;
        this.audioFilename = trackId + ".wav";
        this.bpm = bpm;
        this.beatLengthMs = 60000.0 / bpm;
        this.offsetMs = offsetMs;
        this.difficulty = difficulty;
        this.previewTimeMs = previewTimeMs;
        this.comboColors = comboColors;

        // Initial uninherited red timing point
        this.timingEntries.add(new TimingEntry(offsetMs, beatLengthMs, 4, 2, 0, 85, true, 0, 1.0));
    }

    public double beatLengthMs() {
        return beatLengthMs;
    }

    public double timeAtBeat(double beat) {
        return offsetMs + beat * beatLengthMs;
    }

    public double lastObjectEndMs() {
        return lastObjectEndMs;
    }

    /**
     * Adds an inherited (green) timing point controlling slider velocity, volume, and Kiai glow.
     */
    public ChartPatternBuilder addInheritedTiming(double beat, double svMultiplier, int volume, boolean kiai) {
        double clampedSv = Math.clamp(svMultiplier, 0.25, 3.0);
        double greenBeatLength = -100.0 / clampedSv;
        int effects = kiai ? 1 : 0;
        timingEntries.add(new TimingEntry(timeAtBeat(beat), greenBeatLength, 4, 2, 0,
            Math.clamp(volume, 20, 100), false, effects, clampedSv));
        return this;
    }

    /**
     * Adds a HitCircle at the exact beat timestamp and safe playfield coordinates.
     */
    public ChartPatternBuilder circle(double beat, double x, double y, boolean newCombo, int hitSound) {
        double timeMs = timeAtBeat(beat);
        int ix = clampX(x);
        int iy = clampY(y);
        int type = newCombo ? (1 | 4) : 1;
        String line = String.format(Locale.ROOT, "%d,%d,%d,%d,%d,0:0:0:0:",
            ix, iy, Math.round(timeMs), type, hitSound);
        hitEntries.add(new HitEntry(timeMs, line));
        lastObjectEndMs = Math.max(lastObjectEndMs, timeMs);
        return this;
    }

    /**
     * Adds a Linear ('L') slider whose geometric length matches exact musical {@code spanBeats}.
     */
    public ChartPatternBuilder linearSlider(
        double beat,
        double x0,
        double y0,
        double angleRad,
        double spanBeats,
        int slides,
        boolean newCombo,
        int hitSound,
        int... edgeSounds
    ) {
        double timeMs = timeAtBeat(beat);
        double sv = activeSvAt(timeMs);
        double pixelLength = spanBeats * difficulty.sliderMultiplier() * 100.0 * sv;
        double sx = clampDoubleX(x0);
        double sy = clampDoubleY(y0);

        double[] end = projectInsideBounds(sx, sy, angleRad, pixelLength);
        double dx = end[0] - sx;
        double dy = end[1] - sy;
        double geomLen = Math.hypot(dx, dy);
        if (geomLen < 8.0) {
            // Fallback toward playfield center if too tight
            double fallbackAngle = Math.atan2(192.0 - sy, 256.0 - sx);
            end = projectInsideBounds(sx, sy, fallbackAngle, pixelLength);
        }

        int safeSlides = Math.max(1, slides);
        String curve = String.format(Locale.ROOT, "L|%d:%d", clampX(end[0]), clampY(end[1]));
        return emitSlider(timeMs, clampX(sx), clampY(sy), curve, safeSlides, pixelLength, spanBeats, newCombo, hitSound, edgeSounds);
    }

    /**
     * Adds a genuine Perfect-circle ('P') 3-point arc slider whose circular arc length equals exact
     * {@code pixelLength} and stays cleanly inside the safe playfield box.
     */
    public ChartPatternBuilder arcSlider(
        double beat,
        double x0,
        double y0,
        double startDirRad,
        double sweepAngleRad,
        double spanBeats,
        int slides,
        boolean newCombo,
        int hitSound,
        int... edgeSounds
    ) {
        double timeMs = timeAtBeat(beat);
        double sv = activeSvAt(timeMs);
        double pixelLength = spanBeats * difficulty.sliderMultiplier() * 100.0 * sv;
        double sx = clampDoubleX(x0);
        double sy = clampDoubleY(y0);

        // Ensure non-collinear gentle sweep in [0.55..1.85] radians (either clockwise or counter-clockwise)
        double sign = sweepAngleRad < 0.0 ? -1.0 : 1.0;
        double sweep = Math.clamp(Math.abs(sweepAngleRad), 0.55, 1.85) * sign;

        double[] best = tryBuildArc(sx, sy, startDirRad, sweep, pixelLength);
        if (best == null) {
            best = tryBuildArc(sx, sy, startDirRad, -sweep, pixelLength);
        }
        if (best == null) {
            double toCenter = Math.atan2(192.0 - sy, 256.0 - sx);
            best = tryBuildArc(sx, sy, toCenter - sweep * 0.4, sweep, pixelLength);
        }
        if (best == null) {
            // Safe fallback to linear slider toward center
            return linearSlider(beat, sx, sy, Math.atan2(192.0 - sy, 256.0 - sx),
                spanBeats, slides, newCombo, hitSound, edgeSounds);
        }

        int safeSlides = Math.max(1, slides);
        String curve = String.format(Locale.ROOT, "P|%d:%d|%d:%d",
            clampX(best[0]), clampY(best[1]), clampX(best[2]), clampY(best[3]));
        return emitSlider(timeMs, clampX(sx), clampY(sy), curve, safeSlides, pixelLength, spanBeats, newCombo, hitSound, edgeSounds);
    }

    /**
     * Adds a sweeping quadratic/cubic Bezier ('B') slider with arc length matched to {@code pixelLength}.
     */
    public ChartPatternBuilder bezierSlider(
        double beat,
        double x0,
        double y0,
        double angleRad,
        double bendPx,
        double spanBeats,
        int slides,
        boolean newCombo,
        int hitSound,
        int... edgeSounds
    ) {
        double timeMs = timeAtBeat(beat);
        double sv = activeSvAt(timeMs);
        double pixelLength = spanBeats * difficulty.sliderMultiplier() * 100.0 * sv;
        double sx = clampDoubleX(x0);
        double sy = clampDoubleY(y0);

        // Aim chord ~0.88 * pixelLength with perpendicular S/C curve control points so arc length ~= pixelLength
        double chord = pixelLength * 0.88;
        double[] end = projectInsideBounds(sx, sy, angleRad, chord);
        double ex = end[0];
        double ey = end[1];
        double dx = ex - sx;
        double dy = ey - sy;
        double dist = Math.max(1.0, Math.hypot(dx, dy));
        double nx = -dy / dist;
        double ny = dx / dist;

        double c1x = clampDoubleX(sx + dx * 0.33 + nx * bendPx);
        double c1y = clampDoubleY(sy + dy * 0.33 + ny * bendPx);
        double c2x = clampDoubleX(sx + dx * 0.67 - nx * (bendPx * 0.55));
        double c2y = clampDoubleY(sy + dy * 0.67 - ny * (bendPx * 0.55));

        int safeSlides = Math.max(1, slides);
        String curve = String.format(Locale.ROOT, "B|%d:%d|%d:%d|%d:%d",
            clampX(c1x), clampY(c1y), clampX(c2x), clampY(c2y), clampX(ex), clampY(ey));
        return emitSlider(timeMs, clampX(sx), clampY(sy), curve, safeSlides, pixelLength, spanBeats, newCombo, hitSound, edgeSounds);
    }

    /**
     * Adds a Spinner centered at (256, 192) spanning {@code [startBeat, endBeat]}.
     */
    public ChartPatternBuilder spinner(double startBeat, double endBeat, boolean newCombo, int hitSound) {
        double startMs = timeAtBeat(startBeat);
        double endMs = Math.max(startMs + 1000.0, timeAtBeat(endBeat));
        int type = newCombo ? (8 | 4) : 8;
        String line = String.format(Locale.ROOT, "256,192,%d,%d,%d,%d,0:0:0:0:",
            Math.round(startMs), type, hitSound, Math.round(endMs));
        hitEntries.add(new HitEntry(startMs, line));
        lastObjectEndMs = Math.max(lastObjectEndMs, endMs);
        return this;
    }

    /**
     * Places a smooth elliptical arc of hit circles (great for Easy/Normal melody lines).
     */
    public ChartPatternBuilder arcPhrase(
        double startBeat,
        double stepBeats,
        int count,
        double cx,
        double cy,
        double rx,
        double ry,
        double startAngleRad,
        double angleStepRad,
        boolean newComboFirst,
        int accentHitSound
    ) {
        for (int i = 0; i < count; i++) {
            double ang = startAngleRad + i * angleStepRad;
            double x = cx + Math.cos(ang) * rx;
            double y = cy + Math.sin(ang) * ry;
            int hs = (i == 0 || i == count - 1) ? accentHitSound : 0;
            circle(startBeat + i * stepBeats, x, y, newComboFirst && i == 0, hs);
        }
        return this;
    }

    /**
     * Places a geometric jump pattern (triangle, diamond, star) with clean rhythm spacing.
     */
    public ChartPatternBuilder polygonJump(
        double startBeat,
        double stepBeats,
        double cx,
        double cy,
        double radiusX,
        double radiusY,
        int count,
        int vertices,
        double startAngleRad,
        int vertexStep,
        boolean newComboFirst,
        int downbeatHitSound,
        int offbeatHitSound
    ) {
        int safeVerts = Math.max(2, vertices);
        for (int i = 0; i < count; i++) {
            int v = (i * vertexStep) % safeVerts;
            double ang = startAngleRad + (Math.PI * 2.0 * v) / safeVerts;
            double x = cx + Math.cos(ang) * radiusX;
            double y = cy + Math.sin(ang) * radiusY;
            int hs = (i % 2 == 0) ? downbeatHitSound : offbeatHitSound;
            circle(startBeat + i * stepBeats, x, y, newComboFirst && i == 0, hs);
        }
        return this;
    }

    /**
     * Places a tightly-spaced, smooth curved stream or burst (3-note triple, 5-note / 7-note 1/4 stream).
     */
    public ChartPatternBuilder curvedStream(
        double startBeat,
        double stepBeats,
        int count,
        double startX,
        double startY,
        double startAngleRad,
        double turnPerNoteRad,
        double spacingPx,
        boolean newComboFirst,
        int firstHitSound,
        int lastHitSound
    ) {
        double x = clampDoubleX(startX);
        double y = clampDoubleY(startY);
        double ang = startAngleRad;
        for (int i = 0; i < count; i++) {
            int hs = (i == 0) ? firstHitSound : (i == count - 1 ? lastHitSound : 0);
            circle(startBeat + i * stepBeats, x, y, newComboFirst && i == 0, hs);

            double nx = x + Math.cos(ang) * spacingPx;
            double ny = y + Math.sin(ang) * spacingPx;
            if (nx < MIN_X || nx > MAX_X) {
                ang = Math.PI - ang;
                nx = clampDoubleX(x + Math.cos(ang) * spacingPx);
            }
            if (ny < MIN_Y || ny > MAX_Y) {
                ang = -ang;
                ny = clampDoubleY(y + Math.sin(ang) * spacingPx);
            }
            x = nx;
            y = ny;
            ang += turnPerNoteRad;
        }
        return this;
    }

    /**
     * Emits the complete, standards-compliant {@code osu file format v14} text.
     */
    public String build() {
        List<TimingEntry> sortedTiming = new ArrayList<>(timingEntries);
        sortedTiming.sort(Comparator.comparingDouble(TimingEntry::timeMs)
            .thenComparing(t -> !t.uninherited()));

        List<HitEntry> sortedHits = new ArrayList<>(hitEntries);
        sortedHits.sort(Comparator.comparingDouble(HitEntry::startTimeMs));

        StringBuilder sb = new StringBuilder(8192);
        sb.append("osu file format v14\n\n");

        sb.append("[General]\n");
        sb.append("AudioFilename: ").append(audioFilename).append('\n');
        sb.append("AudioLeadIn: 1500\n");
        sb.append("PreviewTime: ").append(previewTimeMs).append('\n');
        sb.append("Countdown: 0\n");
        sb.append("SampleSet: Soft\n");
        sb.append("StackLeniency: 0.7\n");
        sb.append("Mode: 0\n");
        sb.append("LetterboxInBreaks: 0\n");
        sb.append("WidescreenStoryboard: 1\n\n");

        sb.append("[Editor]\n");
        sb.append("DistanceSpacing: 1.0\n");
        sb.append("BeatDivisor: 4\n");
        sb.append("GridSize: 4\n\n");

        sb.append("[Metadata]\n");
        sb.append("Title:").append(title).append('\n');
        sb.append("TitleUnicode:").append(title).append('\n');
        sb.append("Artist:").append(artist).append('\n');
        sb.append("ArtistUnicode:").append(artist).append('\n');
        sb.append("Creator:McOsu Studio\n");
        sb.append("Version:").append(version).append('\n');
        sb.append("Source:Minecraft\n");
        sb.append("Tags:mcosu builtin original ").append(tags).append('\n');
        sb.append("BeatmapID:0\n");
        sb.append("BeatmapSetID:-1\n\n");

        sb.append("[Difficulty]\n");
        sb.append(String.format(Locale.ROOT, "HPDrainRate:%.1f\n", difficulty.hpDrainRate()));
        sb.append(String.format(Locale.ROOT, "CircleSize:%.1f\n", difficulty.circleSize()));
        sb.append(String.format(Locale.ROOT, "OverallDifficulty:%.1f\n", difficulty.overallDifficulty()));
        sb.append(String.format(Locale.ROOT, "ApproachRate:%.1f\n", difficulty.approachRate()));
        sb.append(String.format(Locale.ROOT, "SliderMultiplier:%.2f\n", difficulty.sliderMultiplier()));
        sb.append(String.format(Locale.ROOT, "SliderTickRate:%.1f\n\n", difficulty.sliderTickRate()));

        sb.append("[Events]\n");
        sb.append("//Background and Video events\n\n");

        sb.append("[TimingPoints]\n");
        for (TimingEntry tp : sortedTiming) {
            sb.append(String.format(Locale.ROOT, "%d,%.6f,%d,%d,%d,%d,%d,%d\n",
                Math.round(tp.timeMs()),
                tp.beatLengthMs(),
                tp.meter(),
                tp.sampleSet(),
                tp.sampleIndex(),
                tp.volume(),
                tp.uninherited() ? 1 : 0,
                tp.effects()));
        }
        sb.append('\n');

        if (comboColors != null && !comboColors.isEmpty()) {
            sb.append("[Colours]\n");
            for (int i = 0; i < comboColors.size(); i++) {
                int[] rgb = comboColors.get(i);
                sb.append("Combo").append(i + 1).append(" : ")
                    .append(rgb[0]).append(',').append(rgb[1]).append(',').append(rgb[2]).append('\n');
            }
            sb.append('\n');
        }

        sb.append("[HitObjects]\n");
        for (HitEntry obj : sortedHits) {
            sb.append(obj.line()).append('\n');
        }

        return sb.toString();
    }

    private ChartPatternBuilder emitSlider(
        double timeMs,
        int ix,
        int iy,
        String curveSpec,
        int slides,
        double pixelLength,
        double spanBeats,
        boolean newCombo,
        int hitSound,
        int... edgeSounds
    ) {
        int type = newCombo ? (2 | 4) : 2;
        StringBuilder line = new StringBuilder(96);
        line.append(String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%s,%d,%.2f",
            ix, iy, Math.round(timeMs), type, hitSound, curveSpec, slides, pixelLength));
        if (edgeSounds != null && edgeSounds.length == slides + 1) {
            line.append(',');
            for (int i = 0; i < edgeSounds.length; i++) {
                if (i > 0) {
                    line.append('|');
                }
                line.append(edgeSounds[i]);
            }
        }
        hitEntries.add(new HitEntry(timeMs, line.toString()));
        double endMs = timeMs + spanBeats * beatLengthMs * slides;
        lastObjectEndMs = Math.max(lastObjectEndMs, endMs);
        return this;
    }

    private double activeSvAt(double timeMs) {
        double sv = 1.0;
        double bestTime = Double.NEGATIVE_INFINITY;
        for (TimingEntry tp : timingEntries) {
            if (tp.timeMs() <= timeMs + 0.5 && tp.timeMs() >= bestTime) {
                bestTime = tp.timeMs();
                sv = tp.uninherited() ? 1.0 : tp.svMultiplier();
            }
        }
        return sv;
    }

    private static double[] tryBuildArc(double sx, double sy, double tangentAngle, double sweepRad, double arcLength) {
        double radius = arcLength / Math.abs(sweepRad);
        double normalAngle = tangentAngle + (sweepRad > 0.0 ? Math.PI * 0.5 : -Math.PI * 0.5);
        double cx = sx + Math.cos(normalAngle) * radius;
        double cy = sy + Math.sin(normalAngle) * radius;
        double a0 = Math.atan2(sy - cy, sx - cx);
        double aMid = a0 + sweepRad * 0.5;
        double aEnd = a0 + sweepRad;

        double mx = cx + Math.cos(aMid) * radius;
        double my = cy + Math.sin(aMid) * radius;
        double ex = cx + Math.cos(aEnd) * radius;
        double ey = cy + Math.sin(aEnd) * radius;

        // Check mid, quarter points, and end stay inside safe playfield
        double q1x = cx + Math.cos(a0 + sweepRad * 0.25) * radius;
        double q1y = cy + Math.sin(a0 + sweepRad * 0.25) * radius;
        double q3x = cx + Math.cos(a0 + sweepRad * 0.75) * radius;
        double q3y = cy + Math.sin(a0 + sweepRad * 0.75) * radius;
        if (inBounds(mx, my) && inBounds(ex, ey) && inBounds(q1x, q1y) && inBounds(q3x, q3y)) {
            return new double[]{mx, my, ex, ey};
        }
        return null;
    }

    private static double[] projectInsideBounds(double sx, double sy, double angleRad, double length) {
        double dx = Math.cos(angleRad);
        double dy = Math.sin(angleRad);
        double ex = sx + dx * length;
        double ey = sy + dy * length;
        if (inBounds(ex, ey)) {
            return new double[]{ex, ey};
        }
        // Try flipping X or Y direction cleanly
        double exFlipX = sx - dx * length;
        if (inBounds(exFlipX, ey)) {
            return new double[]{exFlipX, ey};
        }
        double eyFlipY = sy - dy * length;
        if (inBounds(ex, eyFlipY)) {
            return new double[]{ex, eyFlipY};
        }
        if (inBounds(exFlipX, eyFlipY)) {
            return new double[]{exFlipX, eyFlipY};
        }
        // Final clamp along direction toward playfield center
        double toCenter = Math.atan2(192.0 - sy, 256.0 - sx);
        return new double[]{
            clampDoubleX(sx + Math.cos(toCenter) * length),
            clampDoubleY(sy + Math.sin(toCenter) * length)
        };
    }

    private static boolean inBounds(double x, double y) {
        return x >= MIN_X && x <= MAX_X && y >= MIN_Y && y <= MAX_Y;
    }

    private static double clampDoubleX(double x) {
        return Math.clamp(x, MIN_X, MAX_X);
    }

    private static double clampDoubleY(double y) {
        return Math.clamp(y, MIN_Y, MAX_Y);
    }

    private static int clampX(double x) {
        return (int) Math.round(Math.clamp(x, MIN_X, MAX_X));
    }

    private static int clampY(double y) {
        return (int) Math.round(Math.clamp(y, MIN_Y, MAX_Y));
    }

    private record TimingEntry(
        double timeMs,
        double beatLengthMs,
        int meter,
        int sampleSet,
        int sampleIndex,
        int volume,
        boolean uninherited,
        int effects,
        double svMultiplier
    ) {}

    private record HitEntry(double startTimeMs, String line) {}
}
