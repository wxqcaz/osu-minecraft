package com.mcosu.client.render;

import com.mcosu.McOsuMod;
import com.mcosu.core.engine.RenderState;
import com.mcosu.core.model.Vec2;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * LRU cache (max 16 textures) that rasterizes each visible slider's exact 2D polyline SDF
 * once into a tight bounding-box linear-filtered DynamicTexture.
 * Honors skin SliderBorder & SliderTrackOverride colors and guards against non-finite or
 * pathological imported beatmap coordinates to prevent OOM/crashes.
 */
public final class SliderSpriteCache implements AutoCloseable {
    private static final int MAX_CACHED_SLIDERS = 16;
    private static final int MAX_TEX_DIM = 448;
    private static final double MAX_SLIDER_EXTENT_OSU = 2048.0;
    private static final AtomicLong NEXT_ID = new AtomicLong(1);

    public record CachedSlider(
        Identifier textureId,
        int texWidth,
        int texHeight,
        double osuMinX,
        double osuMinY,
        double osuWidth,
        double osuHeight
    ) {}

    private record CacheKey(
        int objectIndex,
        int bodyRgb,
        int borderRgb,
        boolean hasTrackOverride,
        int radiusBucket,
        int scaleBucket
    ) {}

    private final LinkedHashMap<CacheKey, CachedSlider> cache;

    public SliderSpriteCache() {
        this.cache = new LinkedHashMap<>(MAX_CACHED_SLIDERS + 2, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<CacheKey, CachedSlider> eldest) {
                if (size() > MAX_CACHED_SLIDERS) {
                    releaseTexture(eldest.getValue().textureId());
                    return true;
                }
                return false;
            }
        };
    }

    public CachedSlider getOrCreate(
        RenderState.VisibleSlider slider,
        int resolvedComboColorArgb,
        int sliderBorderArgb,
        Optional<Integer> sliderTrackOverride,
        double circleRadiusOsu,
        PlayfieldTransform transform
    ) {
        boolean hasOverride = sliderTrackOverride != null && sliderTrackOverride.isPresent();
        int bodyRgb = (hasOverride ? sliderTrackOverride.get() : resolvedComboColorArgb) & 0x00FFFFFF;
        int borderRgb = sliderBorderArgb & 0x00FFFFFF;
        double safeRadius = (Double.isFinite(circleRadiusOsu) && circleRadiusOsu > 1.0)
            ? Math.clamp(circleRadiusOsu, 6.0, 120.0)
            : 32.0;
        double safeScale = (transform != null && Double.isFinite(transform.scale()) && transform.scale() > 0.05)
            ? transform.scale()
            : 1.0;

        int radiusBucket = (int) Math.round(safeRadius * 4.0);
        int scaleBucket = (int) Math.round(safeScale * 12.0);
        CacheKey key = new CacheKey(slider.objectIndex(), bodyRgb, borderRgb, hasOverride, radiusBucket, scaleBucket);

        CachedSlider existing = cache.get(key);
        if (existing != null) {
            return existing;
        }

        CachedSlider created = rasterizeSlider(slider, bodyRgb, borderRgb, hasOverride, safeRadius, safeScale);
        cache.put(key, created);
        return created;
    }

    public void clear() {
        for (CachedSlider entry : cache.values()) {
            releaseTexture(entry.textureId());
        }
        cache.clear();
    }

    @Override
    public void close() {
        clear();
    }

    private static CachedSlider rasterizeSlider(
        RenderState.VisibleSlider slider,
        int bodyRgb,
        int borderRgb,
        boolean hasTrackOverride,
        double circleRadiusOsu,
        double transformScale
    ) {
        List<Vec2> rawPoints = (slider.path() != null && !slider.path().sampledPoints().isEmpty())
            ? slider.path().sampledPoints()
            : List.of(
                sanitizePoint(slider.startPos(), Vec2.PLAYFIELD_CENTER),
                sanitizePoint(slider.endPos(), Vec2.PLAYFIELD_CENTER)
            );

        List<Vec2> sanitized = new ArrayList<>(rawPoints.size());
        for (Vec2 p : rawPoints) {
            if (p != null && Double.isFinite(p.x()) && Double.isFinite(p.y())) {
                double cx = Math.clamp(p.x(), -512.0, Vec2.PLAYFIELD_WIDTH + 512.0);
                double cy = Math.clamp(p.y(), -512.0, Vec2.PLAYFIELD_HEIGHT + 512.0);
                sanitized.add(new Vec2(cx, cy));
            }
        }
        if (sanitized.isEmpty()) {
            Vec2 fallback = sanitizePoint(slider.startPos(), Vec2.PLAYFIELD_CENTER);
            sanitized.add(fallback);
            sanitized.add(fallback);
        } else if (sanitized.size() == 1) {
            sanitized.add(sanitized.get(0));
        }

        List<Vec2> pts = decimatePolyline(sanitized);

        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (Vec2 p : pts) {
            if (p.x() < minX) minX = p.x();
            if (p.y() < minY) minY = p.y();
            if (p.x() > maxX) maxX = p.x();
            if (p.y() > maxY) maxY = p.y();
        }

        double radius = Math.clamp(circleRadiusOsu, 6.0, 120.0);
        double pad = radius * 1.22;
        minX -= pad;
        minY -= pad;
        maxX += pad;
        maxY += pad;

        // Guard against pathological extreme extents
        double osuW = Math.clamp(maxX - minX, 1.0, MAX_SLIDER_EXTENT_OSU);
        double osuH = Math.clamp(maxY - minY, 1.0, MAX_SLIDER_EXTENT_OSU);

        double targetPixelsPerOsu = Math.clamp(transformScale * 1.65, 0.85, 2.0);
        double rawW = osuW * targetPixelsPerOsu;
        double rawH = osuH * targetPixelsPerOsu;
        double clampFactor = Math.min(1.0, MAX_TEX_DIM / Math.max(1.0, Math.max(rawW, rawH)));

        int texW = Math.clamp((int) Math.ceil(rawW * clampFactor), 8, MAX_TEX_DIM);
        int texH = Math.clamp((int) Math.ceil(rawH * clampFactor), 8, MAX_TEX_DIM);

        int segCount = Math.max(1, pts.size() - 1);
        double[] ax = new double[segCount];
        double[] ay = new double[segCount];
        double[] abx = new double[segCount];
        double[] aby = new double[segCount];
        double[] invLenSq = new double[segCount];
        double[] sMinX = new double[segCount];
        double[] sMaxX = new double[segCount];
        double[] sMinY = new double[segCount];
        double[] sMaxY = new double[segCount];

        for (int i = 0; i < segCount; i++) {
            Vec2 a = pts.get(i);
            Vec2 b = pts.get(i + 1);
            ax[i] = a.x();
            ay[i] = a.y();
            abx[i] = b.x() - a.x();
            aby[i] = b.y() - a.y();
            double lenSq = abx[i] * abx[i] + aby[i] * aby[i];
            invLenSq[i] = lenSq > 1e-8 ? (1.0 / lenSq) : 0.0;
            sMinX[i] = Math.min(a.x(), b.x());
            sMaxX[i] = Math.max(a.x(), b.x());
            sMinY[i] = Math.min(a.y(), b.y());
            sMaxY[i] = Math.max(a.y(), b.y());
        }

        float bodyR = ((bodyRgb >>> 16) & 0xFF) / 255.0f;
        float bodyG = ((bodyRgb >>> 8) & 0xFF) / 255.0f;
        float bodyB = (bodyRgb & 0xFF) / 255.0f;

        float borderR = ((borderRgb >>> 16) & 0xFF) / 255.0f;
        float borderG = ((borderRgb >>> 8) & 0xFF) / 255.0f;
        float borderB = (borderRgb & 0xFF) / 255.0f;

        double maxDist = radius * 1.16;
        double maxDistSq = maxDist * maxDist;
        double invRadius = 1.0 / radius;
        double pxStepX = osuW / texW;
        double pxStepY = osuH / texH;
        float aa = (float) Math.max(0.018, Math.max(pxStepX, pxStepY) * invRadius * 1.35);

        NativeImage image = new NativeImage(texW, texH, true);

        for (int py = 0; py < texH; py++) {
            double oy = minY + (py + 0.5) * pxStepY;
            for (int px = 0; px < texW; px++) {
                double ox = minX + (px + 0.5) * pxStepX;

                double bestSq = maxDistSq;
                double cutoff = maxDist;

                for (int i = 0; i < segCount; i++) {
                    if (ox < sMinX[i] - cutoff || ox > sMaxX[i] + cutoff
                        || oy < sMinY[i] - cutoff || oy > sMaxY[i] + cutoff) {
                        continue;
                    }
                    double vx = ox - ax[i];
                    double vy = oy - ay[i];
                    double dSq;
                    if (invLenSq[i] == 0.0) {
                        dSq = vx * vx + vy * vy;
                    } else {
                        double t = (vx * abx[i] + vy * aby[i]) * invLenSq[i];
                        if (t <= 0.0) {
                            dSq = vx * vx + vy * vy;
                        } else if (t >= 1.0) {
                            double ex = vx - abx[i];
                            double ey = vy - aby[i];
                            dSq = ex * ex + ey * ey;
                        } else {
                            double ex = vx - abx[i] * t;
                            double ey = vy - aby[i] * t;
                            dSq = ex * ex + ey * ey;
                        }
                    }
                    if (dSq < bestSq) {
                        bestSq = dSq;
                        cutoff = Math.sqrt(dSq);
                    }
                }

                if (bestSq >= maxDistSq) {
                    continue;
                }

                float d = (float) (Math.sqrt(bestSq) * invRadius);
                int pixelArgb = shadeSliderPixel(d, aa, bodyR, bodyG, bodyB, borderR, borderG, borderB, hasTrackOverride);
                if (((pixelArgb >>> 24) & 0xFF) > 0) {
                    image.setPixel(px, py, pixelArgb);
                }
            }
        }

        Identifier id = Identifier.fromNamespaceAndPath(
            McOsuMod.MOD_ID,
            "dynamic/slider_" + NEXT_ID.getAndIncrement()
        );
        TextureManager tm = Minecraft.getInstance().getTextureManager();
        tm.register(id, new UiDrawHelper.LinearDynamicTexture(id.toString(), image));

        return new CachedSlider(id, texW, texH, minX, minY, osuW, osuH);
    }

    private static int shadeSliderPixel(
        float d,
        float aa,
        float bodyBaseR,
        float bodyBaseG,
        float bodyBaseB,
        float borderR,
        float borderG,
        float borderB,
        boolean hasTrackOverride
    ) {
        float shadowA = 0.0f;
        if (d > 0.94f) {
            shadowA = 0.42f * (1.0f - smoothstep(0.95f, 1.15f, d));
        }

        float borderOuter = smoothstep(0.985f + aa, 0.985f - aa, d);
        float borderInner = smoothstep(0.840f - aa, 0.840f + aa, d);
        float borderMask = borderOuter * borderInner;

        float bodyMask = smoothstep(0.850f + aa, 0.850f - aa, d);
        float bodyFactor = 0.0f;
        float bodyR = 0.0f;
        float bodyG = 0.0f;
        float bodyB = 0.0f;
        if (bodyMask > 0.001f) {
            float radial = Math.min(1.0f, d / 0.85f);
            float centerHighlight = 1.0f - radial * radial;
            if (hasTrackOverride) {
                // Honor explicit skin SliderTrackOverride (often dark sleek track in pro skins)
                float shade = 0.82f + 0.24f * centerHighlight;
                bodyR = Math.min(1.0f, bodyBaseR * shade + 0.03f * centerHighlight);
                bodyG = Math.min(1.0f, bodyBaseG * shade + 0.03f * centerHighlight);
                bodyB = Math.min(1.0f, bodyBaseB * shade + 0.03f * centerHighlight);
                bodyFactor = bodyMask * 0.78f;
            } else {
                float shade = 0.34f + 0.42f * centerHighlight;
                float spec = 0.14f * centerHighlight * centerHighlight;
                bodyR = Math.min(1.0f, bodyBaseR * shade + spec);
                bodyG = Math.min(1.0f, bodyBaseG * shade + spec);
                bodyB = Math.min(1.0f, bodyBaseB * shade + spec);
                bodyFactor = bodyMask * (0.72f + 0.10f * centerHighlight);
            }
        }

        float r = 0.02f;
        float g = 0.02f;
        float b = 0.04f;
        float a = shadowA;

        if (bodyFactor > 0.001f) {
            float outA = bodyFactor + a * (1.0f - bodyFactor);
            if (outA > 1e-4f) {
                r = (bodyR * bodyFactor + r * a * (1.0f - bodyFactor)) / outA;
                g = (bodyG * bodyFactor + g * a * (1.0f - bodyFactor)) / outA;
                b = (bodyB * bodyFactor + b * a * (1.0f - bodyFactor)) / outA;
            }
            a = outA;
        }

        float borderA = borderMask * 0.94f;
        if (borderA > 0.001f) {
            float outA = borderA + a * (1.0f - borderA);
            if (outA > 1e-4f) {
                r = (borderR * borderA + r * a * (1.0f - borderA)) / outA;
                g = (borderG * borderA + g * a * (1.0f - borderA)) / outA;
                b = (borderB * borderA + b * a * (1.0f - borderA)) / outA;
            }
            a = outA;
        }

        if (a <= 0.003f) {
            return 0;
        }
        return UiDrawHelper.argb(
            Math.round(a * 255.0f),
            Math.round(r * 255.0f),
            Math.round(g * 255.0f),
            Math.round(b * 255.0f)
        );
    }

    private static Vec2 sanitizePoint(Vec2 p, Vec2 fallback) {
        if (p == null || !Double.isFinite(p.x()) || !Double.isFinite(p.y())) {
            return fallback;
        }
        return new Vec2(
            Math.clamp(p.x(), -512.0, Vec2.PLAYFIELD_WIDTH + 512.0),
            Math.clamp(p.y(), -512.0, Vec2.PLAYFIELD_HEIGHT + 512.0)
        );
    }

    private static List<Vec2> decimatePolyline(List<Vec2> raw) {
        if (raw.size() <= 48) {
            return raw;
        }
        List<Vec2> out = new ArrayList<>(Math.min(raw.size(), 96));
        Vec2 last = raw.get(0);
        out.add(last);
        double minStepSq = 4.0;
        for (int i = 1; i < raw.size() - 1; i++) {
            Vec2 cur = raw.get(i);
            if (cur.distSq(last) >= minStepSq) {
                out.add(cur);
                last = cur;
            }
        }
        out.add(raw.get(raw.size() - 1));
        return out;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (Math.abs(edge1 - edge0) < 1e-6f) {
            return x >= edge1 ? 1.0f : 0.0f;
        }
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static void releaseTexture(Identifier id) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null && id != null) {
            try {
                mc.getTextureManager().release(id);
            } catch (Exception ignored) {
            }
        }
    }
}
