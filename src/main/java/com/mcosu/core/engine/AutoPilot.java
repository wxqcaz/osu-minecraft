package com.mcosu.core.engine;

import com.mcosu.core.model.SliderPath;
import com.mcosu.core.model.Vec2;

import java.util.List;

/**
 * Smooth, deterministic Auto-mod pilot that glides between hit objects with cosine easing,
 * tracks slider paths accurately, spins spinners at high RPM, and alternates K1/K2 independently
 * for 100% SS full-combo runs. Uses O(1) sliding-window lookup for marathon beatmaps.
 */
public final class AutoPilot {
    private static final double SPINNER_RADIUS = 64.0;
    private static final double SPINNER_REV_PER_SEC = 6.5; // 390 RPM -> guaranteed clear + bonus spins
    private static final double MAX_GLIDE_MS = 650.0;
    private static final double CIRCLE_TAP_HOLD_MS = 55.0;
    private static final double HOLD_END_BUFFER_MS = 25.0;

    public record Target(
        int index,
        double startTimeMs,
        double endTimeMs,
        Vec2 startPos,
        Vec2 endPos,
        SliderPath sliderPath,
        int slides,
        double spanDurationMs,
        boolean spinner
    ) {
        public Vec2 positionDuring(double timeMs) {
            if (spinner) {
                double elapsedSec = Math.max(0.0, (timeMs - startTimeMs) / 1000.0);
                double angle = elapsedSec * SPINNER_REV_PER_SEC * Math.PI * 2.0;
                return new Vec2(
                    Vec2.PLAYFIELD_CENTER.x() + Math.cos(angle) * SPINNER_RADIUS,
                    Vec2.PLAYFIELD_CENTER.y() + Math.sin(angle) * SPINNER_RADIUS
                );
            }
            if (sliderPath != null) {
                double elapsed = Math.clamp(timeMs - startTimeMs, 0.0, Math.max(0.0, endTimeMs - startTimeMs));
                double spanDur = Math.max(1.0, spanDurationMs);
                int span = Math.min(Math.max(1, slides) - 1, (int) (elapsed / spanDur));
                double progress = Math.clamp((elapsed - span * spanDur) / spanDur, 0.0, 1.0);
                Vec2 p = sliderPath.positionAtSpan(span, progress);
                return (p != null && Double.isFinite(p.x()) && Double.isFinite(p.y())) ? p : startPos;
            }
            return startPos;
        }
    }

    private final List<Target> targets;
    private int nextHitIndex = 0;
    private int cursorScanIndex = 0;
    private InputChannel nextChannel = InputChannel.K1;
    private boolean k1Held = false;
    private boolean k2Held = false;
    private double k1ReleaseMs = Double.NEGATIVE_INFINITY;
    private double k2ReleaseMs = Double.NEGATIVE_INFINITY;
    private double lastUpdateMs = Double.NEGATIVE_INFINITY;

    public AutoPilot(List<Target> targets) {
        this.targets = targets == null ? List.of() : List.copyOf(targets);
    }

    public void reset() {
        this.nextHitIndex = 0;
        this.cursorScanIndex = 0;
        this.nextChannel = InputChannel.K1;
        this.k1Held = false;
        this.k2Held = false;
        this.k1ReleaseMs = Double.NEGATIVE_INFINITY;
        this.k2ReleaseMs = Double.NEGATIVE_INFINITY;
        this.lastUpdateMs = Double.NEGATIVE_INFINITY;
    }

    public void onSeek(double newSongTimeMs) {
        this.lastUpdateMs = newSongTimeMs;
        if (nextHitIndex > 0 && targets.get(Math.min(nextHitIndex, targets.size() - 1)).startTimeMs() > newSongTimeMs) {
            this.cursorScanIndex = 0;
        }
    }

    /**
     * Drives cursor movement and independent K1/K2 inputs on {@code engine} up to {@code songTimeMs}.
     */
    public void update(double songTimeMs, OsuGameEngine engine) {
        if (targets.isEmpty()) {
            engine.applyAutoCursor(Vec2.PLAYFIELD_CENTER);
            return;
        }

        releaseExpiredChannels(songTimeMs, engine);

        while (nextHitIndex < targets.size() && songTimeMs >= targets.get(nextHitIndex).startTimeMs()) {
            Target target = targets.get(nextHitIndex);
            InputChannel ch = nextChannel;
            nextChannel = (ch == InputChannel.K1) ? InputChannel.K2 : InputChannel.K1;

            if (isHeld(ch)) {
                releaseChannel(ch, engine);
            }

            Vec2 hitPos = target.spinner() ? target.positionDuring(target.startTimeMs()) : target.startPos();
            engine.applyAutoCursor(hitPos);
            engine.applyAutoKeyPress(ch, hitPos.x(), hitPos.y(), target.startTimeMs());

            double holdUntil;
            if (target.sliderPath() != null || target.spinner()) {
                holdUntil = target.endTimeMs() + HOLD_END_BUFFER_MS;
            } else {
                double nextGap = (nextHitIndex + 1 < targets.size())
                    ? (targets.get(nextHitIndex + 1).startTimeMs() - target.startTimeMs())
                    : CIRCLE_TAP_HOLD_MS;
                holdUntil = target.startTimeMs() + Math.min(CIRCLE_TAP_HOLD_MS, Math.max(8.0, nextGap * 0.45));
            }
            markHeld(ch, holdUntil);
            nextHitIndex++;
        }

        Target activeSpinner = findActiveOrFinishingSpinner(songTimeMs);
        Target finishingSlider = findFinishingSlider(songTimeMs);
        if (activeSpinner != null) {
            double fromMs = Math.max(activeSpinner.startTimeMs(),
                Double.isFinite(lastUpdateMs) ? lastUpdateMs : activeSpinner.startTimeMs());
            double toMs = Math.min(songTimeMs, activeSpinner.endTimeMs());
            double stepMs = 8.0;
            for (double t = fromMs + stepMs; t < toMs; t += stepMs) {
                engine.applyAutoCursor(activeSpinner.positionDuring(t));
            }
            engine.applyAutoCursor(activeSpinner.positionDuring(toMs));
        } else if (finishingSlider != null) {
            engine.applyAutoCursor(finishingSlider.endPos());
        } else {
            engine.applyAutoCursor(computeCursorPos(songTimeMs));
        }

        releaseExpiredChannels(songTimeMs, engine);
        lastUpdateMs = songTimeMs;
    }

    private boolean isHeld(InputChannel ch) {
        return ch == InputChannel.K1 ? k1Held : k2Held;
    }

    private void markHeld(InputChannel ch, double releaseAtMs) {
        if (ch == InputChannel.K1) {
            k1Held = true;
            k1ReleaseMs = releaseAtMs;
        } else {
            k2Held = true;
            k2ReleaseMs = releaseAtMs;
        }
    }

    private void releaseChannel(InputChannel ch, OsuGameEngine engine) {
        if (ch == InputChannel.K1 && k1Held) {
            k1Held = false;
            engine.applyAutoKeyRelease(InputChannel.K1);
        } else if (ch == InputChannel.K2 && k2Held) {
            k2Held = false;
            engine.applyAutoKeyRelease(InputChannel.K2);
        }
    }

    private void releaseExpiredChannels(double songTimeMs, OsuGameEngine engine) {
        if (k1Held && songTimeMs >= k1ReleaseMs) {
            releaseChannel(InputChannel.K1, engine);
        }
        if (k2Held && songTimeMs >= k2ReleaseMs) {
            releaseChannel(InputChannel.K2, engine);
        }
    }

    private Target findActiveOrFinishingSpinner(double songTimeMs) {
        double prev = Double.isFinite(lastUpdateMs) ? lastUpdateMs : Double.NEGATIVE_INFINITY;
        for (int i = Math.max(0, nextHitIndex - 3); i < Math.min(targets.size(), nextHitIndex + 1); i++) {
            Target t = targets.get(i);
            if (!t.spinner()) {
                continue;
            }
            boolean activeNow = songTimeMs >= t.startTimeMs() && songTimeMs <= t.endTimeMs();
            boolean finishedThisStep = prev < t.endTimeMs() && songTimeMs >= t.endTimeMs();
            if (activeNow || finishedThisStep) {
                return t;
            }
        }
        return null;
    }

    private Target findFinishingSlider(double songTimeMs) {
        double prev = Double.isFinite(lastUpdateMs) ? lastUpdateMs : Double.NEGATIVE_INFINITY;
        for (int i = Math.max(0, nextHitIndex - 3); i < Math.min(targets.size(), nextHitIndex + 1); i++) {
            Target t = targets.get(i);
            if (t.sliderPath() != null && prev < t.endTimeMs() && songTimeMs >= t.endTimeMs()) {
                return t;
            }
        }
        return null;
    }

    public Vec2 computeCursorPos(double songTimeMs) {
        if (targets.isEmpty()) {
            return Vec2.PLAYFIELD_CENTER;
        }

        Target first = targets.get(0);
        if (songTimeMs <= first.startTimeMs()) {
            double glideStart = first.startTimeMs() - MAX_GLIDE_MS;
            if (songTimeMs <= glideStart) {
                return Vec2.PLAYFIELD_CENTER;
            }
            double t = smoothstep((songTimeMs - glideStart) / MAX_GLIDE_MS);
            return Vec2.PLAYFIELD_CENTER.lerp(first.startPos(), t);
        }

        // Advance sliding scan pointer monotonically while next object has already started
        if (cursorScanIndex >= targets.size() || targets.get(cursorScanIndex).startTimeMs() > songTimeMs) {
            cursorScanIndex = 0;
        }
        while (cursorScanIndex + 1 < targets.size() && targets.get(cursorScanIndex + 1).startTimeMs() <= songTimeMs) {
            cursorScanIndex++;
        }

        for (int i = Math.max(0, cursorScanIndex - 1); i < targets.size(); i++) {
            Target curr = targets.get(i);
            if (songTimeMs >= curr.startTimeMs() && songTimeMs <= curr.endTimeMs()) {
                return curr.positionDuring(songTimeMs);
            }
            if (i + 1 < targets.size()) {
                Target next = targets.get(i + 1);
                if (songTimeMs > curr.endTimeMs() && songTimeMs < next.startTimeMs()) {
                    double gap = next.startTimeMs() - curr.endTimeMs();
                    double glideDuration = Math.min(gap, MAX_GLIDE_MS);
                    double glideStart = next.startTimeMs() - glideDuration;
                    if (songTimeMs <= glideStart) {
                        return curr.endPos();
                    }
                    double t = smoothstep((songTimeMs - glideStart) / Math.max(1.0, glideDuration));
                    Vec2 dest = next.spinner() ? next.positionDuring(next.startTimeMs()) : next.startPos();
                    return curr.endPos().lerp(dest, t);
                }
            }
            if (curr.startTimeMs() > songTimeMs) {
                break;
            }
        }

        return targets.get(targets.size() - 1).endPos();
    }

    private static double smoothstep(double x) {
        double c = Math.clamp(x, 0.0, 1.0);
        return 0.5 - 0.5 * Math.cos(c * Math.PI);
    }
}
