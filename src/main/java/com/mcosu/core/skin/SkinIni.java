package com.mcosu.core.skin;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Pure-Java parser and immutable data model for osu! {@code skin.ini} files.
 * Tolerates UTF-8 BOM, UTF-16 BOM, legacy non-UTF-8 encodings, CRLF/LF, and {@code //} comments.
 */
public record SkinIni(
    String name,
    String author,
    String version,
    boolean sliderBallFlip,
    boolean cursorRotate,
    boolean cursorExpand,
    boolean cursorCentre,
    boolean allowSliderBallTint,
    boolean hitCircleOverlayAboveNumber,
    List<Integer> comboColors,
    Optional<Integer> sliderBorder,
    Optional<Integer> sliderTrackOverride,
    Optional<Integer> sliderBall,
    Optional<Integer> inputOverlayText,
    String hitCirclePrefix,
    int hitCircleOverlap,
    String scorePrefix,
    int scoreOverlap,
    String comboPrefix,
    int comboOverlap,
    Optional<Integer> songSelectActiveText,
    Optional<Integer> songSelectInactiveText
) {
    private static final SkinIni DEFAULTS = new SkinIni(
        "",
        "",
        "latest",
        true,
        true,
        true,
        true,
        false,
        true,
        List.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        "default",
        -2,
        "score",
        0,
        "score",
        0,
        Optional.empty(),
        Optional.empty()
    );

    public SkinIni {
        name = name == null ? "" : name;
        author = author == null ? "" : author;
        version = (version == null || version.isBlank()) ? "latest" : version;
        comboColors = comboColors == null ? List.of() : comboColors.stream().map(c -> c | 0xFF000000).toList();
        sliderBorder = sliderBorder == null ? Optional.empty() : sliderBorder.map(c -> c | 0xFF000000);
        sliderTrackOverride = sliderTrackOverride == null ? Optional.empty() : sliderTrackOverride.map(c -> c | 0xFF000000);
        sliderBall = sliderBall == null ? Optional.empty() : sliderBall.map(c -> c | 0xFF000000);
        inputOverlayText = inputOverlayText == null ? Optional.empty() : inputOverlayText.map(c -> c | 0xFF000000);
        hitCirclePrefix = (hitCirclePrefix == null || hitCirclePrefix.isBlank()) ? "default" : hitCirclePrefix;
        scorePrefix = (scorePrefix == null || scorePrefix.isBlank()) ? "score" : scorePrefix;
        comboPrefix = (comboPrefix == null || comboPrefix.isBlank()) ? "score" : comboPrefix;
        songSelectActiveText = songSelectActiveText == null ? Optional.empty() : songSelectActiveText.map(c -> c | 0xFF000000);
        songSelectInactiveText = songSelectInactiveText == null ? Optional.empty() : songSelectInactiveText.map(c -> c | 0xFF000000);
    }

    /**
     * Backward-compatible 20-argument constructor without Song Select text colors.
     */
    public SkinIni(
        String name,
        String author,
        String version,
        boolean sliderBallFlip,
        boolean cursorRotate,
        boolean cursorExpand,
        boolean cursorCentre,
        boolean allowSliderBallTint,
        boolean hitCircleOverlayAboveNumber,
        List<Integer> comboColors,
        Optional<Integer> sliderBorder,
        Optional<Integer> sliderTrackOverride,
        Optional<Integer> sliderBall,
        Optional<Integer> inputOverlayText,
        String hitCirclePrefix,
        int hitCircleOverlap,
        String scorePrefix,
        int scoreOverlap,
        String comboPrefix,
        int comboOverlap
    ) {
        this(
            name, author, version, sliderBallFlip, cursorRotate, cursorExpand, cursorCentre,
            allowSliderBallTint, hitCircleOverlayAboveNumber, comboColors, sliderBorder,
            sliderTrackOverride, sliderBall, inputOverlayText, hitCirclePrefix, hitCircleOverlap,
            scorePrefix, scoreOverlap, comboPrefix, comboOverlap,
            Optional.empty(), Optional.empty()
        );
    }

    public static SkinIni defaults() {
        return DEFAULTS;
    }

    public static SkinIni parse(Path skinIniPath) throws IOException {
        byte[] bytes = Files.readAllBytes(skinIniPath);
        return parse(decodeTextLenient(bytes));
    }

    public static SkinIni parse(String content) {
        if (content == null || content.isBlank()) {
            return DEFAULTS;
        }

        String name = "";
        String author = "";
        String version = "latest";
        boolean sliderBallFlip = true;
        boolean cursorRotate = true;
        boolean cursorExpand = true;
        boolean cursorCentre = true;
        boolean allowSliderBallTint = false;
        boolean hitCircleOverlayAboveNumber = true;

        TreeMap<Integer, Integer> comboMap = new TreeMap<>();
        Optional<Integer> sliderBorder = Optional.empty();
        Optional<Integer> sliderTrackOverride = Optional.empty();
        Optional<Integer> sliderBall = Optional.empty();
        Optional<Integer> inputOverlayText = Optional.empty();
        Optional<Integer> songSelectActiveText = Optional.empty();
        Optional<Integer> songSelectInactiveText = Optional.empty();

        String hitCirclePrefix = "default";
        int hitCircleOverlap = -2;
        String scorePrefix = "score";
        int scoreOverlap = 0;
        String comboPrefix = "score";
        int comboOverlap = 0;

        String[] rawLines = content.split("\\r?\\n|\\r");
        String section = "";

        for (int i = 0; i < rawLines.length; i++) {
            String line = rawLines[i];
            if (i == 0 && !line.isEmpty() && line.charAt(0) == '\uFEFF') {
                line = line.substring(1);
            }
            line = line.trim();
            if (line.isEmpty() || line.startsWith("//") || line.startsWith(";")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                continue;
            }

            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String rawVal = line.substring(colon + 1).trim();
            String val = stripInlineComment(rawVal);

            switch (section) {
                case "general" -> {
                    switch (key) {
                        case "name" -> name = val;
                        case "author" -> author = val;
                        case "version" -> {
                            if (!val.isEmpty()) {
                                version = val;
                            }
                        }
                        case "sliderballflip" -> sliderBallFlip = parseBool(val, sliderBallFlip);
                        case "cursorrotate" -> cursorRotate = parseBool(val, cursorRotate);
                        case "cursorexpand" -> cursorExpand = parseBool(val, cursorExpand);
                        case "cursorcentre", "cursorcenter" -> cursorCentre = parseBool(val, cursorCentre);
                        case "allowsliderballtint" -> allowSliderBallTint = parseBool(val, allowSliderBallTint);
                        case "hitcircleoverlayabovenumber", "hitcircleoverlayabovenumer" ->
                            hitCircleOverlayAboveNumber = parseBool(val, hitCircleOverlayAboveNumber);
                        default -> {}
                    }
                }
                case "colours", "colors" -> {
                    if (key.startsWith("combo")) {
                        int idx = parseIntLenient(key.substring("combo".length()).trim(), -1);
                        if (idx >= 1 && idx <= 8) {
                            parseRgb(val).ifPresent(argb -> comboMap.put(idx, argb));
                        }
                    } else {
                        switch (key) {
                            case "sliderborder" -> sliderBorder = parseRgb(val);
                            case "slidertrackoverride" -> sliderTrackOverride = parseRgb(val);
                            case "sliderball" -> sliderBall = parseRgb(val);
                            case "inputoverlaytext" -> inputOverlayText = parseRgb(val);
                            case "songselectactivetext" -> songSelectActiveText = parseRgb(val);
                            case "songselectinactivetext" -> songSelectInactiveText = parseRgb(val);
                            default -> {}
                        }
                    }
                }
                case "fonts" -> {
                    switch (key) {
                        case "hitcircleprefix" -> {
                            if (!val.isEmpty()) {
                                hitCirclePrefix = val;
                            }
                        }
                        case "hitcircleoverlap" -> hitCircleOverlap = parseIntLenient(val, hitCircleOverlap);
                        case "scoreprefix" -> {
                            if (!val.isEmpty()) {
                                scorePrefix = val;
                            }
                        }
                        case "scoreoverlap" -> scoreOverlap = parseIntLenient(val, scoreOverlap);
                        case "comboprefix" -> {
                            if (!val.isEmpty()) {
                                comboPrefix = val;
                            }
                        }
                        case "combooverlap" -> comboOverlap = parseIntLenient(val, comboOverlap);
                        default -> {}
                    }
                }
                default -> {}
            }
        }

        return new SkinIni(
            name,
            author,
            version,
            sliderBallFlip,
            cursorRotate,
            cursorExpand,
            cursorCentre,
            allowSliderBallTint,
            hitCircleOverlayAboveNumber,
            List.copyOf(comboMap.values()),
            sliderBorder,
            sliderTrackOverride,
            sliderBall,
            inputOverlayText,
            hitCirclePrefix,
            hitCircleOverlap,
            scorePrefix,
            scoreOverlap,
            comboPrefix,
            comboOverlap,
            songSelectActiveText,
            songSelectInactiveText
        );
    }

    private static String stripInlineComment(String val) {
        int idx = val.indexOf("//");
        while (idx >= 0) {
            // Preserve URLs like https://...
            if (idx == 0 || val.charAt(idx - 1) != ':') {
                return val.substring(0, idx).trim();
            }
            idx = val.indexOf("//", idx + 2);
        }
        return val.trim();
    }

    private static boolean parseBool(String val, boolean fallback) {
        if (val == null || val.isEmpty()) {
            return fallback;
        }
        String lower = val.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("1") || lower.equals("true") || lower.equals("yes")) {
            return true;
        }
        if (lower.equals("0") || lower.equals("false") || lower.equals("no")) {
            return false;
        }
        int parsed = parseIntLenient(lower, fallback ? 1 : 0);
        return parsed != 0;
    }

    private static Optional<Integer> parseRgb(String val) {
        if (val == null || val.isEmpty()) {
            return Optional.empty();
        }
        String[] parts = val.split(",");
        if (parts.length < 3) {
            return Optional.empty();
        }
        Integer r = parseColorComponent(parts[0]);
        Integer g = parseColorComponent(parts[1]);
        Integer b = parseColorComponent(parts[2]);
        if (r == null || g == null || b == null) {
            return Optional.empty();
        }
        return Optional.of(0xFF000000 | (r << 16) | (g << 8) | b);
    }

    private static Integer parseColorComponent(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            double d = Double.parseDouble(token.trim());
            if (!Double.isFinite(d)) {
                return null;
            }
            return Math.clamp((int) Math.round(d), 0, 255);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int parseIntLenient(String val, int fallback) {
        if (val == null || val.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            try {
                double d = Double.parseDouble(val.trim());
                return Double.isFinite(d) ? (int) Math.round(d) : fallback;
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }
    }

    static String decodeTextLenient(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        if (bytes.length >= 2) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            if (b0 == 0xFF && b1 == 0xFE) {
                return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
            }
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }
}
