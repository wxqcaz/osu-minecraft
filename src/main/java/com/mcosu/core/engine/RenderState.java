package com.mcosu.core.engine;

import com.mcosu.core.model.Judgement;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.SliderPath;
import com.mcosu.core.model.Vec2;

import java.util.List;

/**
 * Immutable per-frame snapshot produced by OsuGameEngine for the Minecraft renderer.
 * All coordinates are in osu!standard 512x384 playfield space; all colors are full 0xAARRGGBB.
 */
public record RenderState(
    PlayState state,
    double songTimeMs,
    double mapStartMs,
    double mapEndMs,
    double preemptMs,
    double fadeInMs,
    double circleRadiusOsu,
    long score,
    int combo,
    int maxCombo,
    double accuracy,
    double hp,
    int count300,
    int count100,
    int count50,
    int countMiss,
    boolean kiaiActive,
    Vec2 cursorPos,
    List<CursorTrailPoint> cursorTrail,
    boolean k1Down,
    boolean k2Down,
    int k1Count,
    int k2Count,
    List<VisibleCircle> circles,
    List<VisibleSlider> sliders,
    VisibleSpinner spinner,
    List<FollowPointView> followPoints,
    List<JudgementPopup> popups,
    ModSet mods,
    boolean autoActive,
    List<HitErrorTick> hitErrorTicks,
    double hitWindow300,
    double hitWindow100,
    double hitWindow50,
    boolean canSkipIntro,
    double skipTargetMs,
    double currentBpm
) {
    public RenderState {
        cursorTrail = cursorTrail == null ? List.of() : List.copyOf(cursorTrail);
        circles = circles == null ? List.of() : List.copyOf(circles);
        sliders = sliders == null ? List.of() : List.copyOf(sliders);
        followPoints = followPoints == null ? List.of() : List.copyOf(followPoints);
        popups = popups == null ? List.of() : List.copyOf(popups);
        mods = mods == null ? ModSet.empty() : mods;
        hitErrorTicks = hitErrorTicks == null ? List.of() : List.copyOf(hitErrorTicks);
    }

    public double progress01() {
        double span = Math.max(1.0, mapEndMs - mapStartMs);
        return Math.clamp((songTimeMs - mapStartMs) / span, 0.0, 1.0);
    }

    public double accuracyPercent() {
        return accuracy * 100.0;
    }

    /**
     * Timing error sample for the unstable-rate hit error bar (negative = early, positive = late).
     */
    public record HitErrorTick(double errorMs, double ageMs, Judgement judgement) {}

    public record CursorTrailPoint(Vec2 pos, double ageMs, float alpha) {}

    public record VisibleCircle(
        int objectIndex,
        double startTimeMs,
        Vec2 pos,
        int comboNumber,
        int comboColorArgb,
        float alpha,
        float approachScale,
        boolean judged,
        float hitBurstProgress
    ) {}

    public record VisibleSliderTick(
        Vec2 pos,
        boolean hit,
        boolean passed,
        float alpha
    ) {}

    public record VisibleSlider(
        int objectIndex,
        double startTimeMs,
        double endTimeMs,
        Vec2 startPos,
        Vec2 endPos,
        SliderPath path,
        int slides,
        int currentSpan,
        int comboNumber,
        int comboColorArgb,
        float alpha,
        float headAlpha,
        float approachScale,
        boolean headJudged,
        boolean active,
        Vec2 ballPos,
        double ballAngleRad,
        boolean tracking,
        float followCircleScale,
        boolean showEndReverseArrow,
        double endReverseAngleRad,
        boolean showStartReverseArrow,
        double startReverseAngleRad,
        List<VisibleSliderTick> visibleTicks
    ) {
        public VisibleSlider {
            visibleTicks = visibleTicks == null ? List.of() : List.copyOf(visibleTicks);
        }
    }

    public record VisibleSpinner(
        int objectIndex,
        double startTimeMs,
        double endTimeMs,
        float alpha,
        float approachScale,
        double completionRatio,
        double rotationAngleRad,
        int rpm,
        int bonusSpins
    ) {}

    public record FollowPointView(
        Vec2 pos,
        double angleRad,
        float alpha
    ) {}

    public record JudgementPopup(
        Vec2 pos,
        Judgement judgement,
        float ageProgress01,
        float alpha,
        float scale
    ) {}
}
