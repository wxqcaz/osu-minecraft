package com.mcosu.core.engine;

import com.mcosu.core.model.Beatmap;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.HitObject;
import com.mcosu.core.model.Judgement;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.model.SliderPath;
import com.mcosu.core.model.SliderTick;
import com.mcosu.core.model.Vec2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * Pure-Java osu!standard gameplay engine (zero Minecraft imports).
 * Handles sub-ms audio-synced timing, hit circles, sliders (with 2.4x follow-circle hysteresis
 * and 36ms tail leniency), spinners, HP drain, scoring/accuracy/grade, HR flip, DT/HT/EZ/NF/Auto,
 * hit error bar telemetry, intro skipping, hostile imported-map sanitization, O(visible) sliding-window
 * scanning for marathon beatmaps, and immutable RenderState snapshots.
 */
public final class OsuGameEngine {
    private static final double END_LINGER_MS = 1200.0;
    private static final double HIT_BURST_DURATION_MS = 240.0;
    private static final double POPUP_DURATION_MS = 650.0;
    private static final double HIT_ERROR_LIFETIME_MS = 5000.0;
    private static final int MAX_HIT_ERROR_TICKS = 64;
    private static final double TRAIL_LIFETIME_MS = 140.0;
    private static final int MAX_TRAIL_POINTS = 24;
    private static final double BREAK_GAP_THRESHOLD_MS = 2000.0;
    private static final double BREAK_PADDING_MS = 500.0;
    private static final double FOLLOW_POINT_SPACING_OSU = 32.0;
    private static final int COMBO_BREAK_SOUND_THRESHOLD = 20;
    private static final double SKIP_INTRO_MIN_FIRST_OBJ_MS = 3000.0;
    private static final double SKIP_INTRO_CUTOFF_BEFORE_FIRST_MS = 2200.0;
    private static final double SKIP_INTRO_LAND_BEFORE_FIRST_MS = 1800.0;
    private static final double MAX_LEAD_IN_MS = 30_000.0;

    private final Beatmap beatmap;
    private final ModSet mods;
    private final EngineEvents events;
    private final DifficultyStats stats;
    private final OsuClock clock;
    private final List<RuntimeObject> objects;
    private final List<BreakSpan> breaks;
    private final List<FollowSegment> followSegments;
    private final AutoPilot autoPilot;

    private final double mapStartMs;
    private final double mapEndMs;
    private final double lastObjectEndMs;
    private final int beatmapMaxCombo;

    private PlayState state = PlayState.READY;
    private double lastSongTimeMs;

    // Sliding-window cursors for O(visible) performance on 5,000+ object marathon beatmaps
    private int activeScanStart = 0;
    private int visibleScanStart = 0;
    private int followScanStart = 0;

    private long score = 0L;
    private int combo = 0;
    private int maxCombo = 0;
    private int count300 = 0;
    private int count100 = 0;
    private int count50 = 0;
    private int countMiss = 0;
    private double hp = 1.0;

    private Vec2 cursorPos = Vec2.PLAYFIELD_CENTER;
    private boolean k1Down = false;
    private boolean k2Down = false;
    private int k1Count = 0;
    private int k2Count = 0;
    private boolean sliderSlideSoundActive = false;

    private final Deque<TrailSample> cursorTrail = new ArrayDeque<>();
    private final List<ActivePopup> activePopups = new ArrayList<>();
    private final Deque<ActiveHitError> activeHitErrors = new ArrayDeque<>();
    private final List<Double> allHitErrorsMs = new ArrayList<>();

    public OsuGameEngine(Beatmap beatmap, ModSet mods, double audioOffsetMs, EngineEvents events) {
        this.beatmap = Objects.requireNonNull(beatmap, "beatmap");
        this.mods = mods != null ? mods : ModSet.empty();
        this.events = events != null ? events : EngineEvents.NOOP;

        List<HitObject> rawObjects = beatmap.hitObjects() != null ? beatmap.hitObjects() : List.of();
        double rawFirstStart = 0.0;
        double rawLastEnd = 1000.0;
        if (!rawObjects.isEmpty()) {
            rawFirstStart = Double.POSITIVE_INFINITY;
            rawLastEnd = Double.NEGATIVE_INFINITY;
            for (HitObject obj : rawObjects) {
                if (obj == null) continue;
                double s = sanitizeFinite(obj.startTimeMs(), 0.0);
                double e = Math.max(s, sanitizeFinite(obj.endTimeMs(), s));
                if (s < rawFirstStart) rawFirstStart = s;
                if (e > rawLastEnd) rawLastEnd = e;
            }
            if (!Double.isFinite(rawFirstStart)) rawFirstStart = 0.0;
            if (!Double.isFinite(rawLastEnd)) rawLastEnd = rawFirstStart + 1000.0;
        }

        double drainSec = Math.max(1.0, (rawLastEnd - rawFirstStart) / 1000.0);
        this.stats = new DifficultyStats(beatmap.difficulty(), this.mods, rawObjects.size(), drainSec);

        // Build & sanitize all runtime objects, then ensure chronological order by startTimeMs
        this.objects = new ArrayList<>(rawObjects.size());
        for (HitObject obj : rawObjects) {
            if (obj == null) {
                continue;
            }
            this.objects.add(buildRuntimeObject(obj));
        }
        this.objects.sort(Comparator.comparingDouble((RuntimeObject ro) -> ro.startTimeMs)
            .thenComparingInt(ro -> ro.index));

        double firstStart = this.objects.isEmpty() ? 0.0 : this.objects.get(0).startTimeMs;
        double maxEnd = this.objects.isEmpty() ? 1000.0 : Double.NEGATIVE_INFINITY;
        int computedMaxCombo = 0;
        List<AutoPilot.Target> autoTargets = new ArrayList<>(this.objects.size());
        for (RuntimeObject ro : this.objects) {
            if (ro.endTimeMs > maxEnd) {
                maxEnd = ro.endTimeMs;
            }
            computedMaxCombo += (ro.type == ObjType.SLIDER) ? ro.totalCheckpoints : 1;
            autoTargets.add(new AutoPilot.Target(
                ro.index,
                ro.startTimeMs,
                ro.endTimeMs,
                ro.startPos,
                ro.endPos,
                ro.sliderPath,
                ro.slides,
                ro.spanDurationMs,
                ro.type == ObjType.SPINNER
            ));
        }

        this.mapStartMs = firstStart;
        this.lastObjectEndMs = this.objects.isEmpty() ? 1000.0 : maxEnd;
        this.mapEndMs = this.lastObjectEndMs + END_LINGER_MS;
        this.beatmapMaxCombo = computedMaxCombo;

        // Lead-in starts before min(0, firstStart) so maps with negative timestamps still get full lead-in
        double clampedLeadIn = Math.clamp(beatmap.audioLeadInMs(), 0.0, MAX_LEAD_IN_MS);
        double leadInStartMs = Math.min(0.0, firstStart) - Math.max(clampedLeadIn, OsuClock.DEFAULT_MIN_LEAD_IN_MS);
        this.clock = OsuClock.withStartTime(leadInStartMs, this.mods.clockRate(), audioOffsetMs);
        this.lastSongTimeMs = this.clock.getSongTimeMs();

        this.breaks = computeBreaks(this.objects);
        this.followSegments = computeFollowSegments(this.objects);
        this.autoPilot = this.mods.has(Mod.AUTO) ? new AutoPilot(autoTargets) : null;
    }

    private RuntimeObject buildRuntimeObject(HitObject obj) {
        int color = beatmap.comboColor(obj.comboColorIndex());
        double safeStart = sanitizeFinite(obj.startTimeMs(), 0.0);

        if (obj instanceof HitObject.HitCircle circle) {
            Vec2 pos = sanitizeVec2(stats.transformPos(sanitizeVec2(circle.startPos())));
            return RuntimeObject.circle(circle, safeStart, pos, color);
        } else if (obj instanceof HitObject.SliderObject slider) {
            int safeSlides = Math.clamp(slider.slides(), 1, 1000);
            Vec2 rawStart = sanitizeVec2(slider.startPos());
            SliderPath basePath = slider.path() != null ? slider.path() : fallbackSliderPath(rawStart);
            SliderPath path = wrapSafePath(stats.transformPath(basePath), sanitizeVec2(stats.transformPos(rawStart)));

            double rawSpan = slider.spanDurationMs();
            double rawEnd = sanitizeFinite(slider.endTimeMs(), safeStart);
            double safeSpan = (Double.isFinite(rawSpan) && rawSpan >= 1.0)
                ? rawSpan
                : Math.max(1.0, (rawEnd - safeStart) / safeSlides);
            double safeEnd = safeStart + safeSpan * safeSlides;

            Vec2 start = sanitizeVec2(stats.transformPos(rawStart));
            Vec2 end = sanitizeVec2(path.positionAtSpan(safeSlides - 1, 1.0));

            List<SliderTick> ticks = new ArrayList<>(slider.ticks().size());
            for (SliderTick t : slider.ticks()) {
                if (t == null || !Double.isFinite(t.timeMs())) {
                    continue;
                }
                if (t.timeMs() < safeStart || t.timeMs() > safeEnd) {
                    continue;
                }
                int clampedSpan = Math.clamp(t.spanIndex(), 0, safeSlides - 1);
                ticks.add(new SliderTick(t.timeMs(), sanitizeVec2(stats.transformPos(sanitizeVec2(t.position()))), clampedSpan));
            }
            ticks.sort(Comparator.comparingDouble(SliderTick::timeMs));
            int totalCheckpoints = 1 + ticks.size() + Math.max(0, safeSlides - 1) + 1;
            return RuntimeObject.slider(slider, safeStart, safeEnd, start, end, path, ticks, safeSlides, safeSpan, totalCheckpoints, color);
        } else if (obj instanceof HitObject.SpinnerObject spinner) {
            double rawEnd = sanitizeFinite(spinner.endTimeMs(), safeStart);
            double safeEnd = Math.max(safeStart + 1.0, rawEnd);
            double reqRot = stats.requiredSpinnerRotations(safeEnd - safeStart);
            return RuntimeObject.spinner(spinner, safeStart, safeEnd, color, reqRot);
        }
        throw new IllegalArgumentException("Unsupported HitObject: " + obj);
    }

    private static List<BreakSpan> computeBreaks(List<RuntimeObject> objs) {
        List<BreakSpan> result = new ArrayList<>();
        for (int i = 0; i + 1 < objs.size(); i++) {
            double gapStart = objs.get(i).endTimeMs;
            double gapEnd = objs.get(i + 1).startTimeMs;
            if (gapEnd - gapStart >= BREAK_GAP_THRESHOLD_MS) {
                result.add(new BreakSpan(gapStart + BREAK_PADDING_MS, gapEnd - BREAK_PADDING_MS));
            }
        }
        return result;
    }

    private static List<FollowSegment> computeFollowSegments(List<RuntimeObject> objs) {
        List<FollowSegment> result = new ArrayList<>();
        for (int i = 0; i + 1 < objs.size(); i++) {
            RuntimeObject prev = objs.get(i);
            RuntimeObject next = objs.get(i + 1);
            if (prev.type == ObjType.SPINNER || next.type == ObjType.SPINNER || next.source.newCombo()) {
                continue;
            }
            double dist = prev.endPos.dist(next.startPos);
            if (!Double.isFinite(dist) || dist < FOLLOW_POINT_SPACING_OSU * 2.0) {
                continue;
            }
            double angle = Math.atan2(next.startPos.y() - prev.endPos.y(), next.startPos.x() - prev.endPos.x());
            List<FollowDot> dots = new ArrayList<>();
            int maxDots = 32;
            for (double d = FOLLOW_POINT_SPACING_OSU; d <= dist - FOLLOW_POINT_SPACING_OSU && dots.size() < maxDots; d += FOLLOW_POINT_SPACING_OSU) {
                double frac = d / dist;
                dots.add(new FollowDot(prev.endPos.lerp(next.startPos, frac), frac));
            }
            if (!dots.isEmpty()) {
                result.add(new FollowSegment(prev.endTimeMs, next.startTimeMs, angle, dots));
            }
        }
        return result;
    }

    public void start(long nowNanos) {
        clock.start(nowNanos);
        this.lastSongTimeMs = clock.getSongTimeMs();
        this.state = PlayState.PLAYING;
        this.activeScanStart = 0;
        this.visibleScanStart = 0;
        this.followScanStart = 0;
        if (autoPilot != null) {
            autoPilot.reset();
        }
    }

    public void pause(long nowNanos) {
        if (state != PlayState.PLAYING) {
            return;
        }
        clock.pause(nowNanos);
        this.state = PlayState.PAUSED;
        updateSliderSlideAudio(false);
    }

    public void resume(long nowNanos) {
        if (state != PlayState.PAUSED) {
            return;
        }
        clock.resume(nowNanos);
        this.state = PlayState.PLAYING;
    }

    /**
     * Returns true when a long song intro (>3s before the first note) can be skipped cleanly.
     */
    public boolean canSkipIntro() {
        return state == PlayState.PLAYING
            && !objects.isEmpty()
            && mapStartMs > SKIP_INTRO_MIN_FIRST_OBJ_MS
            && clock.getSongTimeMs() < mapStartMs - SKIP_INTRO_CUTOFF_BEFORE_FIRST_MS;
    }

    /**
     * Jumps the gameplay clock to 1.8s before the first hit object if intro skipping is allowed.
     * Returns the new target song timestamp in ms so the caller can seek audio in sync.
     */
    public OptionalDouble skipIntro(long nowNanos) {
        if (!canSkipIntro()) {
            return OptionalDouble.empty();
        }
        double targetMs = mapStartMs - SKIP_INTRO_LAND_BEFORE_FIRST_MS;
        clock.seekTo(targetMs, nowNanos);
        this.lastSongTimeMs = targetMs;
        this.cursorTrail.clear();
        if (autoPilot != null) {
            autoPilot.onSeek(targetMs);
        }
        return OptionalDouble.of(targetMs);
    }

    public void update(long nowNanos, OptionalDouble audioPositionMs) {
        if (state != PlayState.PLAYING) {
            return;
        }

        double prevTimeMs = this.lastSongTimeMs;
        double nowMs = clock.update(nowNanos, audioPositionMs);
        double dtMs = Math.max(0.0, nowMs - prevTimeMs);
        this.lastSongTimeMs = nowMs;

        if (autoPilot != null) {
            autoPilot.update(nowMs, this);
        }

        // Passive HP drain during active gameplay (outside breaks)
        if (!objects.isEmpty() && nowMs >= mapStartMs && nowMs <= lastObjectEndMs
            && !isInBreak(nowMs) && dtMs > 0.0) {
            hp = Math.max(0.0, hp - stats.hpDrainPerSec() * (dtMs / 1000.0));
            if (checkFail()) {
                return;
            }
        }

        // Advance active scan cursor past already-judged prefix objects (O(visible) on marathon maps)
        while (activeScanStart < objects.size() && objects.get(activeScanStart).judged) {
            activeScanStart++;
        }

        boolean anySliderTrackingNow = false;
        boolean allJudged = (activeScanStart >= objects.size());
        double missHorizon = nowMs + stats.missWindowMs();

        for (int i = activeScanStart; i < objects.size(); i++) {
            RuntimeObject ro = objects.get(i);
            if (ro.judged) {
                continue;
            }
            if (ro.startTimeMs > missHorizon) {
                allJudged = false;
                break; // Objects sorted by startTimeMs: none further can be active or auto-missed
            }

            switch (ro.type) {
                case CIRCLE -> updateCircle(ro, nowMs);
                case SLIDER -> {
                    if (updateSlider(ro, nowMs, dtMs)) {
                        anySliderTrackingNow = true;
                    }
                }
                case SPINNER -> updateSpinner(ro, nowMs, dtMs);
            }

            if (state != PlayState.PLAYING) {
                return;
            }
            if (!ro.judged) {
                allJudged = false;
            }
        }

        // Advance again in case this frame judged the last object(s)
        while (activeScanStart < objects.size() && objects.get(activeScanStart).judged) {
            activeScanStart++;
        }
        if (activeScanStart >= objects.size()) {
            allJudged = true;
        }

        updateSliderSlideAudio(anySliderTrackingNow);
        pruneVisualHistory(nowMs);

        if (allJudged && nowMs >= mapEndMs) {
            this.state = PlayState.COMPLETED;
            updateSliderSlideAudio(false);
            events.onComplete(buildResult());
        }
    }

    private void updateCircle(RuntimeObject ro, double nowMs) {
        if (!ro.judged && nowMs > ro.startTimeMs + stats.hitWindow50Ms()) {
            applyPrimaryJudgement(ro, Judgement.MISS, nowMs, nowMs - ro.startTimeMs, true);
        }
    }

    private boolean updateSlider(RuntimeObject ro, double nowMs, double dtMs) {
        if (!ro.headJudged && nowMs > ro.startTimeMs + stats.hitWindow50Ms()) {
            ro.headJudged = true;
            ro.headHit = false;
            breakCombo();
        }

        if (nowMs < ro.startTimeMs) {
            return false;
        }

        double elapsed = Math.clamp(nowMs - ro.startTimeMs, 0.0, Math.max(0.0, ro.endTimeMs - ro.startTimeMs));
        double spanDur = Math.max(1.0, ro.spanDurationMs);
        int currentSpan = Math.min(ro.slides - 1, (int) (elapsed / spanDur));
        double spanProgress = Math.clamp((elapsed - currentSpan * spanDur) / spanDur, 0.0, 1.0);
        Vec2 ballPos = ro.sliderPath.positionAtSpan(currentSpan, spanProgress);

        double radius = ro.tracking ? (stats.circleRadius() * DifficultyStats.SLIDER_FOLLOW_EXPAND_RATIO) : stats.circleRadius();
        boolean isHolding = anyKeyDown();
        boolean nowTracking = isHolding && cursorPos.distSq(ballPos) <= radius * radius;
        ro.tracking = nowTracking;

        float targetScale = nowTracking ? (float) DifficultyStats.SLIDER_FOLLOW_EXPAND_RATIO : 1.0f;
        float lerpFactor = (float) Math.min(1.0, Math.max(0.15, dtMs / 45.0));
        ro.followCircleScale += (targetScale - ro.followCircleScale) * lerpFactor;

        while (ro.nextTickIndex < ro.sliderTicks.size()
            && nowMs >= ro.sliderTicks.get(ro.nextTickIndex).timeMs()) {
            int idx = ro.nextTickIndex++;
            ro.tickPassed[idx] = true;
            if (nowTracking) {
                ro.tickHit[idx] = true;
                ro.hitCheckpoints++;
                incrementCombo();
                score += 10L;
                adjustHp(stats.hpTickGain());
                events.onSliderTick(0.85f);
            } else {
                breakCombo();
            }
        }

        while (ro.nextRepeatSpan < ro.slides
            && nowMs >= ro.startTimeMs + ro.nextRepeatSpan * ro.spanDurationMs) {
            int edgeIdx = ro.nextRepeatSpan++;
            if (nowTracking) {
                ro.hitCheckpoints++;
                incrementCombo();
                score += 30L;
                adjustHp(stats.hpRepeatGain());
                events.onHitSounds(((HitObject.SliderObject) ro.source).edgeSound(edgeIdx), 0.9f);
            } else {
                breakCombo();
            }
        }

        double tailCheckTimeMs = ro.endTimeMs - Math.min(DifficultyStats.SLIDER_TAIL_LENIENCY_MS, ro.spanDurationMs * 0.5);
        if (!ro.tailEvaluated && nowMs >= tailCheckTimeMs && nowTracking) {
            ro.tailEvaluated = true;
            ro.tailHit = true;
            ro.hitCheckpoints++;
            incrementCombo();
            score += 30L;
            adjustHp(stats.hpRepeatGain());
            events.onHitSounds(((HitObject.SliderObject) ro.source).edgeSound(ro.slides), 0.9f);
        }

        if (nowMs >= ro.endTimeMs) {
            if (!ro.tailEvaluated) {
                ro.tailEvaluated = true;
                if (nowTracking) {
                    ro.tailHit = true;
                    ro.hitCheckpoints++;
                    incrementCombo();
                    score += 30L;
                    adjustHp(stats.hpRepeatGain());
                    events.onHitSounds(((HitObject.SliderObject) ro.source).edgeSound(ro.slides), 0.9f);
                } else {
                    ro.tailHit = false;
                }
            }

            int total = ro.totalCheckpoints;
            Judgement finalJudge;
            if (ro.hitCheckpoints >= total) {
                finalJudge = Judgement.HIT_300;
            } else if (ro.hitCheckpoints * 2 >= total) {
                finalJudge = Judgement.HIT_100;
            } else if (ro.hitCheckpoints > 0) {
                finalJudge = Judgement.HIT_50;
            } else {
                finalJudge = Judgement.MISS;
            }

            ro.tracking = false;
            applyPrimaryJudgement(ro, finalJudge, nowMs, 0.0, false);
            return false;
        }

        return nowTracking;
    }

    private void updateSpinner(RuntimeObject ro, double nowMs, double dtMs) {
        if (nowMs < ro.startTimeMs) {
            return;
        }

        if (dtMs > 0.0) {
            double decay = Math.exp(-dtMs / 180.0);
            ro.smoothedRpm *= decay;
        }

        if (nowMs >= ro.endTimeMs) {
            double ratio = ro.spinnerCompletionRatio();
            Judgement judge;
            if (ratio >= 1.0) {
                judge = Judgement.HIT_300;
            } else if (ratio >= 0.90) {
                judge = Judgement.HIT_100;
            } else if (ratio >= 0.75) {
                judge = Judgement.HIT_50;
            } else {
                judge = Judgement.MISS;
            }
            if (judge.isHit()) {
                events.onHitSounds(ro.source.hitSound(), 1.0f);
            }
            applyPrimaryJudgement(ro, judge, nowMs, 0.0, true);
        }
    }

    private void accumulateSpinnerAngle(Vec2 newPos) {
        double nowMs = clock.getSongTimeMs();
        if (!anyKeyDown() || state != PlayState.PLAYING) {
            return;
        }
        double dx = newPos.x() - Vec2.PLAYFIELD_CENTER.x();
        double dy = newPos.y() - Vec2.PLAYFIELD_CENTER.y();
        if (dx * dx + dy * dy < 16.0) {
            return;
        }
        double angle = Math.atan2(dy, dx);

        for (int i = activeScanStart; i < objects.size(); i++) {
            RuntimeObject ro = objects.get(i);
            if (ro.startTimeMs > nowMs) {
                break;
            }
            if (ro.judged || ro.type != ObjType.SPINNER || nowMs > ro.endTimeMs) {
                continue;
            }
            if (!ro.hasLastSpinnerAngle) {
                ro.lastSpinnerAngleRad = angle;
                ro.hasLastSpinnerAngle = true;
                ro.lastSpinnerMoveMs = nowMs;
                return;
            }
            double delta = wrapAngleRadians(angle - ro.lastSpinnerAngleRad);
            ro.lastSpinnerAngleRad = angle;

            double absDelta = Math.abs(delta);
            if (absDelta > 1e-4) {
                ro.accumulatedSpinnerRadians += absDelta;
                ro.visualSpinnerRotationRad += delta;

                double dtSec = Math.max(0.002, (nowMs - ro.lastSpinnerMoveMs) / 1000.0);
                double instantRpm = (absDelta / (2.0 * Math.PI)) / dtSec * 60.0;
                ro.smoothedRpm = ro.smoothedRpm * 0.75 + Math.min(477.0, instantRpm) * 0.25;
                ro.lastSpinnerMoveMs = nowMs;

                int spinSteps = (int) (ro.accumulatedSpinnerRadians / Math.PI);
                while (ro.spinnerScoreStepsAwarded < spinSteps) {
                    ro.spinnerScoreStepsAwarded++;
                    score += 100L;
                    adjustHp(stats.hpSpinnerSpinGain());
                }

                double fullRotations = ro.accumulatedSpinnerRadians / (2.0 * Math.PI);
                int earnedBonus = (int) Math.floor(fullRotations - ro.requiredSpinnerRotations);
                while (earnedBonus > ro.spinnerBonusAwarded) {
                    ro.spinnerBonusAwarded++;
                    score += 1000L;
                    events.onSpinnerBonus();
                }
            }
            return;
        }
    }

    public void onCursorMove(double osuX, double osuY) {
        if (mods.has(Mod.AUTO)) {
            return;
        }
        applyCursorPosition(sanitizeVec2(new Vec2(osuX, osuY)));
    }

    public void onKeyPress(InputChannel channel, double osuX, double osuY) {
        if (mods.has(Mod.AUTO)) {
            return;
        }
        Objects.requireNonNull(channel, "channel");
        Vec2 safePos = sanitizeVec2(new Vec2(osuX, osuY));
        applyCursorPosition(safePos);
        handleKeyPressInternal(channel, safePos.x(), safePos.y(), clock.getSongTimeMs());
    }

    public void onKeyRelease(InputChannel channel) {
        if (mods.has(Mod.AUTO)) {
            return;
        }
        Objects.requireNonNull(channel, "channel");
        handleKeyReleaseInternal(channel);
    }

    void applyAutoCursor(Vec2 pos) {
        applyCursorPosition(sanitizeVec2(pos));
    }

    void applyAutoKeyPress(InputChannel channel, double osuX, double osuY, double exactHitTimeMs) {
        Vec2 safePos = sanitizeVec2(new Vec2(osuX, osuY));
        handleKeyPressInternal(channel, safePos.x(), safePos.y(), exactHitTimeMs);
    }

    void applyAutoKeyRelease(InputChannel channel) {
        handleKeyReleaseInternal(channel);
    }

    private void applyCursorPosition(Vec2 pos) {
        this.cursorPos = pos;
        double nowMs = clock.getSongTimeMs();
        TrailSample last = cursorTrail.peekLast();
        if (last == null || last.pos.distSq(pos) >= 4.0 || (nowMs - last.timeMs) >= 8.0) {
            cursorTrail.addLast(new TrailSample(pos, nowMs));
            while (cursorTrail.size() > MAX_TRAIL_POINTS) {
                cursorTrail.removeFirst();
            }
        }
        accumulateSpinnerAngle(pos);
    }

    private void handleKeyPressInternal(InputChannel channel, double osuX, double osuY, double judgeTimeMs) {
        boolean alreadyDown = (channel == InputChannel.K1) ? k1Down : k2Down;
        if (alreadyDown) {
            return;
        }
        if (channel == InputChannel.K1) {
            k1Down = true;
            k1Count++;
        } else {
            k2Down = true;
            k2Count++;
        }

        if (state != PlayState.PLAYING) {
            return;
        }

        seedActiveSpinnerAngle(new Vec2(osuX, osuY), judgeTimeMs);

        Vec2 clickPos = new Vec2(osuX, osuY);
        double radiusSq = stats.circleRadius() * stats.circleRadius();

        RuntimeObject earliestUnresolved = null;
        RuntimeObject target = null;

        for (int i = activeScanStart; i < objects.size(); i++) {
            RuntimeObject ro = objects.get(i);
            if (ro.judged || ro.type == ObjType.SPINNER) {
                continue;
            }
            if (ro.type == ObjType.SLIDER && ro.headJudged) {
                continue;
            }

            double deltaMs = judgeTimeMs - ro.startTimeMs;
            if (deltaMs < -stats.missWindowMs()) {
                break;
            }
            if (deltaMs > stats.hitWindow50Ms()) {
                continue;
            }

            if (earliestUnresolved == null) {
                earliestUnresolved = ro;
            }

            boolean hitStart = clickPos.distSq(ro.startPos) <= radiusSq;
            boolean hitMovingBall = false;
            if (!hitStart && ro.type == ObjType.SLIDER && judgeTimeMs >= ro.startTimeMs) {
                Vec2 ballNow = sliderBallAt(ro, judgeTimeMs);
                hitMovingBall = clickPos.distSq(ballNow) <= radiusSq;
            }

            if (hitStart || hitMovingBall) {
                if (deltaMs < -stats.hitWindow50Ms() && ro != earliestUnresolved) {
                    continue;
                }
                target = ro;
                break;
            }
        }

        if (target == null) {
            return;
        }

        double errorMs = judgeTimeMs - target.startTimeMs;
        Judgement judge = stats.evaluateTiming(Math.abs(errorMs));
        recordHitError(errorMs, judgeTimeMs, judge);

        if (target.type == ObjType.CIRCLE) {
            if (judge.isHit()) {
                events.onHitSounds(target.source.hitSound(), 1.0f);
            }
            applyPrimaryJudgement(target, judge, judgeTimeMs, errorMs, true);
        } else if (target.type == ObjType.SLIDER) {
            target.headJudged = true;
            if (judge.isHit()) {
                target.headHit = true;
                target.tracking = true;
                target.hitCheckpoints++;
                incrementCombo();
                score += 30L;
                adjustHp(stats.hpRepeatGain());
                events.onHitSounds(((HitObject.SliderObject) target.source).edgeSound(0), 1.0f);
            } else {
                target.headHit = false;
                breakCombo();
                adjustHp(stats.hpDeltaFor(Judgement.MISS) * 0.5);
                checkFail();
            }
        }
    }

    private void recordHitError(double errorMs, double atMs, Judgement judgement) {
        if (!Double.isFinite(errorMs)) {
            return;
        }
        activeHitErrors.addLast(new ActiveHitError(errorMs, atMs, judgement));
        while (activeHitErrors.size() > MAX_HIT_ERROR_TICKS) {
            activeHitErrors.removeFirst();
        }
        if (judgement != null && judgement.isHit()) {
            allHitErrorsMs.add(errorMs);
        }
    }

    private void handleKeyReleaseInternal(InputChannel channel) {
        if (channel == InputChannel.K1) {
            k1Down = false;
        } else {
            k2Down = false;
        }
        if (!anyKeyDown()) {
            for (int i = activeScanStart; i < objects.size(); i++) {
                RuntimeObject ro = objects.get(i);
                if (ro.startTimeMs > lastSongTimeMs) {
                    break;
                }
                if (ro.type == ObjType.SPINNER && !ro.judged) {
                    ro.hasLastSpinnerAngle = false;
                }
            }
        }
    }

    private void seedActiveSpinnerAngle(Vec2 pos, double nowMs) {
        double dx = pos.x() - Vec2.PLAYFIELD_CENTER.x();
        double dy = pos.y() - Vec2.PLAYFIELD_CENTER.y();
        if (dx * dx + dy * dy < 16.0) {
            return;
        }
        double angle = Math.atan2(dy, dx);
        for (int i = activeScanStart; i < objects.size(); i++) {
            RuntimeObject ro = objects.get(i);
            if (ro.startTimeMs > nowMs) {
                break;
            }
            if (!ro.judged && ro.type == ObjType.SPINNER && nowMs <= ro.endTimeMs) {
                if (!ro.hasLastSpinnerAngle) {
                    ro.lastSpinnerAngleRad = angle;
                    ro.hasLastSpinnerAngle = true;
                    ro.lastSpinnerMoveMs = nowMs;
                }
                return;
            }
        }
    }

    private void applyPrimaryJudgement(RuntimeObject ro, Judgement judgement, double atMs, double timingErrorMs, boolean adjustCombo) {
        ro.judged = true;
        ro.finalJudgement = judgement;
        ro.judgedAtMs = atMs;

        switch (judgement) {
            case HIT_300 -> count300++;
            case HIT_100 -> count100++;
            case HIT_50 -> count50++;
            case MISS -> countMiss++;
        }

        if (judgement.isHit()) {
            if (adjustCombo) {
                incrementCombo();
            }
            int hitVal = judgement.scoreValue();
            long comboBonus = Math.round(hitVal * ((Math.max(combo - 1, 0) * stats.difficultyMultiplier() * mods.scoreMultiplier()) / 25.0));
            score += hitVal + comboBonus;
        } else {
            breakCombo();
        }

        adjustHp(stats.hpDeltaFor(judgement));
        Vec2 popupPos = (ro.type == ObjType.SLIDER) ? ro.endPos : ro.startPos;
        activePopups.add(new ActivePopup(popupPos, judgement, atMs));
        events.onJudgement(ro.index, judgement, popupPos, timingErrorMs);
        checkFail();
    }

    private void incrementCombo() {
        combo++;
        if (combo > maxCombo) {
            maxCombo = combo;
        }
    }

    private void breakCombo() {
        if (combo >= COMBO_BREAK_SOUND_THRESHOLD) {
            events.onComboBreak();
        }
        combo = 0;
    }

    private void adjustHp(double delta) {
        hp = Math.clamp(hp + delta, 0.0, 1.0);
    }

    private boolean checkFail() {
        if (hp <= 0.0 && !mods.has(Mod.NO_FAIL) && !mods.has(Mod.AUTO)) {
            hp = 0.0;
            state = PlayState.FAILED;
            updateSliderSlideAudio(false);
            events.onFail();
            return true;
        }
        return false;
    }

    private void updateSliderSlideAudio(boolean active) {
        if (active != sliderSlideSoundActive) {
            sliderSlideSoundActive = active;
            events.onSliderSlideActive(active, 0.45f);
        }
    }

    private boolean isInBreak(double timeMs) {
        for (BreakSpan b : breaks) {
            if (timeMs >= b.startMs && timeMs <= b.endMs) {
                return true;
            }
            if (b.startMs > timeMs) {
                break;
            }
        }
        return false;
    }

    private boolean anyKeyDown() {
        return k1Down || k2Down;
    }

    private void pruneVisualHistory(double nowMs) {
        while (!cursorTrail.isEmpty() && (nowMs - cursorTrail.peekFirst().timeMs) > TRAIL_LIFETIME_MS) {
            cursorTrail.removeFirst();
        }
        activePopups.removeIf(p -> (nowMs - p.createdAtMs) > POPUP_DURATION_MS);
        while (!activeHitErrors.isEmpty() && (nowMs - activeHitErrors.peekFirst().createdAtMs) > HIT_ERROR_LIFETIME_MS) {
            activeHitErrors.removeFirst();
        }
    }

    public double computeAccuracy() {
        int total = count300 + count100 + count50 + countMiss;
        if (total == 0) {
            return 1.0;
        }
        return (300.0 * count300 + 100.0 * count100 + 50.0 * count50) / (300.0 * total);
    }

    public RenderState snapshot() {
        double nowMs = clock.getSongTimeMs();
        double preempt = stats.preemptMs();
        double fadeIn = stats.fadeInMs();
        double lookaheadMax = Math.max(preempt, 400.0);

        // Advance visible window cursor monotonically past fully faded, already-judged prefix objects
        while (visibleScanStart < objects.size()) {
            RuntimeObject ro = objects.get(visibleScanStart);
            if (!ro.judged) {
                break;
            }
            double fadeOutDoneMs = Math.max(ro.endTimeMs, ro.judgedAtMs) + HIT_BURST_DURATION_MS;
            if (fadeOutDoneMs < nowMs) {
                visibleScanStart++;
            } else {
                break;
            }
        }

        List<RenderState.VisibleCircle> visibleCircles = new ArrayList<>();
        List<RenderState.VisibleSlider> visibleSliders = new ArrayList<>();
        RenderState.VisibleSpinner visibleSpinner = null;

        for (int i = visibleScanStart; i < objects.size(); i++) {
            RuntimeObject ro = objects.get(i);
            if (ro.startTimeMs - lookaheadMax > nowMs) {
                break; // Sorted by startTimeMs -> zero wasted work on 5,000+ object maps
            }

            switch (ro.type) {
                case CIRCLE -> {
                    if (nowMs < ro.startTimeMs - preempt) {
                        continue;
                    }
                    if (!ro.judged) {
                        float alpha = computeFadeInAlpha(nowMs, ro.startTimeMs - preempt, fadeIn);
                        float approach = computeApproachScale(nowMs, ro.startTimeMs, preempt);
                        visibleCircles.add(new RenderState.VisibleCircle(
                            ro.index, ro.startTimeMs, ro.startPos, ro.comboNumber, ro.comboColorArgb,
                            alpha, approach, false, 0.0f
                        ));
                    } else if (nowMs - ro.judgedAtMs <= HIT_BURST_DURATION_MS) {
                        float burst = (float) Math.clamp((nowMs - ro.judgedAtMs) / HIT_BURST_DURATION_MS, 0.0, 1.0);
                        float alpha = ro.finalJudgement.isHit() ? (1.0f - burst) : Math.max(0.0f, 0.5f * (1.0f - burst));
                        visibleCircles.add(new RenderState.VisibleCircle(
                            ro.index, ro.startTimeMs, ro.startPos, ro.comboNumber, ro.comboColorArgb,
                            alpha, 1.0f, true, ro.finalJudgement.isHit() ? burst : 0.0f
                        ));
                    }
                }
                case SLIDER -> {
                    if (nowMs < ro.startTimeMs - preempt || nowMs > ro.endTimeMs + HIT_BURST_DURATION_MS) {
                        continue;
                    }
                    float alpha;
                    if (nowMs <= ro.endTimeMs) {
                        alpha = computeFadeInAlpha(nowMs, ro.startTimeMs - preempt, fadeIn);
                    } else {
                        alpha = (float) Math.clamp(1.0 - (nowMs - ro.endTimeMs) / HIT_BURST_DURATION_MS, 0.0, 1.0);
                    }
                    float approach = computeApproachScale(nowMs, ro.startTimeMs, preempt);
                    boolean active = nowMs >= ro.startTimeMs && nowMs <= ro.endTimeMs;

                    double elapsed = Math.clamp(nowMs - ro.startTimeMs, 0.0, Math.max(0.0, ro.endTimeMs - ro.startTimeMs));
                    double spanDur = Math.max(1.0, ro.spanDurationMs);
                    int currentSpan = active
                        ? Math.min(ro.slides - 1, (int) (elapsed / spanDur))
                        : (nowMs < ro.startTimeMs ? 0 : ro.slides - 1);
                    double spanProgress = active
                        ? Math.clamp((elapsed - currentSpan * spanDur) / spanDur, 0.0, 1.0)
                        : (nowMs < ro.startTimeMs ? 0.0 : 1.0);

                    Vec2 ballPos = ro.sliderPath.positionAtSpan(currentSpan, spanProgress);
                    double ballAngle = ro.sliderPath.tangentAngleAtSpan(currentSpan, spanProgress);

                    float headAlpha = (ro.headJudged || nowMs >= ro.startTimeMs) ? 0.0f : alpha;

                    int lastEndBounceSpan = ro.slides >= 2 ? ((ro.slides - 2) / 2) * 2 : -1;
                    int lastStartBounceSpan = ro.slides >= 3 ? ((ro.slides - 3) / 2) * 2 + 1 : -1;
                    boolean showEndReverse = nowMs <= ro.endTimeMs && lastEndBounceSpan >= 0 && currentSpan <= lastEndBounceSpan;
                    boolean showStartReverse = nowMs <= ro.endTimeMs && lastStartBounceSpan >= 0 && currentSpan <= lastStartBounceSpan;
                    double endReverseAngle = ro.sliderPath.tangentAngleAt(1.0) + Math.PI;
                    double startReverseAngle = ro.sliderPath.tangentAngleAt(0.0);

                    List<RenderState.VisibleSliderTick> ticksView = new ArrayList<>();
                    for (int ti = 0; ti < ro.sliderTicks.size(); ti++) {
                        SliderTick st = ro.sliderTicks.get(ti);
                        if (st.spanIndex() != currentSpan || ro.tickPassed[ti]) {
                            continue;
                        }
                        ticksView.add(new RenderState.VisibleSliderTick(st.position(), ro.tickHit[ti], false, alpha));
                    }

                    visibleSliders.add(new RenderState.VisibleSlider(
                        ro.index, ro.startTimeMs, ro.endTimeMs, ro.startPos, ro.endPos,
                        ro.sliderPath, ro.slides, currentSpan, ro.comboNumber, ro.comboColorArgb,
                        alpha, headAlpha, approach, ro.headJudged, active,
                        ballPos, ballAngle, ro.tracking, ro.followCircleScale,
                        showEndReverse, endReverseAngle, showStartReverse, startReverseAngle,
                        ticksView
                    ));
                }
                case SPINNER -> {
                    if (nowMs < ro.startTimeMs - 400.0 || nowMs > ro.endTimeMs + HIT_BURST_DURATION_MS) {
                        continue;
                    }
                    float alpha;
                    if (nowMs < ro.startTimeMs) {
                        alpha = (float) Math.clamp((nowMs - (ro.startTimeMs - 400.0)) / 400.0, 0.0, 1.0);
                    } else if (nowMs <= ro.endTimeMs) {
                        alpha = 1.0f;
                    } else {
                        alpha = (float) Math.clamp(1.0 - (nowMs - ro.endTimeMs) / HIT_BURST_DURATION_MS, 0.0, 1.0);
                    }
                    double dur = Math.max(1.0, ro.endTimeMs - ro.startTimeMs);
                    float approach = (float) Math.clamp(1.0 - (nowMs - ro.startTimeMs) / dur, 0.0, 1.0);
                    visibleSpinner = new RenderState.VisibleSpinner(
                        ro.index, ro.startTimeMs, ro.endTimeMs, alpha, approach,
                        ro.spinnerCompletionRatio(), ro.visualSpinnerRotationRad,
                        (int) Math.round(ro.smoothedRpm), ro.spinnerBonusAwarded
                    );
                }
            }
        }

        visibleCircles.sort(Comparator.comparingDouble(RenderState.VisibleCircle::startTimeMs).reversed());
        visibleSliders.sort(Comparator.comparingDouble(RenderState.VisibleSlider::startTimeMs).reversed());

        // Cursor trail view
        List<RenderState.CursorTrailPoint> trailViews = new ArrayList<>(cursorTrail.size());
        for (TrailSample sample : cursorTrail) {
            double age = Math.max(0.0, nowMs - sample.timeMs);
            if (age <= TRAIL_LIFETIME_MS) {
                float a = (float) Math.clamp(1.0 - age / TRAIL_LIFETIME_MS, 0.0, 1.0);
                trailViews.add(new RenderState.CursorTrailPoint(sample.pos, age, a));
            }
        }

        // Follow points view (sliding window)
        while (followScanStart < followSegments.size() && followSegments.get(followScanStart).nextStartMs + 120.0 < nowMs) {
            followScanStart++;
        }
        List<RenderState.FollowPointView> followViews = new ArrayList<>();
        for (int i = followScanStart; i < followSegments.size(); i++) {
            FollowSegment seg = followSegments.get(i);
            double appearStart = seg.prevEndMs - preempt * 0.4;
            if (appearStart > nowMs) {
                break;
            }
            if (nowMs > seg.nextStartMs + 120.0) {
                continue;
            }
            double span = Math.max(1.0, seg.nextStartMs - seg.prevEndMs);
            for (FollowDot dot : seg.dots) {
                double dotAppear = seg.prevEndMs - preempt * 0.4 + dot.fraction * span * 0.6;
                double dotFadeOut = seg.prevEndMs + dot.fraction * span;
                if (nowMs < dotAppear || nowMs > dotFadeOut + 120.0) {
                    continue;
                }
                float inAlpha = (float) Math.clamp((nowMs - dotAppear) / 140.0, 0.0, 1.0);
                float outAlpha = (float) Math.clamp(1.0 - (nowMs - dotFadeOut) / 120.0, 0.0, 1.0);
                float a = Math.min(inAlpha, outAlpha) * 0.65f;
                if (a > 0.02f) {
                    followViews.add(new RenderState.FollowPointView(dot.pos, seg.angleRad, a));
                }
            }
        }

        // Judgement popups view
        List<RenderState.JudgementPopup> popupViews = new ArrayList<>(activePopups.size());
        for (ActivePopup p : activePopups) {
            double age = nowMs - p.createdAtMs;
            if (age < 0.0 || age > POPUP_DURATION_MS) {
                continue;
            }
            float progress = (float) (age / POPUP_DURATION_MS);
            float alpha = progress < 0.55f ? 1.0f : (float) Math.clamp(1.0 - (progress - 0.55) / 0.45, 0.0, 1.0);
            float scale = progress < 0.14f
                ? (0.65f + (progress / 0.14f) * 0.50f)
                : (progress < 0.28f ? (1.15f - ((progress - 0.14f) / 0.14f) * 0.15f) : 1.0f);
            popupViews.add(new RenderState.JudgementPopup(p.pos, p.judgement, progress, alpha, scale));
        }

        // Hit error bar ticks view
        List<RenderState.HitErrorTick> errorTickViews = new ArrayList<>(activeHitErrors.size());
        for (ActiveHitError e : activeHitErrors) {
            double age = nowMs - e.createdAtMs;
            if (age >= 0.0 && age <= HIT_ERROR_LIFETIME_MS) {
                errorTickViews.add(new RenderState.HitErrorTick(e.errorMs, age, e.judgement));
            }
        }

        boolean skippable = canSkipIntro();
        double skipTarget = skippable ? (mapStartMs - SKIP_INTRO_LAND_BEFORE_FIRST_MS) : 0.0;
        double rawBpm = beatmap.uninheritedTimingPointAt(nowMs).bpm();
        double currentBpm = (Double.isFinite(rawBpm) && rawBpm > 0.0) ? rawBpm : 120.0;

        return new RenderState(
            state,
            nowMs,
            mapStartMs,
            mapEndMs,
            preempt,
            fadeIn,
            stats.circleRadius(),
            score,
            combo,
            maxCombo,
            computeAccuracy(),
            hp,
            count300,
            count100,
            count50,
            countMiss,
            beatmap.isKiaiAt(nowMs),
            cursorPos,
            trailViews,
            k1Down,
            k2Down,
            k1Count,
            k2Count,
            visibleCircles,
            visibleSliders,
            visibleSpinner,
            followViews,
            popupViews,
            mods,
            mods.has(Mod.AUTO),
            errorTickViews,
            stats.hitWindow300Ms(),
            stats.hitWindow100Ms(),
            stats.hitWindow50Ms(),
            skippable,
            skipTarget,
            currentBpm
        );
    }

    public PlayResult buildResult() {
        boolean passed = state != PlayState.FAILED;
        Grade grade = Grade.compute(count300, count100, count50, countMiss, passed);
        return new PlayResult(
            beatmap.id(),
            score,
            computeAccuracy(),
            maxCombo,
            beatmapMaxCombo,
            count300,
            count100,
            count50,
            countMiss,
            grade,
            mods,
            passed,
            System.currentTimeMillis()
        );
    }

    /**
     * Computes end-of-play osu! timing statistics (Unstable Rate = 10 * population stdev of hit timing errors,
     * mean offset, early/late extremes, and up to 160 chronological error samples for the Results graph).
     */
    public PlayStats buildPlayStats() {
        int judgedTotal = count300 + count100 + count50 + countMiss;
        int n = allHitErrorsMs.size();
        if (n == 0) {
            return judgedTotal == 0
                ? PlayStats.empty()
                : new PlayStats(0.0, 0.0, 0.0, 0.0, judgedTotal, new double[0]);
        }

        double sum = 0.0;
        double maxEarly = 0.0;
        double maxLate = 0.0;
        for (int i = 0; i < n; i++) {
            double e = allHitErrorsMs.get(i);
            sum += e;
            if (e < maxEarly) maxEarly = e;
            if (e > maxLate) maxLate = e;
        }
        double mean = sum / n;

        double varSum = 0.0;
        for (int i = 0; i < n; i++) {
            double d = allHitErrorsMs.get(i) - mean;
            varSum += d * d;
        }
        double ur = 10.0 * Math.sqrt(varSum / n);

        double[] samples;
        if (n <= PlayStats.MAX_GRAPH_SAMPLES) {
            samples = new double[n];
            for (int i = 0; i < n; i++) {
                samples[i] = allHitErrorsMs.get(i);
            }
        } else {
            samples = new double[PlayStats.MAX_GRAPH_SAMPLES];
            double scale = (double) (n - 1) / (PlayStats.MAX_GRAPH_SAMPLES - 1);
            for (int i = 0; i < PlayStats.MAX_GRAPH_SAMPLES; i++) {
                int idx = Math.min(n - 1, (int) Math.round(i * scale));
                samples[i] = allHitErrorsMs.get(idx);
            }
        }

        return new PlayStats(ur, mean, maxEarly, maxLate, judgedTotal, samples);
    }

    public PlayState getState() {
        return state;
    }

    public Beatmap getBeatmap() {
        return beatmap;
    }

    public ModSet getMods() {
        return mods;
    }

    public double getSongTimeMs() {
        return clock.getSongTimeMs();
    }

    public DifficultyStats getDifficultyStats() {
        return stats;
    }

    private static double sanitizeFinite(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    private static Vec2 sanitizeVec2(Vec2 pos) {
        if (pos == null || !Double.isFinite(pos.x()) || !Double.isFinite(pos.y())) {
            return Vec2.PLAYFIELD_CENTER;
        }
        return pos;
    }

    private static SliderPath fallbackSliderPath(Vec2 point) {
        Vec2 p = sanitizeVec2(point);
        List<Vec2> pts = List.of(p, p);
        return new SliderPath() {
            @Override
            public List<Vec2> sampledPoints() { return pts; }
            @Override
            public double pixelLength() { return 0.0; }
            @Override
            public Vec2 positionAt(double progress01) { return p; }
            @Override
            public double tangentAngleAt(double progress01) { return 0.0; }
        };
    }

    private static SliderPath wrapSafePath(SliderPath delegate, Vec2 fallbackPos) {
        if (delegate == null) {
            return fallbackSliderPath(fallbackPos);
        }
        List<Vec2> raw = delegate.sampledPoints();
        List<Vec2> cleanPoints;
        if (raw == null || raw.isEmpty()) {
            cleanPoints = List.of(fallbackPos, fallbackPos);
        } else {
            cleanPoints = new ArrayList<>(raw.size());
            for (Vec2 v : raw) {
                cleanPoints.add(sanitizeVec2(v));
            }
            if (cleanPoints.size() == 1) {
                cleanPoints.add(cleanPoints.get(0));
            }
        }
        double safeLen = Math.max(0.0, sanitizeFinite(delegate.pixelLength(), 0.0));
        return new SliderPath() {
            @Override
            public List<Vec2> sampledPoints() { return cleanPoints; }

            @Override
            public double pixelLength() { return safeLen; }

            @Override
            public Vec2 positionAt(double progress01) {
                double p = Double.isFinite(progress01) ? Math.clamp(progress01, 0.0, 1.0) : 0.0;
                Vec2 out = delegate.positionAt(p);
                return sanitizeVec2(out != null ? out : fallbackPos);
            }

            @Override
            public double tangentAngleAt(double progress01) {
                double p = Double.isFinite(progress01) ? Math.clamp(progress01, 0.0, 1.0) : 0.0;
                double a = delegate.tangentAngleAt(p);
                return Double.isFinite(a) ? a : 0.0;
            }
        };
    }

    private static Vec2 sliderBallAt(RuntimeObject ro, double timeMs) {
        double elapsed = Math.clamp(timeMs - ro.startTimeMs, 0.0, Math.max(0.0, ro.endTimeMs - ro.startTimeMs));
        double spanDur = Math.max(1.0, ro.spanDurationMs);
        int span = Math.min(ro.slides - 1, (int) (elapsed / spanDur));
        double progress = Math.clamp((elapsed - span * spanDur) / spanDur, 0.0, 1.0);
        return ro.sliderPath.positionAtSpan(span, progress);
    }

    private static float computeFadeInAlpha(double nowMs, double appearMs, double fadeInMs) {
        return (float) Math.clamp((nowMs - appearMs) / Math.max(1.0, fadeInMs), 0.0, 1.0);
    }

    private static float computeApproachScale(double nowMs, double startTimeMs, double preemptMs) {
        if (nowMs >= startTimeMs) {
            return 1.0f;
        }
        double remaining = Math.clamp((startTimeMs - nowMs) / Math.max(1.0, preemptMs), 0.0, 1.0);
        return (float) (1.0 + 2.0 * remaining);
    }

    private static double wrapAngleRadians(double a) {
        while (a > Math.PI) a -= 2.0 * Math.PI;
        while (a <= -Math.PI) a += 2.0 * Math.PI;
        return a;
    }

    private enum ObjType { CIRCLE, SLIDER, SPINNER }

    private record BreakSpan(double startMs, double endMs) {}

    private record FollowDot(Vec2 pos, double fraction) {}

    private record FollowSegment(double prevEndMs, double nextStartMs, double angleRad, List<FollowDot> dots) {}

    private record TrailSample(Vec2 pos, double timeMs) {}

    private record ActivePopup(Vec2 pos, Judgement judgement, double createdAtMs) {}

    private record ActiveHitError(double errorMs, double createdAtMs, Judgement judgement) {}

    private static final class RuntimeObject {
        final ObjType type;
        final HitObject source;
        final int index;
        final double startTimeMs;
        final double endTimeMs;
        final Vec2 startPos;
        final Vec2 endPos;
        final int comboNumber;
        final int comboColorArgb;

        final SliderPath sliderPath;
        final List<SliderTick> sliderTicks;
        final int slides;
        final double spanDurationMs;
        final int totalCheckpoints;
        final boolean[] tickHit;
        final boolean[] tickPassed;

        boolean headJudged;
        boolean headHit;
        boolean tracking;
        float followCircleScale = 1.0f;
        int nextTickIndex = 0;
        int nextRepeatSpan = 1;
        boolean tailEvaluated;
        boolean tailHit;
        int hitCheckpoints = 0;

        final double requiredSpinnerRotations;
        double accumulatedSpinnerRadians = 0.0;
        double visualSpinnerRotationRad = 0.0;
        double lastSpinnerAngleRad = 0.0;
        double lastSpinnerMoveMs = 0.0;
        boolean hasLastSpinnerAngle = false;
        int spinnerScoreStepsAwarded = 0;
        int spinnerBonusAwarded = 0;
        double smoothedRpm = 0.0;

        boolean judged = false;
        Judgement finalJudgement = null;
        double judgedAtMs = 0.0;

        private RuntimeObject(
            ObjType type, HitObject source, double startTimeMs, double endTimeMs,
            Vec2 startPos, Vec2 endPos, int comboColorArgb,
            SliderPath sliderPath, List<SliderTick> sliderTicks, int slides, double spanDurationMs,
            int totalCheckpoints, double requiredSpinnerRotations
        ) {
            this.type = type;
            this.source = source;
            this.index = source.index();
            this.startTimeMs = startTimeMs;
            this.endTimeMs = endTimeMs;
            this.startPos = startPos;
            this.endPos = endPos;
            this.comboNumber = source.comboNumber();
            this.comboColorArgb = comboColorArgb;
            this.sliderPath = sliderPath;
            this.sliderTicks = sliderTicks;
            this.slides = slides;
            this.spanDurationMs = spanDurationMs;
            this.totalCheckpoints = totalCheckpoints;
            this.tickHit = new boolean[sliderTicks.size()];
            this.tickPassed = new boolean[sliderTicks.size()];
            this.requiredSpinnerRotations = requiredSpinnerRotations;
        }

        static RuntimeObject circle(HitObject.HitCircle c, double startMs, Vec2 pos, int color) {
            return new RuntimeObject(ObjType.CIRCLE, c, startMs, startMs, pos, pos, color, null, List.of(), 0, 0.0, 1, 0.0);
        }

        static RuntimeObject slider(HitObject.SliderObject s, double startMs, double endMs, Vec2 start, Vec2 end,
                                    SliderPath path, List<SliderTick> ticks, int slides, double spanDurationMs,
                                    int totalCheckpoints, int color) {
            return new RuntimeObject(ObjType.SLIDER, s, startMs, endMs, start, end, color, path, ticks,
                slides, spanDurationMs, totalCheckpoints, 0.0);
        }

        static RuntimeObject spinner(HitObject.SpinnerObject sp, double startMs, double endMs, int color, double requiredRotations) {
            return new RuntimeObject(ObjType.SPINNER, sp, startMs, endMs, Vec2.PLAYFIELD_CENTER, Vec2.PLAYFIELD_CENTER,
                color, null, List.of(), 0, 0.0, 1, requiredRotations);
        }

        double spinnerCompletionRatio() {
            if (requiredSpinnerRotations <= 0.0) {
                return 1.0;
            }
            return (accumulatedSpinnerRadians / (2.0 * Math.PI)) / requiredSpinnerRotations;
        }
    }
}
