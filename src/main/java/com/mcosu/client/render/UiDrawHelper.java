package com.mcosu.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2fStack;

/**
 * Minecraft 26.3 GuiGraphicsExtractor utilities: linear-filtered dynamic textures,
 * sub-pixel sprite blitting, alpha-safe text drawing, panels, lines, and progress bars.
 */
public final class UiDrawHelper {
    private UiDrawHelper() {}

    /**
     * DynamicTexture subclass configured with bilinear filtering and clamp-to-edge sampling
     * for smooth, artifact-free anti-aliased osu! sprites.
     */
    public static final class LinearDynamicTexture extends DynamicTexture {
        public LinearDynamicTexture(String label, NativeImage image) {
            super(() -> label, image);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }

    public static int argb(int a, int r, int g, int b) {
        return ((Math.clamp(a, 0, 255) & 0xFF) << 24)
            | ((Math.clamp(r, 0, 255) & 0xFF) << 16)
            | ((Math.clamp(g, 0, 255) & 0xFF) << 8)
            | (Math.clamp(b, 0, 255) & 0xFF);
    }

    public static int withAlpha(int argb, float alpha01) {
        int a = Math.clamp(Math.round(alpha01 * 255.0f), 0, 255);
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    public static int mulAlpha(int argb, float factor) {
        int baseA = (argb >>> 24) & 0xFF;
        int a = Math.clamp(Math.round(baseA * factor), 0, 255);
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    public static int ensureOpaqueAlpha(int argb) {
        return ((argb >>> 24) == 0) ? (argb | 0xFF000000) : argb;
    }

    public static int lerpColor(int argbA, int argbB, float t) {
        float c = Math.clamp(t, 0.0f, 1.0f);
        int aA = (argbA >>> 24) & 0xFF;
        int rA = (argbA >>> 16) & 0xFF;
        int gA = (argbA >>> 8) & 0xFF;
        int bA = argbA & 0xFF;

        int aB = (argbB >>> 24) & 0xFF;
        int rB = (argbB >>> 16) & 0xFF;
        int gB = (argbB >>> 8) & 0xFF;
        int bB = argbB & 0xFF;

        return argb(
            Math.round(aA + (aB - aA) * c),
            Math.round(rA + (rB - rA) * c),
            Math.round(gA + (gB - gA) * c),
            Math.round(bA + (bB - bA) * c)
        );
    }

    public static int brighten(int argb, float factor) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.clamp(Math.round(((argb >>> 16) & 0xFF) * factor), 0, 255);
        int g = Math.clamp(Math.round(((argb >>> 8) & 0xFF) * factor), 0, 255);
        int b = Math.clamp(Math.round((argb & 0xFF) * factor), 0, 255);
        return argb(a, r, g, b);
    }

    public static void drawText(GuiGraphicsExtractor g, Font font, String text, int x, int y, int argb, boolean shadow) {
        if (text == null || text.isEmpty() || ((argb >>> 24) & 0xFF) < 4) {
            return;
        }
        g.text(font, text, x, y, argb, shadow);
    }

    public static void drawText(GuiGraphicsExtractor g, Font font, String text, int x, int y, int argb) {
        drawText(g, font, text, x, y, argb, true);
    }

    public static void drawCenteredText(GuiGraphicsExtractor g, Font font, String text, int centerX, int y, int argb) {
        if (text == null || text.isEmpty() || ((argb >>> 24) & 0xFF) < 4) {
            return;
        }
        int w = font.width(text);
        g.text(font, text, centerX - w / 2, y, argb, true);
    }

    public static void drawRightAlignedText(
        GuiGraphicsExtractor g,
        Font font,
        String text,
        int rightX,
        int y,
        int argb,
        boolean shadow
    ) {
        if (text == null || text.isEmpty() || ((argb >>> 24) & 0xFF) < 4) {
            return;
        }
        int w = font.width(text);
        g.text(font, text, rightX - w, y, argb, shadow);
    }

    public static void drawScaledText(
        GuiGraphicsExtractor g,
        Font font,
        String text,
        float x,
        float y,
        float scale,
        int argb,
        boolean shadow
    ) {
        if (text == null || text.isEmpty() || scale <= 0.05f || ((argb >>> 24) & 0xFF) < 4) {
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(scale, scale);
        g.text(font, text, 0, 0, argb, shadow);
        pose.popMatrix();
    }

    public static void drawScaledRightAlignedText(
        GuiGraphicsExtractor g,
        Font font,
        String text,
        float rightX,
        float y,
        float scale,
        int argb,
        boolean shadow
    ) {
        if (text == null || text.isEmpty() || scale <= 0.05f || ((argb >>> 24) & 0xFF) < 4) {
            return;
        }
        float w = font.width(text) * scale;
        drawScaledText(g, font, text, rightX - w, y, scale, argb, shadow);
    }

    public static void drawScaledCenteredText(
        GuiGraphicsExtractor g,
        Font font,
        String text,
        float centerX,
        float centerY,
        float scale,
        int argb,
        boolean shadow
    ) {
        if (text == null || text.isEmpty() || scale <= 0.05f || ((argb >>> 24) & 0xFF) < 4) {
            return;
        }
        float halfW = font.width(text) * 0.5f;
        float halfH = (font.lineHeight - 1) * 0.5f;
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(centerX, centerY);
        pose.scale(scale, scale);
        pose.translate(-halfW, -halfH);
        g.text(font, text, 0, 0, argb, shadow);
        pose.popMatrix();
    }

    public static String truncate(Font font, String text, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (maxWidth <= 8 || font.width(text) <= maxWidth) {
            return text;
        }
        int ellipsisW = font.width("...");
        if (maxWidth <= ellipsisW) {
            return "...";
        }
        return font.plainSubstrByWidth(text, maxWidth - ellipsisW) + "...";
    }

    /**
     * Sub-pixel accurate centered square sprite blit with ARGB color tint.
     */
    public static void blitCentered(
        GuiGraphicsExtractor g,
        Identifier texture,
        float centerX,
        float centerY,
        float drawSize,
        int texSize,
        int argbTint
    ) {
        blitCentered(g, texture, centerX, centerY, drawSize, drawSize, texSize, argbTint);
    }

    /**
     * Sub-pixel accurate centered sprite blit with independent width/height and ARGB color tint.
     */
    public static void blitCentered(
        GuiGraphicsExtractor g,
        Identifier texture,
        float centerX,
        float centerY,
        float drawWidth,
        float drawHeight,
        int texSize,
        int argbTint
    ) {
        if (texture == null || drawWidth <= 0.25f || drawHeight <= 0.25f || ((argbTint >>> 24) & 0xFF) < 2) {
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(centerX - drawWidth * 0.5f, centerY - drawHeight * 0.5f);
        pose.scale(drawWidth / texSize, drawHeight / texSize);
        g.blit(
            RenderPipelines.GUI_TEXTURED,
            texture,
            0, 0,
            0.0f, 0.0f,
            texSize, texSize,
            texSize, texSize,
            texSize, texSize,
            argbTint
        );
        pose.popMatrix();
    }

    /**
     * Sub-pixel accurate centered + rotated sprite blit (angleRad in radians, screen-space clockwise from +X).
     */
    public static void blitRotatedCentered(
        GuiGraphicsExtractor g,
        Identifier texture,
        float centerX,
        float centerY,
        float drawWidth,
        float drawHeight,
        float angleRad,
        int texSize,
        int argbTint
    ) {
        if (texture == null || drawWidth <= 0.25f || drawHeight <= 0.25f || ((argbTint >>> 24) & 0xFF) < 2) {
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(centerX, centerY);
        pose.rotate(angleRad);
        pose.scale(drawWidth / texSize, drawHeight / texSize);
        pose.translate(-texSize * 0.5f, -texSize * 0.5f);
        g.blit(
            RenderPipelines.GUI_TEXTURED,
            texture,
            0, 0,
            0.0f, 0.0f,
            texSize, texSize,
            texSize, texSize,
            texSize, texSize,
            argbTint
        );
        pose.popMatrix();
    }

    /**
     * Sub-pixel accurate rectangular texture blit (used for cached slider body sprites).
     */
    public static void blitRect(
        GuiGraphicsExtractor g,
        Identifier texture,
        float x,
        float y,
        float drawWidth,
        float drawHeight,
        int texWidth,
        int texHeight,
        int argbTint
    ) {
        if (texture == null || drawWidth <= 0.25f || drawHeight <= 0.25f
            || texWidth <= 0 || texHeight <= 0 || ((argbTint >>> 24) & 0xFF) < 2) {
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(drawWidth / texWidth, drawHeight / texHeight);
        g.blit(
            RenderPipelines.GUI_TEXTURED,
            texture,
            0, 0,
            0.0f, 0.0f,
            texWidth, texHeight,
            texWidth, texHeight,
            texWidth, texHeight,
            argbTint
        );
        pose.popMatrix();
    }

    public static void drawPanel(
        GuiGraphicsExtractor g,
        int x,
        int y,
        int w,
        int h,
        int topArgb,
        int bottomArgb,
        int borderArgb
    ) {
        if (w <= 0 || h <= 0) {
            return;
        }
        g.fillGradient(x, y, x + w, y + h, topArgb, bottomArgb);
        if (((borderArgb >>> 24) & 0xFF) > 0) {
            g.outline(x, y, w, h, borderArgb);
        }
        if (w > 4 && h > 4) {
            g.horizontalLine(x + 1, x + w - 2, y + 1, 0x1AFFFFFF);
        }
    }

    public static void drawAccentCard(
        GuiGraphicsExtractor g,
        int x,
        int y,
        int w,
        int h,
        int topArgb,
        int bottomArgb,
        int borderArgb,
        int accentArgb,
        int accentWidth
    ) {
        drawPanel(g, x, y, w, h, topArgb, bottomArgb, borderArgb);
        if (accentWidth > 0 && h > 2) {
            g.fill(x + 1, y + 1, x + 1 + Math.min(accentWidth, w - 2), y + h - 1, accentArgb);
        }
    }

    public static void drawProgressBar(
        GuiGraphicsExtractor g,
        int x,
        int y,
        int w,
        int h,
        double fill01,
        int bgArgb,
        int fillTopArgb,
        int fillBottomArgb,
        int borderArgb
    ) {
        if (w <= 0 || h <= 0) {
            return;
        }
        g.fill(x, y, x + w, y + h, bgArgb);
        double clamped = Math.clamp(fill01, 0.0, 1.0);
        int fillW = (int) Math.round(w * clamped);
        if (fillW > 0) {
            g.fillGradient(x, y, x + fillW, y + h, fillTopArgb, fillBottomArgb);
            if (h >= 4) {
                g.horizontalLine(x, x + fillW - 1, y, 0x38FFFFFF);
            }
        }
        if (((borderArgb >>> 24) & 0xFF) > 0) {
            g.outline(x, y, w, h, borderArgb);
        }
    }

    public static void drawLine(
        GuiGraphicsExtractor g,
        float x1,
        float y1,
        float x2,
        float y2,
        float thickness,
        int argb
    ) {
        if (((argb >>> 24) & 0xFF) < 2) {
            return;
        }
        float dx = x2 - x1;
        float dy = y2 - y1;
        float len = (float) Math.hypot(dx, dy);
        if (len < 0.5f) {
            return;
        }
        float angle = (float) Math.atan2(dy, dx);
        int lenPx = Math.max(1, Math.round(len));
        int halfT = Math.max(1, Math.round(thickness * 0.5f));
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        pose.translate(x1, y1);
        pose.rotate(angle);
        g.fill(0, -halfT, lenPx, halfT, argb);
        pose.popMatrix();
    }

    public static int drawPill(
        GuiGraphicsExtractor g,
        Font font,
        String label,
        int x,
        int y,
        int padX,
        int height,
        int bgArgb,
        int borderArgb,
        int textArgb
    ) {
        int textW = font.width(label);
        int w = textW + padX * 2;
        g.fill(x, y, x + w, y + height, bgArgb);
        if (((borderArgb >>> 24) & 0xFF) > 0) {
            g.outline(x, y, w, height, borderArgb);
        }
        int textY = y + (height - font.lineHeight) / 2 + 1;
        drawText(g, font, label, x + padX, textY, textArgb, true);
        return w;
    }

    public static boolean hitTest(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < (x + w) && my >= y && my < (y + h);
    }
}
