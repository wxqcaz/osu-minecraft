package com.mcosu.core.parser;

import com.mcosu.core.curve.SliderCurveMath;
import com.mcosu.core.curve.StandardSliderPath;
import com.mcosu.core.model.AudioSourceRef;
import com.mcosu.core.model.Beatmap;
import com.mcosu.core.model.BeatmapMetadata;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.CurveType;
import com.mcosu.core.model.DifficultySettings;
import com.mcosu.core.model.HitObject;
import com.mcosu.core.model.SliderTick;
import com.mcosu.core.model.TimingPoint;
import com.mcosu.core.model.Vec2;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Pure-Java parser for standard osu! {@code .osu} beatmap files (v3 through v14+).
 * Supports UTF-8 BOM, CRLF/LF endings, {@code //} comments, timing/SV points,
 * combo color palettes, slider curve math, slider ticks, edge hitsounds, stack leniency,
 * and star rating calculation.
 */
public final class OsuBeatmapParser {
    private static final double STACK_DISTANCE = 3.0;
    private static final double MIN_TICK_END_MARGIN_MS = 10.0;
    private static final int MAX_TICKS_PER_SPAN = 1000;
    private static final int MAX_TOTAL_TICKS_PER_SLIDER = 2000;
    private static final int MAX_SLIDES = 1000;
    private static final double MAX_SLIDER_PIXEL_LENGTH = 10_000.0;
    private static final double MAX_ABS_COORD = 4096.0;

    private OsuBeatmapParser() {}

    public static Beatmap parseFull(String osuContent, String id, AudioSourceRef audioRef) {
        return parseFull(osuContent, id, audioRef, null, null, false);
    }

    public static Beatmap parseFull(
        String osuContent,
        String id,
        AudioSourceRef audioRef,
        Path sourcePath,
        String zipEntryName,
        boolean builtin
    ) {
        return parseInternal(osuContent, id, ignored -> audioRef, sourcePath, zipEntryName, builtin).beatmap();
    }

    public static Beatmap parseFull(
        String osuContent,
        String id,
        Function<String, AudioSourceRef> audioRefResolver,
        Path sourcePath,
        String zipEntryName,
        boolean builtin
    ) {
        return parseInternal(osuContent, id, audioRefResolver, sourcePath, zipEntryName, builtin).beatmap();
    }

    public static Beatmap parseFull(
        InputStream in,
        String id,
        AudioSourceRef audioRef,
        Path sourcePath,
        String zipEntryName,
        boolean builtin
    ) throws IOException {
        String content = readUtf8(in);
        return parseFull(content, id, audioRef, sourcePath, zipEntryName, builtin);
    }

    public static BeatmapSummary parseSummary(
        String osuContent,
        String id,
        AudioSourceRef audioRef,
        Path sourcePath,
        String zipEntryName,
        boolean builtin
    ) {
        return parseFull(osuContent, id, audioRef, sourcePath, zipEntryName, builtin).summary();
    }

    /**
     * Parses a beatmap summary only if it targets osu!standard ({@code Mode == 0}).
     * Non-standard modes (Taiko/Catch/Mania) return {@link Optional#empty()}.
     */
    public static Optional<BeatmapSummary> parseStandardSummary(
        String osuContent,
        String id,
        Function<String, AudioSourceRef> audioRefResolver,
        Path sourcePath,
        String zipEntryName,
        boolean builtin
    ) {
        if (osuContent == null || osuContent.isBlank()) {
            return Optional.empty();
        }
        ParsedResult result = parseInternal(osuContent, id, audioRefResolver, sourcePath, zipEntryName, builtin);
        if (result.mode() != 0) {
            return Optional.empty();
        }
        return Optional.of(result.beatmap().summary());
    }

    /**
     * Fast scan of {@code [General]} to read the beatmap game mode ({@code 0} = osu!standard).
     */
    public static int extractMode(String osuContent) {
        if (osuContent == null || osuContent.isEmpty()) {
            return 0;
        }
        String section = "";
        int pos = 0;
        int len = osuContent.length();
        while (pos < len) {
            int nl = osuContent.indexOf('\n', pos);
            int end = nl < 0 ? len : nl;
            String line = stripBomAndTrim(osuContent.substring(pos, end), pos == 0);
            pos = nl < 0 ? len : nl + 1;

            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                if (section.equals("hitobjects")) {
                    break;
                }
                continue;
            }
            if (section.equals("general")) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim();
                    if (key.equalsIgnoreCase("Mode")) {
                        return parseIntLenient(line.substring(colon + 1).trim(), 0);
                    }
                }
            }
        }
        return 0;
    }

    /**
     * Fast scan of {@code [General]} to extract {@code AudioFilename}.
     */
    public static String extractAudioFilename(String osuContent) {
        if (osuContent == null || osuContent.isEmpty()) {
            return "";
        }
        String section = "";
        int pos = 0;
        int len = osuContent.length();
        while (pos < len) {
            int nl = osuContent.indexOf('\n', pos);
            int end = nl < 0 ? len : nl;
            String line = stripBomAndTrim(osuContent.substring(pos, end), pos == 0);
            pos = nl < 0 ? len : nl + 1;

            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                if (section.equals("hitobjects")) {
                    break;
                }
                continue;
            }
            if (section.equals("general")) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim();
                    if (key.equalsIgnoreCase("AudioFilename")) {
                        return line.substring(colon + 1).trim();
                    }
                }
            }
        }
        return "";
    }

    /**
     * Video background metadata parsed from an osu! {@code [Events]} section.
     */
    public record VideoInfo(String filename, int offsetMs) {
        public static final VideoInfo EMPTY = new VideoInfo("", 0);

        public VideoInfo {
            filename = filename == null ? "" : filename;
        }

        public boolean isPresent() {
            return !filename.isBlank();
        }
    }

    /**
     * Fast scan of {@code [Events]} to extract the beatmap background image filename
     * (handles quoted and unquoted filenames in {@code 0,0,"bg.jpg",0,0} or {@code Background,0,bg.jpg}).
     */
    public static String extractBackgroundFilename(String osuContent) {
        if (osuContent == null || osuContent.isEmpty()) {
            return "";
        }
        String section = "";
        int pos = 0;
        int len = osuContent.length();
        while (pos < len) {
            int nl = osuContent.indexOf('\n', pos);
            int end = nl < 0 ? len : nl;
            String line = stripBomAndTrim(osuContent.substring(pos, end), pos == 0);
            pos = nl < 0 ? len : nl + 1;

            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                if (section.equals("timingpoints") || section.equals("hitobjects")) {
                    break;
                }
                continue;
            }
            if (section.equals("events")) {
                String bg = parseBackgroundEvent(line);
                if (!bg.isEmpty()) {
                    return bg;
                }
            }
        }
        return "";
    }

    /**
     * Fast scan of {@code [Events]} to extract a beatmap video entry
     * ({@code Video,<offsetMs>,"<filename>"} or {@code 1,<offsetMs>,"<filename>"}).
     */
    public static VideoInfo extractVideoInfo(String osuContent) {
        if (osuContent == null || osuContent.isEmpty()) {
            return VideoInfo.EMPTY;
        }
        String section = "";
        int pos = 0;
        int len = osuContent.length();
        while (pos < len) {
            int nl = osuContent.indexOf('\n', pos);
            int end = nl < 0 ? len : nl;
            String line = stripBomAndTrim(osuContent.substring(pos, end), pos == 0);
            pos = nl < 0 ? len : nl + 1;

            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                if (section.equals("timingpoints") || section.equals("hitobjects")) {
                    break;
                }
                continue;
            }
            if (section.equals("events")) {
                VideoInfo info = parseVideoEvent(line);
                if (info.isPresent()) {
                    return info;
                }
            }
        }
        return VideoInfo.EMPTY;
    }

    private record ParsedResult(int mode, Beatmap beatmap) {}

    private static ParsedResult parseInternal(
        String osuContent,
        String id,
        Function<String, AudioSourceRef> audioRefResolver,
        Path sourcePath,
        String zipEntryName,
        boolean builtin
    ) {
        String safeContent = osuContent == null ? "" : osuContent;
        String[] rawLines = safeContent.split("\\r?\\n|\\r");

        // [General]
        String audioFilename = "";
        int audioLeadInMs = 0;
        int previewTimeMs = -1;
        double stackLeniency = 0.7;
        int mode = 0;

        // [Metadata]
        String title = "";
        String titleUnicode = "";
        String artist = "";
        String artistUnicode = "";
        String creator = "";
        String version = "";
        String source = "";
        String tags = "";

        // [Difficulty]
        double hpDrainRate = 5.0;
        double circleSize = 4.0;
        double overallDifficulty = 5.0;
        Double approachRateOpt = null;
        double sliderMultiplier = 1.4;
        double sliderTickRate = 1.0;

        // [Events]
        String backgroundFilename = "";
        VideoInfo videoInfo = VideoInfo.EMPTY;

        // [TimingPoints], [Colours], [HitObjects]
        List<TimingPoint> timingPoints = new ArrayList<>();
        TreeMap<Integer, Integer> comboColorMap = new TreeMap<>();
        List<String> hitObjectLines = new ArrayList<>();

        String section = "";
        for (int i = 0; i < rawLines.length; i++) {
            String line = stripBomAndTrim(rawLines[i], i == 0);
            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                continue;
            }

            switch (section) {
                case "general" -> {
                    int colon = line.indexOf(':');
                    if (colon <= 0) {
                        break;
                    }
                    String key = line.substring(0, colon).trim();
                    String val = line.substring(colon + 1).trim();
                    switch (key.toLowerCase(Locale.ROOT)) {
                        case "audiofilename" -> audioFilename = val;
                        case "audioleadin" -> audioLeadInMs = Math.max(0, parseIntLenient(val, 0));
                        case "previewtime" -> previewTimeMs = parseIntLenient(val, -1);
                        case "stackleniency" -> stackLeniency = Math.clamp(parseDoubleLenient(val, 0.7), 0.0, 1.0);
                        case "mode" -> mode = parseIntLenient(val, 0);
                        default -> {}
                    }
                }
                case "metadata" -> {
                    int colon = line.indexOf(':');
                    if (colon <= 0) {
                        break;
                    }
                    String key = line.substring(0, colon).trim();
                    String val = line.substring(colon + 1).trim();
                    switch (key.toLowerCase(Locale.ROOT)) {
                        case "title" -> title = val;
                        case "titleunicode" -> titleUnicode = val;
                        case "artist" -> artist = val;
                        case "artistunicode" -> artistUnicode = val;
                        case "creator" -> creator = val;
                        case "version" -> version = val;
                        case "source" -> source = val;
                        case "tags" -> tags = val;
                        default -> {}
                    }
                }
                case "difficulty" -> {
                    int colon = line.indexOf(':');
                    if (colon <= 0) {
                        break;
                    }
                    String key = line.substring(0, colon).trim();
                    String val = line.substring(colon + 1).trim();
                    switch (key.toLowerCase(Locale.ROOT)) {
                        case "hpdrainrate" -> hpDrainRate = parseDoubleLenient(val, 5.0);
                        case "circlesize" -> circleSize = parseDoubleLenient(val, 4.0);
                        case "overalldifficulty" -> overallDifficulty = parseDoubleLenient(val, 5.0);
                        case "approachrate" -> approachRateOpt = parseDoubleLenient(val, overallDifficulty);
                        case "slidermultiplier" -> sliderMultiplier = parseDoubleLenient(val, 1.4);
                        case "slidertickrate" -> sliderTickRate = parseDoubleLenient(val, 1.0);
                        default -> {}
                    }
                }
                case "events" -> {
                    if (backgroundFilename.isEmpty()) {
                        String bg = parseBackgroundEvent(line);
                        if (!bg.isEmpty()) {
                            backgroundFilename = bg;
                        }
                    }
                    if (!videoInfo.isPresent()) {
                        VideoInfo parsedVideo = parseVideoEvent(line);
                        if (parsedVideo.isPresent()) {
                            videoInfo = parsedVideo;
                        }
                    }
                }
                case "timingpoints" -> {
                    TimingPoint tp = parseTimingPoint(line);
                    if (tp != null) {
                        timingPoints.add(tp);
                    }
                }
                case "colours", "colors" -> parseComboColor(line, comboColorMap);
                case "hitobjects" -> hitObjectLines.add(line);
                default -> {}
            }
        }

        // Legacy maps (v3-v9) omit ApproachRate -> fallback to OverallDifficulty
        double approachRate = (approachRateOpt != null) ? approachRateOpt : overallDifficulty;
        DifficultySettings difficulty = new DifficultySettings(
            hpDrainRate, circleSize, overallDifficulty, approachRate, sliderMultiplier, sliderTickRate
        );
        BeatmapMetadata metadata = new BeatmapMetadata(
            title, titleUnicode, artist, artistUnicode, creator, version, source, tags
        );

        // Sort timing points stably by timestamp (uninherited red lines before inherited green lines at equal time)
        timingPoints.sort(
            Comparator.comparingDouble(TimingPoint::timeMs)
                .thenComparing((a, b) -> Boolean.compare(b.uninherited(), a.uninherited()))
        );
        boolean hasUninherited = false;
        for (TimingPoint tp : timingPoints) {
            if (tp.uninherited() && tp.beatLengthMs() > 0.0) {
                hasUninherited = true;
                break;
            }
        }
        if (!hasUninherited) {
            timingPoints.add(0, TimingPoint.DEFAULT);
        }

        List<Integer> comboColors = comboColorMap.isEmpty()
            ? Beatmap.DEFAULT_COMBO_COLORS
            : List.copyOf(comboColorMap.values());

        // Parse raw hit objects, sort stably by startTimeMs, assign combo numbers/colors, then apply stacking
        List<RawHitObject> rawObjects = new ArrayList<>(hitObjectLines.size());
        for (String hoLine : hitObjectLines) {
            RawHitObject parsed = parseRawHitObject(hoLine);
            if (parsed != null) {
                rawObjects.add(parsed);
            }
        }
        rawObjects.sort(Comparator.comparingDouble(o -> o.startTimeMs));

        List<HitObject> hitObjects = buildHitObjects(rawObjects, timingPoints, difficulty, comboColors.size());
        hitObjects = applyStackLeniency(hitObjects, difficulty, stackLeniency);

        int circleCount = 0;
        int sliderCount = 0;
        int spinnerCount = 0;
        double maxEndTimeMs = 0.0;
        for (HitObject obj : hitObjects) {
            if (obj instanceof HitObject.HitCircle) {
                circleCount++;
            } else if (obj instanceof HitObject.SliderObject) {
                sliderCount++;
            } else if (obj instanceof HitObject.SpinnerObject) {
                spinnerCount++;
            }
            if (obj.endTimeMs() > maxEndTimeMs) {
                maxEndTimeMs = obj.endTimeMs();
            }
        }

        BpmStats bpmStats = computeBpmStats(timingPoints, hitObjects, maxEndTimeMs);
        double starRating = StarRatingCalculator.calculate(difficulty, hitObjects);
        long lengthMs = Math.max(0L, Math.round(maxEndTimeMs));

        String effectiveId = (id != null && !id.isBlank())
            ? id
            : (metadata.displayArtist() + "-" + metadata.displayTitle() + "-" + metadata.displayVersion());
        AudioSourceRef audioRef = audioRefResolver == null ? null : audioRefResolver.apply(audioFilename);

        BeatmapSummary summary = new BeatmapSummary(
            effectiveId,
            metadata,
            difficulty,
            starRating,
            bpmStats.dominantBpm(),
            bpmStats.minBpm(),
            bpmStats.maxBpm(),
            lengthMs,
            previewTimeMs,
            hitObjects.size(),
            circleCount,
            sliderCount,
            spinnerCount,
            builtin,
            audioRef,
            sourcePath,
            zipEntryName,
            videoInfo.filename(),
            videoInfo.offsetMs()
        );

        Beatmap beatmap = new Beatmap(
            effectiveId,
            metadata,
            difficulty,
            audioLeadInMs,
            previewTimeMs,
            stackLeniency,
            audioFilename,
            backgroundFilename,
            comboColors,
            timingPoints,
            hitObjects,
            audioRef,
            summary,
            videoInfo.filename(),
            videoInfo.offsetMs()
        );

        return new ParsedResult(mode, beatmap);
    }

    private static List<HitObject> buildHitObjects(
        List<RawHitObject> rawObjects,
        List<TimingPoint> timingPoints,
        DifficultySettings difficulty,
        int paletteSize
    ) {
        int safePalette = Math.max(1, paletteSize);
        List<HitObject> result = new ArrayList<>(rawObjects.size());

        int comboColorIndex = 0;
        int comboNumber = 0;
        boolean forceNewCombo = true;
        boolean isFirstPlayable = true;

        for (int index = 0; index < rawObjects.size(); index++) {
            RawHitObject raw = rawObjects.get(index);
            int type = raw.type;
            boolean isCircle = (type & 1) != 0;
            boolean isSlider = (type & 2) != 0;
            boolean newCombo = (type & 4) != 0;
            boolean isSpinner = (type & 8) != 0;
            int colorSkip = (type >> 4) & 0x7;

            if (isSpinner) {
                double endTime = Math.max(raw.startTimeMs, raw.spinnerEndTimeMs);
                result.add(new HitObject.SpinnerObject(
                    index,
                    raw.startTimeMs,
                    endTime,
                    newCombo,
                    1,
                    comboColorIndex,
                    raw.hitSound
                ));
                forceNewCombo = true;
                continue;
            }

            if (isFirstPlayable || newCombo || forceNewCombo) {
                if (isFirstPlayable) {
                    comboColorIndex = Math.floorMod(colorSkip, safePalette);
                    isFirstPlayable = false;
                } else {
                    comboColorIndex = Math.floorMod(comboColorIndex + 1 + colorSkip, safePalette);
                }
                comboNumber = 1;
                forceNewCombo = false;
            } else {
                comboNumber++;
            }

            if (isSlider) {
                result.add(buildSlider(index, raw, comboNumber, comboColorIndex, newCombo, timingPoints, difficulty));
            } else if (isCircle || !isSpinner) {
                result.add(new HitObject.HitCircle(
                    index,
                    raw.startTimeMs,
                    raw.startPos,
                    newCombo,
                    comboNumber,
                    comboColorIndex,
                    raw.hitSound
                ));
            }
        }
        return result;
    }

    private static HitObject.SliderObject buildSlider(
        int index,
        RawHitObject raw,
        int comboNumber,
        int comboColorIndex,
        boolean newCombo,
        List<TimingPoint> timingPoints,
        DifficultySettings difficulty
    ) {
        TimingPoint red = uninheritedTimingPointAt(timingPoints, raw.startTimeMs);
        TimingPoint active = timingPointAt(timingPoints, raw.startTimeMs);

        double beatLengthMs = red.beatLengthMs() > 0.0 ? red.beatLengthMs() : 500.0;
        double svMultiplier = active.svMultiplier();

        int slides = Math.clamp(raw.slides, 1, MAX_SLIDES);
        double pixelLength = (!Double.isFinite(raw.pixelLength) || raw.pixelLength <= 0.0)
            ? 0.0
            : Math.min(raw.pixelLength, MAX_SLIDER_PIXEL_LENGTH);

        double denominator = difficulty.sliderMultiplier() * 100.0 * svMultiplier;
        double spanDurationMs = (denominator > 1e-9 && pixelLength > 0.0)
            ? (pixelLength / denominator) * beatLengthMs
            : 0.0;
        if (!Double.isFinite(spanDurationMs) || spanDurationMs < 0.0) {
            spanDurationMs = 0.0;
        }

        double endTimeMs = raw.startTimeMs + spanDurationMs * slides;
        if (!Double.isFinite(endTimeMs) || endTimeMs < raw.startTimeMs) {
            endTimeMs = raw.startTimeMs;
        }

        StandardSliderPath path = SliderCurveMath.buildPath(raw.curveType, raw.controlPoints, pixelLength);
        Vec2 endPos = path.positionAtSpan(slides - 1, 1.0);

        List<SliderTick> ticks = generateSliderTicks(
            raw.startTimeMs,
            spanDurationMs,
            slides,
            beatLengthMs,
            difficulty.sliderTickRate(),
            path
        );

        List<Integer> edgeSounds = normalizeEdgeSounds(raw.edgeSounds, slides, raw.hitSound);

        return new HitObject.SliderObject(
            index,
            raw.startTimeMs,
            endTimeMs,
            path.startPos(),
            endPos,
            newCombo,
            comboNumber,
            comboColorIndex,
            raw.hitSound,
            raw.curveType,
            raw.controlPoints,
            slides,
            pixelLength,
            spanDurationMs,
            path,
            ticks,
            edgeSounds
        );
    }

    private static List<SliderTick> generateSliderTicks(
        double startTimeMs,
        double spanDurationMs,
        int slides,
        double beatLengthMs,
        double sliderTickRate,
        StandardSliderPath path
    ) {
        if (spanDurationMs <= MIN_TICK_END_MARGIN_MS || beatLengthMs <= 0.0 || sliderTickRate <= 0.0) {
            return List.of();
        }
        double tickIntervalMs = beatLengthMs / sliderTickRate;
        if (!Double.isFinite(tickIntervalMs) || tickIntervalMs < 1.0) {
            return List.of();
        }

        // Compute forward-span tick fractions once; odd spans visit the exact same physical dots in reverse
        List<Double> forwardProgresses = new ArrayList<>();
        for (int k = 1; k <= MAX_TICKS_PER_SPAN; k++) {
            double elapsed = k * tickIntervalMs;
            if (spanDurationMs - elapsed < MIN_TICK_END_MARGIN_MS) {
                break;
            }
            double progress = elapsed / spanDurationMs;
            if (progress > 0.0 && progress < 1.0) {
                forwardProgresses.add(progress);
            }
        }
        if (forwardProgresses.isEmpty()) {
            return List.of();
        }

        int initialCap = (int) Math.min((long) forwardProgresses.size() * slides, MAX_TOTAL_TICKS_PER_SLIDER);
        List<SliderTick> ticks = new ArrayList<>(initialCap);
        for (int span = 0; span < slides && ticks.size() < MAX_TOTAL_TICKS_PER_SLIDER; span++) {
            double spanStartMs = startTimeMs + span * spanDurationMs;
            boolean reversed = (span & 1) == 1;
            if (!reversed) {
                for (double p : forwardProgresses) {
                    if (ticks.size() >= MAX_TOTAL_TICKS_PER_SLIDER) {
                        break;
                    }
                    double timeMs = spanStartMs + p * spanDurationMs;
                    Vec2 pos = path.positionAt(p);
                    ticks.add(new SliderTick(timeMs, pos, span));
                }
            } else {
                for (int i = forwardProgresses.size() - 1; i >= 0; i--) {
                    if (ticks.size() >= MAX_TOTAL_TICKS_PER_SLIDER) {
                        break;
                    }
                    double forwardP = forwardProgresses.get(i);
                    double spanP = 1.0 - forwardP;
                    double timeMs = spanStartMs + spanP * spanDurationMs;
                    Vec2 pos = path.positionAtSpan(span, spanP);
                    ticks.add(new SliderTick(timeMs, pos, span));
                }
            }
        }
        return ticks;
    }

    private static List<Integer> normalizeEdgeSounds(List<Integer> parsed, int slides, int fallbackHitSound) {
        int required = slides + 1;
        List<Integer> out = new ArrayList<>(required);
        for (int i = 0; i < required; i++) {
            if (parsed != null && i < parsed.size()) {
                out.add(parsed.get(i));
            } else {
                out.add(fallbackHitSound);
            }
        }
        return out;
    }

    /**
     * osu!standard stack leniency pass: objects stacked within {@code STACK_DISTANCE} pixels
     * and within {@code preemptMs * stackLeniency} ms are shifted up-left by
     * {@code stackHeight * (circleRadius / 10.0)}.
     */
    private static List<HitObject> applyStackLeniency(
        List<HitObject> objects,
        DifficultySettings difficulty,
        double stackLeniency
    ) {
        int n = objects.size();
        if (n < 2 || stackLeniency <= 0.0) {
            return objects;
        }

        double ar = difficulty.approachRate();
        double preemptMs = (ar < 5.0)
            ? 1200.0 + 600.0 * (5.0 - ar) / 5.0
            : (ar == 5.0 ? 1200.0 : 1200.0 - 750.0 * (ar - 5.0) / 5.0);
        double stackThresholdMs = preemptMs * stackLeniency;
        if (stackThresholdMs <= 0.0) {
            return objects;
        }

        int[] stackHeights = new int[n];

        for (int i = n - 1; i > 0; i--) {
            int objectIIdx = i;
            HitObject objectI = objects.get(objectIIdx);

            if (stackHeights[objectIIdx] != 0 || objectI instanceof HitObject.SpinnerObject) {
                continue;
            }

            if (objectI instanceof HitObject.HitCircle) {
                for (int j = i - 1; j >= 0; j--) {
                    HitObject objectN = objects.get(j);
                    if (objectN instanceof HitObject.SpinnerObject) {
                        continue;
                    }
                    if (objectI.startTimeMs() - objectN.endTimeMs() > stackThresholdMs) {
                        break;
                    }

                    if (objectN instanceof HitObject.SliderObject
                        && objectN.endPos().dist(objectI.startPos()) < STACK_DISTANCE) {
                        int offset = stackHeights[objectIIdx] - stackHeights[j] + 1;
                        for (int k = j + 1; k <= i; k++) {
                            HitObject objectK = objects.get(k);
                            if (objectN.endPos().dist(objectK.startPos()) < STACK_DISTANCE) {
                                stackHeights[k] -= offset;
                            }
                        }
                        break;
                    }

                    if (objectN.startPos().dist(objectI.startPos()) < STACK_DISTANCE) {
                        stackHeights[j] = stackHeights[objectIIdx] + 1;
                        objectIIdx = j;
                        objectI = objectN;
                    }
                }
            } else if (objectI instanceof HitObject.SliderObject) {
                for (int j = i - 1; j >= 0; j--) {
                    HitObject objectN = objects.get(j);
                    if (objectN instanceof HitObject.SpinnerObject) {
                        continue;
                    }
                    if (objectI.startTimeMs() - objectN.startTimeMs() > stackThresholdMs) {
                        break;
                    }
                    if (objectN.endPos().dist(objectI.startPos()) < STACK_DISTANCE) {
                        stackHeights[j] = stackHeights[objectIIdx] + 1;
                        objectIIdx = j;
                        objectI = objectN;
                    }
                }
            }
        }

        double circleRadius = 54.4 - 4.48 * difficulty.circleSize();
        double stackOffset = circleRadius / 10.0;

        boolean anyStacked = false;
        for (int h : stackHeights) {
            if (h != 0) {
                anyStacked = true;
                break;
            }
        }
        if (!anyStacked) {
            return objects;
        }

        List<HitObject> shifted = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            HitObject obj = objects.get(i);
            int h = stackHeights[i];
            if (h == 0 || obj instanceof HitObject.SpinnerObject) {
                shifted.add(obj);
                continue;
            }
            Vec2 delta = new Vec2(-h * stackOffset, -h * stackOffset);
            if (obj instanceof HitObject.HitCircle circle) {
                shifted.add(new HitObject.HitCircle(
                    circle.index(),
                    circle.startTimeMs(),
                    circle.startPos().add(delta),
                    circle.newCombo(),
                    circle.comboNumber(),
                    circle.comboColorIndex(),
                    circle.hitSound()
                ));
            } else if (obj instanceof HitObject.SliderObject slider) {
                List<Vec2> shiftedControlPoints = new ArrayList<>(slider.controlPoints().size());
                for (Vec2 cp : slider.controlPoints()) {
                    shiftedControlPoints.add(cp.add(delta));
                }
                StandardSliderPath shiftedPath = (slider.path() instanceof StandardSliderPath stdPath)
                    ? stdPath.translated(delta)
                    : SliderCurveMath.buildPath(slider.curveType(), shiftedControlPoints, slider.pixelLength());

                List<SliderTick> shiftedTicks = new ArrayList<>(slider.ticks().size());
                for (SliderTick tick : slider.ticks()) {
                    shiftedTicks.add(new SliderTick(tick.timeMs(), tick.position().add(delta), tick.spanIndex()));
                }

                shifted.add(new HitObject.SliderObject(
                    slider.index(),
                    slider.startTimeMs(),
                    slider.endTimeMs(),
                    slider.startPos().add(delta),
                    slider.endPos().add(delta),
                    slider.newCombo(),
                    slider.comboNumber(),
                    slider.comboColorIndex(),
                    slider.hitSound(),
                    slider.curveType(),
                    shiftedControlPoints,
                    slider.slides(),
                    slider.pixelLength(),
                    slider.spanDurationMs(),
                    shiftedPath,
                    shiftedTicks,
                    slider.edgeSounds()
                ));
            }
        }
        return shifted;
    }

    private record BpmStats(double dominantBpm, double minBpm, double maxBpm) {}

    private static BpmStats computeBpmStats(
        List<TimingPoint> timingPoints,
        List<HitObject> hitObjects,
        double maxEndTimeMs
    ) {
        List<TimingPoint> redLines = new ArrayList<>();
        for (TimingPoint tp : timingPoints) {
            if (tp.uninherited() && tp.beatLengthMs() > 0.0) {
                redLines.add(tp);
            }
        }
        if (redLines.isEmpty()) {
            return new BpmStats(120.0, 120.0, 120.0);
        }

        double minBpm = Double.POSITIVE_INFINITY;
        double maxBpm = Double.NEGATIVE_INFINITY;
        for (TimingPoint red : redLines) {
            double bpm = red.bpm();
            if (bpm > 0.0 && Double.isFinite(bpm)) {
                minBpm = Math.min(minBpm, bpm);
                maxBpm = Math.max(maxBpm, bpm);
            }
        }
        if (!Double.isFinite(minBpm)) {
            return new BpmStats(120.0, 120.0, 120.0);
        }
        if (redLines.size() == 1 || hitObjects.isEmpty()) {
            double firstBpm = redLines.get(0).bpm();
            return new BpmStats(firstBpm, minBpm, maxBpm);
        }

        double mapEnd = Math.max(maxEndTimeMs, redLines.get(redLines.size() - 1).timeMs());
        Map<Long, Double> durationByRoundedBpm = new HashMap<>();
        Map<Long, Double> actualBpmByKey = new HashMap<>();

        for (int i = 0; i < redLines.size(); i++) {
            TimingPoint curr = redLines.get(i);
            double nextTime = (i + 1 < redLines.size()) ? redLines.get(i + 1).timeMs() : mapEnd;
            double dur = Math.max(0.0, nextTime - curr.timeMs());
            double bpm = curr.bpm();
            long key = Math.round(bpm * 100.0);
            durationByRoundedBpm.merge(key, dur, Double::sum);
            actualBpmByKey.putIfAbsent(key, bpm);
        }

        double dominantBpm = redLines.get(0).bpm();
        double bestDuration = -1.0;
        for (Map.Entry<Long, Double> entry : durationByRoundedBpm.entrySet()) {
            if (entry.getValue() > bestDuration) {
                bestDuration = entry.getValue();
                dominantBpm = actualBpmByKey.get(entry.getKey());
            }
        }
        return new BpmStats(dominantBpm, minBpm, maxBpm);
    }

    private static TimingPoint timingPointAt(List<TimingPoint> timingPoints, double timeMs) {
        if (timingPoints.isEmpty()) {
            return TimingPoint.DEFAULT;
        }
        TimingPoint active = timingPoints.get(0);
        for (TimingPoint tp : timingPoints) {
            if (tp.timeMs() <= timeMs) {
                active = tp;
            } else {
                break;
            }
        }
        return active;
    }

    private static TimingPoint uninheritedTimingPointAt(List<TimingPoint> timingPoints, double timeMs) {
        TimingPoint first = null;
        TimingPoint active = null;
        for (TimingPoint tp : timingPoints) {
            if (!tp.uninherited() || tp.beatLengthMs() <= 0.0) {
                continue;
            }
            if (first == null) {
                first = tp;
            }
            if (tp.timeMs() <= timeMs) {
                active = tp;
            } else {
                break;
            }
        }
        if (active != null) {
            return active;
        }
        return first != null ? first : TimingPoint.DEFAULT;
    }

    private static String parseBackgroundEvent(String line) {
        int firstComma = line.indexOf(',');
        if (firstComma <= 0) {
            return "";
        }
        String eventType = line.substring(0, firstComma).trim();
        if (!eventType.equals("0") && !eventType.equalsIgnoreCase("Background")) {
            return "";
        }
        int secondComma = line.indexOf(',', firstComma + 1);
        if (secondComma < 0 || secondComma + 1 >= line.length()) {
            return "";
        }
        String rest = line.substring(secondComma + 1).trim();
        if (rest.startsWith("\"")) {
            int closeQuote = rest.indexOf('"', 1);
            if (closeQuote > 1) {
                return rest.substring(1, closeQuote).trim();
            }
        }
        int thirdComma = rest.indexOf(',');
        String rawFile = thirdComma >= 0 ? rest.substring(0, thirdComma) : rest;
        rawFile = rawFile.trim();
        if (rawFile.length() >= 2 && rawFile.startsWith("\"") && rawFile.endsWith("\"")) {
            rawFile = rawFile.substring(1, rawFile.length() - 1);
        }
        return rawFile.trim();
    }

    private static VideoInfo parseVideoEvent(String line) {
        int firstComma = line.indexOf(',');
        if (firstComma <= 0) {
            return VideoInfo.EMPTY;
        }
        String eventType = line.substring(0, firstComma).trim();
        if (!eventType.equals("1") && !eventType.equalsIgnoreCase("Video")) {
            return VideoInfo.EMPTY;
        }
        int secondComma = line.indexOf(',', firstComma + 1);
        if (secondComma < 0 || secondComma + 1 >= line.length()) {
            return VideoInfo.EMPTY;
        }
        int offsetMs = parseIntLenient(line.substring(firstComma + 1, secondComma).trim(), 0);
        String rest = line.substring(secondComma + 1).trim();
        String filename;
        if (rest.startsWith("\"")) {
            int closeQuote = rest.indexOf('"', 1);
            if (closeQuote > 1) {
                filename = rest.substring(1, closeQuote).trim();
            } else {
                return VideoInfo.EMPTY;
            }
        } else {
            int thirdComma = rest.indexOf(',');
            String rawFile = thirdComma >= 0 ? rest.substring(0, thirdComma) : rest;
            rawFile = rawFile.trim();
            if (rawFile.length() >= 2 && rawFile.startsWith("\"") && rawFile.endsWith("\"")) {
                rawFile = rawFile.substring(1, rawFile.length() - 1);
            }
            filename = rawFile.trim();
        }
        if (filename.isEmpty()) {
            return VideoInfo.EMPTY;
        }
        return new VideoInfo(filename, offsetMs);
    }

    private static TimingPoint parseTimingPoint(String line) {
        String[] parts = line.split(",");
        if (parts.length < 2) {
            return null;
        }
        double timeMs = parseDoubleLenient(parts[0].trim(), Double.NaN);
        double beatLengthMs = parseDoubleLenient(parts[1].trim(), Double.NaN);
        if (!Double.isFinite(timeMs) || !Double.isFinite(beatLengthMs) || beatLengthMs == 0.0) {
            return null;
        }
        int meter = parts.length > 2 ? Math.max(1, parseIntLenient(parts[2].trim(), 4)) : 4;
        int sampleSet = parts.length > 3 ? parseIntLenient(parts[3].trim(), 1) : 1;
        int sampleIndex = parts.length > 4 ? parseIntLenient(parts[4].trim(), 0) : 0;
        int volume = parts.length > 5 ? Math.clamp(parseIntLenient(parts[5].trim(), 100), 0, 100) : 100;
        boolean uninherited = parts.length > 6
            ? parseIntLenient(parts[6].trim(), beatLengthMs > 0.0 ? 1 : 0) != 0
            : beatLengthMs > 0.0;
        if (uninherited && beatLengthMs <= 0.0) {
            uninherited = false;
        }
        int effects = parts.length > 7 ? parseIntLenient(parts[7].trim(), 0) : 0;
        return new TimingPoint(timeMs, beatLengthMs, meter, sampleSet, sampleIndex, volume, uninherited, effects);
    }

    private static void parseComboColor(String line, TreeMap<Integer, Integer> comboColorMap) {
        int colon = line.indexOf(':');
        if (colon <= 0) {
            return;
        }
        String key = line.substring(0, colon).trim();
        String lower = key.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("combo")) {
            return;
        }
        int comboIdx = parseIntLenient(lower.substring("combo".length()).trim(), -1);
        if (comboIdx < 1 || comboIdx > 8) {
            return;
        }
        String[] rgb = line.substring(colon + 1).trim().split(",");
        if (rgb.length < 3) {
            return;
        }
        int r = Math.clamp(parseIntLenient(rgb[0].trim(), 255), 0, 255);
        int g = Math.clamp(parseIntLenient(rgb[1].trim(), 255), 0, 255);
        int b = Math.clamp(parseIntLenient(rgb[2].trim(), 255), 0, 255);
        int argb = 0xFF000000 | (r << 16) | (g << 8) | b;
        comboColorMap.put(comboIdx, argb);
    }

    private static final class RawHitObject {
        final Vec2 startPos;
        final double startTimeMs;
        final int type;
        final int hitSound;
        // Slider fields
        CurveType curveType = CurveType.BEZIER;
        List<Vec2> controlPoints = List.of();
        int slides = 1;
        double pixelLength = 0.0;
        List<Integer> edgeSounds = List.of();
        // Spinner field
        double spinnerEndTimeMs;

        RawHitObject(Vec2 startPos, double startTimeMs, int type, int hitSound) {
            this.startPos = startPos;
            this.startTimeMs = startTimeMs;
            this.type = type;
            this.hitSound = hitSound;
            this.spinnerEndTimeMs = startTimeMs;
        }
    }

    private static RawHitObject parseRawHitObject(String line) {
        String[] parts = line.split(",");
        if (parts.length < 5) {
            return null;
        }
        double x = parseDoubleLenient(parts[0].trim(), Double.NaN);
        double y = parseDoubleLenient(parts[1].trim(), Double.NaN);
        double time = parseDoubleLenient(parts[2].trim(), Double.NaN);
        int type = parseIntLenient(parts[3].trim(), -1);
        int hitSound = parseIntLenient(parts[4].trim(), 0);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(time) || type < 0) {
            return null;
        }

        Vec2 startPos = new Vec2(
            Math.clamp(x, -MAX_ABS_COORD, MAX_ABS_COORD),
            Math.clamp(y, -MAX_ABS_COORD, MAX_ABS_COORD)
        );
        RawHitObject obj = new RawHitObject(startPos, time, type, Math.max(0, hitSound));

        boolean isSlider = (type & 2) != 0;
        boolean isSpinner = (type & 8) != 0;

        if (isSlider) {
            if (parts.length > 5 && !parts[5].trim().isEmpty()) {
                parseSliderCurveField(parts[5].trim(), startPos, obj);
            } else {
                obj.controlPoints = List.of(startPos);
            }
            obj.slides = parts.length > 6 ? Math.clamp(parseIntLenient(parts[6].trim(), 1), 1, MAX_SLIDES) : 1;
            double parsedLength = parts.length > 7 ? parseDoubleLenient(parts[7].trim(), 0.0) : 0.0;
            obj.pixelLength = (!Double.isFinite(parsedLength) || parsedLength <= 0.0)
                ? 0.0
                : Math.min(parsedLength, MAX_SLIDER_PIXEL_LENGTH);
            if (parts.length > 8 && !parts[8].trim().isEmpty()) {
                String[] soundTokens = parts[8].trim().split("\\|");
                int soundLimit = Math.min(soundTokens.length, obj.slides + 1);
                List<Integer> sounds = new ArrayList<>(soundLimit);
                for (int i = 0; i < soundLimit; i++) {
                    sounds.add(Math.max(0, parseIntLenient(soundTokens[i].trim(), obj.hitSound)));
                }
                obj.edgeSounds = sounds;
            }
        } else if (isSpinner) {
            double endTime = parts.length > 5
                ? parseDoubleLenient(parts[5].trim(), time)
                : time;
            obj.spinnerEndTimeMs = Double.isFinite(endTime) ? Math.max(time, endTime) : time;
        }
        return obj;
    }

    private static void parseSliderCurveField(String field, Vec2 startPos, RawHitObject out) {
        String[] tokens = field.split("\\|");
        out.curveType = tokens.length > 0 ? CurveType.fromToken(tokens[0]) : CurveType.BEZIER;

        List<Vec2> controlPoints = new ArrayList<>(Math.max(1, tokens.length));
        controlPoints.add(startPos);
        for (int i = 1; i < tokens.length; i++) {
            String tok = tokens[i].trim();
            if (tok.isEmpty()) {
                continue;
            }
            String[] xy = tok.split(":");
            if (xy.length < 2) {
                continue;
            }
            double px = parseDoubleLenient(xy[0].trim(), Double.NaN);
            double py = parseDoubleLenient(xy[1].trim(), Double.NaN);
            if (Double.isFinite(px) && Double.isFinite(py)) {
                controlPoints.add(new Vec2(
                    Math.clamp(px, -MAX_ABS_COORD, MAX_ABS_COORD),
                    Math.clamp(py, -MAX_ABS_COORD, MAX_ABS_COORD)
                ));
            }
        }
        out.controlPoints = controlPoints;
    }

    private static String stripBomAndTrim(String line, boolean checkBom) {
        if (checkBom && !line.isEmpty() && line.charAt(0) == '\uFEFF') {
            line = line.substring(1);
        }
        return line.trim();
    }

    private static double parseDoubleLenient(String s, double fallback) {
        if (s == null || s.isEmpty()) {
            return fallback;
        }
        try {
            double v = Double.parseDouble(s);
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int parseIntLenient(String s, int fallback) {
        if (s == null || s.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            try {
                double d = Double.parseDouble(s);
                return Double.isFinite(d) ? (int) Math.round(d) : fallback;
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }
    }

    private static String readUtf8(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int read;
            while ((read = reader.read(buf)) != -1) {
                sb.append(buf, 0, read);
            }
        }
        return sb.toString();
    }
}
