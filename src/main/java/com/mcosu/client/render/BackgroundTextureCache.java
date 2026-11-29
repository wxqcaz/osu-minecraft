package com.mcosu.client.render;

import com.mcosu.McOsuMod;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.parser.BeatmapLibrary;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single-entry asynchronous cache for the currently active beatmap background image.
 * Decodes PNG/JPG off-thread via ImageIO (downscaled to max 1280x720), uploads to a linear-filtered
 * DynamicTexture on the render thread, and cleanly releases old GPU textures on switch/shutdown.
 */
public final class BackgroundTextureCache implements AutoCloseable {
    private static final int MAX_BG_WIDTH = 1280;
    private static final int MAX_BG_HEIGHT = 720;
    private static final AtomicLong TEXTURE_GEN = new AtomicLong(1);

    public record ActiveBackground(String beatmapId, Identifier textureId, int width, int height) {}

    private record PendingUpload(long token, String beatmapId, ImageDecoder.DecodedPixels pixels) {}

    private final BeatmapLibrary library;
    private final AtomicLong requestToken = new AtomicLong(0);

    private volatile String requestedBeatmapId;
    private volatile PendingUpload pendingUpload;
    private ActiveBackground active;
    private boolean closed;

    public BackgroundTextureCache(BeatmapLibrary library) {
        this.library = library;
    }

    /**
     * Requests background loading for {@code summary}, applies any completed decode on the render
     * thread, and returns the active background texture (or null if built-in/missing/loading).
     */
    public ActiveBackground getCurrent(BeatmapSummary summary) {
        if (closed) {
            return null;
        }
        String targetId = (summary != null && !summary.builtin()) ? summary.id() : null;

        if (targetId == null) {
            if (requestedBeatmapId != null || active != null) {
                clear();
            }
            return null;
        }

        if (!targetId.equals(requestedBeatmapId)) {
            request(summary);
        }

        // Upload pending decoded pixels on the render thread
        PendingUpload upload = pendingUpload;
        if (upload != null) {
            pendingUpload = null;
            if (upload.token == requestToken.get() && targetId.equals(upload.beatmapId)) {
                releaseActiveTexture();
                if (upload.pixels != null) {
                    NativeImage nativeImg = ImageDecoder.toNativeImage(upload.pixels);
                    if (nativeImg != null) {
                        Identifier texId = Identifier.fromNamespaceAndPath(
                            McOsuMod.MOD_ID,
                            "dynamic/bg_" + TEXTURE_GEN.getAndIncrement()
                        );
                        TextureManager tm = Minecraft.getInstance().getTextureManager();
                        tm.register(texId, new UiDrawHelper.LinearDynamicTexture(texId.toString(), nativeImg));
                        active = new ActiveBackground(targetId, texId, upload.pixels.width(), upload.pixels.height());
                    }
                }
            }
        }

        return (active != null && targetId.equals(active.beatmapId())) ? active : null;
    }

    public void request(BeatmapSummary summary) {
        if (closed) {
            return;
        }
        if (summary == null || summary.builtin()) {
            clear();
            return;
        }
        String id = summary.id();
        if (id.equals(requestedBeatmapId)) {
            return;
        }
        requestedBeatmapId = id;
        pendingUpload = null;
        long token = requestToken.incrementAndGet();
        // Release previous beatmap's texture immediately so old art doesn't flash on a map with no bg
        releaseActiveTexture();

        CompletableFuture.runAsync(() -> {
            if (closed || token != requestToken.get()) {
                return;
            }
            try {
                Optional<byte[]> bytesOpt = library.loadBackgroundBytes(summary);
                if (closed || token != requestToken.get()) {
                    return;
                }
                ImageDecoder.DecodedPixels decoded = bytesOpt
                    .map(b -> ImageDecoder.decodePixels(b, MAX_BG_WIDTH, MAX_BG_HEIGHT))
                    .orElse(null);
                if (!closed && token == requestToken.get()) {
                    pendingUpload = new PendingUpload(token, id, decoded);
                }
            } catch (Throwable ignored) {
                if (!closed && token == requestToken.get()) {
                    pendingUpload = new PendingUpload(token, id, null);
                }
            }
        });
    }

    /**
     * Renders the active background with aspect-preserving cover scaling and dark dim overlay.
     * Returns true if a beatmap background image was drawn.
     */
    public boolean renderCover(
        GuiGraphicsExtractor g,
        BeatmapSummary summary,
        int screenWidth,
        int screenHeight,
        float dim01
    ) {
        ActiveBackground bg = getCurrent(summary);
        if (bg == null || bg.width() <= 0 || bg.height() <= 0) {
            return false;
        }
        float scale = Math.max((float) screenWidth / bg.width(), (float) screenHeight / bg.height());
        float drawW = bg.width() * scale;
        float drawH = bg.height() * scale;
        float x = (screenWidth - drawW) * 0.5f;
        float y = (screenHeight - drawH) * 0.5f;

        UiDrawHelper.blitRect(g, bg.textureId(), x, y, drawW, drawH, bg.width(), bg.height(), 0xFFFFFFFF);
        float dim = Math.clamp(dim01, 0.0f, 1.0f);
        if (dim > 0.01f) {
            g.fill(0, 0, screenWidth, screenHeight, UiDrawHelper.withAlpha(0xFF060812, dim));
        }
        return true;
    }

    public void clear() {
        requestToken.incrementAndGet();
        requestedBeatmapId = null;
        pendingUpload = null;
        releaseActiveTexture();
    }

    private void releaseActiveTexture() {
        ActiveBackground old = active;
        active = null;
        if (old != null && old.textureId() != null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getTextureManager() != null) {
                try {
                    mc.getTextureManager().release(old.textureId());
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        clear();
    }
}
