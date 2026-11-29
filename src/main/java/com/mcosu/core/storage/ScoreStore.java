package com.mcosu.core.storage;

import com.mcosu.core.model.Grade;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.model.ScoreRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Persisted personal-best score store and top-5 local leaderboard per beatmap
 * ({@code <gameDir>/mcosu_scores.json}).
 * Pure Java zero-dep JSON serialization with atomic writes, full legacy backward compatibility,
 * and corruption resilience.
 */
public final class ScoreStore {
    public static final int MAX_LEADERBOARD_ENTRIES = 5;
    private static final String DEFAULT_PLAYER_NAME = "Player";

    public record LeaderboardEntry(
        String playerName,
        long score,
        double accuracy,
        int maxCombo,
        Grade grade,
        String modsCode,
        int count300,
        int count100,
        int count50,
        int countMiss,
        long achievedAtEpochMs
    ) {
        public LeaderboardEntry {
            playerName = (playerName == null || playerName.isBlank()) ? DEFAULT_PLAYER_NAME : playerName.trim();
            accuracy = Math.clamp(Double.isFinite(accuracy) ? accuracy : 0.0, 0.0, 1.0);
            maxCombo = Math.max(0, maxCombo);
            grade = grade == null ? Grade.D : grade;
            modsCode = modsCode == null ? "" : modsCode;
            count300 = Math.max(0, count300);
            count100 = Math.max(0, count100);
            count50 = Math.max(0, count50);
            countMiss = Math.max(0, countMiss);
        }

        public static LeaderboardEntry fromResult(PlayResult result, String playerName) {
            return new LeaderboardEntry(
                playerName,
                result.score(),
                result.accuracy(),
                result.maxCombo(),
                result.grade(),
                result.mods() == null ? "" : result.mods().shortCode(),
                result.count300(),
                result.count100(),
                result.count50(),
                result.countMiss(),
                result.timestampEpochMs()
            );
        }
    }

    private static final Comparator<LeaderboardEntry> ENTRY_ORDER = Comparator
        .comparingLong(LeaderboardEntry::score).reversed()
        .thenComparing(Comparator.comparingDouble(LeaderboardEntry::accuracy).reversed())
        .thenComparing(Comparator.comparingLong(LeaderboardEntry::achievedAtEpochMs).reversed());

    private final Path storeFile;
    private final Map<String, ScoreRecord> bestByBeatmap = new LinkedHashMap<>();
    private final Map<String, List<LeaderboardEntry>> leaderboardsByBeatmap = new LinkedHashMap<>();

    public ScoreStore(Path storeFile) {
        this.storeFile = storeFile;
    }

    public synchronized void load() {
        bestByBeatmap.clear();
        leaderboardsByBeatmap.clear();
        if (storeFile == null || !Files.isRegularFile(storeFile)) {
            return;
        }
        try {
            String json = Files.readString(storeFile, StandardCharsets.UTF_8);
            parseScoresArray(json);
            parseLeaderboardEntriesArray(json);
            backfillMissingLeaderboards();
        } catch (IOException | RuntimeException ignored) {
            // Graceful fallback to empty store if corrupted
        }
    }

    public synchronized void save() {
        if (storeFile == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"scores\": [\n");
        int i = 0;
        int n = bestByBeatmap.size();
        for (ScoreRecord r : bestByBeatmap.values()) {
            sb.append("    {\n");
            sb.append("      \"beatmapId\": \"").append(OsuConfig.escapeJson(r.beatmapId())).append("\",\n");
            sb.append("      \"bestScore\": ").append(r.bestScore()).append(",\n");
            sb.append(String.format(Locale.ROOT, "      \"bestAccuracy\": %.6f,\n", r.bestAccuracy()));
            sb.append("      \"bestCombo\": ").append(r.bestCombo()).append(",\n");
            sb.append("      \"bestGrade\": \"").append(r.bestGrade().name()).append("\",\n");
            sb.append("      \"modsCode\": \"").append(OsuConfig.escapeJson(r.modsCode() == null ? "" : r.modsCode())).append("\",\n");
            sb.append("      \"achievedAtEpochMs\": ").append(r.achievedAtEpochMs()).append("\n");
            sb.append("    }").append(++i < n ? ",\n" : "\n");
        }
        sb.append("  ],\n  \"leaderboardEntries\": [\n");

        List<TaggedEntry> allEntries = new ArrayList<>();
        for (Map.Entry<String, List<LeaderboardEntry>> mapEntry : leaderboardsByBeatmap.entrySet()) {
            for (LeaderboardEntry le : mapEntry.getValue()) {
                allEntries.add(new TaggedEntry(mapEntry.getKey(), le));
            }
        }
        for (int idx = 0; idx < allEntries.size(); idx++) {
            TaggedEntry te = allEntries.get(idx);
            LeaderboardEntry e = te.entry;
            sb.append("    {\n");
            sb.append("      \"beatmapId\": \"").append(OsuConfig.escapeJson(te.beatmapId)).append("\",\n");
            sb.append("      \"playerName\": \"").append(OsuConfig.escapeJson(e.playerName())).append("\",\n");
            sb.append("      \"score\": ").append(e.score()).append(",\n");
            sb.append(String.format(Locale.ROOT, "      \"accuracy\": %.6f,\n", e.accuracy()));
            sb.append("      \"maxCombo\": ").append(e.maxCombo()).append(",\n");
            sb.append("      \"grade\": \"").append(e.grade().name()).append("\",\n");
            sb.append("      \"modsCode\": \"").append(OsuConfig.escapeJson(e.modsCode())).append("\",\n");
            sb.append("      \"count300\": ").append(e.count300()).append(",\n");
            sb.append("      \"count100\": ").append(e.count100()).append(",\n");
            sb.append("      \"count50\": ").append(e.count50()).append(",\n");
            sb.append("      \"countMiss\": ").append(e.countMiss()).append(",\n");
            sb.append("      \"achievedAtEpochMs\": ").append(e.achievedAtEpochMs()).append("\n");
            sb.append("    }").append(idx + 1 < allEntries.size() ? ",\n" : "\n");
        }
        sb.append("  ]\n}\n");
        OsuConfig.writeAtomic(storeFile, sb.toString());
    }

    public synchronized Optional<ScoreRecord> getBest(String beatmapId) {
        if (beatmapId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(bestByBeatmap.get(beatmapId));
    }

    /**
     * Returns up to 5 local leaderboard entries for the given beatmap, sorted descending by score.
     */
    public synchronized List<LeaderboardEntry> getLeaderboard(String beatmapId) {
        if (beatmapId == null) {
            return List.of();
        }
        List<LeaderboardEntry> list = leaderboardsByBeatmap.get(beatmapId);
        return list == null ? List.of() : List.copyOf(list);
    }

    public synchronized Map<String, ScoreRecord> allRecords() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(bestByBeatmap));
    }

    /**
     * Records a completed play result using the default player name ("Player").
     *
     * @return true if a new #1 personal best was recorded
     */
    public synchronized boolean recordResult(PlayResult result) {
        return recordResult(result, DEFAULT_PLAYER_NAME);
    }

    /**
     * Records a completed play result into the top-5 local leaderboard and personal-best map.
     * Ignores failed plays and unranked mods (such as AUTO).
     *
     * @return true if a new #1 personal best was recorded
     */
    public synchronized boolean recordResult(PlayResult result, String playerName) {
        if (result == null || !result.passed() || result.beatmapId() == null || result.beatmapId().isBlank()) {
            return false;
        }
        if (result.mods() != null && result.mods().isUnranked()) {
            return false;
        }

        String id = result.beatmapId();
        ScoreRecord existing = bestByBeatmap.get(id);
        boolean isNewPb = existing == null
            || result.score() > existing.bestScore()
            || (result.score() == existing.bestScore() && result.accuracy() > existing.bestAccuracy());

        LeaderboardEntry candidate = LeaderboardEntry.fromResult(result, playerName);
        List<LeaderboardEntry> board = leaderboardsByBeatmap.computeIfAbsent(id, k -> new ArrayList<>());
        List<LeaderboardEntry> before = List.copyOf(board);
        board.add(candidate);
        board.sort(ENTRY_ORDER);
        if (board.size() > MAX_LEADERBOARD_ENTRIES) {
            board.subList(MAX_LEADERBOARD_ENTRIES, board.size()).clear();
        }
        boolean boardChanged = !board.equals(before);

        if (isNewPb) {
            bestByBeatmap.put(id, ScoreRecord.fromResult(result));
        }
        if (isNewPb || boardChanged) {
            save();
        }
        return isNewPb;
    }

    // --- Minimal zero-dependency JSON parser for scores & leaderboardEntries arrays ---

    private void parseScoresArray(String json) {
        String arraySlice = extractNamedArray(json, "scores");
        if (arraySlice == null) {
            // Fallback for minimal/legacy files containing a single array
            int arrStart = json.indexOf('[');
            int arrEnd = json.lastIndexOf(']');
            if (arrStart >= 0 && arrEnd > arrStart) {
                arraySlice = json.substring(arrStart + 1, arrEnd);
            } else {
                return;
            }
        }
        for (String objBody : extractObjects(arraySlice)) {
            ScoreRecord rec = parseScoreRecordObject(objBody);
            if (rec != null && rec.beatmapId() != null && !rec.beatmapId().isEmpty()) {
                bestByBeatmap.put(rec.beatmapId(), rec);
            }
        }
    }

    private void parseLeaderboardEntriesArray(String json) {
        String arraySlice = extractNamedArray(json, "leaderboardEntries");
        if (arraySlice == null) {
            return;
        }
        for (String objBody : extractObjects(arraySlice)) {
            TaggedEntry te = parseLeaderboardEntryObject(objBody);
            if (te != null && te.beatmapId != null && !te.beatmapId.isEmpty()) {
                leaderboardsByBeatmap.computeIfAbsent(te.beatmapId, k -> new ArrayList<>()).add(te.entry);
            }
        }
        for (List<LeaderboardEntry> board : leaderboardsByBeatmap.values()) {
            board.sort(ENTRY_ORDER);
            if (board.size() > MAX_LEADERBOARD_ENTRIES) {
                board.subList(MAX_LEADERBOARD_ENTRIES, board.size()).clear();
            }
        }
    }

    private void backfillMissingLeaderboards() {
        for (ScoreRecord rec : bestByBeatmap.values()) {
            List<LeaderboardEntry> board = leaderboardsByBeatmap.get(rec.beatmapId());
            if (board == null || board.isEmpty()) {
                List<LeaderboardEntry> seeded = new ArrayList<>();
                seeded.add(new LeaderboardEntry(
                    DEFAULT_PLAYER_NAME,
                    rec.bestScore(),
                    rec.bestAccuracy(),
                    rec.bestCombo(),
                    rec.bestGrade(),
                    rec.modsCode(),
                    0, 0, 0, 0,
                    rec.achievedAtEpochMs()
                ));
                leaderboardsByBeatmap.put(rec.beatmapId(), seeded);
            }
        }
    }

    private ScoreRecord parseScoreRecordObject(String body) {
        Map<String, String> fields = parseFlatObjectFields(body);
        String beatmapId = fields.get("beatmapId");
        if (beatmapId == null) {
            return null;
        }
        return new ScoreRecord(
            beatmapId,
            parseLong(fields.get("bestScore"), 0L),
            Math.clamp(parseDouble(fields.get("bestAccuracy"), 0.0), 0.0, 1.0),
            Math.max(0, parseInt(fields.get("bestCombo"), 0)),
            parseGrade(fields.get("bestGrade")),
            fields.getOrDefault("modsCode", ""),
            parseLong(fields.get("achievedAtEpochMs"), 0L)
        );
    }

    private TaggedEntry parseLeaderboardEntryObject(String body) {
        Map<String, String> fields = parseFlatObjectFields(body);
        String beatmapId = fields.get("beatmapId");
        if (beatmapId == null) {
            return null;
        }
        LeaderboardEntry entry = new LeaderboardEntry(
            fields.getOrDefault("playerName", DEFAULT_PLAYER_NAME),
            parseLong(fields.get("score"), 0L),
            parseDouble(fields.get("accuracy"), 0.0),
            parseInt(fields.get("maxCombo"), 0),
            parseGrade(fields.get("grade")),
            fields.getOrDefault("modsCode", ""),
            parseInt(fields.get("count300"), 0),
            parseInt(fields.get("count100"), 0),
            parseInt(fields.get("count50"), 0),
            parseInt(fields.get("countMiss"), 0),
            parseLong(fields.get("achievedAtEpochMs"), 0L)
        );
        return new TaggedEntry(beatmapId, entry);
    }

    private static String extractNamedArray(String json, String fieldName) {
        String needle = "\"" + fieldName + "\"";
        int idx = 0;
        while (idx < json.length()) {
            int found = json.indexOf(needle, idx);
            if (found < 0) {
                return null;
            }
            int colon = json.indexOf(':', found + needle.length());
            if (colon < 0) {
                return null;
            }
            int bracket = skipWhitespace(json, colon + 1);
            if (bracket < json.length() && json.charAt(bracket) == '[') {
                int close = findMatchingDelimiter(json, bracket, json.length(), '[', ']');
                if (close > bracket) {
                    return json.substring(bracket + 1, close);
                }
                return null;
            }
            idx = found + needle.length();
        }
        return null;
    }

    private static List<String> extractObjects(String arrayContent) {
        List<String> objects = new ArrayList<>();
        int pos = 0;
        int len = arrayContent.length();
        while (pos < len) {
            int objStart = findNextUnquoted(arrayContent, '{', pos, len);
            if (objStart < 0) {
                break;
            }
            int objEnd = findMatchingDelimiter(arrayContent, objStart, len, '{', '}');
            if (objEnd < 0) {
                break;
            }
            objects.add(arrayContent.substring(objStart + 1, objEnd));
            pos = objEnd + 1;
        }
        return objects;
    }

    private static Map<String, String> parseFlatObjectFields(String body) {
        Map<String, String> map = new LinkedHashMap<>();
        int i = 0;
        int len = body.length();
        while (i < len) {
            int keyQuoteStart = findNextUnquoted(body, '"', i, len);
            if (keyQuoteStart < 0) break;
            String key = readJsonString(body, keyQuoteStart);
            int afterKey = skipJsonString(body, keyQuoteStart);
            int colon = body.indexOf(':', afterKey);
            if (colon < 0) break;

            int valStart = skipWhitespace(body, colon + 1);
            if (valStart >= len) break;

            String val;
            int nextPos;
            if (body.charAt(valStart) == '"') {
                val = readJsonString(body, valStart);
                nextPos = skipJsonString(body, valStart);
            } else {
                int end = valStart;
                while (end < len && body.charAt(end) != ',' && body.charAt(end) != '}' && !Character.isWhitespace(body.charAt(end))) {
                    end++;
                }
                val = body.substring(valStart, end);
                nextPos = end;
            }
            map.put(key, val);
            i = nextPos;
        }
        return map;
    }

    private static long parseLong(String s, long fallback) {
        if (s == null) return fallback;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int parseInt(String s, int fallback) {
        if (s == null) return fallback;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parseDouble(String s, double fallback) {
        if (s == null) return fallback;
        try {
            double v = Double.parseDouble(s);
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Grade parseGrade(String name) {
        if (name == null) return Grade.D;
        try {
            return Grade.valueOf(name);
        } catch (IllegalArgumentException e) {
            return Grade.D;
        }
    }

    private static int skipWhitespace(String s, int idx) {
        while (idx < s.length() && Character.isWhitespace(s.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static int findNextUnquoted(String s, char ch, int from, int end) {
        boolean inQuotes = false;
        for (int i = from; i < end; i++) {
            char c = s.charAt(i);
            if (c == '\\' && inQuotes) {
                i++;
                continue;
            }
            if (c == '"') {
                if (!inQuotes && ch == '"') {
                    return i;
                }
                inQuotes = !inQuotes;
            } else if (!inQuotes && c == ch) {
                return i;
            }
        }
        return -1;
    }

    private static int findMatchingDelimiter(String s, int openIdx, int end, char openCh, char closeCh) {
        boolean inQuotes = false;
        int depth = 0;
        for (int i = openIdx; i < end; i++) {
            char c = s.charAt(i);
            if (c == '\\' && inQuotes) {
                i++;
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
            } else if (!inQuotes) {
                if (c == openCh) depth++;
                else if (c == closeCh) {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        return -1;
    }

    private static String readJsonString(String s, int quoteIdx) {
        StringBuilder out = new StringBuilder();
        for (int i = quoteIdx + 1; i < s.length(); i++) {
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
            } else if (c == '"') {
                break;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static int skipJsonString(String s, int quoteIdx) {
        for (int i = quoteIdx + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                return i + 1;
            }
        }
        return s.length();
    }

    private record TaggedEntry(String beatmapId, LeaderboardEntry entry) {}
}
