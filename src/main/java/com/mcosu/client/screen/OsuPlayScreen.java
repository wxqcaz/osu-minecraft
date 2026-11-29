package com.mcosu.client.screen;

import com.mcosu.McOsuMod;
import com.mcosu.audio.api.OsuAudioEngine;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.audio.api.SoundEffect;
import com.mcosu.client.OsuClientRuntime;
import com.mcosu.client.render.OsuPlayfieldRenderer;
import com.mcosu.client.render.OsuSkin;
import com.mcosu.client.render.PlayfieldTransform;
import com.mcosu.client.render.UiDrawHelper;
import com.mcosu.client.render.VideoBackgroundPlayer;
import com.mcosu.core.engine.EngineEvents;
import com.mcosu.core.engine.InputChannel;
import com.mcosu.core.engine.OsuGameEngine;
import com.mcosu.core.engine.PlayState;
import com.mcosu.core.engine.PlayStats;
import com.mcosu.core.engine.RenderState;
import com.mcosu.core.model.Beatmap;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.model.Vec2;
import com.mcosu.core.parser.BeatmapLibrary;
import com.mcosu.core.storage.OsuConfig;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.sdl.SDLMouse;

import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;

/**
 * High-FPS playable osu!standard screen driven every render frame by System.nanoTime()
 * and hardware-synced audio position, with optional ffmpeg video backgrounds, SDL3 dual-key &
 * mouse input, Skip Intro, hardened Throwable async loading, and skinnable Pause/Fail overlays.
 */
public final class OsuPlayScreen extends Screen {
    private final BeatmapSummary summary;
    private final ModSet mods;
    private final boolean autotestMode;

    private PlayfieldTransform transform;
    private boolean loadStarted = false;
    private volatile Beatmap loadedBeatmap;
    private volatile PcmTrack loadedTrack;
    private volatile BeatmapLibrary.VideoAsset loadedVideoAsset;
    private volatile String loadError;
    private volatile boolean loadDone = false;

    private OsuGameEngine engine;
    private VideoBackgroundPlayer videoPlayer;
    private boolean audioStarted = false;
    private boolean cursorHidden = false;
    private boolean transitionedToResults = false;
    private PlayResult pendingCompletionResult = null;

    // Held state per physical source so OS key repeat is ignored and K1/LMB release never clobbers the other
    private boolean k1KeyHeld = false;
    private boolean k2KeyHeld = false;
    private boolean lmbHeld = false;
    private boolean rmbHeld = false;
    private boolean escKeyHeld = false;
    private boolean retryKeyHeld = false;
    private boolean spaceKeyHeld = false;

    // Overlay button hit rectangles
    private final int[] btnContinueRect = new int[4];
    private final int[] btnRetryRect = new int[4];
    private final int[] btnBackRect = new int[4];

    public OsuPlayScreen(BeatmapSummary summary, ModSet mods) {
        this(summary, mods, false);
    }

    public OsuPlayScreen(BeatmapSummary summary, ModSet mods, boolean autotestMode) {
        super(Component.literal("MC osu! - Play"));
        this.summary = summary;
        this.mods = mods == null ? ModSet.empty() : mods;
        this.autotestMode = autotestMode;
    }

    @Override
    protected void init() {
        this.transform = PlayfieldTransform.create(this.width, this.height);
        OsuClientRuntime.stopMcMusic();
        if (OsuClientRuntime.isInitialized()) {
            OsuClientRuntime.getBackgroundCache().request(summary);
        }

        if (!loadStarted) {
            loadStarted = true;
            startAsyncLoad();
        }
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    @Override
    public void tick() {
        OsuClientRuntime.stopMcMusic();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        // Rendered inside extractRenderState
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        if (!OsuClientRuntime.isInitialized()) {
            return;
        }
        if (transform == null || transform.screenWidth() != this.width || transform.screenHeight() != this.height) {
            transform = PlayfieldTransform.create(this.width, this.height);
        }

        if (loadError != null) {
            showOsCursor();
            renderLoadError(g, mouseX, mouseY);
            return;
        }

        if (!loadDone) {
            showOsCursor();
            renderLoading(g);
            return;
        }

        if (engine == null) {
            initializeGameplaySession();
        }

        if (engine == null) {
            renderLoadError(g, mouseX, mouseY);
            return;
        }

        // Drive engine every single render frame for sub-millisecond timing accuracy!
        if (engine.getState() == PlayState.PLAYING) {
            if (!mods.has(Mod.AUTO)) {
                syncCursorFromMouseHandler();
            }

            OsuAudioEngine audio = OsuClientRuntime.getAudioEngine();
            double preSongTime = engine.getSongTimeMs();
            if (!audioStarted && preSongTime >= 0.0) {
                audio.play(Math.max(0.0, preSongTime), mods.clockRate());
                audioStarted = true;
            }

            OptionalDouble audioPos = audioStarted ? audio.getPlaybackPositionMs() : OptionalDouble.empty();
            engine.update(System.nanoTime(), audioPos);

            if (!audioStarted && engine.getState() == PlayState.PLAYING && engine.getSongTimeMs() >= 0.0) {
                audio.play(Math.max(0.0, engine.getSongTimeMs()), mods.clockRate());
                audioStarted = true;
            }

            if (engine.getState() == PlayState.PLAYING && !autotestMode) {
                hideOsCursor();
            } else {
                showOsCursor();
            }
        } else {
            showOsCursor();
        }

        // Pace optional video background cleanly against song time & pause state
        if (videoPlayer != null) {
            videoPlayer.update(engine.getSongTimeMs(), engine.getState() != PlayState.PLAYING);
        }

        // Transition cleanly to Results screen on completion
        if (engine.getState() == PlayState.COMPLETED && !transitionedToResults) {
            transitionToResults();
            return;
        }

        // Render full playfield & HUD
        RenderState snapshot = engine.snapshot();
        OsuPlayfieldRenderer renderer = OsuClientRuntime.getOrCreateRenderer();
        boolean drawOsuCursor = (engine.getState() == PlayState.PLAYING) || mods.has(Mod.AUTO);
        renderer.render(
            g, this.font, transform, snapshot, summary, OsuClientRuntime.getConfig(),
            videoPlayer, drawOsuCursor, mouseX, mouseY
        );

        // Render interactive skinnable Pause or Failed overlay on top of the frozen playfield
        if (engine.getState() == PlayState.PAUSED) {
            renderPauseOverlay(g, mouseX, mouseY);
        } else if (engine.getState() == PlayState.FAILED) {
            renderFailedOverlay(g, mouseX, mouseY, snapshot);
        }
    }

    private void startAsyncLoad() {
        boolean wantVideo = OsuClientRuntime.getConfig().enableVideoBackgrounds && VideoBackgroundPlayer.isFfmpegAvailable();
        CompletableFuture.runAsync(() -> {
            try {
                Beatmap map = OsuClientRuntime.getLibrary().loadFull(summary);
                PcmTrack track = OsuClientRuntime.getTrackLoader().loadSync(map.audioRef());
                BeatmapLibrary.VideoAsset videoAsset = null;
                if (wantVideo && (map.hasVideo() || summary.hasVideo())) {
                    videoAsset = OsuClientRuntime.getLibrary().resolveVideoAsset(summary).orElse(null);
                }
                this.loadedBeatmap = map;
                this.loadedTrack = track;
                this.loadedVideoAsset = videoAsset;
                this.loadDone = true;
            } catch (Throwable t) {
                McOsuMod.LOGGER.error("Failed to load beatmap {}: {}", summary.id(), t.getMessage(), t);
                this.loadError = t.getMessage() != null && !t.getMessage().isBlank()
                    ? t.getMessage()
                    : t.getClass().getSimpleName();
                this.loadDone = true;
            }
        });
    }

    private void initializeGameplaySession() {
        if (loadedBeatmap == null) {
            loadError = "Beatmap failed to parse";
            return;
        }
        closeVideoPlayer();
        try {
            OsuAudioEngine audio = OsuClientRuntime.getAudioEngine();
            OsuClientRuntime.applyAudioVolumes();
            audio.setSliderSlideActive(false, 0.0f);
            audio.stop();
            if (loadedTrack != null && !loadedTrack.isEmpty()) {
                audio.loadTrack(loadedTrack);
            }

            OsuConfig cfg = OsuClientRuntime.getConfig();
            if (cfg.enableVideoBackgrounds && loadedVideoAsset != null && VideoBackgroundPlayer.isFfmpegAvailable()) {
                this.videoPlayer = new VideoBackgroundPlayer(loadedVideoAsset);
            }

            EngineEvents events = new EngineEvents() {
                @Override
                public void onHitSounds(int hitSoundMask, float volume) {
                    audio.playHitSounds(hitSoundMask, volume);
                }

                @Override
                public void onSliderTick(float volume) {
                    audio.playEffect(SoundEffect.SLIDER_TICK, volume);
                }

                @Override
                public void onSliderSlideActive(boolean active, float volume) {
                    audio.setSliderSlideActive(active, volume);
                }

                @Override
                public void onComboBreak() {
                    audio.playEffect(SoundEffect.COMBO_BREAK, 0.90f);
                }

                @Override
                public void onSpinnerBonus() {
                    audio.playEffect(SoundEffect.SPINNER_BONUS, 0.90f);
                }

                @Override
                public void onFail() {
                    audio.setSliderSlideActive(false, 0.0f);
                    audio.stop();
                    audio.playEffect(SoundEffect.FAIL, 0.95f);
                    if (videoPlayer != null) {
                        videoPlayer.setPaused(true);
                    }
                    showOsCursor();
                }

                @Override
                public void onComplete(PlayResult result) {
                    audio.setSliderSlideActive(false, 0.0f);
                    pendingCompletionResult = result;
                    showOsCursor();
                }
            };

            OsuPlayfieldRenderer renderer = OsuClientRuntime.getOrCreateRenderer();
            renderer.resetSessionState();

            this.audioStarted = false;
            this.transitionedToResults = false;
            this.pendingCompletionResult = null;
            this.k1KeyHeld = false;
            this.k2KeyHeld = false;
            this.lmbHeld = false;
            this.rmbHeld = false;
            this.escKeyHeld = false;
            this.retryKeyHeld = false;
            this.spaceKeyHeld = false;

            this.engine = new OsuGameEngine(loadedBeatmap, mods, cfg.audioOffsetMs, events);
            this.engine.start(System.nanoTime());
            if (!mods.has(Mod.AUTO)) {
                syncCursorFromMouseHandler();
            }
        } catch (Throwable t) {
            closeVideoPlayer();
            McOsuMod.LOGGER.error("Failed to initialize gameplay session for {}: {}", summary.id(), t.getMessage(), t);
            this.loadError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            this.engine = null;
        }
    }

    private void transitionToResults() {
        transitionedToResults = true;
        closeVideoPlayer();
        showOsCursor();
        OsuAudioEngine audio = OsuClientRuntime.getAudioEngine();
        audio.setSliderSlideActive(false, 0.0f);
        audio.stop();

        PlayResult result = pendingCompletionResult != null ? pendingCompletionResult : engine.buildResult();
        PlayStats stats = engine.buildPlayStats();
        String playerName = OsuClientRuntime.getLocalPlayerName();
        boolean newPb = OsuClientRuntime.getScoreStore().recordResult(result, playerName);
        OsuClientRuntime.getScoreStore().save();
        this.minecraft.gui.setScreen(new OsuResultsScreen(summary, result, stats, newPb, playerName));
    }

    private void triggerSkipIntro() {
        if (engine == null || !engine.canSkipIntro()) {
            return;
        }
        OptionalDouble skipped = engine.skipIntro(System.nanoTime());
        if (skipped.isPresent()) {
            double targetMs = skipped.getAsDouble();
            OsuAudioEngine audio = OsuClientRuntime.getAudioEngine();
            if (audioStarted) {
                audio.seekMs(Math.max(0.0, targetMs));
            } else if (targetMs >= 0.0) {
                audio.play(targetMs, mods.clockRate());
                audioStarted = true;
            }
            if (videoPlayer != null) {
                videoPlayer.seek(targetMs);
            }
            OsuClientRuntime.playUiClick();
        }
    }

    private void renderLoading(GuiGraphicsExtractor g) {
        if (!OsuClientRuntime.getBackgroundCache().renderCover(g, summary, this.width, this.height, 0.78f)) {
            g.fillGradient(0, 0, this.width, this.height, 0xFF0A0D18, 0xFF1A0F2A);
        }

        int cx = this.width / 2;
        int cy = this.height / 2;
        UiDrawHelper.drawScaledCenteredText(
            g, this.font, summary.metadata().displayTitle(), cx, cy - 24, 1.35f, 0xFFFFFFFF, true
        );
        String sub = summary.metadata().displayArtist() + "  [" + summary.metadata().displayVersion() + "]";
        UiDrawHelper.drawCenteredText(g, this.font, sub, cx, cy - 8, 0xFFC0CCE8);

        int barW = Math.min(200, this.width - 60);
        int barX = cx - barW / 2;
        int barY = cy + 10;
        double anim = 0.5 + 0.5 * Math.sin(System.nanoTime() * 1e-9 * 5.0);
        UiDrawHelper.drawProgressBar(g, barX, barY, barW, 6, 0.25 + anim * 0.65, 0xAA121626, 0xFFFF55AA, 0xFF44DDFF, 0xAAFFFFFF);
        UiDrawHelper.drawCenteredText(g, this.font, "Loading beatmap & audio...", cx, barY + 12, 0xFF96A4C8);
    }

    private void renderLoadError(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        g.fillGradient(0, 0, this.width, this.height, 0xFF14090F, 0xFF0B0A14);
        int cx = this.width / 2;
        int cy = this.height / 2;

        UiDrawHelper.drawScaledCenteredText(g, this.font, "Could not load beatmap", cx, cy - 28, 1.25f, 0xFFFF5566, true);
        String msg = UiDrawHelper.truncate(this.font, loadError != null ? loadError : "Unknown error", this.width - 40);
        UiDrawHelper.drawCenteredText(g, this.font, msg, cx, cy - 10, 0xFFE8CCD0);

        int bw = 115;
        int bh = 24;
        int gap = 10;
        btnRetryRect[0] = cx - bw - gap / 2;
        btnRetryRect[1] = cy + 12;
        btnRetryRect[2] = bw;
        btnRetryRect[3] = bh;

        btnBackRect[0] = cx + gap / 2;
        btnBackRect[1] = cy + 12;
        btnBackRect[2] = bw;
        btnBackRect[3] = bh;

        drawModalButton(g, btnRetryRect, null, "Retry", mouseX, mouseY, 0xFFE09628, 0xFFA66414);
        drawModalButton(g, btnBackRect, null, "Back", mouseX, mouseY, 0xFFCC3366, 0xFF8A1E44);
    }

    private void renderPauseOverlay(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        OsuSkin skin = OsuClientRuntime.getActiveSkin();
        if (skin.pauseOverlay != null) {
            renderFullOverlaySprite(g, skin.pauseOverlay, 0.55f);
        }
        g.fill(0, 0, this.width, this.height, 0x99060812);

        int modalW = Math.clamp((int) (this.width * 0.44), 178, 250);
        int modalH = 152;
        int mx = (this.width - modalW) / 2;
        int my = (this.height - modalH) / 2;

        UiDrawHelper.drawPanel(g, mx, my, modalW, modalH, 0xEE181C32, 0xF4101324, 0xDDFF66AA);
        UiDrawHelper.drawScaledCenteredText(g, this.font, "PAUSED", this.width * 0.5f, my + 16.0f, 1.45f, 0xFFFFFFFF, true);

        String sub = UiDrawHelper.truncate(
            this.font,
            summary.metadata().displayTitle() + " [" + summary.metadata().displayVersion() + "]",
            modalW - 20
        );
        UiDrawHelper.drawCenteredText(g, this.font, sub, this.width / 2, my + 31, 0xFFB8C6E8);

        int bx = mx + 16;
        int bw = modalW - 32;
        int bh = 25;
        int gap = 7;
        int by = my + 48;

        btnContinueRect[0] = bx; btnContinueRect[1] = by; btnContinueRect[2] = bw; btnContinueRect[3] = bh;
        btnRetryRect[0] = bx; btnRetryRect[1] = by + bh + gap; btnRetryRect[2] = bw; btnRetryRect[3] = bh;
        btnBackRect[0] = bx; btnBackRect[1] = by + (bh + gap) * 2; btnBackRect[2] = bw; btnBackRect[3] = bh;

        drawModalButton(g, btnContinueRect, skin.pauseContinue, "Continue", mouseX, mouseY, 0xFF2CB888, 0xFF1B7E5C);
        drawModalButton(g, btnRetryRect, skin.pauseRetry, "Retry", mouseX, mouseY, 0xFFE09628, 0xFFA66414);
        drawModalButton(g, btnBackRect, skin.pauseBack, "Back to Song Select", mouseX, mouseY, 0xFFCC3372, 0xFF881C4A);
    }

    private void renderFailedOverlay(GuiGraphicsExtractor g, int mouseX, int mouseY, RenderState state) {
        OsuSkin skin = OsuClientRuntime.getActiveSkin();
        if (skin.failBackground != null) {
            renderFullOverlaySprite(g, skin.failBackground, 0.55f);
        }
        g.fill(0, 0, this.width, this.height, 0xB816060B);

        int modalW = Math.clamp((int) (this.width * 0.44), 178, 250);
        int modalH = 128;
        int mx = (this.width - modalW) / 2;
        int my = (this.height - modalH) / 2;

        UiDrawHelper.drawPanel(g, mx, my, modalW, modalH, 0xF024101A, 0xF6140A10, 0xEEFF4455);
        UiDrawHelper.drawScaledCenteredText(g, this.font, "FAILED", this.width * 0.5f, my + 18.0f, 1.55f, 0xFFFF4455, true);

        String stats = String.format("Score %08d  |  %.1f%%  |  %dx max", state.score(), state.accuracyPercent(), state.maxCombo());
        UiDrawHelper.drawCenteredText(g, this.font, UiDrawHelper.truncate(this.font, stats, modalW - 14), this.width / 2, my + 36, 0xFFE8C4CC);

        int bx = mx + 16;
        int bw = modalW - 32;
        int bh = 25;
        int gap = 8;
        int by = my + 54;

        btnRetryRect[0] = bx; btnRetryRect[1] = by; btnRetryRect[2] = bw; btnRetryRect[3] = bh;
        btnBackRect[0] = bx; btnBackRect[1] = by + bh + gap; btnBackRect[2] = bw; btnBackRect[3] = bh;

        drawModalButton(g, btnRetryRect, skin.pauseRetry, "Retry", mouseX, mouseY, 0xFFE09628, 0xFFA66414);
        drawModalButton(g, btnBackRect, skin.pauseBack, "Back to Song Select", mouseX, mouseY, 0xFFCC3372, 0xFF881C4A);
    }

    private void renderFullOverlaySprite(GuiGraphicsExtractor g, OsuSkin.Sprite sp, float alpha) {
        if (sp == null || sp.texWidth() <= 0 || sp.texHeight() <= 0) {
            return;
        }
        float scale = Math.max((float) this.width / sp.texWidth(), (float) this.height / sp.texHeight());
        float dw = sp.texWidth() * scale;
        float dh = sp.texHeight() * scale;
        UiDrawHelper.blitRect(
            g, sp.textureId(), (this.width - dw) * 0.5f, (this.height - dh) * 0.5f,
            dw, dh, sp.texWidth(), sp.texHeight(), UiDrawHelper.withAlpha(0xFFFFFFFF, alpha)
        );
    }

    private void drawModalButton(
        GuiGraphicsExtractor g,
        int[] r,
        OsuSkin.Sprite skinnedBtn,
        String label,
        int mouseX,
        int mouseY,
        int topCol,
        int botCol
    ) {
        boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, r[0], r[1], r[2], r[3]);
        if (skinnedBtn != null && skinnedBtn.textureId() != null) {
            // Subtle hover frame behind alpha-cropped skin pause button
            if (hover) {
                g.fill(r[0], r[1], r[0] + r[2], r[1] + r[3], 0x33FFFFFF);
                g.outline(r[0], r[1], r[2], r[3], 0xCCFFFFFF);
            }
            float drawH = r[3] - 2.0f;
            float drawW = drawH * Math.clamp(skinnedBtn.aspectRatio(), 0.7f, 6.0f);
            if (drawW > r[2] - 4.0f) {
                float s = (r[2] - 4.0f) / drawW;
                drawW *= s;
                drawH *= s;
            }
            float cx = r[0] + r[2] * 0.5f;
            float cy = r[1] + r[3] * 0.5f;
            UiDrawHelper.blitRect(
                g, skinnedBtn.textureId(), cx - drawW * 0.5f, cy - drawH * 0.5f,
                drawW, drawH, skinnedBtn.texWidth(), skinnedBtn.texHeight(), hover ? 0xFFFFFFFF : 0xDDFFFFFF
            );
            return;
        }

        int top = hover ? UiDrawHelper.brighten(topCol, 1.18f) : topCol;
        int bot = hover ? UiDrawHelper.brighten(botCol, 1.15f) : botCol;
        int border = hover ? 0xFFFFFFFF : 0x88FFFFFF;
        UiDrawHelper.drawPanel(g, r[0], r[1], r[2], r[3], top, bot, border);
        UiDrawHelper.drawCenteredText(
            g, this.font, label, r[0] + r[2] / 2, r[1] + (r[3] - this.font.lineHeight) / 2 + 1, 0xFFFFFFFF
        );
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int scancode = event.key();
        if (scancode == InputConstants.KEY_ESCAPE) {
            if (!escKeyHeld) {
                escKeyHeld = true;
                if (loadError != null || engine == null) {
                    returnToSongSelect();
                } else if (engine.getState() == PlayState.PLAYING) {
                    pauseGame();
                } else if (engine.getState() == PlayState.PAUSED) {
                    resumeGame();
                } else if (engine.getState() == PlayState.FAILED) {
                    returnToSongSelect();
                }
            }
            return true;
        }

        if (scancode == InputConstants.KEY_SPACE) {
            if (!spaceKeyHeld) {
                spaceKeyHeld = true;
                if (engine != null && engine.getState() == PlayState.PLAYING && engine.canSkipIntro()) {
                    triggerSkipIntro();
                    return true;
                }
            }
            return true;
        }

        if (scancode == InputConstants.KEY_R
            && (event.hasControlDown() || (engine != null && (engine.getState() == PlayState.PAUSED || engine.getState() == PlayState.FAILED)))) {
            if (!retryKeyHeld) {
                retryKeyHeld = true;
                retryGame();
            }
            return true;
        }

        if (engine != null && engine.getState() == PlayState.PLAYING && !mods.has(Mod.AUTO) && OsuClientRuntime.isInitialized()) {
            OsuConfig cfg = OsuClientRuntime.getConfig();
            if (scancode == cfg.k1Scancode) {
                if (!k1KeyHeld) {
                    k1KeyHeld = true;
                    Vec2 osu = currentCursorOsu();
                    engine.onKeyPress(InputChannel.K1, osu.x(), osu.y());
                }
                return true;
            }
            if (scancode == cfg.k2Scancode) {
                if (!k2KeyHeld) {
                    k2KeyHeld = true;
                    Vec2 osu = currentCursorOsu();
                    engine.onKeyPress(InputChannel.K2, osu.x(), osu.y());
                }
                return true;
            }
        }

        return super.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        int scancode = event.key();
        if (scancode == InputConstants.KEY_ESCAPE) {
            escKeyHeld = false;
            return true;
        }
        if (scancode == InputConstants.KEY_R) {
            retryKeyHeld = false;
            return true;
        }
        if (scancode == InputConstants.KEY_SPACE) {
            spaceKeyHeld = false;
            return true;
        }
        if (!OsuClientRuntime.isInitialized()) {
            return super.keyReleased(event);
        }
        OsuConfig cfg = OsuClientRuntime.getConfig();
        if (scancode == cfg.k1Scancode && k1KeyHeld) {
            k1KeyHeld = false;
            if (engine != null && !lmbHeld && !mods.has(Mod.AUTO)) {
                engine.onKeyRelease(InputChannel.K1);
            }
            return true;
        }
        if (scancode == cfg.k2Scancode && k2KeyHeld) {
            k2KeyHeld = false;
            if (engine != null && !rmbHeld && !mods.has(Mod.AUTO)) {
                engine.onKeyRelease(InputChannel.K2);
            }
            return true;
        }
        return super.keyReleased(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        double mx = event.x();
        double my = event.y();

        if (loadError != null && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            if (UiDrawHelper.hitTest(mx, my, btnRetryRect[0], btnRetryRect[1], btnRetryRect[2], btnRetryRect[3])) {
                OsuClientRuntime.playUiClick();
                retryGame();
                return true;
            }
            if (UiDrawHelper.hitTest(mx, my, btnBackRect[0], btnBackRect[1], btnBackRect[2], btnBackRect[3])) {
                OsuClientRuntime.playUiClick();
                returnToSongSelect();
                return true;
            }
            return true;
        }

        if (engine == null) {
            return true;
        }

        if (engine.getState() == PlayState.PAUSED && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            if (UiDrawHelper.hitTest(mx, my, btnContinueRect[0], btnContinueRect[1], btnContinueRect[2], btnContinueRect[3])) {
                OsuClientRuntime.playUiClick();
                resumeGame();
                return true;
            }
            if (UiDrawHelper.hitTest(mx, my, btnRetryRect[0], btnRetryRect[1], btnRetryRect[2], btnRetryRect[3])) {
                OsuClientRuntime.playUiClick();
                retryGame();
                return true;
            }
            if (UiDrawHelper.hitTest(mx, my, btnBackRect[0], btnBackRect[1], btnBackRect[2], btnBackRect[3])) {
                OsuClientRuntime.playUiClick();
                returnToSongSelect();
                return true;
            }
            return true;
        }

        if (engine.getState() == PlayState.FAILED && event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            if (UiDrawHelper.hitTest(mx, my, btnRetryRect[0], btnRetryRect[1], btnRetryRect[2], btnRetryRect[3])) {
                OsuClientRuntime.playUiClick();
                retryGame();
                return true;
            }
            if (UiDrawHelper.hitTest(mx, my, btnBackRect[0], btnBackRect[1], btnBackRect[2], btnBackRect[3])) {
                OsuClientRuntime.playUiClick();
                returnToSongSelect();
                return true;
            }
            return true;
        }

        if (engine.getState() == PlayState.PLAYING
            && event.button() == InputConstants.MOUSE_BUTTON_LEFT
            && engine.canSkipIntro()
            && OsuClientRuntime.isInitialized()
            && OsuClientRuntime.getOrCreateRenderer().isSkipButtonHit(mx, my)) {
            triggerSkipIntro();
            return true;
        }

        if (engine.getState() == PlayState.PLAYING && !mods.has(Mod.AUTO) && OsuClientRuntime.isInitialized()) {
            Vec2 osu = updateCursorFromGuiCoords(mx, my);
            if (!OsuClientRuntime.getConfig().disableMouseButtons) {
                if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
                    if (!lmbHeld) {
                        lmbHeld = true;
                        engine.onKeyPress(InputChannel.K1, osu.x(), osu.y());
                    }
                    return true;
                }
                if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
                    if (!rmbHeld) {
                        rmbHeld = true;
                        engine.onKeyPress(InputChannel.K2, osu.x(), osu.y());
                    }
                    return true;
                }
            }
        }

        return super.mouseClicked(event, isDoubleClick);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && lmbHeld) {
            lmbHeld = false;
            if (engine != null && !k1KeyHeld && !mods.has(Mod.AUTO)) {
                engine.onKeyRelease(InputChannel.K1);
            }
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT && rmbHeld) {
            rmbHeld = false;
            if (engine != null && !k2KeyHeld && !mods.has(Mod.AUTO)) {
                engine.onKeyRelease(InputChannel.K2);
            }
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public void mouseMoved(double x, double y) {
        if (engine != null && engine.getState() == PlayState.PLAYING && !mods.has(Mod.AUTO)) {
            updateCursorFromGuiCoords(x, y);
        }
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (engine != null && engine.getState() == PlayState.PLAYING && !mods.has(Mod.AUTO)) {
            updateCursorFromGuiCoords(event.x(), event.y());
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public void onClose() {
        cleanupSession();
        super.onClose();
    }

    @Override
    public void removed() {
        cleanupSession();
        super.removed();
    }

    private void cleanupSession() {
        escKeyHeld = false;
        retryKeyHeld = false;
        spaceKeyHeld = false;
        k1KeyHeld = false;
        k2KeyHeld = false;
        lmbHeld = false;
        rmbHeld = false;
        closeVideoPlayer();
        showOsCursor();
        OsuClientRuntime.stopAudioIfInitialized();
    }

    private void closeVideoPlayer() {
        VideoBackgroundPlayer vp = this.videoPlayer;
        this.videoPlayer = null;
        if (vp != null) {
            try {
                vp.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void pauseGame() {
        if (engine == null || engine.getState() != PlayState.PLAYING) {
            return;
        }
        engine.pause(System.nanoTime());
        OsuAudioEngine audio = OsuClientRuntime.getAudioEngine();
        audio.setSliderSlideActive(false, 0.0f);
        if (audioStarted) {
            audio.pause();
        }
        if (videoPlayer != null) {
            videoPlayer.setPaused(true);
        }
        k1KeyHeld = false;
        k2KeyHeld = false;
        lmbHeld = false;
        rmbHeld = false;
        showOsCursor();
    }

    private void resumeGame() {
        if (engine == null || engine.getState() != PlayState.PAUSED) {
            return;
        }
        engine.resume(System.nanoTime());
        if (audioStarted) {
            OsuClientRuntime.getAudioEngine().resume();
        }
        if (videoPlayer != null) {
            videoPlayer.setPaused(false);
        }
        if (!autotestMode) {
            hideOsCursor();
        }
    }

    private void retryGame() {
        showOsCursor();
        if (loadedBeatmap != null && loadError == null) {
            initializeGameplaySession();
        } else {
            closeVideoPlayer();
            OsuClientRuntime.startMap(summary, mods, autotestMode);
        }
    }

    private void returnToSongSelect() {
        cleanupSession();
        OsuClientRuntime.openSongSelect();
    }

    private Vec2 updateCursorFromGuiCoords(double guiX, double guiY) {
        if (transform == null) {
            return Vec2.PLAYFIELD_CENTER;
        }
        Vec2 osu = transform.screenToOsu(guiX, guiY);
        if (engine != null) {
            engine.onCursorMove(osu.x(), osu.y());
        }
        return osu;
    }

    private Vec2 currentCursorOsu() {
        double mx = this.minecraft.mouseHandler.getScaledXPos(this.minecraft.getWindow());
        double my = this.minecraft.mouseHandler.getScaledYPos(this.minecraft.getWindow());
        return updateCursorFromGuiCoords(mx, my);
    }

    private void syncCursorFromMouseHandler() {
        if (this.minecraft == null || this.minecraft.mouseHandler == null || this.minecraft.getWindow() == null) {
            return;
        }
        double mx = this.minecraft.mouseHandler.getScaledXPos(this.minecraft.getWindow());
        double my = this.minecraft.mouseHandler.getScaledYPos(this.minecraft.getWindow());
        updateCursorFromGuiCoords(mx, my);
    }

    private void hideOsCursor() {
        if (!cursorHidden) {
            cursorHidden = true;
            try {
                SDLMouse.SDL_HideCursor();
            } catch (Throwable ignored) {
            }
        }
    }

    private void showOsCursor() {
        cursorHidden = false;
        OsuClientRuntime.ensureOsCursorVisible();
    }

    // --- Autotest Helpers ---

    public void triggerPauseForAutotest() {
        pauseGame();
    }

    public boolean isPlayingAndPastMs(double targetSongTimeMs) {
        return engine != null && engine.getState() == PlayState.PLAYING && engine.getSongTimeMs() >= targetSongTimeMs;
    }

    public PlayState getPlayState() {
        return engine != null ? engine.getState() : null;
    }

    public double getSongTimeMs() {
        return engine != null ? engine.getSongTimeMs() : Double.NEGATIVE_INFINITY;
    }

    public String getLoadError() {
        return loadError;
    }
}
