package com.mcosu.client.render;

import com.mcosu.McOsuMod;
import com.mcosu.core.parser.BeatmapLibrary;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Streams beatmap video backgrounds via an external {@code ffmpeg} process on a daemon thread,
 * decoding 640x360 @ 24fps raw RGBA frames paced to osu! song time (respecting offset, pause,
 * DT/HT rate, and seek/skipIntro) into a single reused LinearDynamicTexture.
 * Degrades silently to static beatmap backgrounds when {@code ffmpeg} is unavailable and guarantees
 * zero leaked {@code ffmpeg} processes on {@link #close()}.
 */
public final class VideoBackgroundPlayer implements AutoCloseable {
    public static final int FRAME_WIDTH = 640;
    public static final int FRAME_HEIGHT = 360;
    public static final int TARGET_FPS = 24;
    public static final int FRAME_BYTES = FRAME_WIDTH * FRAME_HEIGHT * 4;
    private static final double FRAME_DURATION_MS = 1000.0 / TARGET_FPS;

    private static final AtomicLong TEXTURE_GEN = new AtomicLong(1);
    private static volatile Boolean ffmpegAvailableCache;

    private final Path videoFile;
    private final int videoOffsetMs;
    private final Object processLock = new Object();
    private final Object frameLock = new Object();

    private Process activeProcess;
    private Thread decoderThread;
    private volatile long sessionGeneration = 0L;

    private byte[] frontFrame = new byte[FRAME_BYTES];
    private byte[] uploadScratch = new byte[FRAME_BYTES];
    private volatile boolean hasNewFrame = false;
    private volatile boolean hasAnyFrame = false;
    private volatile boolean eof = false;
    private volatile boolean paused = false;
    private volatile boolean started = false;
    private volatile boolean closed = false;
    private volatile double currentSongTimeMs = Double.NEGATIVE_INFINITY;

    // Render-thread GPU texture state (lazily created in render())
    private Identifier textureId;
    private UiDrawHelper.LinearDynamicTexture dynamicTexture;

    public VideoBackgroundPlayer(BeatmapLibrary.VideoAsset asset) {
        if (asset == null || asset.file() == null) {
            throw new IllegalArgumentException("VideoAsset and video file must not be null");
        }
        this.videoFile = asset.file().toAbsolutePath().normalize();
        this.videoOffsetMs = asset.offsetMs();
    }

    /**
     * Probes once whether {@code ffmpeg} is available on PATH (result cached JVM-wide).
     */
    public static boolean isFfmpegAvailable() {
        Boolean cached = ffmpegAvailableCache;
        if (cached != null) {
            return cached;
        }
        synchronized (VideoBackgroundPlayer.class) {
            if (ffmpegAvailableCache != null) {
                return ffmpegAvailableCache;
            }
            boolean available = false;
            Process proc = null;
            try {
                ProcessBuilder pb = new ProcessBuilder("ffmpeg", "-version");
                pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
                pb.redirectError(ProcessBuilder.Redirect.DISCARD);
                proc = pb.start();
                boolean finished = proc.waitFor(3, TimeUnit.SECONDS);
                available = finished && proc.exitValue() == 0;
            } catch (Throwable ignored) {
                available = false;
            } finally {
                if (proc != null && proc.isAlive()) {
                    proc.destroyForcibly();
                }
            }
            ffmpegAvailableCache = available;
            return available;
        }
    }

    public int getVideoOffsetMs() {
        return videoOffsetMs;
    }

    public boolean hasDecodedFrame() {
        return hasAnyFrame;
    }

    public boolean isEof() {
        return eof;
    }

    /**
     * Updates playback pacing state. Starts decoding shortly before {@code videoOffsetMs} so
     * frame 0 is ready cleanly without blocking the render thread.
     */
    public void update(double songTimeMs, boolean isPaused) {
        if (closed || !isFfmpegAvailable()) {
            return;
        }
        this.currentSongTimeMs = songTimeMs;
        this.paused = isPaused;

        if (!started && songTimeMs >= videoOffsetMs - 1600.0) {
            double startSec = Math.max(0.0, (songTimeMs - videoOffsetMs) / 1000.0);
            startDecoderAt(startSec);
        }
    }

    /**
     * Seeks/restarts video playback cleanly at the given beatmap song timestamp (e.g. Skip Intro or Retry).
     */
    public void seek(double targetSongTimeMs) {
        if (closed || !isFfmpegAvailable()) {
            return;
        }
        this.currentSongTimeMs = targetSongTimeMs;
        double startSec = Math.max(0.0, (targetSongTimeMs - videoOffsetMs) / 1000.0);
        startDecoderAt(startSec);
    }

    public void setPaused(boolean isPaused) {
        this.paused = isPaused;
    }

    /**
     * Uploads any newly decoded RGBA frame into the reused LinearDynamicTexture on the render thread
     * and draws it full-screen dimmed by {@code dim01}. Returns false before offset, after EOF,
     * or while warming up so callers cleanly fall back to the static beatmap background.
     */
    public boolean render(
        GuiGraphicsExtractor g,
        int screenWidth,
        int screenHeight,
        double songTimeMs,
        float dim01
    ) {
        if (closed || !isFfmpegAvailable() || eof || songTimeMs < videoOffsetMs || !hasAnyFrame) {
            return false;
        }

        if (hasNewFrame) {
            uploadPendingFrame();
        }
        if (textureId == null || dynamicTexture == null) {
            return false;
        }

        float scale = Math.max((float) screenWidth / FRAME_WIDTH, (float) screenHeight / FRAME_HEIGHT);
        float drawW = FRAME_WIDTH * scale;
        float drawH = FRAME_HEIGHT * scale;
        float x = (screenWidth - drawW) * 0.5f;
        float y = (screenHeight - drawH) * 0.5f;

        UiDrawHelper.blitRect(g, textureId, x, y, drawW, drawH, FRAME_WIDTH, FRAME_HEIGHT, 0xFFFFFFFF);
        float dim = Math.clamp(dim01, 0.0f, 1.0f);
        if (dim > 0.01f) {
            g.fill(0, 0, screenWidth, screenHeight, UiDrawHelper.withAlpha(0xFF060812, dim));
        }
        return true;
    }

    /**
     * Returns a copy of the latest decoded RGBA frame bytes (useful for headless testing).
     */
    public byte[] copyLatestFrameRgba() {
        if (!hasAnyFrame) {
            return null;
        }
        byte[] copy = new byte[FRAME_BYTES];
        synchronized (frameLock) {
            System.arraycopy(frontFrame, 0, copy, 0, FRAME_BYTES);
        }
        return copy;
    }

    private void uploadPendingFrame() {
        synchronized (frameLock) {
            if (!hasNewFrame) {
                return;
            }
            System.arraycopy(frontFrame, 0, uploadScratch, 0, FRAME_BYTES);
            hasNewFrame = false;
        }

        if (dynamicTexture == null) {
            NativeImage image = new NativeImage(FRAME_WIDTH, FRAME_HEIGHT, true);
            textureId = Identifier.fromNamespaceAndPath(
                McOsuMod.MOD_ID,
                "dynamic/video_" + TEXTURE_GEN.getAndIncrement()
            );
            dynamicTexture = new UiDrawHelper.LinearDynamicTexture(textureId.toString(), image);
            Minecraft.getInstance().getTextureManager().register(textureId, dynamicTexture);
        }

        NativeImage pixels = dynamicTexture.getPixels();
        if (pixels == null) {
            return;
        }

        byte[] src = uploadScratch;
        int off = 0;
        for (int y = 0; y < FRAME_HEIGHT; y++) {
            for (int x = 0; x < FRAME_WIDTH; x++) {
                int r = src[off] & 0xFF;
                int gr = src[off + 1] & 0xFF;
                int b = src[off + 2] & 0xFF;
                off += 4;
                pixels.setPixel(x, y, 0xFF000000 | (r << 16) | (gr << 8) | b);
            }
        }
        dynamicTexture.upload();
    }

    private void startDecoderAt(double startSec) {
        if (closed || !Files.isRegularFile(videoFile)) {
            return;
        }
        synchronized (processLock) {
            if (closed) {
                return;
            }
            stopActiveProcessLocked();
            started = true;
            eof = false;
            hasNewFrame = false;
            hasAnyFrame = false;

            long gen = ++sessionGeneration;
            double safeStartSec = Math.max(0.0, Double.isFinite(startSec) ? startSec : 0.0);

            Thread t = new Thread(() -> runDecoderLoop(gen, safeStartSec), "McOsu-VideoDecoder");
            t.setDaemon(true);
            this.decoderThread = t;
            t.start();
        }
    }

    private void runDecoderLoop(long gen, double startSec) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                "ffmpeg",
                "-nostdin",
                "-loglevel", "error",
                "-ss", String.format(Locale.ROOT, "%.3f", startSec),
                "-i", videoFile.toString(),
                "-vf", "scale=" + FRAME_WIDTH + ":" + FRAME_HEIGHT
                    + ":force_original_aspect_ratio=increase,crop=" + FRAME_WIDTH + ":" + FRAME_HEIGHT
                    + ",fps=" + TARGET_FPS,
                "-f", "rawvideo",
                "-pix_fmt", "rgba",
                "pipe:1"
            );
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            proc = pb.start();

            synchronized (processLock) {
                if (closed || gen != sessionGeneration) {
                    destroyProcessCleanly(proc);
                    return;
                }
                this.activeProcess = proc;
            }

            byte[] readBuf = new byte[FRAME_BYTES];
            long frameIdx = 0L;
            double startVideoMs = startSec * 1000.0;

            try (InputStream in = proc.getInputStream()) {
                while (!closed && gen == sessionGeneration) {
                    double targetVideoMs = startVideoMs + frameIdx * FRAME_DURATION_MS;

                    // Pace decoding cleanly against song time (and pause consumption while paused)
                    while (!closed && gen == sessionGeneration) {
                        double elapsedVideoMs = currentSongTimeMs - videoOffsetMs;
                        if (frameIdx == 0L && !paused) {
                            // Always pre-decode frame 0 right away so start is instant
                            break;
                        }
                        if (!paused && elapsedVideoMs >= targetVideoMs - 15.0) {
                            break;
                        }
                        try {
                            Thread.sleep(6);
                        } catch (InterruptedException ie) {
                            if (closed || gen != sessionGeneration) {
                                return;
                            }
                        }
                    }

                    if (closed || gen != sessionGeneration) {
                        return;
                    }

                    if (!readFully(in, readBuf, FRAME_BYTES)) {
                        if (!closed && gen == sessionGeneration) {
                            eof = true;
                        }
                        return;
                    }
                    frameIdx++;

                    // Skip publishing stale frames if playback (e.g. DT 1.5x or lag spike) ran ahead
                    double nowVideoMs = currentSongTimeMs - videoOffsetMs;
                    boolean catchUpSkip = frameIdx > 1L && (nowVideoMs - targetVideoMs) > (FRAME_DURATION_MS * 1.8);
                    if (!catchUpSkip || !hasAnyFrame) {
                        synchronized (frameLock) {
                            System.arraycopy(readBuf, 0, frontFrame, 0, FRAME_BYTES);
                            hasNewFrame = true;
                            hasAnyFrame = true;
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            if (!closed && gen == sessionGeneration) {
                eof = true;
            }
        } finally {
            destroyProcessCleanly(proc);
            synchronized (processLock) {
                if (this.activeProcess == proc) {
                    this.activeProcess = null;
                }
            }
        }
    }

    private static boolean readFully(InputStream in, byte[] dst, int length) throws IOException {
        int off = 0;
        while (off < length) {
            int n = in.read(dst, off, length - off);
            if (n < 0) {
                return false;
            }
            off += n;
        }
        return true;
    }

    private void stopActiveProcessLocked() {
        sessionGeneration++;
        Process p = this.activeProcess;
        this.activeProcess = null;
        if (p != null) {
            destroyProcessCleanly(p);
        }
        Thread t = this.decoderThread;
        this.decoderThread = null;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
        }
    }

    private static void destroyProcessCleanly(Process proc) {
        if (proc == null) {
            return;
        }
        try {
            proc.getOutputStream().close();
        } catch (Throwable ignored) {
        }
        try {
            proc.getInputStream().close();
        } catch (Throwable ignored) {
        }
        try {
            proc.getErrorStream().close();
        } catch (Throwable ignored) {
        }
        try {
            if (proc.isAlive()) {
                proc.destroyForcibly();
                proc.waitFor(500, TimeUnit.MILLISECONDS);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void close() {
        closed = true;
        synchronized (processLock) {
            stopActiveProcessLocked();
        }
        hasNewFrame = false;
        hasAnyFrame = false;

        Identifier id = this.textureId;
        UiDrawHelper.LinearDynamicTexture tex = this.dynamicTexture;
        this.textureId = null;
        this.dynamicTexture = null;
        if (id != null) {
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.getTextureManager() != null) {
                    TextureManager tm = mc.getTextureManager();
                    tm.release(id);
                } else if (tex != null) {
                    tex.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
