package com.mcosu.client.render;

import com.mcosu.core.model.Vec2;

/**
 * Maps osu!standard 512x384 (4:3) playfield coordinates into any Minecraft GUI viewport
 * with exact aspect ratio preservation and safe HUD margins.
 */
public final class PlayfieldTransform {
    private final int screenWidth;
    private final int screenHeight;
    private final double scale;
    private final double offsetX;
    private final double offsetY;
    private final double playfieldWidth;
    private final double playfieldHeight;

    private PlayfieldTransform(
        int screenWidth,
        int screenHeight,
        double scale,
        double offsetX,
        double offsetY
    ) {
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        this.scale = scale;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.playfieldWidth = Vec2.PLAYFIELD_WIDTH * scale;
        this.playfieldHeight = Vec2.PLAYFIELD_HEIGHT * scale;
    }

    public static PlayfieldTransform create(int screenWidth, int screenHeight) {
        int sw = Math.max(1, screenWidth);
        int sh = Math.max(1, screenHeight);

        double topClearance = Math.max(40.0, sh * 0.145);
        double bottomClearance = Math.max(22.0, sh * 0.085);
        double sideClearance = Math.max(16.0, sw * 0.11);

        double availW = Math.max(120.0, sw - sideClearance * 2.0);
        double availH = Math.max(90.0, sh - topClearance - bottomClearance);
        double scale = Math.max(0.20, Math.min(availW / Vec2.PLAYFIELD_WIDTH, availH / Vec2.PLAYFIELD_HEIGHT));

        double pfW = Vec2.PLAYFIELD_WIDTH * scale;
        double pfH = Vec2.PLAYFIELD_HEIGHT * scale;
        double ox = (sw - pfW) * 0.5;
        double oy = topClearance + (availH - pfH) * 0.5;

        return new PlayfieldTransform(sw, sh, scale, ox, oy);
    }

    public float osuToScreenX(double osuX) {
        return (float) (offsetX + osuX * scale);
    }

    public float osuToScreenY(double osuY) {
        return (float) (offsetY + osuY * scale);
    }

    public Vec2 screenToOsu(double screenX, double screenY) {
        return new Vec2((screenX - offsetX) / scale, (screenY - offsetY) / scale);
    }

    public float osuRadiusToScreen(double osuRadius) {
        return (float) (osuRadius * scale);
    }

    public double scale() {
        return scale;
    }

    public double offsetX() {
        return offsetX;
    }

    public double offsetY() {
        return offsetY;
    }

    public double playfieldWidth() {
        return playfieldWidth;
    }

    public double playfieldHeight() {
        return playfieldHeight;
    }

    public int screenWidth() {
        return screenWidth;
    }

    public int screenHeight() {
        return screenHeight;
    }

    public int frameLeft() {
        return (int) Math.floor(offsetX);
    }

    public int frameTop() {
        return (int) Math.floor(offsetY);
    }

    public int frameRight() {
        return (int) Math.ceil(offsetX + playfieldWidth);
    }

    public int frameBottom() {
        return (int) Math.ceil(offsetY + playfieldHeight);
    }
}
