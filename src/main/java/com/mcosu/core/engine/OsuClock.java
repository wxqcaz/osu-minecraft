package com.mcosu.core.engine;

import java.util.OptionalDouble;

/**
 * High-precision sub-millisecond gameplay clock driven by System.nanoTime()
 * with smooth PLL drift correction against hardware audio playback position.
 *
 * <p>Audio offset convention: effective audio target is {@code audioPositionMs + audioOffsetMs}
 * (positive offset pulls gameplay time slightly earlier; negative offset delays it).
 */
public final class OsuClock {
    public static final double DEFAULT_MIN_LEAD_IN_MS = 1500.0;
    public static final double PLL_DEADBAND_MS = 2.0;
    public static final double PLL_SNAP_THRESHOLD_MS = 35.0;
    public static final double PLL_PULL_FACTOR = 0.10;

    private final double leadInStartMs;
    private final double clockRate;
    private final double audioOffsetMs;

    private double songTimeMs;
    private long lastUpdateNanos;
    private boolean started;
    private boolean paused;

    public OsuClock(double audioLeadInMs, double clockRate, double audioOffsetMs) {
        this(
            -Math.max(Double.isFinite(audioLeadInMs) ? audioLeadInMs : 0.0, DEFAULT_MIN_LEAD_IN_MS),
            clockRate,
            audioOffsetMs,
            true
        );
    }

    private OsuClock(double explicitStartMs, double clockRate, double audioOffsetMs, boolean explicit) {
        this.leadInStartMs = Double.isFinite(explicitStartMs) ? explicitStartMs : -DEFAULT_MIN_LEAD_IN_MS;
        this.clockRate = (Double.isFinite(clockRate) && clockRate > 0.0) ? clockRate : 1.0;
        this.audioOffsetMs = Double.isFinite(audioOffsetMs) ? audioOffsetMs : 0.0;
        this.songTimeMs = this.leadInStartMs;
    }

    /**
     * Creates a clock with an explicit initial song timestamp (used when the beatmap contains
     * objects at negative timestamps so lead-in still precedes the earliest object).
     */
    public static OsuClock withStartTime(double startSongTimeMs, double clockRate, double audioOffsetMs) {
        return new OsuClock(startSongTimeMs, clockRate, audioOffsetMs, true);
    }

    public void start(long nowNanos) {
        this.started = true;
        this.paused = false;
        this.lastUpdateNanos = nowNanos;
        this.songTimeMs = this.leadInStartMs;
    }

    public void pause(long nowNanos) {
        if (!started || paused) {
            return;
        }
        advanceWallClock(nowNanos);
        this.paused = true;
    }

    public void resume(long nowNanos) {
        if (!started || !paused) {
            return;
        }
        this.paused = false;
        this.lastUpdateNanos = nowNanos;
    }

    public void seekTo(double targetSongTimeMs, long nowNanos) {
        if (!Double.isFinite(targetSongTimeMs)) {
            return;
        }
        this.songTimeMs = targetSongTimeMs;
        this.lastUpdateNanos = nowNanos;
    }

    /**
     * Advances the clock using monotonic nanoseconds and applies smooth PLL drift correction
     * when hardware audio playback position is available.
     */
    public double update(long nowNanos, OptionalDouble audioPositionMs) {
        if (!started || paused) {
            return songTimeMs;
        }
        advanceWallClock(nowNanos);

        if (audioPositionMs != null && audioPositionMs.isPresent() && songTimeMs >= -50.0) {
            double rawAudioMs = audioPositionMs.getAsDouble();
            if (Double.isFinite(rawAudioMs) && rawAudioMs >= 0.0) {
                double targetMs = rawAudioMs + audioOffsetMs;
                double drift = targetMs - songTimeMs;
                double absDrift = Math.abs(drift);
                if (absDrift > PLL_SNAP_THRESHOLD_MS) {
                    songTimeMs = targetMs;
                } else if (absDrift >= PLL_DEADBAND_MS) {
                    songTimeMs += drift * PLL_PULL_FACTOR;
                }
            }
        }
        return songTimeMs;
    }

    private void advanceWallClock(long nowNanos) {
        long deltaNanos = nowNanos - lastUpdateNanos;
        if (deltaNanos > 0L) {
            double deltaMs = deltaNanos / 1_000_000.0;
            songTimeMs += deltaMs * clockRate;
        }
        lastUpdateNanos = nowNanos;
    }

    public double getSongTimeMs() {
        return songTimeMs;
    }

    public double getLeadInStartMs() {
        return leadInStartMs;
    }

    public double getClockRate() {
        return clockRate;
    }

    public double getAudioOffsetMs() {
        return audioOffsetMs;
    }

    public boolean isStarted() {
        return started;
    }

    public boolean isPaused() {
        return paused;
    }
}
