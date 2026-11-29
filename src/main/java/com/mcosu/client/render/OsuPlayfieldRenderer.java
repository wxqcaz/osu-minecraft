package com.mcosu.client.render;

import com.mcosu.client.OsuClientRuntime;
import com.mcosu.core.engine.RenderState;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.Judgement;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.Vec2;
import com.mcosu.core.skin.SkinIni;
import com.mcosu.core.storage.OsuConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import org.joml.Matrix3x2fStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * High-FPS authentic osu!standard playfield and HUD renderer supporting full .osk/folder UI
 * skinning (scorebar, score/combo bitmap digits, play-skip, inputoverlay, mod icons, blank-300
 * hiding), optional ffmpeg video backgrounds, borderless playfield by default, SDF sliders &
 * combo digits, circular song progress pie, and unstable-rate hit error bar.
 */
public final class OsuPlayfieldRenderer implements AutoCloseable {
    private static final double HIT_ERROR_LIFETIME_MS = 5000.0;
    private static final Comparator<DrawEntry> REVERSE_CHRONO_ORDER = (a, b) -> {
        int cmp = Double.compare(b.startTimeMs, a.startTimeMs);
        if (cmp != 0) {
            return cmp;
        }
        return Integer.compare(b.objectIndex, a.objectIndex);
    };

    private record DrawEntry(double startTimeMs, int objectIndex, RenderState.VisibleCircle circle, RenderState.VisibleSlider slider) {}

    private final SliderSpriteCache sliderCache = new SliderSpriteCache();
    private final List<DrawEntry> sortBuffer = new ArrayList<>(32);
    private final List<Integer> seenBeatmapColors = new ArrayList<>(8);

    private int lastCombo = 0;
    private long comboBounceStartNanos = 0L;
    private double smoothedHitErrorMeanMs = 0.0;
    private boolean skipButtonVisible = false;
    private final int[] skipButtonRect = new int[4];
    private boolean closed;

    public OsuTextureAtlas atlas() {
        return OsuClientRuntime.getActiveSkin().fallbackAtlas();
    }

    public void resetSessionState() {
        sliderCache.clear();
        seenBeatmapColors.clear();
        lastCombo = 0;
        comboBounceStartNanos = 0L;
        smoothedHitErrorMeanMs = 0.0;
        skipButtonVisible = false;
    }

    public boolean isSkipButtonHit(double mouseX, double mouseY) {
        return skipButtonVisible && UiDrawHelper.hitTest(
            mouseX, mouseY, skipButtonRect[0], skipButtonRect[1], skipButtonRect[2], skipButtonRect[3]
        );
    }

    public void render(
        GuiGraphicsExtractor g,
        Font font,
        PlayfieldTransform transform,
        RenderState state,
        BeatmapSummary summary,
        OsuConfig config,
        boolean renderOsuCursor,
        int mouseX,
        int mouseY
    ) {
        render(g, font, transform, state, summary, config, null, renderOsuCursor, mouseX, mouseY);
    }

    public void render(
        GuiGraphicsExtractor g,
        Font font,
        PlayfieldTransform transform,
        RenderState state,
        BeatmapSummary summary,
        OsuConfig config,
        VideoBackgroundPlayer videoPlayer,
        boolean renderOsuCursor,
        int mouseX,
        int mouseY
    ) {
        if (closed || state == null || transform == null || !OsuClientRuntime.isInitialized()) {
            return;
        }

        OsuSkin skin = OsuClientRuntime.getActiveSkin();
        long nowNanos = System.nanoTime();
        if (state.combo() > lastCombo) {
            comboBounceStartNanos = nowNanos;
        }
        lastCombo = state.combo();

        // 1. Video or static beatmap background (dimmed by config.backgroundDim) + optional playfield border
        renderBackdropAndFrame(g, transform, state, summary, config, videoPlayer);

        // 2. Skinnable follow points connecting sequential combo objects
        renderFollowPoints(g, transform, state, skin);

        // 3. Skinnable spinner (if active)
        if (state.spinner() != null) {
            renderSpinner(g, font, transform, state.spinner(), skin);
        }

        // 4. Merged circles & sliders sorted in reverse chronological order (earliest on TOP!)
        renderHitObjects(g, transform, state, skin);

        // 5. Skinnable animated judgement popups (300 hidden if skin intentionally ships 1x1 blank hit300!)
        renderPopups(g, transform, state, skin);

        // 6. Authentic skinnable osu! gameplay HUD
        renderHud(g, font, transform, state, summary, config, skin, nowNanos, mouseX, mouseY);

        // 7. Skinnable cursor trail + cursor on very top
        if (renderOsuCursor) {
            renderCursor(g, transform, state, skin, nowNanos);
        }
    }

    private int mapComboColor(int beatmapColorArgb, OsuSkin skin) {
        int rgb = beatmapColorArgb & 0x00FFFFFF;
        int idx = seenBeatmapColors.indexOf(rgb);
        if (idx < 0) {
            idx = seenBeatmapColors.size();
            seenBeatmapColors.add(rgb);
        }
        return skin.resolveComboColor(beatmapColorArgb, idx);
    }

    private void renderBackdropAndFrame(
        GuiGraphicsExtractor g,
        PlayfieldTransform transform,
        RenderState state,
        BeatmapSummary summary,
        OsuConfig config,
        VideoBackgroundPlayer videoPlayer
    ) {
        int sw = transform.screenWidth();
        int sh = transform.screenHeight();
        float dim = config != null ? Math.clamp(config.backgroundDim, 0.0f, 1.0f) : 0.75f;
        boolean videoEnabled = config == null || config.enableVideoBackgrounds;

        boolean drewBg = false;
        if (videoEnabled && videoPlayer != null) {
            drewBg = videoPlayer.render(g, sw, sh, state.songTimeMs(), dim);
        }
        if (!drewBg) {
            drewBg = OsuClientRuntime.getBackgroundCache().renderCover(g, summary, sw, sh, dim);
        }
        if (!drewBg) {
            float darkness = 0.82f + dim * 0.16f;
            int topBg = UiDrawHelper.argb(
                Math.round(darkness * 255.0f),
                Math.round(11 + (1.0f - dim) * 18),
                Math.round(13 + (1.0f - dim) * 14),
                Math.round(26 + (1.0f - dim) * 28)
            );
            int botBg = UiDrawHelper.argb(
                Math.round(Math.min(1.0f, darkness + 0.04f) * 255.0f),
                Math.round(18 + (1.0f - dim) * 22),
                Math.round(10 + (1.0f - dim) * 12),
                Math.round(32 + (1.0f - dim) * 24)
            );
            g.fillGradient(0, 0, sw, sh, topBg, botBg);
        }

        float kiaiPulse = state.kiaiActive()
            ? (float) (0.5 + 0.5 * Math.sin(state.songTimeMs() * 0.012))
            : 0.0f;

        if (state.kiaiActive()) {
            int kiaiGlow = UiDrawHelper.withAlpha(0xFFFF44AA, 0.06f + 0.07f * kiaiPulse);
            g.fillGradient(0, 0, sw, Math.max(20, sh / 6), kiaiGlow, 0x00FF44AA);
            g.fillGradient(0, sh - Math.max(20, sh / 6), sw, sh, 0x0044DDFF, UiDrawHelper.withAlpha(0xFF44DDFF, 0.06f + 0.06f * kiaiPulse));
        }

        // Only draw 4:3 playfield border, grid lines & corner brackets when explicitly enabled in Options!
        if (config != null && config.showPlayfieldBorder) {
            int pad = Math.max(4, Math.round(transform.osuRadiusToScreen(state.circleRadiusOsu() * 0.25)));
            int fx0 = transform.frameLeft() - pad;
            int fy0 = transform.frameTop() - pad;
            int fx1 = transform.frameRight() + pad;
            int fy1 = transform.frameBottom() + pad;
            int fw = Math.max(1, fx1 - fx0);
            int fh = Math.max(1, fy1 - fy0);

            g.fill(fx0, fy0, fx1, fy1, drewBg ? 0x3805070E : 0x48060812);

            int gridColor = state.kiaiActive() ? 0x16FF88CC : 0x0EFFFFFF;
            for (int i = 1; i <= 3; i++) {
                int gx = Math.round(transform.osuToScreenX(Vec2.PLAYFIELD_WIDTH * (i / 4.0)));
                g.verticalLine(gx, fy0 + 2, fy1 - 2, gridColor);
            }
            for (int j = 1; j <= 2; j++) {
                int gy = Math.round(transform.osuToScreenY(Vec2.PLAYFIELD_HEIGHT * (j / 3.0)));
                g.horizontalLine(fx0 + 2, fx1 - 2, gy, gridColor);
            }

            int borderColor = state.kiaiActive()
                ? UiDrawHelper.lerpColor(0x99FF55AA, 0xDD55EEFF, kiaiPulse)
                : 0x4C7A88BB;
            g.outline(fx0, fy0, fw, fh, borderColor);

            int cornerLen = Math.max(8, Math.min(18, fw / 18));
            int cornerColor = state.kiaiActive() ? 0xEEFF77CC : 0xAAFF55AA;
            g.horizontalLine(fx0, fx0 + cornerLen, fy0, cornerColor);
            g.verticalLine(fx0, fy0, fy0 + cornerLen, cornerColor);
            g.horizontalLine(fx1 - 1 - cornerLen, fx1 - 1, fy0, cornerColor);
            g.verticalLine(fx1 - 1, fy0, fy0 + cornerLen, cornerColor);
            g.horizontalLine(fx0, fx0 + cornerLen, fy1 - 1, cornerColor);
            g.verticalLine(fx0, fy1 - 1 - cornerLen, fy1 - 1, cornerColor);
            g.horizontalLine(fx1 - 1 - cornerLen, fx1 - 1, fy1 - 1, cornerColor);
            g.verticalLine(fx1 - 1, fy1 - 1 - cornerLen, fy1 - 1, cornerColor);
        }
    }

    private void renderFollowPoints(GuiGraphicsExtractor g, PlayfieldTransform transform, RenderState state, OsuSkin skin) {
        List<RenderState.FollowPointView> points = state.followPoints();
        if (points.isEmpty()) {
            return;
        }
        OsuSkin.Sprite fpSprite = skin.followPoint;
        float baseH = Math.max(3.5f, transform.osuRadiusToScreen(fpSprite.custom() ? 8.5 : 5.0));
        float baseW = baseH * Math.clamp(fpSprite.aspectRatio(), 0.4f, 3.0f);
        for (RenderState.FollowPointView fp : points) {
            if (fp.alpha() <= 0.02f || fp.pos() == null) {
                continue;
            }
            float sx = transform.osuToScreenX(fp.pos().x());
            float sy = transform.osuToScreenY(fp.pos().y());
            int tint = UiDrawHelper.withAlpha(0xFFE6EEFF, fp.alpha() * 0.78f);
            if (fpSprite.custom()) {
                blitSpriteRotated(g, fpSprite, sx, sy, baseW, baseH, (float) fp.angleRad(), tint);
            } else {
                blitSpriteCentered(g, fpSprite, sx, sy, baseW, baseH, tint);
            }
        }
    }

    private void renderSpinner(
        GuiGraphicsExtractor g,
        Font font,
        PlayfieldTransform transform,
        RenderState.VisibleSpinner spinner,
        OsuSkin skin
    ) {
        if (spinner.alpha() <= 0.01f) {
            return;
        }
        float cx = transform.osuToScreenX(Vec2.PLAYFIELD_CENTER.x());
        float cy = transform.osuToScreenY(Vec2.PLAYFIELD_CENTER.y());
        float baseR = transform.osuRadiusToScreen(142.0);
        float alpha = Math.clamp(spinner.alpha(), 0.0f, 1.0f);
        double comp = Math.max(0.0, spinner.completionRatio());

        int spinColor;
        if (comp < 0.65) {
            spinColor = UiDrawHelper.lerpColor(0xFF44CCFF, 0xFFFF55BB, (float) (comp / 0.65));
        } else if (comp < 1.0) {
            spinColor = UiDrawHelper.lerpColor(0xFFFF55BB, 0xFFFFDD44, (float) ((comp - 0.65) / 0.35));
        } else {
            spinColor = 0xFFFFE455;
        }

        OsuTextureAtlas fallback = skin.fallbackAtlas();
        UiDrawHelper.blitCentered(
            g, fallback.softCircle, cx, cy, baseR * 2.08f, OsuTextureAtlas.SMALL_TEX_SIZE,
            UiDrawHelper.withAlpha(0xFF0A0D18, alpha * 0.55f)
        );

        float discScale = 0.78f + 0.24f * (float) Math.min(1.0, comp);
        int discTint = skin.spinnerRing.custom()
            ? UiDrawHelper.withAlpha(0xFFFFFFFF, alpha * 0.96f)
            : UiDrawHelper.withAlpha(spinColor, alpha * 0.94f);
        blitSpriteRotated(
            g, skin.spinnerRing, cx, cy, baseR * 2.0f * discScale, baseR * 2.0f * discScale,
            (float) spinner.rotationAngleRad(), discTint
        );

        float approach = Math.max(0.16f, spinner.approachScale());
        float ringDiam = (baseR * 2.0f / (skin.spinnerApproach.custom() ? 1.0f : OsuTextureAtlas.CIRCLE_EDGE_UV)) * approach;
        blitSpriteCentered(g, skin.spinnerApproach, cx, cy, ringDiam, ringDiam, UiDrawHelper.withAlpha(0xFFFFFFFF, alpha * 0.90f));

        String prompt = comp >= 1.0 ? "CLEAR!" : "SPIN!";
        int promptColor = comp >= 1.0 ? UiDrawHelper.withAlpha(0xFFFFE455, alpha) : UiDrawHelper.withAlpha(0xFFFFFFFF, alpha);
        UiDrawHelper.drawScaledCenteredText(g, font, prompt, cx, cy - baseR * 0.36f, 1.35f, promptColor, true);

        int barW = Math.max(70, Math.round(baseR * 1.25f));
        int barH = 7;
        int barX = Math.round(cx - barW * 0.5f);
        int barY = Math.round(cy + baseR * 0.34f);
        UiDrawHelper.drawProgressBar(
            g, barX, barY, barW, barH, Math.min(1.0, comp),
            UiDrawHelper.withAlpha(0xFF141828, alpha * 0.85f),
            UiDrawHelper.withAlpha(spinColor, alpha),
            UiDrawHelper.withAlpha(UiDrawHelper.brighten(spinColor, 0.75f), alpha),
            UiDrawHelper.withAlpha(0xFFFFFFFF, alpha * 0.70f)
        );

        UiDrawHelper.drawScaledCenteredText(
            g, font, spinner.rpm() + " RPM", cx, barY + barH + 10.0f, 0.95f, UiDrawHelper.withAlpha(0xFFE0ECFF, alpha), true
        );

        if (spinner.bonusSpins() > 0) {
            UiDrawHelper.drawScaledCenteredText(
                g, font, "+" + (spinner.bonusSpins() * 1000), cx, cy + 2.0f, 1.25f, UiDrawHelper.withAlpha(0xFFFFE455, alpha), true
            );
        }
    }

    private void renderHitObjects(
        GuiGraphicsExtractor g,
        PlayfieldTransform transform,
        RenderState state,
        OsuSkin skin
    ) {
        sortBuffer.clear();
        for (RenderState.VisibleCircle c : state.circles()) {
            if (c.alpha() > 0.01f) {
                sortBuffer.add(new DrawEntry(c.startTimeMs(), c.objectIndex(), c, null));
            }
        }
        for (RenderState.VisibleSlider s : state.sliders()) {
            if (s.alpha() > 0.01f) {
                sortBuffer.add(new DrawEntry(s.startTimeMs(), s.objectIndex(), null, s));
            }
        }
        if (sortBuffer.isEmpty()) {
            return;
        }
        sortBuffer.sort(REVERSE_CHRONO_ORDER);

        float circleScreenR = transform.osuRadiusToScreen(state.circleRadiusOsu());
        float edgeUv = skin.hitCircle.custom() ? 0.93f : OsuTextureAtlas.CIRCLE_EDGE_UV;
        float baseCircleDiam = (2.0f * circleScreenR) / edgeUv;

        for (DrawEntry entry : sortBuffer) {
            if (entry.slider != null) {
                renderSlider(g, transform, state, entry.slider, skin, circleScreenR, baseCircleDiam);
            } else if (entry.circle != null) {
                renderCircle(g, transform, entry.circle, skin, circleScreenR, baseCircleDiam);
            }
        }
    }

    private void renderCircle(
        GuiGraphicsExtractor g,
        PlayfieldTransform transform,
        RenderState.VisibleCircle circle,
        OsuSkin skin,
        float circleScreenR,
        float baseCircleDiam
    ) {
        float cx = transform.osuToScreenX(circle.pos().x());
        float cy = transform.osuToScreenY(circle.pos().y());
        float alpha = Math.clamp(circle.alpha(), 0.0f, 1.0f);
        float burstScale = circle.judged() ? (1.0f + Math.clamp(circle.hitBurstProgress(), 0.0f, 1.0f) * 0.38f) : 1.0f;
        float diam = baseCircleDiam * burstScale;

        int comboColor = mapComboColor(circle.comboColorArgb(), skin);
        blitSpriteCentered(g, skin.hitCircle, cx, cy, diam, diam, UiDrawHelper.withAlpha(comboColor, alpha));

        boolean overlayAbove = skin.ini().hitCircleOverlayAboveNumber();
        if (!overlayAbove) {
            blitSpriteCentered(g, skin.hitCircleOverlay, cx, cy, diam, diam, UiDrawHelper.withAlpha(0xFFFFFFFF, alpha));
        }

        if (!circle.judged()) {
            renderComboNumber(g, skin, circle.comboNumber(), cx, cy, circleScreenR, alpha);
        }

        if (overlayAbove) {
            blitSpriteCentered(g, skin.hitCircleOverlay, cx, cy, diam, diam, UiDrawHelper.withAlpha(0xFFFFFFFF, alpha));
        }

        if (!circle.judged() && circle.approachScale() > 0.94f) {
            float approachDiam = baseCircleDiam * circle.approachScale();
            int ringTint = UiDrawHelper.withAlpha(UiDrawHelper.brighten(comboColor, 1.15f), alpha * 0.92f);
            blitSpriteCentered(g, skin.approachCircle, cx, cy, approachDiam, approachDiam, ringTint);
        }
    }

    private void renderSlider(
        GuiGraphicsExtractor g,
        PlayfieldTransform transform,
        RenderState state,
        RenderState.VisibleSlider slider,
        OsuSkin skin,
        float circleScreenR,
        float baseCircleDiam
    ) {
        float alpha = Math.clamp(slider.alpha(), 0.0f, 1.0f);
        int comboColor = mapComboColor(slider.comboColorArgb(), skin);

        SliderSpriteCache.CachedSlider cached = sliderCache.getOrCreate(
            slider, comboColor, skin.sliderBorderArgb(), skin.sliderTrackOverride(), state.circleRadiusOsu(), transform
        );
        float bodyX = transform.osuToScreenX(cached.osuMinX());
        float bodyY = transform.osuToScreenY(cached.osuMinY());
        float bodyW = (float) (cached.osuWidth() * transform.scale());
        float bodyH = (float) (cached.osuHeight() * transform.scale());
        UiDrawHelper.blitRect(
            g, cached.textureId(), bodyX, bodyY, bodyW, bodyH,
            cached.texWidth(), cached.texHeight(), UiDrawHelper.withAlpha(0xFFFFFFFF, alpha)
        );

        float tickSize = Math.max(5.5f, circleScreenR * 0.38f);
        for (RenderState.VisibleSliderTick tick : slider.visibleTicks()) {
            if (tick.alpha() <= 0.02f || tick.pos() == null) {
                continue;
            }
            float tx = transform.osuToScreenX(tick.pos().x());
            float ty = transform.osuToScreenY(tick.pos().y());
            int tickTint = tick.hit()
                ? UiDrawHelper.withAlpha(0xFFFFEE88, tick.alpha() * alpha)
                : UiDrawHelper.withAlpha(0xFFFFFFFF, tick.alpha() * alpha * 0.92f);
            blitSpriteCentered(g, skin.sliderTick, tx, ty, tickSize, tickSize, tickTint);
        }

        float arrowPulse = 1.0f + 0.11f * (float) Math.sin(state.songTimeMs() * 0.015);
        float arrowSize = circleScreenR * 1.15f * arrowPulse;
        if (slider.showEndReverseArrow() && slider.endPos() != null) {
            float ex = transform.osuToScreenX(slider.endPos().x());
            float ey = transform.osuToScreenY(slider.endPos().y());
            blitSpriteRotated(
                g, skin.reverseArrow, ex, ey, arrowSize, arrowSize, (float) slider.endReverseAngleRad(),
                UiDrawHelper.withAlpha(0xFFFFFFFF, alpha * 0.96f)
            );
        }
        if (slider.showStartReverseArrow() && slider.startPos() != null) {
            float sx = transform.osuToScreenX(slider.startPos().x());
            float sy = transform.osuToScreenY(slider.startPos().y());
            blitSpriteRotated(
                g, skin.reverseArrow, sx, sy, arrowSize, arrowSize, (float) slider.startReverseAngleRad(),
                UiDrawHelper.withAlpha(0xFFFFFFFF, alpha * 0.96f)
            );
        }

        float headAlpha = Math.clamp(slider.headAlpha(), 0.0f, 1.0f);
        if (headAlpha > 0.01f && slider.startPos() != null) {
            float hx = transform.osuToScreenX(slider.startPos().x());
            float hy = transform.osuToScreenY(slider.startPos().y());
            blitSpriteCentered(g, skin.hitCircle, hx, hy, baseCircleDiam, baseCircleDiam, UiDrawHelper.withAlpha(comboColor, headAlpha));

            boolean overlayAbove = skin.ini().hitCircleOverlayAboveNumber();
            if (!overlayAbove) {
                blitSpriteCentered(g, skin.hitCircleOverlay, hx, hy, baseCircleDiam, baseCircleDiam, UiDrawHelper.withAlpha(0xFFFFFFFF, headAlpha));
            }
            if (!slider.headJudged()) {
                renderComboNumber(g, skin, slider.comboNumber(), hx, hy, circleScreenR, headAlpha);
            }
            if (overlayAbove) {
                blitSpriteCentered(g, skin.hitCircleOverlay, hx, hy, baseCircleDiam, baseCircleDiam, UiDrawHelper.withAlpha(0xFFFFFFFF, headAlpha));
            }

            if (!slider.headJudged() && !slider.active() && slider.approachScale() > 0.94f) {
                float approachDiam = baseCircleDiam * slider.approachScale();
                int ringTint = UiDrawHelper.withAlpha(UiDrawHelper.brighten(comboColor, 1.15f), headAlpha * 0.92f);
                blitSpriteCentered(g, skin.approachCircle, hx, hy, approachDiam, approachDiam, ringTint);
            }
        }

        if (slider.active() && slider.ballPos() != null) {
            float bx = transform.osuToScreenX(slider.ballPos().x());
            float by = transform.osuToScreenY(slider.ballPos().y());

            if (slider.followCircleScale() > 0.05f) {
                float followUv = skin.sliderFollowCircle.custom() ? 0.95f : 0.88f;
                float followDiam = (circleScreenR * 2.0f / followUv) * slider.followCircleScale();
                int followColor = slider.tracking()
                    ? (skin.sliderFollowCircle.custom() ? 0xFFFFFFFF : UiDrawHelper.lerpColor(comboColor, 0xFFFFFFFF, 0.65f))
                    : 0xFFBBBBCC;
                float followA = slider.tracking() ? 0.90f : 0.45f;
                blitSpriteCentered(g, skin.sliderFollowCircle, bx, by, followDiam, followDiam, UiDrawHelper.withAlpha(followColor, followA * alpha));
            }

            int ballTint = skin.sliderBallTint(comboColor);
            float ballAngle = skin.ini().sliderBallFlip() ? (float) slider.ballAngleRad() : 0.0f;
            float ballDiam = baseCircleDiam * 0.98f;
            blitSpriteRotated(g, skin.sliderBall, bx, by, ballDiam, ballDiam, ballAngle, UiDrawHelper.withAlpha(ballTint, alpha));
        }
    }

    private void renderComboNumber(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        int comboNumber,
        float cx,
        float cy,
        float circleScreenR,
        float alpha
    ) {
        String text = Integer.toString(Math.max(0, comboNumber));
        int len = text.length();
        float targetH = circleScreenR * (len >= 2 ? 0.84f : 0.94f);

        float[] widths = new float[len];
        float totalW = 0.0f;
        int overlapIni = skin.ini().hitCircleOverlap();
        float overlapPx = 0.0f;

        for (int i = 0; i < len; i++) {
            int d = Math.clamp(text.charAt(i) - '0', 0, 9);
            OsuSkin.Sprite sp = skin.defaultDigits[d];
            float aspect = sp.custom() ? Math.clamp(sp.aspectRatio(), 0.35f, 1.4f) : 0.68f;
            widths[i] = targetH * aspect;
            totalW += widths[i];
            if (i == 0) {
                float scaleToScreen = sp.custom()
                    ? (targetH / Math.max(16.0f, sp.logicalHeight()))
                    : (targetH / 64.0f);
                overlapPx = Math.clamp(overlapIni * scaleToScreen, -targetH * 0.35f, targetH * 0.45f);
            }
        }
        if (len > 1) {
            totalW -= overlapPx * (len - 1);
        }

        float cursorX = cx - totalW * 0.5f;
        int tint = UiDrawHelper.withAlpha(0xFFFFFFFF, alpha);
        for (int i = 0; i < len; i++) {
            int d = Math.clamp(text.charAt(i) - '0', 0, 9);
            OsuSkin.Sprite sp = skin.defaultDigits[d];
            float drawW = sp.custom() ? widths[i] : targetH;
            float centerX = cursorX + widths[i] * 0.5f;
            blitSpriteCentered(g, sp, centerX, cy, drawW, targetH, tint);
            cursorX += widths[i] - overlapPx;
        }
    }

    private void renderPopups(GuiGraphicsExtractor g, PlayfieldTransform transform, RenderState state, OsuSkin skin) {
        List<RenderState.JudgementPopup> popups = state.popups();
        if (popups.isEmpty()) {
            return;
        }
        float baseH = Math.max(20.0f, transform.osuRadiusToScreen(state.circleRadiusOsu() * 1.18));
        for (RenderState.JudgementPopup popup : popups) {
            if (popup.alpha() <= 0.02f || popup.pos() == null || popup.judgement() == null) {
                continue;
            }
            OsuSkin.Sprite sp = switch (popup.judgement()) {
                case HIT_300 -> skin.hit300;
                case HIT_100 -> skin.hit100;
                case HIT_50 -> skin.hit50;
                case MISS -> skin.hitMiss;
            };
            // Honor blank 1x1 skin hit300 during gameplay (hides 300 popups like real osu!)
            if (sp == null || sp.textureId() == null) {
                continue;
            }
            float px = transform.osuToScreenX(popup.pos().x());
            float floatY = popup.judgement() == Judgement.MISS
                ? (popup.ageProgress01() * 8.0f)
                : (-popup.ageProgress01() * 5.0f);
            float py = transform.osuToScreenY(popup.pos().y()) + floatY;
            float scale = Math.clamp(popup.scale(), 0.4f, 1.8f);
            float drawH = baseH * scale;
            float drawW = drawH * Math.clamp(sp.aspectRatio(), 0.5f, 2.5f);
            blitSpriteCentered(g, sp, px, py, drawW, drawH, UiDrawHelper.withAlpha(0xFFFFFFFF, popup.alpha()));
        }
    }

    private void renderHud(
        GuiGraphicsExtractor g,
        Font font,
        PlayfieldTransform transform,
        RenderState state,
        BeatmapSummary summary,
        OsuConfig config,
        OsuSkin skin,
        long nowNanos,
        int mouseX,
        int mouseY
    ) {
        int sw = transform.screenWidth();
        int sh = transform.screenHeight();

        // --- TOP-LEFT: SKINNABLE HP BAR + BEATMAP TITLE + MOD ICONS ---
        int hpW = Math.clamp((int) (sw * 0.28), 100, 195);
        int hpX = 10;
        int hpY = 7;
        int metaY;
        double hp = Math.clamp(state.hp(), 0.0, 1.0);

        if (skin.scorebarBg != null && skin.scorebarColour != null) {
            float bgH = Math.clamp(hpW / Math.max(3.5f, skin.scorebarBg.aspectRatio()), 14.0f, 26.0f);
            float bgW = bgH * Math.clamp(skin.scorebarBg.aspectRatio(), 3.0f, 9.0f);
            UiDrawHelper.blitRect(
                g, skin.scorebarBg.textureId(), hpX, hpY, bgW, bgH,
                skin.scorebarBg.texWidth(), skin.scorebarBg.texHeight(), 0xFFFFFFFF
            );
            int fillX = hpX + Math.round(bgW * 0.14f);
            int fillW = Math.max(20, Math.round(bgW * 0.82f));
            int fillH = Math.max(5, Math.round(bgH * 0.40f));
            int fillY = hpY + Math.round((bgH - fillH) * 0.42f);
            int clipW = (int) Math.round(fillW * hp);
            if (clipW > 0) {
                g.enableScissor(fillX, fillY, fillX + clipW, fillY + fillH);
                UiDrawHelper.blitRect(
                    g, skin.scorebarColour.textureId(), fillX, fillY, fillW, fillH,
                    skin.scorebarColour.texWidth(), skin.scorebarColour.texHeight(), 0xFFFFFFFF
                );
                g.disableScissor();
            }
            metaY = hpY + Math.round(bgH) + 3;
        } else {
            int hpH = 8;
            int hpTop;
            int hpBot;
            if (hp > 0.50) {
                hpTop = 0xFF66F4CC;
                hpBot = 0xFF22B094;
            } else if (hp > 0.25) {
                hpTop = 0xFFFFCC44;
                hpBot = 0xFFDD8822;
            } else {
                float warn = (float) (0.5 + 0.5 * Math.sin(nowNanos * 1e-8 * 1.4));
                hpTop = UiDrawHelper.lerpColor(0xFFFF4455, 0xFFFF99AA, warn);
                hpBot = 0xFFBB1828;
            }
            UiDrawHelper.drawProgressBar(g, hpX, hpY, hpW, hpH, hp, 0xB80E1222, hpTop, hpBot, 0xDDFFFFFF);
            if (hp > 0.03) {
                int tipX = hpX + Math.max(2, (int) Math.round(hpW * hp)) - 2;
                g.fill(tipX, hpY + 1, tipX + 2, hpY + hpH - 1, 0xEEFFFFFF);
            }
            UiDrawHelper.drawText(g, font, "HP", hpX + hpW + 5, hpY, 0xCCDAE6FF, true);
            metaY = hpY + hpH + 4;
        }

        if (summary != null) {
            String header = UiDrawHelper.truncate(
                font,
                summary.metadata().displayTitle() + " [" + summary.metadata().displayVersion() + "]",
                Math.max(110, sw / 2 - 24)
            );
            UiDrawHelper.drawText(g, font, header, hpX, metaY, 0xCCD0DCF4, true);
            metaY += 11;
        }

        int pillX = hpX;
        if (state.autoActive()) {
            OsuSkin.Sprite autoIcon = skin.modIcon(Mod.AUTO);
            if (autoIcon != null) {
                float ih = 16.0f;
                float iw = ih * Math.clamp(autoIcon.aspectRatio(), 0.7f, 1.5f);
                UiDrawHelper.blitRect(g, autoIcon.textureId(), pillX, metaY, iw, ih, autoIcon.texWidth(), autoIcon.texHeight(), 0xFFFFFFFF);
                pillX += Math.round(iw) + 4;
            } else {
                pillX += UiDrawHelper.drawPill(g, font, "AUTOPLAY", pillX, metaY, 5, 13, 0xCC184866, 0xFF55DDFF, 0xFFFFFFFF) + 4;
            }
        }
        if (state.mods() != null && !state.mods().isEmpty()) {
            for (Mod mod : state.mods().mods()) {
                if (mod == Mod.AUTO && state.autoActive()) {
                    continue;
                }
                OsuSkin.Sprite icon = skin.modIcon(mod);
                if (icon != null) {
                    float ih = 16.0f;
                    float iw = ih * Math.clamp(icon.aspectRatio(), 0.7f, 1.5f);
                    UiDrawHelper.blitRect(g, icon.textureId(), pillX, metaY, iw, ih, icon.texWidth(), icon.texHeight(), 0xFFFFFFFF);
                    pillX += Math.round(iw) + 3;
                } else {
                    pillX += UiDrawHelper.drawPill(g, font, mod.shortName(), pillX, metaY, 4, 13, 0xBB3A1E4D, 0xFFFF66AA, 0xFFFFFFFF) + 3;
                }
            }
        }

        // --- TOP-RIGHT: SKINNABLE 8-DIGIT SCORE + ACCURACY + CIRCULAR SONG PROGRESS PIE ---
        int rightMargin = sw - 10;
        String scoreText = String.format("%08d", Math.max(0L, state.score()));
        int accY;
        if (skin.hasScoreFont()) {
            float scoreH = sw >= 540 ? 18.0f : 14.0f;
            drawSkinnedScoreStringRight(g, skin, scoreText, rightMargin, 6.0f, scoreH, 0xFFFFFFFF);
            accY = Math.round(6.0f + scoreH + 3.0f);
        } else {
            float scoreScale = sw >= 540 ? 1.42f : 1.15f;
            UiDrawHelper.drawScaledRightAlignedText(g, font, scoreText, rightMargin, 6.0f, scoreScale, 0xFFFFFFFF, true);
            accY = Math.round(6.0f + font.lineHeight * scoreScale + 3.0f);
        }

        String accText = String.format("%.2f%%", state.accuracyPercent());
        int pieY;
        if (skin.hasScoreFont() && skin.scoreDot != null && skin.scorePercent != null) {
            float accH = sw >= 540 ? 11.5f : 9.5f;
            drawSkinnedScoreStringRight(g, skin, accText, rightMargin, accY, accH, 0xFFCCF6FF);
            pieY = Math.round(accY + accH + 10.0f);
        } else {
            UiDrawHelper.drawRightAlignedText(g, font, accText, rightMargin, accY, 0xFF88EEFF, true);
            pieY = accY + 15;
        }

        int pieX = rightMargin - 8;
        renderProgressPie(g, skin.fallbackAtlas(), pieX, pieY, 7.5f, state.progress01());

        String timeText = formatTimeMs(Math.max(0.0, state.songTimeMs())) + " / " + formatTimeMs(Math.max(0.0, state.mapEndMs()));
        UiDrawHelper.drawRightAlignedText(g, font, timeText, pieX - 12, pieY - 4, 0xAAB8C6E6, false);

        // --- BOTTOM-LEFT: SKINNABLE BOUNCING COMBO COUNTER ---
        double bounceAgeSec = Math.max(0.0, (nowNanos - comboBounceStartNanos) * 1e-9);
        float bounceExtra = (state.combo() > 0 && bounceAgeSec < 0.16)
            ? (float) ((1.0 - bounceAgeSec / 0.16) * 0.34)
            : 0.0f;
        String comboText = state.combo() + "x";
        int comboColor = state.kiaiActive() ? 0xFFFFDD66 : 0xFFFFFFFF;
        if (skin.hasComboFont()) {
            float comboH = (sw >= 540 ? 22.0f : 17.0f) * (1.0f + bounceExtra * 0.5f);
            drawSkinnedComboStringLeft(g, skin, comboText, 12.0f, sh - 10.0f - comboH, comboH, comboColor);
        } else {
            float comboScale = (sw >= 540 ? 2.0f : 1.55f) + bounceExtra;
            float comboY = sh - 10.0f - font.lineHeight * comboScale;
            UiDrawHelper.drawScaledText(g, font, comboText, 12.0f, comboY, comboScale, comboColor, true);
        }

        // --- BOTTOM-CENTER: REAL OSU! HIT ERROR BAR ---
        if (config == null || config.showHitErrorBar) {
            renderHitErrorBar(g, sw, sh, state);
        }

        // --- RIGHT EDGE: SKINNABLE K1 / K2 KEY OVERLAY ---
        if (config == null || config.showKeyOverlay) {
            int keyBoxW = 28;
            int keyBoxH = 24;
            int keyX = sw - keyBoxW - 8;
            int keyY1 = sh / 2 - keyBoxH - 3;
            int keyY2 = sh / 2 + 3;
            int keyTextCol = skin.inputOverlayTextArgb();

            if (skin.inputOverlayBg != null) {
                int bgX = keyX - 4;
                int bgY = keyY1 - 6;
                int bgW = keyBoxW + 8;
                int bgH = keyBoxH * 2 + 18;
                UiDrawHelper.blitRect(
                    g, skin.inputOverlayBg.textureId(), bgX, bgY, bgW, bgH,
                    skin.inputOverlayBg.texWidth(), skin.inputOverlayBg.texHeight(), 0xCCFFFFFF
                );
            }
            renderKeyTile(g, font, skin, keyX, keyY1, keyBoxW, keyBoxH, "K1", state.k1Count(), state.k1Down(), 0xFFFF55AA, keyTextCol);
            renderKeyTile(g, font, skin, keyX, keyY2, keyBoxW, keyBoxH, "K2", state.k2Count(), state.k2Down(), 0xFF44DDFF, keyTextCol);
        }

        // --- BOTTOM-RIGHT: SKINNABLE PLAY-SKIP OR GLOWING SKIP >> BUTTON ---
        if (state.canSkipIntro()) {
            if (skin.playSkip != null) {
                float skipH = 28.0f;
                float skipW = Math.clamp(skipH * skin.playSkip.aspectRatio(), 48.0f, 110.0f);
                skipButtonRect[0] = rightMargin - Math.round(skipW);
                skipButtonRect[1] = sh - Math.round(skipH) - 8;
                skipButtonRect[2] = Math.round(skipW);
                skipButtonRect[3] = Math.round(skipH);
                skipButtonVisible = true;
                boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, skipButtonRect[0], skipButtonRect[1], skipButtonRect[2], skipButtonRect[3]);
                UiDrawHelper.blitRect(
                    g, skin.playSkip.textureId(), skipButtonRect[0], skipButtonRect[1], skipW, skipH,
                    skin.playSkip.texWidth(), skin.playSkip.texHeight(), hover ? 0xFFFFFFFF : 0xDDFFFFFF
                );
            } else {
                int skipW = 72;
                int skipH = 22;
                skipButtonRect[0] = rightMargin - skipW;
                skipButtonRect[1] = sh - skipH - 10;
                skipButtonRect[2] = skipW;
                skipButtonRect[3] = skipH;
                skipButtonVisible = true;

                boolean hover = UiDrawHelper.hitTest(mouseX, mouseY, skipButtonRect[0], skipButtonRect[1], skipW, skipH);
                float pulse = (float) (0.5 + 0.5 * Math.sin(nowNanos * 1e-9 * 6.0));
                int topCol = hover ? 0xFFFF77CC : UiDrawHelper.lerpColor(0xEEFF4499, 0xFFFF66BB, pulse);
                int botCol = hover ? 0xFFCC2878 : 0xEEB01E68;
                UiDrawHelper.drawPanel(g, skipButtonRect[0], skipButtonRect[1], skipW, skipH, topCol, botCol, 0xFFFFFFFF);
                UiDrawHelper.drawCenteredText(
                    g, font, "SKIP >>", skipButtonRect[0] + skipW / 2, skipButtonRect[1] + (skipH - font.lineHeight) / 2 + 1, 0xFFFFFFFF
                );
            }
        } else {
            skipButtonVisible = false;
            double offsetMs = config != null ? config.audioOffsetMs : 0.0;
            String hint = String.format("ESC Pause | %+.0fms", offsetMs);
            UiDrawHelper.drawRightAlignedText(g, font, hint, rightMargin, sh - 12, 0x77A8B4D0, false);
        }
    }

    /**
     * Reusable skinnable score bitmap-font right-aligned drawer (also used on Results screen!).
     */
    public static void drawSkinnedScoreStringRight(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        String text,
        float rightX,
        float topY,
        float height,
        int tintArgb
    ) {
        if (skin == null || !skin.hasScoreFont() || text == null || text.isEmpty()) {
            return;
        }
        List<OsuSkin.Sprite> glyphs = new ArrayList<>(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            OsuSkin.Sprite sp = resolveScoreGlyph(skin, c);
            if (sp != null) {
                glyphs.add(sp);
            }
        }
        if (glyphs.isEmpty()) {
            return;
        }
        float overlapPx = computeFontOverlapPx(skin.ini().scoreOverlap(), height, glyphs.get(0));
        float totalW = 0.0f;
        float[] widths = new float[glyphs.size()];
        for (int i = 0; i < glyphs.size(); i++) {
            widths[i] = height * Math.clamp(glyphs.get(i).aspectRatio(), 0.25f, 1.4f);
            totalW += widths[i];
        }
        if (glyphs.size() > 1) {
            totalW -= overlapPx * (glyphs.size() - 1);
        }
        float x = rightX - totalW;
        for (int i = 0; i < glyphs.size(); i++) {
            OsuSkin.Sprite sp = glyphs.get(i);
            UiDrawHelper.blitRect(g, sp.textureId(), x, topY, widths[i], height, sp.texWidth(), sp.texHeight(), tintArgb);
            x += widths[i] - overlapPx;
        }
    }

    private static void drawSkinnedComboStringLeft(
        GuiGraphicsExtractor g,
        OsuSkin skin,
        String text,
        float leftX,
        float topY,
        float height,
        int tintArgb
    ) {
        if (skin == null || !skin.hasComboFont() || text == null || text.isEmpty()) {
            return;
        }
        List<OsuSkin.Sprite> glyphs = new ArrayList<>(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            OsuSkin.Sprite sp;
            if (c >= '0' && c <= '9') {
                sp = skin.comboDigits[c - '0'];
            } else if (c == 'x' || c == 'X') {
                sp = skin.comboX;
            } else {
                sp = null;
            }
            if (sp != null) {
                glyphs.add(sp);
            }
        }
        if (glyphs.isEmpty()) {
            return;
        }
        float overlapPx = computeFontOverlapPx(skin.ini().comboOverlap(), height, glyphs.get(0));
        float x = leftX;
        for (OsuSkin.Sprite sp : glyphs) {
            float w = height * Math.clamp(sp.aspectRatio(), 0.25f, 1.4f);
            UiDrawHelper.blitRect(g, sp.textureId(), x, topY, w, height, sp.texWidth(), sp.texHeight(), tintArgb);
            x += w - overlapPx;
        }
    }

    private static OsuSkin.Sprite resolveScoreGlyph(OsuSkin skin, char c) {
        if (c >= '0' && c <= '9') return skin.scoreDigits[c - '0'];
        if (c == ',') return skin.scoreComma;
        if (c == '.') return skin.scoreDot;
        if (c == '%') return skin.scorePercent;
        return null;
    }

    private static float computeFontOverlapPx(int overlapIni, float targetH, OsuSkin.Sprite sample) {
        float scale = targetH / Math.max(16.0f, sample.logicalHeight());
        return Math.clamp(overlapIni * scale, -targetH * 0.25f, targetH * 0.35f);
    }

    private void renderProgressPie(
        GuiGraphicsExtractor g,
        OsuTextureAtlas atlas,
        float cx,
        float cy,
        float radius,
        double progress01
    ) {
        double p = Math.clamp(progress01, 0.0, 1.0);
        UiDrawHelper.blitCentered(g, atlas.softCircle, cx, cy, radius * 2.15f, OsuTextureAtlas.SMALL_TEX_SIZE, 0xBB0C1020);
        int totalSteps = 36;
        int filledSteps = (int) Math.round(p * totalSteps);
        Matrix3x2fStack pose = g.pose();
        int spokeLen = Math.max(2, Math.round(radius * 0.86f));
        for (int i = 0; i < filledSteps; i++) {
            float angle = (float) (-Math.PI * 0.5 + (i / (double) totalSteps) * Math.PI * 2.0);
            int col = UiDrawHelper.lerpColor(0xFFFF66AA, 0xFF55DDFF, (float) i / totalSteps);
            pose.pushMatrix();
            pose.translate(cx, cy);
            pose.rotate(angle);
            g.fill(0, -1, spokeLen, 1, col);
            pose.popMatrix();
        }
        UiDrawHelper.blitCentered(
            g, atlas.approachCircle, cx, cy, (radius * 2.0f) / OsuTextureAtlas.CIRCLE_EDGE_UV, OsuTextureAtlas.CIRCLE_TEX_SIZE, 0xEEFFFFFF
        );
    }

    private void renderHitErrorBar(GuiGraphicsExtractor g, int sw, int sh, RenderState state) {
        int barW = Math.clamp((int) (sw * 0.34), 130, 210);
        int halfW = barW / 2;
        int cx = sw / 2;
        int barY = sh - 10;
        int bandH = 3;

        g.fill(cx - halfW - 3, barY - 4, cx + halfW + 3, barY + bandH + 4, 0x88080B16);

        double w50 = Math.max(1.0, state.hitWindow50());
        double w100 = Math.clamp(state.hitWindow100(), 0.0, w50);
        double w300 = Math.clamp(state.hitWindow300(), 0.0, w100);

        int half100 = (int) Math.round(halfW * (w100 / w50));
        int half300 = (int) Math.round(halfW * (w300 / w50));

        g.fill(cx - halfW, barY, cx + halfW, barY + bandH, 0xBBFFAA33);
        g.fill(cx - half100, barY, cx + half100, barY + bandH, 0xCC55EE66);
        g.fill(cx - half300, barY, cx + half300, barY + bandH, 0xEE44DDFF);
        g.fill(cx - 1, barY - 4, cx + 1, barY + bandH + 4, 0xEEFFFFFF);

        List<RenderState.HitErrorTick> ticks = state.hitErrorTicks();
        double sumErr = 0.0;
        double sumWeight = 0.0;
        for (RenderState.HitErrorTick tick : ticks) {
            if (tick.ageMs() < 0.0 || tick.ageMs() > HIT_ERROR_LIFETIME_MS) {
                continue;
            }
            float alpha = (float) Math.clamp(1.0 - (tick.ageMs() / HIT_ERROR_LIFETIME_MS), 0.0, 1.0);
            double norm = Math.clamp(tick.errorMs() / w50, -1.0, 1.0);
            int tx = cx + (int) Math.round(norm * halfW);
            int tickCol = tick.judgement() != null ? tick.judgement().argbColor() : 0xFFFFFFFF;
            g.fill(tx, barY - 3, tx + 1, barY + bandH + 3, UiDrawHelper.withAlpha(tickCol, alpha * 0.90f));

            sumErr += tick.errorMs() * alpha;
            sumWeight += alpha;
        }

        if (sumWeight > 0.05) {
            double mean = sumErr / sumWeight;
            smoothedHitErrorMeanMs += (mean - smoothedHitErrorMeanMs) * 0.18;
        } else {
            smoothedHitErrorMeanMs *= 0.92;
        }

        int avgX = cx + (int) Math.round(Math.clamp(smoothedHitErrorMeanMs / w50, -1.0, 1.0) * halfW);
        g.fill(avgX - 2, barY - 6, avgX + 3, barY - 5, 0xFFFFFFFF);
        g.fill(avgX - 1, barY - 5, avgX + 2, barY - 4, 0xFFFFFFFF);
        g.fill(avgX, barY - 4, avgX + 1, barY - 3, 0xFFFFFFFF);
    }

    private void renderKeyTile(
        GuiGraphicsExtractor g,
        Font font,
        OsuSkin skin,
        int x,
        int y,
        int w,
        int h,
        String label,
        int count,
        boolean pressed,
        int activeArgb,
        int textBaseArgb
    ) {
        if (skin.inputOverlayKey != null) {
            float aspect = skin.inputOverlayKey.aspectRatio();
            if (aspect >= 0.55f && aspect <= 1.8f) {
                // Full square-ish key cap sprite
                int tint = pressed ? activeArgb : 0xCCFFFFFF;
                UiDrawHelper.blitRect(
                    g, skin.inputOverlayKey.textureId(), x, y, w, h,
                    skin.inputOverlayKey.texWidth(), skin.inputOverlayKey.texHeight(), tint
                );
            } else {
                // Thin vertical accent bar (e.g. WhiteCat's 10x50 inputoverlay-key@2x.png)
                int topBg = pressed ? UiDrawHelper.withAlpha(activeArgb, 0.72f) : 0x99121626;
                int botBg = pressed ? UiDrawHelper.withAlpha(UiDrawHelper.brighten(activeArgb, 0.55f), 0.80f) : 0xAA0A0D18;
                UiDrawHelper.drawPanel(g, x, y, w, h, topBg, botBg, pressed ? 0xFFFFFFFF : 0x558899BB);
                UiDrawHelper.blitRect(
                    g, skin.inputOverlayKey.textureId(), x + 2, y + 2, 4, h - 4,
                    skin.inputOverlayKey.texWidth(), skin.inputOverlayKey.texHeight(), pressed ? activeArgb : 0xCCFFFFFF
                );
            }
        } else {
            int topBg = pressed ? UiDrawHelper.withAlpha(activeArgb, 0.85f) : 0x99121626;
            int botBg = pressed ? UiDrawHelper.withAlpha(UiDrawHelper.brighten(activeArgb, 0.65f), 0.90f) : 0xAA0A0D18;
            int border = pressed ? 0xFFFFFFFF : UiDrawHelper.withAlpha(activeArgb, 0.65f);
            UiDrawHelper.drawPanel(g, x, y, w, h, topBg, botBg, border);
        }

        String display = count > 0 ? Integer.toString(count) : label;
        // Keep dark InputOverlayText legible on dark tiles by ensuring sufficient contrast
        int textColor = pressed ? 0xFFFFFFFF : ensureReadableOnDark(textBaseArgb);
        UiDrawHelper.drawCenteredText(g, font, display, x + w / 2, y + (h - font.lineHeight) / 2 + 1, textColor);
    }

    private static int ensureReadableOnDark(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        int lum = (r * 3 + g * 6 + b) / 10;
        if (lum < 120) {
            return UiDrawHelper.lerpColor(argb, 0xFFE6EEFF, 0.65f);
        }
        return UiDrawHelper.ensureOpaqueAlpha(argb);
    }

    private void renderCursor(
        GuiGraphicsExtractor g,
        PlayfieldTransform transform,
        RenderState state,
        OsuSkin skin,
        long nowNanos
    ) {
        float cursorSize = Math.max(16.0f, transform.osuRadiusToScreen(28.0));
        SkinIni ini = skin.ini();

        List<RenderState.CursorTrailPoint> trail = state.cursorTrail();
        for (RenderState.CursorTrailPoint tp : trail) {
            if (tp.alpha() <= 0.02f || tp.pos() == null) {
                continue;
            }
            float tx = transform.osuToScreenX(tp.pos().x());
            float ty = transform.osuToScreenY(tp.pos().y());
            float trailSize = cursorSize * (0.48f + 0.42f * tp.alpha());
            int tint = UiDrawHelper.withAlpha(0xFFFFFFFF, tp.alpha() * 0.60f);
            blitSpriteCentered(g, skin.cursorTrail, tx, ty, trailSize, trailSize, tint);
        }

        Vec2 pos = state.cursorPos() != null ? state.cursorPos() : Vec2.PLAYFIELD_CENTER;
        float cx = transform.osuToScreenX(pos.x());
        float cy = transform.osuToScreenY(pos.y());
        float clickExpand = (ini.cursorExpand() && (state.k1Down() || state.k2Down())) ? 1.30f : 1.0f;
        float drawW = cursorSize * clickExpand;
        float drawH = drawW / Math.max(0.25f, skin.cursor.aspectRatio());

        float drawCx = ini.cursorCentre() ? cx : (cx + drawW * 0.5f);
        float drawCy = ini.cursorCentre() ? cy : (cy + drawH * 0.5f);
        float rot = (ini.cursorRotate() && skin.cursor.custom())
            ? (float) ((nowNanos * 1e-9) * 0.65)
            : 0.0f;

        if (rot != 0.0f) {
            blitSpriteRotated(g, skin.cursor, drawCx, drawCy, drawW, drawH, rot, 0xFFFFFFFF);
        } else {
            blitSpriteCentered(g, skin.cursor, drawCx, drawCy, drawW, drawH, 0xFFFFFFFF);
        }
        if (skin.cursorMiddle != null) {
            float midSize = cursorSize * 0.45f;
            blitSpriteCentered(g, skin.cursorMiddle, cx, cy, midSize, midSize, 0xFFFFFFFF);
        }
    }

    private static void blitSpriteCentered(
        GuiGraphicsExtractor g,
        OsuSkin.Sprite sprite,
        float cx,
        float cy,
        float drawW,
        float drawH,
        int tintArgb
    ) {
        if (sprite == null || sprite.textureId() == null) {
            return;
        }
        UiDrawHelper.blitRect(
            g, sprite.textureId(), cx - drawW * 0.5f, cy - drawH * 0.5f, drawW, drawH,
            sprite.texWidth(), sprite.texHeight(), tintArgb
        );
    }

    private static void blitSpriteRotated(
        GuiGraphicsExtractor g,
        OsuSkin.Sprite sprite,
        float cx,
        float cy,
        float drawW,
        float drawH,
        float angleRad,
        int tintArgb
    ) {
        if (sprite == null || sprite.textureId() == null || drawW <= 0.25f || drawH <= 0.25f || ((tintArgb >>> 24) & 0xFF) < 2) {
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(cx, cy);
        pose.rotate(angleRad);
        pose.scale(drawW / sprite.texWidth(), drawH / sprite.texHeight());
        pose.translate(-sprite.texWidth() * 0.5f, -sprite.texHeight() * 0.5f);
        g.blit(
            RenderPipelines.GUI_TEXTURED,
            sprite.textureId(),
            0, 0,
            0.0f, 0.0f,
            sprite.texWidth(), sprite.texHeight(),
            sprite.texWidth(), sprite.texHeight(),
            sprite.texWidth(), sprite.texHeight(),
            tintArgb
        );
        pose.popMatrix();
    }

    private static String formatTimeMs(double ms) {
        long secTotal = Math.max(0L, Math.round(ms / 1000.0));
        long min = secTotal / 60L;
        long sec = secTotal % 60L;
        return String.format("%d:%02d", min, sec);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        sliderCache.close();
    }
}
