package com.mcosu.core.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java JSON configuration persisted at {@code <gameDir>/config/mcosu.json}.
 * Zero external dependencies; atomic file write with graceful fallback to defaults.
 */
public final class OsuConfig {
    public static final String DEFAULT_SKIN = "builtin:neon";
    public static final String DEFAULT_SORT_MODE = "DIFFICULTY";

    public float masterVolume = 0.8f;
    public float musicVolume = 0.7f;
    public float effectsVolume = 0.85f;
    public double audioOffsetMs = 0.0;
    public float backgroundDim = 0.75f;
    public boolean disableMouseButtons = false;
    public int k1Scancode = 29; // SDL_SCANCODE_Z
    public int k2Scancode = 27; // SDL_SCANCODE_X
    public String selectedSkin = DEFAULT_SKIN;
    public boolean showHitErrorBar = true;
    public boolean showKeyOverlay = true;
    public boolean showPlayfieldBorder = false;
    public boolean enableVideoBackgrounds = true;
    public String beatmapSortMode = DEFAULT_SORT_MODE;
    public boolean beatmapSortAscending = true;

    private static final Pattern NUM_FIELD = Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern BOOL_FIELD = Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:\\s*(true|false)");
    private static final Pattern STR_FIELD = Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    public static OsuConfig load(Path configFile) {
        OsuConfig cfg = new OsuConfig();
        if (configFile == null || !Files.isRegularFile(configFile)) {
            return cfg;
        }
        try {
            String json = Files.readString(configFile, StandardCharsets.UTF_8);
            Matcher num = NUM_FIELD.matcher(json);
            while (num.find()) {
                String key = num.group(1);
                String val = num.group(2);
                try {
                    switch (key) {
                        case "masterVolume" -> cfg.masterVolume = clampFloat(Float.parseFloat(val), 0.0f, 1.0f);
                        case "musicVolume" -> cfg.musicVolume = clampFloat(Float.parseFloat(val), 0.0f, 1.0f);
                        case "effectsVolume" -> cfg.effectsVolume = clampFloat(Float.parseFloat(val), 0.0f, 1.0f);
                        case "audioOffsetMs" -> cfg.audioOffsetMs = Math.clamp(Double.parseDouble(val), -300.0, 300.0);
                        case "backgroundDim" -> cfg.backgroundDim = clampFloat(Float.parseFloat(val), 0.0f, 1.0f);
                        case "k1Scancode" -> cfg.k1Scancode = Integer.parseInt(val);
                        case "k2Scancode" -> cfg.k2Scancode = Integer.parseInt(val);
                        default -> { /* ignore unknown keys */ }
                    }
                } catch (NumberFormatException ignored) {
                    // Keep default for malformed field
                }
            }
            Matcher bool = BOOL_FIELD.matcher(json);
            while (bool.find()) {
                String key = bool.group(1);
                boolean val = Boolean.parseBoolean(bool.group(2));
                switch (key) {
                    case "disableMouseButtons" -> cfg.disableMouseButtons = val;
                    case "showHitErrorBar" -> cfg.showHitErrorBar = val;
                    case "showKeyOverlay" -> cfg.showKeyOverlay = val;
                    case "showPlayfieldBorder" -> cfg.showPlayfieldBorder = val;
                    case "enableVideoBackgrounds" -> cfg.enableVideoBackgrounds = val;
                    case "beatmapSortAscending" -> cfg.beatmapSortAscending = val;
                    default -> { /* ignore unknown keys */ }
                }
            }
            Matcher str = STR_FIELD.matcher(json);
            while (str.find()) {
                String key = str.group(1);
                String unescaped = unescapeJson(str.group(2));
                if (!unescaped.isBlank()) {
                    switch (key) {
                        case "selectedSkin" -> cfg.selectedSkin = unescaped;
                        case "beatmapSortMode" -> cfg.beatmapSortMode = unescaped;
                        default -> { /* ignore unknown keys */ }
                    }
                }
            }
        } catch (IOException ignored) {
            // Fall back cleanly to defaults
        }
        return cfg;
    }

    public void save(Path configFile) {
        if (configFile == null) {
            return;
        }
        clampValues();
        String json = String.format(
            Locale.ROOT,
            """
            {
              "masterVolume": %.4f,
              "musicVolume": %.4f,
              "effectsVolume": %.4f,
              "audioOffsetMs": %.2f,
              "backgroundDim": %.4f,
              "disableMouseButtons": %s,
              "k1Scancode": %d,
              "k2Scancode": %d,
              "selectedSkin": "%s",
              "showHitErrorBar": %s,
              "showKeyOverlay": %s,
              "showPlayfieldBorder": %s,
              "enableVideoBackgrounds": %s,
              "beatmapSortMode": "%s",
              "beatmapSortAscending": %s
            }
            """,
            masterVolume,
            musicVolume,
            effectsVolume,
            audioOffsetMs,
            backgroundDim,
            disableMouseButtons,
            k1Scancode,
            k2Scancode,
            escapeJson(selectedSkin),
            showHitErrorBar,
            showKeyOverlay,
            showPlayfieldBorder,
            enableVideoBackgrounds,
            escapeJson(beatmapSortMode),
            beatmapSortAscending
        );
        writeAtomic(configFile, json);
    }

    private void clampValues() {
        masterVolume = clampFloat(masterVolume, 0.0f, 1.0f);
        musicVolume = clampFloat(musicVolume, 0.0f, 1.0f);
        effectsVolume = clampFloat(effectsVolume, 0.0f, 1.0f);
        audioOffsetMs = Math.clamp(Double.isFinite(audioOffsetMs) ? audioOffsetMs : 0.0, -300.0, 300.0);
        backgroundDim = clampFloat(backgroundDim, 0.0f, 1.0f);
        if (selectedSkin == null || selectedSkin.isBlank()) {
            selectedSkin = DEFAULT_SKIN;
        }
        if (beatmapSortMode == null || beatmapSortMode.isBlank()) {
            beatmapSortMode = DEFAULT_SORT_MODE;
        }
    }

    private static float clampFloat(float v, float min, float max) {
        if (!Float.isFinite(v)) {
            return min;
        }
        return Math.max(min, Math.min(max, v));
    }

    static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    static String unescapeJson(String s) {
        if (s == null || s.indexOf('\\') < 0) {
            return s == null ? "" : s;
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                switch (next) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (i + 4 < s.length()) {
                            String hex = s.substring(i + 1, i + 5);
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException ignored) {
                                out.append(next);
                            }
                        }
                    }
                    default -> out.append(next);
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    static void writeAtomic(Path targetFile, String content) {
        try {
            Path parent = targetFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = targetFile.resolveSibling(targetFile.getFileName().toString() + ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // Never crash gameplay on disk I/O errors
        }
    }
}
