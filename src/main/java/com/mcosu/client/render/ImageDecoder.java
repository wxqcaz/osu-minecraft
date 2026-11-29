package com.mcosu.client.render;

import com.mojang.blaze3d.platform.NativeImage;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Safe JDK ImageIO image decoder supporting both PNG and JPG/JPEG assets (unlike vanilla MC's
 * NativeImage.read which rejects JPEGs). Includes blank-image detection, tight alpha-bounds
 * cropping, and largest-dense-cluster cropping for osu! stable megacanvas skin elements.
 */
public final class ImageDecoder {
    private static final long MAX_IMAGE_FILE_BYTES = 24L * 1024L * 1024L;
    private static final int BLANK_ALPHA_THRESHOLD = 20;
    private static final int BLANK_MIN_OPAQUE_PIXELS = 5;
    private static final int CROP_ALPHA_THRESHOLD = 16;
    private static final int CLUSTER_ALPHA_THRESHOLD = 24;
    private static final int CLUSTER_MAX_GAP_PX = 16;

    public enum CropMode {
        NONE,
        ALPHA_BOUNDS,
        LARGEST_CLUSTER
    }

    public record DecodedPixels(
        int[] argbPixels,
        int width,
        int height,
        int rawWidth,
        int rawHeight,
        boolean blank
    ) {
        public DecodedPixels(int[] argbPixels, int width, int height, int rawWidth, int rawHeight) {
            this(argbPixels, width, height, rawWidth, rawHeight, false);
        }
    }

    private ImageDecoder() {}

    /**
     * Returns true if {@code img} has fewer than 5 pixels with alpha &gt;= 20
     * (catches 1x1 transparent dummy PNGs and blank fade-in animation frames).
     */
    public static boolean isEffectivelyBlank(BufferedImage img) {
        if (img == null) {
            return true;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        if (w <= 0 || h <= 0) {
            return true;
        }
        if (w <= 2 && h <= 2) {
            // Check every pixel directly; 1x1 or 2x2 dummy files have at most 4 pixels total
            int opaque = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (((img.getRGB(x, y) >>> 24) & 0xFF) >= BLANK_ALPHA_THRESHOLD) {
                        opaque++;
                    }
                }
            }
            return opaque < BLANK_MIN_OPAQUE_PIXELS;
        }

        int[] row = new int[w];
        int opaque = 0;
        for (int y = 0; y < h; y++) {
            img.getRGB(0, y, w, 1, row, 0, w);
            for (int x = 0; x < w; x++) {
                if (((row[x] >>> 24) & 0xFF) >= BLANK_ALPHA_THRESHOLD) {
                    opaque++;
                    if (opaque >= BLANK_MIN_OPAQUE_PIXELS) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Trims transparent margins around the opaque bounding box with 2px padding.
     * Returns {@code null} if the image is effectively blank.
     */
    public static BufferedImage cropAlphaBounds(BufferedImage img) {
        return cropAlphaBounds(img, 2);
    }

    public static BufferedImage cropAlphaBounds(BufferedImage img, int padding) {
        if (isEffectivelyBlank(img)) {
            return null;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        int minX = w, minY = h, maxX = -1, maxY = -1;
        int[] row = new int[w];

        for (int y = 0; y < h; y++) {
            img.getRGB(0, y, w, 1, row, 0, w);
            for (int x = 0; x < w; x++) {
                if (((row[x] >>> 24) & 0xFF) >= CROP_ALPHA_THRESHOLD) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return null;
        }
        int pad = Math.max(0, padding);
        int x0 = Math.max(0, minX - pad);
        int y0 = Math.max(0, minY - pad);
        int x1 = Math.min(w - 1, maxX + pad);
        int y1 = Math.min(h - 1, maxY + pad);
        return img.getSubimage(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    }

    /**
     * Splits opaque regions separated by &gt;16px transparent horizontal/vertical gaps and returns
     * a tightly cropped subimage of the largest dense opaque cluster.
     * Cleanly isolates emblems like WhiteCat's circular ranking-C while discarding stray accents.
     */
    public static BufferedImage cropLargestDenseCluster(BufferedImage img) {
        if (isEffectivelyBlank(img)) {
            return null;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        int[] pixels = new int[w * h];
        img.getRGB(0, 0, w, h, pixels, 0, w);

        boolean[] colActive = new boolean[w];
        for (int y = 0; y < h; y++) {
            int rowOff = y * w;
            for (int x = 0; x < w; x++) {
                if (((pixels[rowOff + x] >>> 24) & 0xFF) >= CLUSTER_ALPHA_THRESHOLD) {
                    colActive[x] = true;
                }
            }
        }

        List<int[]> xRuns = findRuns(colActive, CLUSTER_MAX_GAP_PX);
        if (xRuns.isEmpty()) {
            return cropAlphaBounds(img, 2);
        }

        int bestCount = -1;
        int bestX0 = 0, bestY0 = 0, bestX1 = w - 1, bestY1 = h - 1;

        for (int[] xr : xRuns) {
            boolean[] rowActive = new boolean[h];
            for (int y = 0; y < h; y++) {
                int rowOff = y * w;
                for (int x = xr[0]; x <= xr[1]; x++) {
                    if (((pixels[rowOff + x] >>> 24) & 0xFF) >= CLUSTER_ALPHA_THRESHOLD) {
                        rowActive[y] = true;
                        break;
                    }
                }
            }
            List<int[]> yRuns = findRuns(rowActive, CLUSTER_MAX_GAP_PX);
            for (int[] yr : yRuns) {
                int count = 0;
                int minX = xr[1], maxX = xr[0], minY = yr[1], maxY = yr[0];
                for (int y = yr[0]; y <= yr[1]; y++) {
                    int rowOff = y * w;
                    for (int x = xr[0]; x <= xr[1]; x++) {
                        if (((pixels[rowOff + x] >>> 24) & 0xFF) >= CLUSTER_ALPHA_THRESHOLD) {
                            count++;
                            if (x < minX) minX = x;
                            if (x > maxX) maxX = x;
                            if (y < minY) minY = y;
                            if (y > maxY) maxY = y;
                        }
                    }
                }
                if (count > bestCount && maxX >= minX && maxY >= minY) {
                    bestCount = count;
                    bestX0 = minX;
                    bestY0 = minY;
                    bestX1 = maxX;
                    bestY1 = maxY;
                }
            }
        }

        if (bestCount <= 0) {
            return cropAlphaBounds(img, 2);
        }
        int pad = 4;
        int x0 = Math.max(0, bestX0 - pad);
        int y0 = Math.max(0, bestY0 - pad);
        int x1 = Math.min(w - 1, bestX1 + pad);
        int y1 = Math.min(h - 1, bestY1 + pad);
        return img.getSubimage(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    }

    private static List<int[]> findRuns(boolean[] active, int maxGap) {
        List<int[]> runs = new ArrayList<>();
        int n = active.length;
        int start = -1;
        int lastTrue = -1;
        for (int i = 0; i < n; i++) {
            if (active[i]) {
                if (start < 0) {
                    start = i;
                }
                lastTrue = i;
            } else if (start >= 0 && (i - lastTrue) > maxGap) {
                runs.add(new int[]{start, lastTrue});
                start = -1;
                lastTrue = -1;
            }
        }
        if (start >= 0 && lastTrue >= start) {
            runs.add(new int[]{start, lastTrue});
        }
        return runs;
    }

    public static DecodedPixels decodePixels(byte[] bytes, int maxWidth, int maxHeight) {
        return decodePixels(bytes, maxWidth, maxHeight, CropMode.NONE);
    }

    public static DecodedPixels decodePixels(byte[] bytes, int maxWidth, int maxHeight, CropMode cropMode) {
        if (bytes == null || bytes.length == 0 || maxWidth <= 0 || maxHeight <= 0) {
            return null;
        }
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(bytes));
            if (src == null) {
                return null;
            }
            int origW = src.getWidth();
            int origH = src.getHeight();
            if (origW <= 0 || origH <= 0) {
                return null;
            }

            if (isEffectivelyBlank(src)) {
                return new DecodedPixels(new int[0], 0, 0, origW, origH, true);
            }

            BufferedImage working = switch (cropMode != null ? cropMode : CropMode.NONE) {
                case ALPHA_BOUNDS -> cropAlphaBounds(src, 2);
                case LARGEST_CLUSTER -> cropLargestDenseCluster(src);
                case NONE -> src;
            };
            if (working == null) {
                return new DecodedPixels(new int[0], 0, 0, origW, origH, true);
            }

            int rawW = working.getWidth();
            int rawH = working.getHeight();
            double scale = Math.min(1.0, Math.min((double) maxWidth / rawW, (double) maxHeight / rawH));
            int dstW = Math.max(1, (int) Math.round(rawW * scale));
            int dstH = Math.max(1, (int) Math.round(rawH * scale));

            BufferedImage argb;
            if (dstW == rawW && dstH == rawH && working.getType() == BufferedImage.TYPE_INT_ARGB) {
                argb = working;
            } else {
                argb = new BufferedImage(dstW, dstH, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g2 = argb.createGraphics();
                try {
                    g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                    g2.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
                    g2.drawImage(working, 0, 0, dstW, dstH, null);
                } finally {
                    g2.dispose();
                }
            }

            int[] pixels = new int[dstW * dstH];
            argb.getRGB(0, 0, dstW, dstH, pixels, 0, dstW);
            return new DecodedPixels(pixels, dstW, dstH, rawW, rawH, false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static DecodedPixels decodePixels(Path path, int maxWidth, int maxHeight) {
        return decodePixels(path, maxWidth, maxHeight, CropMode.NONE);
    }

    public static DecodedPixels decodePixels(Path path, int maxWidth, int maxHeight, CropMode cropMode) {
        if (path == null) {
            return null;
        }
        try {
            if (!Files.isRegularFile(path)) {
                return null;
            }
            long size = Files.size(path);
            if (size <= 0L || size > MAX_IMAGE_FILE_BYTES) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(path);
            return decodePixels(bytes, maxWidth, maxHeight, cropMode);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static NativeImage toNativeImage(DecodedPixels decoded) {
        if (decoded == null || decoded.blank() || decoded.width() <= 0 || decoded.height() <= 0) {
            return null;
        }
        try {
            NativeImage image = new NativeImage(decoded.width(), decoded.height(), true);
            int[] px = decoded.argbPixels();
            int w = decoded.width();
            int h = decoded.height();
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    image.setPixel(x, y, px[row + x]);
                }
            }
            return image;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static NativeImage decodeToNativeImage(byte[] bytes, int maxWidth, int maxHeight) {
        return toNativeImage(decodePixels(bytes, maxWidth, maxHeight, CropMode.NONE));
    }

    public static NativeImage decodePathToNativeImage(Path path, int maxWidth, int maxHeight) {
        return toNativeImage(decodePixels(path, maxWidth, maxHeight, CropMode.NONE));
    }
}
