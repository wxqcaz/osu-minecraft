package com.mcosu.client.render;

import com.mcosu.McOsuMod;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Procedurally generates crisp SDF anti-aliased osu! sprites and rounded vector combo digits 0-9
 * into linear-filtered DynamicTextures registered on Minecraft's TextureManager.
 * Supports 3 distinct built-in visual styles: "neon", "classic", and "pro".
 */
public final class OsuTextureAtlas implements AutoCloseable {
    public static final int CIRCLE_TEX_SIZE = 256;
    public static final int MEDIUM_TEX_SIZE = 128;
    public static final int SMALL_TEX_SIZE = 64;

    /**
     * Normalized radius inside [-1, 1] UV space corresponding to exact osu! circleRadius.
     */
    public static final float CIRCLE_EDGE_UV = 0.86f;

    private static final AtomicLong ATLAS_GEN = new AtomicLong(1);

    public final String style;
    public final Identifier hitCircle;
    public final Identifier hitCircleOverlay;
    public final Identifier approachCircle;
    public final Identifier sliderBall;
    public final Identifier sliderFollowCircle;
    public final Identifier reverseArrow;
    public final Identifier sliderTick;
    public final Identifier spinnerRing;
    public final Identifier cursor;
    public final Identifier cursorTrail;
    public final Identifier softCircle;
    public final Identifier hit300;
    public final Identifier hit100;
    public final Identifier hit50;
    public final Identifier hitMiss;
    public final Identifier[] defaultDigits = new Identifier[10];

    private final List<Identifier> registeredIds = new ArrayList<>();
    private final String prefix;
    private boolean closed;

    public OsuTextureAtlas() {
        this("neon");
    }

    public OsuTextureAtlas(String rawStyle) {
        String normalized = rawStyle == null ? "neon" : rawStyle.trim().toLowerCase(Locale.ROOT);
        if (!normalized.equals("classic") && !normalized.equals("pro")) {
            normalized = "neon";
        }
        this.style = normalized;
        this.prefix = "dynamic/atlas_" + ATLAS_GEN.getAndIncrement() + "/";

        this.hitCircle = register("hitcircle", generateHitCircle(CIRCLE_TEX_SIZE, this.style));
        this.hitCircleOverlay = register("hitcircleoverlay", generateHitCircleOverlay(CIRCLE_TEX_SIZE, this.style));
        this.approachCircle = register("approachcircle", generateApproachCircle(CIRCLE_TEX_SIZE, this.style));
        this.sliderBall = register("sliderball", generateSliderBall(CIRCLE_TEX_SIZE, this.style));
        this.sliderFollowCircle = register("sliderfollowcircle", generateSliderFollowCircle(CIRCLE_TEX_SIZE, this.style));
        this.reverseArrow = register("reversearrow", generateReverseArrow(MEDIUM_TEX_SIZE));
        this.sliderTick = register("slidertick", generateSliderTick(SMALL_TEX_SIZE));
        this.spinnerRing = register("spinner_ring", generateSpinnerRing(CIRCLE_TEX_SIZE));
        this.cursor = register("cursor", generateCursor(MEDIUM_TEX_SIZE, this.style));
        this.cursorTrail = register("cursortrail", generateCursorTrail(SMALL_TEX_SIZE, this.style));
        this.softCircle = register("soft_circle", generateSoftCircle(SMALL_TEX_SIZE));
        this.hit300 = register("hit_300", generateJudgement300(MEDIUM_TEX_SIZE));
        this.hit100 = register("hit_100", generateJudgement100(MEDIUM_TEX_SIZE));
        this.hit50 = register("hit_50", generateJudgement50(MEDIUM_TEX_SIZE));
        this.hitMiss = register("hit_miss", generateJudgementMiss(MEDIUM_TEX_SIZE));
        for (int d = 0; d <= 9; d++) {
            this.defaultDigits[d] = register("digit_" + d, generateComboDigit(MEDIUM_TEX_SIZE, (char) ('0' + d), this.style));
        }
    }

    private Identifier register(String name, NativeImage image) {
        Identifier id = Identifier.fromNamespaceAndPath(McOsuMod.MOD_ID, prefix + name);
        TextureManager tm = Minecraft.getInstance().getTextureManager();
        UiDrawHelper.LinearDynamicTexture tex = new UiDrawHelper.LinearDynamicTexture("mcosu:" + prefix + name, image);
        tm.register(id, tex);
        registeredIds.add(id);
        return id;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null) {
            TextureManager tm = mc.getTextureManager();
            for (Identifier id : registeredIds) {
                try {
                    tm.release(id);
                } catch (Exception ignored) {
                }
            }
        }
        registeredIds.clear();
    }

    private static NativeImage generateHitCircle(int size, String style) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.2f / (size * 0.5f);
        float fillEdge = CIRCLE_EDGE_UV - (style.equals("pro") ? 0.045f : 0.03f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);
                float alpha = smoothstep(fillEdge + aa, fillEdge - aa, r);
                if (alpha <= 0.002f) {
                    continue;
                }

                float normR = Math.min(1.0f, r / fillEdge);
                float lum;
                float alphaMul;
                if (style.equals("pro")) {
                    // Minimal pro tournament skin: dark crisp interior + vibrant colored outer band
                    float band = smoothstep(0.58f, 0.85f, normR);
                    lum = 0.24f + 0.74f * band;
                    alphaMul = 0.86f;
                } else if (style.equals("classic")) {
                    // Classic osu! dome shading with bold glossy top reflection
                    float shade = 0.96f - 0.36f * (normR * normR);
                    float glossDist = (float) Math.hypot(nx * 0.82f, (ny + 0.34f) * 1.15f);
                    float gloss = 0.34f * smoothstep(0.62f, 0.06f, glossDist);
                    lum = Math.clamp(shade + gloss, 0.0f, 1.0f);
                    alphaMul = 0.94f;
                } else {
                    // MC osu! Neon: vibrant shaded disc with subtle rim vignette
                    float shade = 0.94f - 0.24f * (normR * normR);
                    float highlightDist = (float) Math.hypot(nx + 0.28f, ny + 0.30f);
                    float gloss = 0.22f * smoothstep(0.68f, 0.05f, highlightDist);
                    lum = Math.clamp(shade + gloss, 0.0f, 1.0f);
                    alphaMul = 0.90f;
                }

                int c = Math.round(lum * 255.0f);
                int a = Math.round(alpha * alphaMul * 255.0f);
                img.setPixel(x, y, UiDrawHelper.argb(a, c, c, c));
            }
        }
        return img;
    }

    private static NativeImage generateHitCircleOverlay(int size, String style) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.0f / (size * 0.5f);
        float ringCenter = CIRCLE_EDGE_UV - 0.025f;
        float ringHalfW = style.equals("pro") ? 0.036f : (style.equals("classic") ? 0.068f : 0.055f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);

                float outerShadow = 0.0f;
                if (r > ringCenter + ringHalfW * 0.5f) {
                    float sd = (r - (ringCenter + ringHalfW * 0.5f)) / (style.equals("pro") ? 0.08f : 0.13f);
                    outerShadow = (style.equals("pro") ? 0.35f : 0.52f) * (1.0f - smoothstep(0.0f, 1.0f, sd));
                }

                float innerShadow = 0.0f;
                float innerDist = (ringCenter - ringHalfW) - r;
                if (innerDist > 0.0f && innerDist < 0.08f) {
                    innerShadow = 0.24f * (1.0f - smoothstep(0.0f, 0.08f, innerDist));
                }

                float ringDist = Math.abs(r - ringCenter);
                float ringAlpha = smoothstep(ringHalfW + aa, ringHalfW - aa, ringDist);

                float crescent = 0.0f;
                if (!style.equals("pro") && r < ringCenter - ringHalfW && ny < -0.08f) {
                    float cDist = (float) Math.hypot(nx * 0.85f, (ny + 0.34f) * 1.35f);
                    crescent = (style.equals("classic") ? 0.22f : 0.14f) * smoothstep(0.55f, 0.08f, cDist);
                }

                float darkA = Math.max(outerShadow, innerShadow);
                float whiteA = Math.max(ringAlpha, crescent);
                float outA = whiteA + darkA * (1.0f - whiteA);
                if (outA <= 0.003f) {
                    continue;
                }
                float lum = (whiteA * 1.0f + darkA * (1.0f - whiteA) * 0.04f) / outA;
                int c = Math.clamp(Math.round(lum * 255.0f), 0, 255);
                int a = Math.clamp(Math.round(outA * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, c, c, c));
            }
        }
        return img;
    }

    private static NativeImage generateApproachCircle(int size, String style) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.4f / (size * 0.5f);
        float ringCenter = CIRCLE_EDGE_UV;
        float ringHalfW = style.equals("pro") ? 0.022f : (style.equals("classic") ? 0.038f : 0.032f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);
                float d = Math.abs(r - ringCenter);

                float core = smoothstep(ringHalfW + aa, ringHalfW - aa, d);
                float glow = (style.equals("pro") ? 0.14f : 0.35f) * smoothstep(ringHalfW + 0.075f, ringHalfW * 0.5f, d);
                float alpha = Math.max(core, glow);
                if (alpha <= 0.003f) {
                    continue;
                }
                int a = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, 255, 255, 255));
            }
        }
        return img;
    }

    private static NativeImage generateSliderBall(int size, String style) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.2f / (size * 0.5f);
        float outerR = CIRCLE_EDGE_UV;
        float innerR = CIRCLE_EDGE_UV - (style.equals("pro") ? 0.08f : 0.12f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);

                float ring = smoothstep(outerR + aa, outerR - aa, r) * smoothstep(innerR - aa, innerR + aa, r);
                float body = smoothstep(innerR + aa, innerR - aa, r) * (style.equals("pro") ? 0.16f : 0.38f);
                float centerDot = smoothstep(0.16f + aa, 0.16f - aa, r);
                float pipDist = (float) Math.hypot(nx - 0.45f, ny);
                float pip = style.equals("pro") ? 0.0f : smoothstep(0.09f + aa, 0.09f - aa, pipDist) * 0.85f;
                float outerGlow = (style.equals("pro") ? 0.12f : 0.30f) * smoothstep(outerR + 0.11f, outerR, r) * smoothstep(outerR - 0.04f, outerR, r);

                float whiteLayer = Math.max(Math.max(ring, centerDot), Math.max(pip, outerGlow));
                float outA = whiteLayer + body * (1.0f - whiteLayer);
                if (outA <= 0.003f) {
                    continue;
                }
                float lum = (whiteLayer * 1.0f + body * (1.0f - whiteLayer) * 0.15f) / outA;
                int c = Math.clamp(Math.round(lum * 255.0f), 0, 255);
                int a = Math.clamp(Math.round(outA * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, c, c, c));
            }
        }
        return img;
    }

    private static NativeImage generateSliderFollowCircle(int size, String style) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.4f / (size * 0.5f);
        float ringCenter = 0.88f;
        float ringHalfW = style.equals("pro") ? 0.022f : 0.032f;

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);
                float d = Math.abs(r - ringCenter);

                float ring = smoothstep(ringHalfW + aa, ringHalfW - aa, d);
                float bloom = (style.equals("pro") ? 0.16f : 0.32f) * smoothstep(ringHalfW + 0.08f, ringHalfW * 0.5f, d);
                float fill = smoothstep(ringCenter, ringCenter - 0.04f, r) * (style.equals("pro") ? 0.06f : (0.08f + 0.10f * (r / ringCenter)));
                float alpha = Math.max(Math.max(ring, bloom), fill);
                if (alpha <= 0.003f) {
                    continue;
                }
                int a = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, 255, 255, 255));
            }
        }
        return img;
    }

    private static NativeImage generateReverseArrow(int size) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.2f / (size * 0.5f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float dShaft = distToSegment(nx, ny, -0.52f, 0.0f, 0.44f, 0.0f);
                float dTop = distToSegment(nx, ny, 0.48f, 0.0f, 0.04f, -0.44f);
                float dBot = distToSegment(nx, ny, 0.48f, 0.0f, 0.04f, 0.44f);
                float d = Math.min(dShaft, Math.min(dTop, dBot));

                float core = smoothstep(0.115f + aa, 0.115f - aa, d);
                float shadow = 0.65f * smoothstep(0.21f + aa, 0.115f, d);
                float outA = core + shadow * (1.0f - core);
                if (outA <= 0.003f) {
                    continue;
                }
                float lum = core / outA;
                int c = Math.clamp(Math.round(lum * 255.0f), 0, 255);
                int a = Math.clamp(Math.round(outA * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, c, c, c));
            }
        }
        return img;
    }

    private static NativeImage generateSliderTick(int size) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.4f / (size * 0.5f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);
                float core = smoothstep(0.46f + aa, 0.46f - aa, r);
                float halo = 0.65f * smoothstep(0.76f, 0.44f, r);
                float outA = core + halo * (1.0f - core);
                if (outA <= 0.003f) {
                    continue;
                }
                float lum = (core + halo * (1.0f - core) * 0.12f) / outA;
                int c = Math.clamp(Math.round(lum * 255.0f), 0, 255);
                int a = Math.clamp(Math.round(outA * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, c, c, c));
            }
        }
        return img;
    }

    private static NativeImage generateSpinnerRing(int size) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.0f / (size * 0.5f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);
                if (r > 0.99f) {
                    continue;
                }
                float ang = (float) Math.atan2(ny, nx);

                float outerRing = smoothstep(0.032f + aa, 0.032f - aa, Math.abs(r - 0.88f));
                float segWave = (float) Math.cos(ang * 6.0f);
                float segOuter = outerRing * (0.45f + 0.55f * smoothstep(-0.2f, 0.35f, segWave));

                float midRing = smoothstep(0.022f + aa, 0.022f - aa, Math.abs(r - 0.56f)) * 0.78f;
                float innerRing = smoothstep(0.028f + aa, 0.028f - aa, Math.abs(r - 0.16f));
                float hubDot = smoothstep(0.07f + aa, 0.07f - aa, r);

                float spokeWave = Math.abs((float) Math.sin(ang * 3.0f));
                float spokeWidth = (r > 0.18f && r < 0.85f)
                    ? smoothstep(0.045f + aa, 0.015f, spokeWave * r) * 0.65f
                    : 0.0f;

                float discGlow = smoothstep(0.90f, 0.15f, r) * 0.16f;
                float alpha = Math.clamp(Math.max(Math.max(segOuter, midRing), Math.max(Math.max(innerRing, hubDot), Math.max(spokeWidth, discGlow))), 0.0f, 1.0f);
                if (alpha <= 0.003f) {
                    continue;
                }

                float isLine = Math.max(Math.max(segOuter, innerRing), Math.max(hubDot, midRing * 0.8f));
                int cr = Math.clamp(Math.round((0.55f + 0.45f * isLine) * 255.0f), 0, 255);
                int cg = Math.clamp(Math.round((0.88f + 0.12f * isLine) * 255.0f), 0, 255);
                int cb = 255;
                int a = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, cr, cg, cb));
            }
        }
        return img;
    }

    private static NativeImage generateCursor(int size, String style) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.4f / (size * 0.5f);

        int coreRgb = switch (style) {
            case "classic" -> 0xFFFFCC22;
            case "pro" -> 0xFFFFEE33;
            default -> 0xFFFF48A8;
        };
        int rimRgb = switch (style) {
            case "classic" -> 0xFFFF8811;
            case "pro" -> 0xFF33EEFF;
            default -> 0xFFFFFFFF;
        };

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);

                float whiteCore = smoothstep(0.28f + aa, 0.28f - aa, r);
                float body = smoothstep(0.54f + aa, 0.54f - aa, r);
                float rim = smoothstep(0.62f + aa, 0.62f - aa, r) * smoothstep(0.50f - aa, 0.50f + aa, r);
                float outerBloom = (style.equals("pro") ? 0.35f : 0.55f) * smoothstep(0.96f, 0.54f, r);

                float alpha = Math.max(Math.max(body, rim), outerBloom);
                if (alpha <= 0.003f) {
                    continue;
                }
                int col = UiDrawHelper.lerpColor(coreRgb, 0xFFFFFFFF, whiteCore * 0.92f);
                col = UiDrawHelper.lerpColor(col, rimRgb, rim * 0.95f);
                img.setPixel(x, y, UiDrawHelper.withAlpha(col, alpha));
            }
        }
        return img;
    }

    private static NativeImage generateCursorTrail(int size, String style) {
        NativeImage img = new NativeImage(size, size, true);
        int trailRgb = switch (style) {
            case "classic" -> 0xFFFFBB33;
            case "pro" -> 0xFF44EEFF;
            default -> 0xFFFF66BB;
        };
        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);
                float t = 1.0f - Math.min(1.0f, r);
                float alpha = t * t * (style.equals("pro") ? 0.65f : 0.85f);
                if (alpha <= 0.003f) {
                    continue;
                }
                img.setPixel(x, y, UiDrawHelper.withAlpha(trailRgb, alpha));
            }
        }
        return img;
    }

    private static NativeImage generateSoftCircle(int size) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.6f / (size * 0.5f);
        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float r = (float) Math.hypot(nx, ny);
                float alpha = smoothstep(0.90f + aa, 0.90f - aa, r);
                if (alpha <= 0.003f) {
                    continue;
                }
                int a = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, 255, 255, 255));
            }
        }
        return img;
    }

    /**
     * Generates a crisp rounded SDF vector osu! combo digit ('0'..'9') with dark drop-outline
     * and glossy white stroke so built-in skins render authentic osu! numbers on hitcircles.
     */
    private static NativeImage generateComboDigit(int size, char digit, String style) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.4f / (size * 0.5f);
        float stroke = style.equals("pro") ? 0.145f : 0.175f;
        float outline = stroke + (style.equals("pro") ? 0.085f : 0.115f);

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                // Map into digit coordinates with breathing room for stroke + shadow
                float lx = nx / 0.62f;
                float ly = ny / 0.72f;
                float d = sdDigit(digit, lx, ly) * 0.66f;

                float core = smoothstep(stroke + aa, stroke - aa, d);
                float shadowD = sdDigit(digit, (nx - 0.04f) / 0.62f, (ny - 0.05f) / 0.72f) * 0.66f;
                float rim = 0.76f * smoothstep(outline + aa, stroke * 0.85f, Math.min(d, shadowD));

                float outA = core + rim * (1.0f - core);
                if (outA <= 0.003f) {
                    continue;
                }
                float lum = (core * 1.0f + rim * (1.0f - core) * 0.06f) / outA;
                int c = Math.clamp(Math.round(lum * 255.0f), 0, 255);
                int a = Math.clamp(Math.round(outA * 255.0f), 0, 255);
                img.setPixel(x, y, UiDrawHelper.argb(a, c, c, c));
            }
        }
        return img;
    }

    private static NativeImage generateJudgement300(int size) {
        return generateStylizedDigits(size, "300", 0xFF55DDFF, 0xFFE8FAFF);
    }

    private static NativeImage generateJudgement100(int size) {
        return generateStylizedDigits(size, "100", 0xFF55EE66, 0xFFE8FFEE);
    }

    private static NativeImage generateJudgement50(int size) {
        return generateStylizedDigits(size, "50", 0xFFFFB833, 0xFFFFF6DD);
    }

    private static NativeImage generateJudgementMiss(int size) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.4f / (size * 0.5f);
        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float d1 = distToSegment(nx, ny, -0.45f, -0.45f, 0.45f, 0.45f);
                float d2 = distToSegment(nx, ny, 0.45f, -0.45f, -0.45f, 0.45f);
                float d = Math.min(d1, d2);

                float core = smoothstep(0.11f + aa, 0.11f - aa, d);
                float innerWhite = smoothstep(0.055f + aa, 0.055f - aa, d);
                float glow = 0.65f * smoothstep(0.32f, 0.10f, d);
                float alpha = Math.max(core, glow);
                if (alpha <= 0.003f) {
                    continue;
                }
                int col = UiDrawHelper.lerpColor(0xFFFF3344, 0xFFFFD8DC, innerWhite * 0.72f);
                img.setPixel(x, y, UiDrawHelper.withAlpha(col, alpha));
            }
        }
        return img;
    }

    private static NativeImage generateStylizedDigits(int size, String digits, int glowArgb, int coreArgb) {
        NativeImage img = new NativeImage(size, size, true);
        float aa = 2.2f / (size * 0.5f);
        int count = digits.length();
        float charSpacing = (count == 3) ? 0.56f : 0.62f;
        float charScale = (count == 3) ? 0.25f : 0.30f;
        float startX = -((count - 1) * 0.5f) * charSpacing;

        for (int y = 0; y < size; y++) {
            float ny = ((y + 0.5f) / size) * 2.0f - 1.0f;
            for (int x = 0; x < size; x++) {
                float nx = ((x + 0.5f) / size) * 2.0f - 1.0f;
                float minD = 10.0f;
                for (int i = 0; i < count; i++) {
                    float cx = startX + i * charSpacing;
                    float lx = (nx - cx) / charScale;
                    float ly = ny / (charScale * 1.45f);
                    float d = sdDigit(digits.charAt(i), lx, ly) * charScale;
                    if (d < minD) {
                        minD = d;
                    }
                }

                float stroke = 0.068f;
                float core = smoothstep(stroke + aa, stroke - aa, minD);
                float inner = smoothstep(stroke * 0.50f + aa, stroke * 0.50f - aa, minD);
                float glow = 0.58f * smoothstep(stroke + 0.19f, stroke * 0.7f, minD);
                float alpha = Math.max(core, glow);
                if (alpha <= 0.003f) {
                    continue;
                }
                int col = UiDrawHelper.lerpColor(glowArgb, coreArgb, inner * 0.85f);
                img.setPixel(x, y, UiDrawHelper.withAlpha(col, alpha));
            }
        }
        return img;
    }

    /**
     * Rounded geometric SDF for all 10 digits '0'..'9' in normalized [-1, 1] glyph box.
     */
    private static float sdDigit(char ch, float x, float y) {
        return switch (ch) {
            case '0' -> {
                float py = Math.max(0.0f, Math.abs(y) - 0.36f);
                yield Math.abs((float) Math.hypot(x * 1.15f, py) - 0.58f);
            }
            case '1' -> {
                float stem = distToSegment(x, y, 0.06f, -0.90f, 0.06f, 0.90f);
                float serif = distToSegment(x, y, -0.34f, -0.56f, 0.06f, -0.90f);
                float base = distToSegment(x, y, -0.36f, 0.90f, 0.44f, 0.90f);
                yield Math.min(stem, Math.min(serif, base));
            }
            case '2' -> {
                float top = distToSegment(x, y, -0.46f, -0.64f, -0.15f, -0.90f);
                float top2 = distToSegment(x, y, -0.15f, -0.90f, 0.32f, -0.88f);
                float tr = distToSegment(x, y, 0.32f, -0.88f, 0.50f, -0.45f);
                float diag = distToSegment(x, y, 0.50f, -0.45f, -0.48f, 0.90f);
                float bot = distToSegment(x, y, -0.48f, 0.90f, 0.52f, 0.90f);
                yield Math.min(Math.min(top, top2), Math.min(tr, Math.min(diag, bot)));
            }
            case '3' -> {
                float top = distToSegment(x, y, -0.48f, -0.90f, 0.38f, -0.90f);
                float tr = distToSegment(x, y, 0.38f, -0.90f, 0.50f, -0.32f);
                float midIn = distToSegment(x, y, 0.50f, -0.32f, -0.12f, -0.02f);
                float midOut = distToSegment(x, y, -0.12f, -0.02f, 0.52f, 0.28f);
                float br = distToSegment(x, y, 0.52f, 0.28f, 0.38f, 0.90f);
                float bot = distToSegment(x, y, 0.38f, 0.90f, -0.48f, 0.90f);
                yield Math.min(Math.min(top, tr), Math.min(Math.min(midIn, midOut), Math.min(br, bot)));
            }
            case '4' -> {
                float diag = distToSegment(x, y, 0.26f, -0.90f, -0.52f, 0.24f);
                float bar = distToSegment(x, y, -0.52f, 0.24f, 0.54f, 0.24f);
                float stem = distToSegment(x, y, 0.26f, -0.90f, 0.26f, 0.90f);
                yield Math.min(diag, Math.min(bar, stem));
            }
            case '5' -> {
                float top = distToSegment(x, y, 0.48f, -0.90f, -0.46f, -0.90f);
                float left = distToSegment(x, y, -0.46f, -0.90f, -0.46f, -0.08f);
                float mid = distToSegment(x, y, -0.46f, -0.08f, 0.34f, -0.08f);
                float right = distToSegment(x, y, 0.34f, -0.08f, 0.50f, 0.42f);
                float br = distToSegment(x, y, 0.50f, 0.42f, 0.32f, 0.90f);
                float bot = distToSegment(x, y, 0.32f, 0.90f, -0.48f, 0.90f);
                yield Math.min(Math.min(top, left), Math.min(Math.min(mid, right), Math.min(br, bot)));
            }
            case '6' -> {
                float arch = distToSegment(x, y, 0.38f, -0.90f, -0.34f, -0.56f);
                float spine = distToSegment(x, y, -0.34f, -0.56f, -0.48f, 0.34f);
                float loop = Math.abs((float) Math.hypot(x * 1.05f, (y - 0.36f) * 0.95f) - 0.52f);
                yield Math.min(Math.min(arch, spine), loop);
            }
            case '7' -> {
                float top = distToSegment(x, y, -0.50f, -0.90f, 0.50f, -0.90f);
                float diag = distToSegment(x, y, 0.50f, -0.90f, -0.18f, 0.90f);
                yield Math.min(top, diag);
            }
            case '8' -> {
                float topLoop = Math.abs((float) Math.hypot(x * 1.12f, (y + 0.44f) * 1.05f) - 0.46f);
                float botLoop = Math.abs((float) Math.hypot(x * 1.04f, (y - 0.42f) * 1.00f) - 0.50f);
                yield Math.min(topLoop, botLoop);
            }
            case '9' -> {
                float loop = Math.abs((float) Math.hypot(x * 1.05f, (y + 0.36f) * 0.95f) - 0.52f);
                float spine = distToSegment(x, y, 0.48f, -0.34f, 0.34f, 0.56f);
                float tail = distToSegment(x, y, 0.34f, 0.56f, -0.38f, 0.90f);
                yield Math.min(loop, Math.min(spine, tail));
            }
            default -> 10.0f;
        };
    }

    private static float distToSegment(float px, float py, float ax, float ay, float bx, float by) {
        float abx = bx - ax;
        float aby = by - ay;
        float lenSq = abx * abx + aby * aby;
        if (lenSq < 1e-8f) {
            return (float) Math.hypot(px - ax, py - ay);
        }
        float t = Math.clamp(((px - ax) * abx + (py - ay) * aby) / lenSq, 0.0f, 1.0f);
        float cx = ax + abx * t;
        float cy = ay + aby * t;
        return (float) Math.hypot(px - cx, py - cy);
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (Math.abs(edge1 - edge0) < 1e-6f) {
            return x >= edge1 ? 1.0f : 0.0f;
        }
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }
}
