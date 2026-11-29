package com.mcosu.core.parser;

import com.mcosu.audio.api.BuiltinMapSource;
import com.mcosu.audio.api.BuiltinTrackProvider;
import com.mcosu.core.model.AudioSourceRef;
import com.mcosu.core.model.Beatmap;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.Grade;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Manages discovery, beatmapset grouping, caching, importing, background/video loading,
 * and full loading of built-in and user beatmaps from {@code .osz} archives, subdirectories,
 * and loose {@code .osu} files.
 */
public final class BeatmapLibrary {
    private static final Logger LOGGER = Logger.getLogger(BeatmapLibrary.class.getName());
    private static final long MAX_OSU_BYTES = 20L * 1024L * 1024L;
    private static final int MAX_BACKGROUND_BYTES = 16 * 1024 * 1024;
    private static final long MAX_VIDEO_BYTES = 250L * 1024L * 1024L;
    private static final String VIDEO_CACHE_DIR_NAME = ".video_cache";
    private static final String DELETED_BUILTINS_FILE_NAME = ".deleted_builtins.txt";
    private static final int VIDEO_CACHE_MAX_FILES = 5;
    private static final long VIDEO_CACHE_MAX_TOTAL_BYTES = 500L * 1024L * 1024L;
    private static final int MAX_SCAN_DEPTH = 4;
    private static final Set<String> IMPORTABLE_LOOSE_EXTENSIONS = Set.of(
        ".osu", ".mp3", ".ogg", ".wav", ".jpg", ".jpeg", ".png",
        ".mp4", ".avi", ".flv", ".mkv", ".webm", ".mov", ".wmv"
    );

    /**
     * Resolved on-disk video file paired with its beatmap {@code [Events]} offset in milliseconds.
     */
    public record VideoAsset(Path file, int offsetMs) {}

    private static final Comparator<BeatmapSummary> BUILTIN_ORDER = Comparator
        .comparingDouble(BeatmapSummary::starRating)
        .thenComparing(s -> s.metadata().displayTitle().toLowerCase(Locale.ROOT))
        .thenComparing(s -> s.metadata().displayVersion().toLowerCase(Locale.ROOT))
        .thenComparing(BeatmapSummary::id);

    private static final Comparator<BeatmapSummary> USER_ORDER = Comparator
        .comparing((BeatmapSummary s) -> s.metadata().displayTitle().toLowerCase(Locale.ROOT))
        .thenComparingDouble(BeatmapSummary::starRating)
        .thenComparing(s -> s.metadata().displayVersion().toLowerCase(Locale.ROOT))
        .thenComparing(BeatmapSummary::id);

    private static final Comparator<BeatmapSummary> SET_DIFF_ORDER = Comparator
        .comparingDouble(BeatmapSummary::starRating)
        .thenComparingInt(BeatmapSummary::objectCount)
        .thenComparing(s -> s.metadata().displayVersion().toLowerCase(Locale.ROOT))
        .thenComparing(BeatmapSummary::id);

    private static final Comparator<BeatmapSetGroup> BUILTIN_SET_ORDER = Comparator
        .comparingDouble(BeatmapSetGroup::minStars)
        .thenComparing(g -> g.title().toLowerCase(Locale.ROOT))
        .thenComparing(BeatmapSetGroup::setId);

    private static final Comparator<BeatmapSetGroup> USER_SET_ORDER = Comparator
        .comparing((BeatmapSetGroup g) -> g.title().toLowerCase(Locale.ROOT))
        .thenComparing(g -> g.artist().toLowerCase(Locale.ROOT))
        .thenComparingDouble(BeatmapSetGroup::minStars)
        .thenComparing(BeatmapSetGroup::setId);

    private final Path beatmapsDir;
    private final BuiltinTrackProvider builtins;
    private final Object videoCacheLock = new Object();
    private final Set<String> deletedBuiltinIds = new LinkedHashSet<>();

    private volatile List<BeatmapSummary> summaries = List.of();
    private volatile List<BeatmapSetGroup> groupedSummaries = List.of();
    private volatile Map<String, BuiltinMapSource> builtinSources = Map.of();
    private volatile Map<String, String> backgroundFilenamesById = Map.of();

    public BeatmapLibrary(Path beatmapsDir, BuiltinTrackProvider builtins) {
        this.beatmapsDir = Objects.requireNonNull(beatmapsDir, "beatmapsDir").toAbsolutePath().normalize();
        this.builtins = builtins;
    }

    /**
     * Ensures {@code beatmapsDir} exists and reloads all built-in beatmaps plus all
     * osu!standard beatmaps found in {@code .osz} archives and loose {@code .osu} files.
     * Malformed user files or archives are logged and skipped cleanly.
     */
    public synchronized void reload() {
        try {
            Files.createDirectories(beatmapsDir);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Failed to create beatmaps directory: " + beatmapsDir, e);
        }

        List<BeatmapSummary> builtinList = new ArrayList<>();
        Map<String, BuiltinMapSource> builtinMap = new HashMap<>();
        Map<String, String> bgMap = new HashMap<>();

        loadDeletedBuiltinIds();

        if (builtins != null) {
            try {
                List<BuiltinMapSource> sources = builtins.getBuiltinMapSources();
                if (sources != null) {
                    for (BuiltinMapSource src : sources) {
                        if (src == null || src.osuContent() == null) {
                            continue;
                        }
                        if (src.id() != null && deletedBuiltinIds.contains(src.id())) {
                            continue;
                        }
                        try {
                            AudioSourceRef audioRef = new AudioSourceRef.BuiltinRef(src.trackId());
                            Optional<BeatmapSummary> parsed = OsuBeatmapParser.parseStandardSummary(
                                src.osuContent(),
                                src.id(),
                                ignored -> audioRef,
                                null,
                                null,
                                true
                            );
                            if (parsed.isPresent()) {
                                BeatmapSummary summary = parsed.get();
                                builtinList.add(summary);
                                builtinMap.put(summary.id(), src);
                            }
                        } catch (Exception e) {
                            LOGGER.log(Level.WARNING, "Failed to parse built-in beatmap " + src.id(), e);
                        }
                    }
                }
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Failed to enumerate built-in beatmaps", e);
            }
        }

        List<BeatmapSummary> userList = new ArrayList<>();
        if (Files.isDirectory(beatmapsDir)) {
            scanUserBeatmaps(userList, bgMap);
        }

        builtinList.sort(BUILTIN_ORDER);
        userList.sort(USER_ORDER);

        List<BeatmapSummary> combined = new ArrayList<>(builtinList.size() + userList.size());
        combined.addAll(builtinList);
        combined.addAll(userList);

        List<BeatmapSetGroup> groups = buildBeatmapSetGroups(builtinList, userList);

        this.builtinSources = Map.copyOf(builtinMap);
        this.backgroundFilenamesById = Map.copyOf(bgMap);
        this.summaries = List.copyOf(combined);
        this.groupedSummaries = List.copyOf(groups);
    }

    public List<BeatmapSummary> listAll() {
        return summaries;
    }

    /**
     * Returns beatmaps grouped into collapsible osu! beatmapsets:
     * built-in sets first (ascending {@code minStars}), then user-imported sets alphabetically by title.
     * Difficulties within each set are sorted ascending by star rating, object count, then version.
     */
    public List<BeatmapSetGroup> listGrouped() {
        return groupedSummaries;
    }

    /**
     * Returns all beatmapsets (built-in and user) sorted by the requested {@link BeatmapSortMode}
     * and direction. For {@link BeatmapSortMode#RANK_ACHIEVED}, sets are ordered by the best
     * {@link Grade} achieved on any difficulty in the set ({@code SS..F} ascending or {@code F..SS}
     * descending), with unplayed sets always grouped cleanly at the bottom.
     */
    public List<BeatmapSetGroup> listGrouped(
        BeatmapSortMode sortMode,
        boolean ascending,
        Function<String, Optional<Grade>> bestGradeLookup
    ) {
        List<BeatmapSetGroup> snapshot = groupedSummaries;
        if (snapshot.size() <= 1) {
            return snapshot;
        }
        BeatmapSortMode mode = sortMode == null ? BeatmapSortMode.DIFFICULTY : sortMode;
        Function<String, Optional<Grade>> lookup = bestGradeLookup == null ? ignored -> Optional.empty() : bestGradeLookup;

        List<BeatmapSetGroup> sorted = new ArrayList<>(snapshot);

        if (mode == BeatmapSortMode.RANK_ACHIEVED) {
            Map<String, Integer> rankBySet = new HashMap<>(sorted.size() * 2);
            for (BeatmapSetGroup g : sorted) {
                rankBySet.put(g.setId(), computeBestGradeRank(g, lookup));
            }
            Comparator<BeatmapSetGroup> cmp = (a, b) -> {
                int rankA = rankBySet.getOrDefault(a.setId(), 7);
                int rankB = rankBySet.getOrDefault(b.setId(), 7);
                boolean unplayedA = rankA >= 7;
                boolean unplayedB = rankB >= 7;
                if (unplayedA != unplayedB) {
                    return unplayedA ? 1 : -1;
                }
                int r = Integer.compare(rankA, rankB);
                if (!ascending) {
                    r = -r;
                }
                if (r != 0) {
                    return r;
                }
                return compareTieBreakTitleArtistId(a, b);
            };
            sorted.sort(cmp);
            return List.copyOf(sorted);
        }

        Comparator<BeatmapSetGroup> primary = switch (mode) {
            case TITLE -> Comparator
                .comparing((BeatmapSetGroup g) -> g.title().toLowerCase(Locale.ROOT))
                .thenComparing(g -> g.artist().toLowerCase(Locale.ROOT))
                .thenComparingDouble(BeatmapSetGroup::minStars);
            case ARTIST -> Comparator
                .comparing((BeatmapSetGroup g) -> g.artist().toLowerCase(Locale.ROOT))
                .thenComparing(g -> g.title().toLowerCase(Locale.ROOT));
            case CREATOR -> Comparator
                .comparing((BeatmapSetGroup g) -> g.creator().toLowerCase(Locale.ROOT))
                .thenComparing(g -> g.title().toLowerCase(Locale.ROOT));
            case DIFFICULTY -> Comparator
                .comparingDouble(BeatmapSetGroup::minStars)
                .thenComparingDouble(BeatmapSetGroup::maxStars);
            case BPM -> Comparator
                .comparingDouble(BeatmapSetGroup::maxBpm)
                .thenComparingDouble(BeatmapSetGroup::minBpm);
            case LENGTH -> Comparator.comparingLong(BeatmapSetGroup::maxLengthMs);
            case DATE_ADDED -> Comparator.comparingLong(BeatmapSetGroup::dateAddedEpochMs);
            case RANK_ACHIEVED -> Comparator.comparing(BeatmapSetGroup::setId);
        };

        Comparator<BeatmapSetGroup> effective = (ascending ? primary : primary.reversed())
            .thenComparing(BeatmapLibrary::compareTieBreakTitleArtistId);
        sorted.sort(effective);
        return List.copyOf(sorted);
    }

    /**
     * Returns whether an individual difficulty can be deleted separately (true only for
     * user loose {@code .osu} files; false for built-in maps and maps inside {@code .osz} archives).
     */
    public boolean canDeleteDifficultyIndividually(BeatmapSummary summary) {
        return summary != null
            && !summary.builtin()
            && (summary.zipEntryName() == null || summary.zipEntryName().isEmpty())
            && summary.sourcePath() != null;
    }

    /**
     * Safely deletes a beatmapset (built-in songs are persisted in {@code .deleted_builtins.txt}
     * and can be restored via {@link #restoreBuiltinMaps()}; user sets delete their {@code .osz}
     * archive + cached video(s), beatmap subfolder under {@code beatmapsDir}, or loose root
     * {@code .osu} files belonging to the set) and reloads the library. Paths outside
     * {@code beatmapsDir} are strictly rejected and return {@code false}.
     */
    public synchronized boolean deleteBeatmapSet(BeatmapSetGroup group) throws IOException {
        if (group == null) {
            return false;
        }
        List<BeatmapSummary> diffs = group.difficulties();
        if (diffs.isEmpty() && group.representative() != null) {
            diffs = List.of(group.representative());
        }
        if (diffs.isEmpty()) {
            return false;
        }

        if (group.builtin()) {
            boolean addedAny = false;
            for (BeatmapSummary d : diffs) {
                if (d != null && d.id() != null && !d.id().isBlank()) {
                    deletedBuiltinIds.add(d.id());
                    addedAny = true;
                }
            }
            if (!addedAny) {
                return false;
            }
            saveDeletedBuiltinIds();
            reload();
            return true;
        }

        if (!Files.isDirectory(beatmapsDir)) {
            return false;
        }

        Path root = beatmapsDir.toRealPath();
        Path videoCacheRoot = root.resolve(VIDEO_CACHE_DIR_NAME).normalize();

        // 1. Check if backed by an .osz archive
        BeatmapSummary zipSample = null;
        for (BeatmapSummary d : diffs) {
            if (d.zipEntryName() != null && !d.zipEntryName().isEmpty()) {
                zipSample = d;
                break;
            }
            if (d.sourcePath() != null && d.sourcePath().getFileName() != null
                && d.sourcePath().getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".osz")) {
                zipSample = d;
                break;
            }
        }
        if (zipSample != null) {
            Path rawArchive = zipSample.sourcePath();
            if (rawArchive == null || !Files.exists(rawArchive) || Files.isSymbolicLink(rawArchive)) {
                return false;
            }
            Path realArchive = rawArchive.toRealPath();
            if (!isStrictlyInside(realArchive, root) || realArchive.startsWith(videoCacheRoot)
                || !Files.isRegularFile(realArchive)
                || !realArchive.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".osz")) {
                return false;
            }
            deleteCachedVideosForArchive(rawArchive, realArchive, diffs, videoCacheRoot);
            boolean deleted = Files.deleteIfExists(realArchive);
            if (deleted) {
                reload();
            }
            return deleted;
        }

        // 2. Check if backed by a dedicated subfolder under beatmapsDir
        Path firstSource = null;
        for (BeatmapSummary d : diffs) {
            if (d.sourcePath() != null) {
                firstSource = d.sourcePath();
                break;
            }
        }
        if (firstSource == null || !Files.exists(firstSource) || Files.isSymbolicLink(firstSource)) {
            return false;
        }
        Path firstReal = firstSource.toRealPath();
        if (!isStrictlyInside(firstReal, root) || firstReal.startsWith(videoCacheRoot)) {
            return false;
        }
        Path parentReal = firstReal.getParent();
        if (parentReal != null && isStrictlyInside(parentReal, root) && !parentReal.startsWith(videoCacheRoot)) {
            // Verify every difficulty in this group resides within this subfolder
            for (BeatmapSummary d : diffs) {
                Path p = d.sourcePath();
                if (p == null || Files.isSymbolicLink(p) || !Files.exists(p)) {
                    return false;
                }
                Path realP = p.toRealPath();
                if (!realP.startsWith(parentReal) || realP.startsWith(videoCacheRoot)) {
                    return false;
                }
            }
            deleteDirectoryRecursivelySafely(parentReal, root, videoCacheRoot);
            reload();
            return true;
        }

        // 3. Loose .osu file(s) directly inside root beatmapsDir
        boolean deletedAny = false;
        for (BeatmapSummary d : diffs) {
            Path raw = d.sourcePath();
            if (raw == null || !Files.exists(raw) || Files.isSymbolicLink(raw)) {
                continue;
            }
            Path real = raw.toRealPath();
            if (!isStrictlyInside(real, root) || real.startsWith(videoCacheRoot)
                || !Files.isRegularFile(real)
                || !real.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".osu")) {
                continue;
            }
            if (Files.deleteIfExists(real)) {
                deletedAny = true;
            }
        }
        if (deletedAny) {
            reload();
        }
        return deletedAny;
    }

    /**
     * Safely deletes an individual difficulty: built-in songs are added to
     * {@code .deleted_builtins.txt} (restorable via {@link #restoreBuiltinMaps()});
     * loose user {@code .osu} files are removed (cleaning up their parent subfolder if under
     * {@code beatmapsDir} and now empty), then the library is reloaded.
     * Returns {@code false} for {@code .osz} entries, symlinks, or unsafe paths.
     */
    public synchronized boolean deleteDifficulty(BeatmapSummary summary) throws IOException {
        if (summary == null) {
            return false;
        }
        if (summary.builtin()) {
            if (summary.id() == null || summary.id().isBlank()) {
                return false;
            }
            deletedBuiltinIds.add(summary.id());
            saveDeletedBuiltinIds();
            reload();
            return true;
        }
        if (!canDeleteDifficultyIndividually(summary) || !Files.isDirectory(beatmapsDir)) {
            return false;
        }
        Path raw = summary.sourcePath();
        if (raw == null || !Files.exists(raw) || Files.isSymbolicLink(raw)) {
            return false;
        }

        Path root = beatmapsDir.toRealPath();
        Path videoCacheRoot = root.resolve(VIDEO_CACHE_DIR_NAME).normalize();
        Path real = raw.toRealPath();
        if (!isStrictlyInside(real, root) || real.startsWith(videoCacheRoot)
            || !Files.isRegularFile(real)
            || !real.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".osu")) {
            return false;
        }

        boolean deleted = Files.deleteIfExists(real);
        if (deleted) {
            Path parent = real.getParent();
            if (parent != null && isStrictlyInside(parent, root) && !parent.startsWith(videoCacheRoot)
                && isDirectoryEmptyQuiet(parent)) {
                Files.deleteIfExists(parent);
            }
            reload();
        }
        return deleted;
    }

    /**
     * Restores all deleted built-in songs by clearing {@code .deleted_builtins.txt} and reloading.
     *
     * @return number of deleted built-in map IDs restored
     */
    public synchronized int restoreBuiltinMaps() throws IOException {
        loadDeletedBuiltinIds();
        int restored = deletedBuiltinIds.size();
        deletedBuiltinIds.clear();
        Path marker = beatmapsDir.resolve(DELETED_BUILTINS_FILE_NAME).normalize();
        if (marker.startsWith(beatmapsDir)) {
            Files.deleteIfExists(marker);
        }
        reload();
        return restored;
    }

    /**
     * Returns the count of currently deleted (hidden) built-in beatmaps.
     */
    public synchronized int getDeletedBuiltinCount() {
        return deletedBuiltinIds.size();
    }

    private void loadDeletedBuiltinIds() {
        deletedBuiltinIds.clear();
        Path marker = beatmapsDir.resolve(DELETED_BUILTINS_FILE_NAME).normalize();
        if (!marker.startsWith(beatmapsDir) || !Files.isRegularFile(marker) || Files.isSymbolicLink(marker)) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(marker, StandardCharsets.UTF_8);
            for (String line : lines) {
                String trimmed = line == null ? "" : line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    deletedBuiltinIds.add(trimmed);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Failed to read deleted built-ins list: " + marker, e);
        }
    }

    private void saveDeletedBuiltinIds() throws IOException {
        Files.createDirectories(beatmapsDir);
        Path marker = beatmapsDir.resolve(DELETED_BUILTINS_FILE_NAME).normalize();
        if (!marker.startsWith(beatmapsDir)) {
            return;
        }
        if (deletedBuiltinIds.isEmpty()) {
            Files.deleteIfExists(marker);
            return;
        }
        List<String> sorted = new ArrayList<>(deletedBuiltinIds);
        sorted.sort(String::compareTo);
        String content = String.join("\n", sorted) + "\n";
        Path temp = Files.createTempFile(beatmapsDir, ".deleted_builtins_", ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            Files.move(temp, marker, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            Files.deleteIfExists(temp);
            throw ex;
        }
    }

    public Beatmap loadFull(BeatmapSummary summary) throws IOException {
        Objects.requireNonNull(summary, "summary");

        if (summary.builtin()) {
            BuiltinMapSource src = builtinSources.get(summary.id());
            if (src == null && builtins != null) {
                for (BuiltinMapSource candidate : builtins.getBuiltinMapSources()) {
                    if (candidate != null && summary.id().equals(candidate.id())) {
                        src = candidate;
                        break;
                    }
                }
            }
            if (src == null) {
                throw new IOException("Built-in beatmap not found: " + summary.id());
            }
            return OsuBeatmapParser.parseFull(
                src.osuContent(),
                summary.id(),
                summary.audioRef(),
                null,
                null,
                true
            );
        }

        Path sourcePath = summary.sourcePath();
        if (sourcePath == null || !Files.isRegularFile(sourcePath)) {
            throw new IOException("Beatmap source file missing: " + sourcePath);
        }

        if (summary.zipEntryName() != null && !summary.zipEntryName().isEmpty()) {
            if (!isSafeZipEntryName(summary.zipEntryName())) {
                throw new IOException("Unsafe zip entry path: " + summary.zipEntryName());
            }
            try (ZipFile zipFile = openZipLenient(sourcePath)) {
                ZipEntry entry = findZipEntryLenient(zipFile, summary.zipEntryName());
                if (entry == null || entry.isDirectory()) {
                    throw new IOException("Zip entry not found: " + summary.zipEntryName());
                }
                String content = readZipEntryText(zipFile, entry);
                return OsuBeatmapParser.parseFull(
                    content,
                    summary.id(),
                    summary.audioRef(),
                    sourcePath,
                    entry.getName(),
                    false
                );
            }
        }

        String content = readFileText(sourcePath);
        return OsuBeatmapParser.parseFull(
            content,
            summary.id(),
            summary.audioRef(),
            sourcePath,
            null,
            false
        );
    }

    /**
     * Loads the beatmap's background image bytes (from {@code [Events]}) out of a loose folder
     * or {@code .osz} archive. Caps reads at 16 MB and returns {@link Optional#empty()} cleanly
     * on missing backgrounds, built-in maps, unsafe paths, or any I/O error.
     */
    public Optional<byte[]> loadBackgroundBytes(BeatmapSummary summary) {
        if (summary == null || summary.builtin()) {
            return Optional.empty();
        }
        try {
            String bgFilename = resolveBackgroundFilename(summary);
            if (bgFilename == null || bgFilename.isBlank()) {
                return Optional.empty();
            }

            if (summary.zipEntryName() != null && !summary.zipEntryName().isEmpty()) {
                Path zipPath = summary.sourcePath();
                if (zipPath == null && summary.audioRef() instanceof AudioSourceRef.ZipEntryRef ref) {
                    zipPath = ref.zipPath();
                }
                if (zipPath == null || !Files.isRegularFile(zipPath)) {
                    return Optional.empty();
                }
                return readBackgroundFromZip(zipPath, summary.zipEntryName(), bgFilename);
            }

            if (summary.audioRef() instanceof AudioSourceRef.ZipEntryRef ref) {
                if (ref.zipPath() != null && Files.isRegularFile(ref.zipPath())) {
                    return readBackgroundFromZip(ref.zipPath(), ref.entryName(), bgFilename);
                }
                return Optional.empty();
            }

            Path parentDir = resolveLooseParentDir(summary);
            if (parentDir == null || !Files.isDirectory(parentDir)) {
                return Optional.empty();
            }
            return readBackgroundFromDir(parentDir, bgFilename);
        } catch (Exception e) {
            LOGGER.log(Level.FINE, "Could not load background image for beatmap " + summary.id(), e);
            return Optional.empty();
        }
    }

    /**
     * Resolves a beatmap's video background on disk.
     * For loose beatmaps, locates the sibling video file case-insensitively.
     * For {@code .osz} archives, safely extracts the video entry into
     * {@code <beatmapsDir>/.video_cache/<stableHash>_<safeFilename>} (250 MB cap, zip-slip safe,
     * reuses existing cached file on size match, and prunes stale cache entries if &gt; 5 files or &gt; 500 MB).
     */
    public Optional<VideoAsset> resolveVideoAsset(BeatmapSummary summary) {
        if (summary == null || summary.builtin()) {
            return Optional.empty();
        }
        String videoFilename = summary.videoFilename();
        if (videoFilename == null || videoFilename.isBlank()) {
            return Optional.empty();
        }
        int offsetMs = summary.videoOffsetMs();

        try {
            if (summary.zipEntryName() != null && !summary.zipEntryName().isEmpty()) {
                Path zipPath = summary.sourcePath();
                if (zipPath == null && summary.audioRef() instanceof AudioSourceRef.ZipEntryRef ref) {
                    zipPath = ref.zipPath();
                }
                if (zipPath == null || !Files.isRegularFile(zipPath)) {
                    return Optional.empty();
                }
                return extractVideoFromZip(zipPath, summary.zipEntryName(), videoFilename, offsetMs);
            }

            if (summary.audioRef() instanceof AudioSourceRef.ZipEntryRef ref) {
                if (ref.zipPath() != null && Files.isRegularFile(ref.zipPath())) {
                    return extractVideoFromZip(ref.zipPath(), ref.entryName(), videoFilename, offsetMs);
                }
                return Optional.empty();
            }

            Path parentDir = resolveLooseParentDir(summary);
            if (parentDir == null || !Files.isDirectory(parentDir)) {
                return Optional.empty();
            }
            return resolveVideoFromDir(parentDir, videoFilename, offsetMs);
        } catch (Exception e) {
            LOGGER.log(Level.FINE, "Could not resolve video background for beatmap " + summary.id(), e);
            return Optional.empty();
        }
    }

    public Optional<BeatmapSummary> findFirstMatching(String query) {
        if (query == null || query.isBlank()) {
            return Optional.empty();
        }
        String needle = query.trim().toLowerCase(Locale.ROOT);
        for (BeatmapSummary summary : summaries) {
            if (matchesQuery(summary, needle)) {
                return Optional.of(summary);
            }
        }
        return Optional.empty();
    }

    public Path getBeatmapsDir() {
        return beatmapsDir;
    }

    /**
     * Imports dropped {@code .osz} archives, loose {@code .osu}/audio/image/video files,
     * or beatmap folders into {@code beatmapsDir} while preventing path traversal and zip-slip,
     * then reloads the library.
     *
     * @return count of files successfully imported
     */
    public synchronized int importFiles(List<Path> droppedFiles) throws IOException {
        Files.createDirectories(beatmapsDir);
        if (droppedFiles == null || droppedFiles.isEmpty()) {
            reload();
            return 0;
        }

        int imported = 0;
        for (Path rawPath : droppedFiles) {
            if (rawPath == null) {
                continue;
            }
            Path source = rawPath.toAbsolutePath().normalize();
            if (!Files.exists(source) || Files.isSymbolicLink(source)) {
                continue;
            }

            if (Files.isDirectory(source)) {
                imported += importDirectory(source);
                continue;
            }

            if (!Files.isRegularFile(source)) {
                continue;
            }

            String fileName = safeLeafName(source.getFileName());
            if (fileName == null) {
                continue;
            }
            String lower = fileName.toLowerCase(Locale.ROOT);

            if (lower.endsWith(".osz")) {
                if (!isValidSafeZipArchive(source)) {
                    LOGGER.log(Level.WARNING, "Rejected unsafe or invalid .osz archive: " + source);
                    continue;
                }
                Path dest = resolveSafelyInside(beatmapsDir, fileName);
                if (dest == null) {
                    continue;
                }
                if (!isSameFileQuiet(source, dest)) {
                    Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
                }
                imported++;
            } else if (hasAllowedLooseExtension(lower)) {
                Path dest = resolveSafelyInside(beatmapsDir, fileName);
                if (dest == null) {
                    continue;
                }
                if (!isSameFileQuiet(source, dest)) {
                    Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
                }
                imported++;
            }
        }

        reload();
        return imported;
    }

    private List<BeatmapSetGroup> buildBeatmapSetGroups(List<BeatmapSummary> builtinList, List<BeatmapSummary> userList) {
        List<BeatmapSetGroup> builtinGroups = new ArrayList<>(builtinList.size());
        for (BeatmapSummary b : builtinList) {
            builtinGroups.add(createSetGroup("builtin:" + b.id(), true, List.of(b)));
        }
        builtinGroups.sort(BUILTIN_SET_ORDER);

        Map<String, List<BeatmapSummary>> userBuckets = new LinkedHashMap<>();
        for (BeatmapSummary u : userList) {
            String key = computeUserSetId(u);
            userBuckets.computeIfAbsent(key, ignored -> new ArrayList<>()).add(u);
        }

        List<BeatmapSetGroup> userGroups = new ArrayList<>(userBuckets.size());
        for (Map.Entry<String, List<BeatmapSummary>> entry : userBuckets.entrySet()) {
            userGroups.add(createSetGroup(entry.getKey(), false, entry.getValue()));
        }
        userGroups.sort(USER_SET_ORDER);

        List<BeatmapSetGroup> all = new ArrayList<>(builtinGroups.size() + userGroups.size());
        all.addAll(builtinGroups);
        all.addAll(userGroups);
        return all;
    }

    private String computeUserSetId(BeatmapSummary s) {
        if (s.zipEntryName() != null && !s.zipEntryName().isEmpty() && s.sourcePath() != null) {
            Path normSource = s.sourcePath().toAbsolutePath().normalize();
            String rel = normSource.startsWith(beatmapsDir)
                ? normalizeRelativePath(beatmapsDir.relativize(normSource))
                : normSource.toString().replace('\\', '/');
            return "osz:" + rel;
        }
        if (s.sourcePath() != null) {
            Path normSource = s.sourcePath().toAbsolutePath().normalize();
            Path parent = normSource.getParent();
            if (parent != null && !parent.equals(beatmapsDir)) {
                String relDir = parent.startsWith(beatmapsDir)
                    ? normalizeRelativePath(beatmapsDir.relativize(parent))
                    : parent.toString().replace('\\', '/');
                return "dir:" + relDir;
            }
            return "loose:" + normalizeGroupToken(s.metadata().displayArtist())
                + "|" + normalizeGroupToken(s.metadata().displayTitle())
                + "|" + normalizeGroupToken(s.metadata().creator());
        }
        return "map:" + s.id();
    }

    private static BeatmapSetGroup createSetGroup(String setId, boolean builtin, List<BeatmapSummary> rawDiffs) {
        List<BeatmapSummary> sorted = new ArrayList<>(rawDiffs);
        sorted.sort(SET_DIFF_ORDER);

        BeatmapSummary rep = sorted.get(0);
        double minStars = Double.POSITIVE_INFINITY;
        double maxStars = Double.NEGATIVE_INFINITY;
        double minBpm = Double.POSITIVE_INFINITY;
        double maxBpm = Double.NEGATIVE_INFINITY;
        long maxLengthMs = 0L;

        for (BeatmapSummary d : sorted) {
            double sr = Double.isFinite(d.starRating()) ? Math.max(0.0, d.starRating()) : 0.0;
            minStars = Math.min(minStars, sr);
            maxStars = Math.max(maxStars, sr);

            double dMinBpm = d.minBpm() > 0.0 ? d.minBpm() : d.dominantBpm();
            double dMaxBpm = d.maxBpm() > 0.0 ? d.maxBpm() : d.dominantBpm();
            if (dMinBpm > 0.0 && Double.isFinite(dMinBpm)) {
                minBpm = Math.min(minBpm, dMinBpm);
            }
            if (dMaxBpm > 0.0 && Double.isFinite(dMaxBpm)) {
                maxBpm = Math.max(maxBpm, dMaxBpm);
            }
            if (d.lengthMs() > maxLengthMs) {
                maxLengthMs = d.lengthMs();
            }
        }

        if (!Double.isFinite(minStars)) {
            minStars = 0.0;
            maxStars = 0.0;
        }
        if (!Double.isFinite(minBpm)) {
            double fallbackBpm = rep.dominantBpm() > 0.0 ? rep.dominantBpm() : 120.0;
            minBpm = fallbackBpm;
            maxBpm = fallbackBpm;
        }

        long dateAddedEpochMs = 0L;
        if (!builtin) {
            for (BeatmapSummary d : sorted) {
                Path src = d.sourcePath();
                if (src != null) {
                    try {
                        long mtime = Files.getLastModifiedTime(src).toMillis();
                        if (mtime > dateAddedEpochMs) {
                            dateAddedEpochMs = mtime;
                        }
                    } catch (IOException ignored) {
                        // Keep best available mtime
                    }
                }
            }
        }

        return new BeatmapSetGroup(
            setId,
            rep.metadata().displayTitle(),
            rep.metadata().displayArtist(),
            rep.metadata().creator(),
            builtin,
            minStars,
            maxStars,
            minBpm,
            maxBpm,
            maxLengthMs,
            rep,
            List.copyOf(sorted),
            dateAddedEpochMs
        );
    }

    private static int computeBestGradeRank(BeatmapSetGroup group, Function<String, Optional<Grade>> lookup) {
        int best = 7;
        for (BeatmapSummary diff : group.difficulties()) {
            Optional<Grade> opt = lookup.apply(diff.id());
            if (opt != null && opt.isPresent()) {
                int rank = gradeRank(opt.get());
                if (rank < best) {
                    best = rank;
                }
            }
        }
        return best;
    }

    private static int gradeRank(Grade grade) {
        if (grade == null) {
            return 7;
        }
        return switch (grade) {
            case SS -> 0;
            case S -> 1;
            case A -> 2;
            case B -> 3;
            case C -> 4;
            case D -> 5;
            case F -> 6;
        };
    }

    private static int compareTieBreakTitleArtistId(BeatmapSetGroup a, BeatmapSetGroup b) {
        int c = a.title().compareToIgnoreCase(b.title());
        if (c != 0) {
            return c;
        }
        c = a.artist().compareToIgnoreCase(b.artist());
        if (c != 0) {
            return c;
        }
        return a.setId().compareTo(b.setId());
    }

    private void deleteCachedVideosForArchive(
        Path rawArchive,
        Path realArchive,
        List<BeatmapSummary> diffs,
        Path videoCacheRoot
    ) {
        if (!Files.isDirectory(videoCacheRoot)) {
            return;
        }
        synchronized (videoCacheLock) {
            long zipMtime;
            try {
                zipMtime = Files.getLastModifiedTime(realArchive).toMillis();
            } catch (IOException e) {
                return;
            }

            List<String> allEntries = new ArrayList<>();
            try (ZipFile zipFile = openZipLenient(realArchive)) {
                Enumeration<? extends ZipEntry> entries = zipFile.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    if (!e.isDirectory() && isSafeZipEntryName(e.getName())) {
                        allEntries.add(e.getName());
                    }
                }
            } catch (Exception e) {
                return;
            }

            Path normRaw = rawArchive.toAbsolutePath().normalize();
            Path normReal = realArchive.toAbsolutePath().normalize();

            for (BeatmapSummary diff : diffs) {
                if (!diff.hasVideo()) {
                    continue;
                }
                String matched = resolveZipRelativeEntry(diff.zipEntryName(), diff.videoFilename(), allEntries);
                if (matched == null) {
                    continue;
                }
                String safeName = sanitizeCacheFileName(leafOf(matched.replace('\\', '/')));
                deleteCacheCandidate(videoCacheRoot, sha256Hex16(normRaw + "::" + matched + "::" + zipMtime) + "_" + safeName);
                if (!normReal.equals(normRaw)) {
                    deleteCacheCandidate(videoCacheRoot, sha256Hex16(normReal + "::" + matched + "::" + zipMtime) + "_" + safeName);
                }
            }
        }
    }

    private static void deleteCacheCandidate(Path videoCacheRoot, String fileName) {
        Path candidate = resolveSafelyInside(videoCacheRoot, fileName);
        if (candidate != null && Files.isRegularFile(candidate) && !Files.isSymbolicLink(candidate)) {
            try {
                Files.deleteIfExists(candidate);
            } catch (IOException ignored) {
                // Non-fatal
            }
        }
    }

    private static void deleteDirectoryRecursivelySafely(Path dirToDelete, Path root, Path videoCacheRoot) throws IOException {
        if (!isStrictlyInside(dirToDelete, root) || dirToDelete.startsWith(videoCacheRoot)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dirToDelete)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                Path norm = p.toAbsolutePath().normalize();
                if (!norm.startsWith(dirToDelete) || !norm.startsWith(root) || norm.startsWith(videoCacheRoot)) {
                    continue;
                }
                Files.deleteIfExists(p);
            }
        }
    }

    private static boolean isStrictlyInside(Path target, Path root) {
        return target != null && root != null && target.startsWith(root) && !target.equals(root);
    }

    private static boolean isDirectoryEmptyQuiet(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.findAny().isEmpty();
        } catch (IOException e) {
            return false;
        }
    }

    private static String normalizeGroupToken(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static Path resolveLooseParentDir(BeatmapSummary summary) {
        if (summary.sourcePath() != null) {
            return summary.sourcePath().toAbsolutePath().normalize().getParent();
        }
        if (summary.audioRef() instanceof AudioSourceRef.FileRef ref && ref.filePath() != null) {
            return ref.filePath().toAbsolutePath().normalize().getParent();
        }
        return null;
    }

    private String resolveBackgroundFilename(BeatmapSummary summary) throws IOException {
        String cached = backgroundFilenamesById.get(summary.id());
        if (cached != null) {
            return cached;
        }
        Path sourcePath = summary.sourcePath();
        if (sourcePath == null || !Files.isRegularFile(sourcePath)) {
            return "";
        }
        if (summary.zipEntryName() != null && !summary.zipEntryName().isEmpty()) {
            if (!isSafeZipEntryName(summary.zipEntryName())) {
                return "";
            }
            try (ZipFile zipFile = openZipLenient(sourcePath)) {
                ZipEntry entry = findZipEntryLenient(zipFile, summary.zipEntryName());
                if (entry == null || entry.isDirectory()) {
                    return "";
                }
                return OsuBeatmapParser.extractBackgroundFilename(readZipEntryText(zipFile, entry));
            }
        }
        return OsuBeatmapParser.extractBackgroundFilename(readFileText(sourcePath));
    }

    private Optional<VideoAsset> resolveVideoFromDir(Path parentDir, String videoFilename, int offsetMs) throws IOException {
        Path normalizedParent = parentDir.toAbsolutePath().normalize();
        String cleaned = videoFilename.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty() || cleaned.indexOf('\0') >= 0) {
            return Optional.empty();
        }
        Path candidate = resolveExistingRelativeIgnoreCase(normalizedParent, cleaned);
        if (candidate == null || !Files.isRegularFile(candidate) || Files.isSymbolicLink(candidate)) {
            return Optional.empty();
        }
        long size = Files.size(candidate);
        if (size <= 0L || size > MAX_VIDEO_BYTES) {
            return Optional.empty();
        }
        return Optional.of(new VideoAsset(candidate.toAbsolutePath().normalize(), offsetMs));
    }

    private Optional<VideoAsset> extractVideoFromZip(
        Path zipPath,
        String osuEntryName,
        String videoFilename,
        int offsetMs
    ) throws IOException {
        Path normalizedZip = zipPath.toAbsolutePath().normalize();
        try (ZipFile zipFile = openZipLenient(normalizedZip)) {
            List<String> allEntries = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && isSafeZipEntryName(entry.getName())) {
                    allEntries.add(entry.getName());
                }
            }
            String matched = resolveZipRelativeEntry(osuEntryName, videoFilename, allEntries);
            if (matched == null) {
                return Optional.empty();
            }
            ZipEntry videoEntry = zipFile.getEntry(matched);
            if (videoEntry == null || videoEntry.isDirectory()) {
                return Optional.empty();
            }
            long declaredSize = videoEntry.getSize();
            if (declaredSize == 0L || declaredSize > MAX_VIDEO_BYTES) {
                return Optional.empty();
            }

            long zipMtime = Files.getLastModifiedTime(normalizedZip).toMillis();
            String hash = sha256Hex16(normalizedZip + "::" + matched + "::" + zipMtime);
            String safeName = sanitizeCacheFileName(leafOf(matched.replace('\\', '/')));
            String cachedName = hash + "_" + safeName;

            synchronized (videoCacheLock) {
                Path cacheDir = beatmapsDir.resolve(VIDEO_CACHE_DIR_NAME).normalize();
                if (!cacheDir.startsWith(beatmapsDir)) {
                    return Optional.empty();
                }
                Files.createDirectories(cacheDir);

                Path cachedFile = resolveSafelyInside(cacheDir, cachedName);
                if (cachedFile == null) {
                    return Optional.empty();
                }

                // Reuse cached file immediately if present and matching size
                if (Files.isRegularFile(cachedFile) && !Files.isSymbolicLink(cachedFile)) {
                    long existingSize = Files.size(cachedFile);
                    boolean sizeMatches = (declaredSize > 0L) ? (existingSize == declaredSize) : (existingSize > 0L);
                    if (sizeMatches) {
                        touchQuiet(cachedFile);
                        return Optional.of(new VideoAsset(cachedFile, offsetMs));
                    }
                }

                Path tempFile = Files.createTempFile(cacheDir, "vid_", ".tmp");
                try {
                    long written = 0L;
                    byte[] buf = new byte[16384];
                    try (InputStream in = zipFile.getInputStream(videoEntry);
                         OutputStream out = Files.newOutputStream(tempFile)) {
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            written += read;
                            if (written > MAX_VIDEO_BYTES) {
                                Files.deleteIfExists(tempFile);
                                return Optional.empty();
                            }
                            out.write(buf, 0, read);
                        }
                    }
                    if (written <= 0L) {
                        Files.deleteIfExists(tempFile);
                        return Optional.empty();
                    }
                    Files.move(tempFile, cachedFile, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ex) {
                    Files.deleteIfExists(tempFile);
                    throw ex;
                }

                pruneVideoCache(cacheDir, cachedFile);
                return Optional.of(new VideoAsset(cachedFile, offsetMs));
            }
        }
    }

    private static void pruneVideoCache(Path cacheDir, Path protectedFile) {
        record CachedEntry(Path path, long size, long mtimeMillis) {}
        List<CachedEntry> entries = new ArrayList<>();
        long totalBytes = 0L;
        try (Stream<Path> files = Files.list(cacheDir)) {
            for (Path p : files.toList()) {
                if (!Files.isRegularFile(p) || Files.isSymbolicLink(p)) {
                    continue;
                }
                long size = Files.size(p);
                long mtime = Files.getLastModifiedTime(p).toMillis();
                entries.add(new CachedEntry(p, size, mtime));
                totalBytes += size;
            }
        } catch (IOException e) {
            return;
        }

        if (entries.size() <= VIDEO_CACHE_MAX_FILES && totalBytes <= VIDEO_CACHE_MAX_TOTAL_BYTES) {
            return;
        }

        // Delete oldest entries first while preserving the newly extracted file
        entries.sort(Comparator.comparingLong(CachedEntry::mtimeMillis));
        int remainingFiles = entries.size();
        for (CachedEntry entry : entries) {
            if (remainingFiles <= VIDEO_CACHE_MAX_FILES && totalBytes <= VIDEO_CACHE_MAX_TOTAL_BYTES) {
                break;
            }
            if (protectedFile != null && entry.path().equals(protectedFile)) {
                continue;
            }
            try {
                if (Files.deleteIfExists(entry.path())) {
                    remainingFiles--;
                    totalBytes -= entry.size();
                }
            } catch (IOException ignored) {
                // Skip locked files cleanly
            }
        }
    }

    private static void touchQuiet(Path file) {
        try {
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException ignored) {
            // Non-fatal
        }
    }

    private static String sha256Hex16(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                int b = digest[i] & 0xFF;
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static String sanitizeCacheFileName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "video.mp4";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String cleaned = sb.toString();
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.length() > 64) {
            int dot = cleaned.lastIndexOf('.');
            String ext = (dot > 0 && cleaned.length() - dot <= 8) ? cleaned.substring(dot) : "";
            cleaned = cleaned.substring(0, 64 - ext.length()) + ext;
        }
        return cleaned.isBlank() ? "video.mp4" : cleaned;
    }

    private static Optional<byte[]> readBackgroundFromZip(Path zipPath, String osuEntryName, String bgFilename) throws IOException {
        try (ZipFile zipFile = openZipLenient(zipPath)) {
            List<String> allEntries = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && isSafeZipEntryName(entry.getName())) {
                    allEntries.add(entry.getName());
                }
            }
            String matched = resolveZipRelativeEntry(osuEntryName, bgFilename, allEntries);
            if (matched == null) {
                return Optional.empty();
            }
            ZipEntry bgEntry = zipFile.getEntry(matched);
            if (bgEntry == null || bgEntry.isDirectory()) {
                return Optional.empty();
            }
            long declaredSize = bgEntry.getSize();
            if (declaredSize > MAX_BACKGROUND_BYTES) {
                return Optional.empty();
            }
            try (InputStream in = zipFile.getInputStream(bgEntry)) {
                byte[] bytes = in.readNBytes(MAX_BACKGROUND_BYTES + 1);
                if (bytes.length == 0 || bytes.length > MAX_BACKGROUND_BYTES) {
                    return Optional.empty();
                }
                return Optional.of(bytes);
            }
        }
    }

    private static Optional<byte[]> readBackgroundFromDir(Path parentDir, String bgFilename) throws IOException {
        Path normalizedParent = parentDir.toAbsolutePath().normalize();
        String cleaned = bgFilename.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty() || cleaned.indexOf('\0') >= 0) {
            return Optional.empty();
        }
        Path candidate = resolveExistingRelativeIgnoreCase(normalizedParent, cleaned);
        if (candidate == null || !Files.isRegularFile(candidate) || Files.isSymbolicLink(candidate)) {
            return Optional.empty();
        }
        long size = Files.size(candidate);
        if (size <= 0L || size > MAX_BACKGROUND_BYTES) {
            return Optional.empty();
        }
        return Optional.of(Files.readAllBytes(candidate));
    }

    private static Path resolveExistingRelativeIgnoreCase(Path baseDir, String normalizedRelPath) {
        try {
            Path direct = baseDir.resolve(normalizedRelPath).normalize();
            if (!direct.startsWith(baseDir) || direct.equals(baseDir)) {
                return null;
            }
            if (Files.isRegularFile(direct)) {
                return direct;
            }
            String targetLower = normalizedRelPath.toLowerCase(Locale.ROOT);
            String targetLeaf = leafOf(normalizedRelPath);
            Path leafFallback = null;
            try (Stream<Path> walk = Files.walk(baseDir, MAX_SCAN_DEPTH)) {
                List<Path> files = walk
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(Files::isRegularFile)
                    .toList();
                for (Path file : files) {
                    String rel = baseDir.relativize(file).toString().replace('\\', '/');
                    if (rel.equalsIgnoreCase(targetLower)) {
                        return file;
                    }
                    if (leafFallback == null && file.getFileName() != null
                        && file.getFileName().toString().equalsIgnoreCase(targetLeaf)) {
                        leafFallback = file;
                    }
                }
            } catch (IOException ignored) {
                return null;
            }
            return leafFallback;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private int importDirectory(Path sourceDir) throws IOException {
        String dirName = safeLeafName(sourceDir.getFileName());
        if (dirName == null) {
            return 0;
        }
        Path targetDir = resolveSafelyInside(beatmapsDir, dirName);
        if (targetDir == null) {
            return 0;
        }

        int count = 0;
        try (Stream<Path> walk = Files.walk(sourceDir, MAX_SCAN_DEPTH)) {
            List<Path> candidates = walk
                .filter(p -> !Files.isSymbolicLink(p))
                .filter(Files::isRegularFile)
                .toList();

            for (Path file : candidates) {
                String leaf = safeLeafName(file.getFileName());
                if (leaf == null) {
                    continue;
                }
                String lower = leaf.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".osz") && !hasAllowedLooseExtension(lower)) {
                    continue;
                }
                if (lower.endsWith(".osz") && !isValidSafeZipArchive(file)) {
                    continue;
                }
                Path rel = sourceDir.relativize(file);
                Path dest = targetDir.resolve(rel).normalize();
                if (!dest.startsWith(targetDir) || dest.equals(targetDir)) {
                    continue;
                }
                Files.createDirectories(dest.getParent());
                if (!isSameFileQuiet(file, dest)) {
                    Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
                }
                count++;
            }
        }
        return count;
    }

    private void scanUserBeatmaps(List<BeatmapSummary> out, Map<String, String> bgMap) {
        Path videoCacheDir = beatmapsDir.resolve(VIDEO_CACHE_DIR_NAME).normalize();
        Path deletedBuiltinsFile = beatmapsDir.resolve(DELETED_BUILTINS_FILE_NAME).normalize();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(beatmapsDir, MAX_SCAN_DEPTH)) {
            walk.filter(Files::isRegularFile)
                .filter(p -> {
                    Path norm = p.toAbsolutePath().normalize();
                    return !norm.startsWith(videoCacheDir) && !norm.equals(deletedBuiltinsFile);
                })
                .forEach(files::add);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Error walking beatmaps directory: " + beatmapsDir, e);
        }

        for (Path path : files) {
            Path fileNamePath = path.getFileName();
            if (fileNamePath == null) {
                continue;
            }
            String lower = fileNamePath.toString().toLowerCase(Locale.ROOT);
            if (lower.endsWith(".osz")) {
                scanOszArchive(path, out, bgMap);
            } else if (lower.endsWith(".osu")) {
                scanLooseOsuFile(path, out, bgMap);
            }
        }
    }

    private void scanOszArchive(Path zipPath, List<BeatmapSummary> out, Map<String, String> bgMap) {
        try (ZipFile zipFile = openZipLenient(zipPath)) {
            List<ZipEntry> osuEntries = new ArrayList<>();
            List<String> allEntryNames = new ArrayList<>();

            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !isSafeZipEntryName(name)) {
                    continue;
                }
                allEntryNames.add(name);
                if (name.toLowerCase(Locale.ROOT).endsWith(".osu")) {
                    osuEntries.add(entry);
                }
            }

            String relZip = normalizeRelativePath(beatmapsDir.relativize(zipPath));
            for (ZipEntry osuEntry : osuEntries) {
                try {
                    String content = readZipEntryText(zipFile, osuEntry);
                    if (OsuBeatmapParser.extractMode(content) != 0) {
                        continue;
                    }
                    String entryName = osuEntry.getName();
                    String id = "osz:" + relZip + "::" + entryName.replace('\\', '/');
                    String bgFilename = OsuBeatmapParser.extractBackgroundFilename(content);

                    Optional<BeatmapSummary> parsed = OsuBeatmapParser.parseStandardSummary(
                        content,
                        id,
                        audioFilename -> resolveZipAudioRef(zipPath, entryName, audioFilename, allEntryNames),
                        zipPath,
                        entryName,
                        false
                    );
                    if (parsed.isPresent()) {
                        out.add(parsed.get());
                        bgMap.put(id, bgFilename);
                    }
                } catch (Exception e) {
                    LOGGER.log(Level.WARNING, "Skipping malformed .osu entry " + osuEntry.getName() + " in " + zipPath, e);
                }
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Skipping malformed .osz archive: " + zipPath, e);
        }
    }

    private void scanLooseOsuFile(Path osuPath, List<BeatmapSummary> out, Map<String, String> bgMap) {
        try {
            if (Files.size(osuPath) > MAX_OSU_BYTES) {
                return;
            }
            String content = readFileText(osuPath);
            if (OsuBeatmapParser.extractMode(content) != 0) {
                return;
            }
            String relPath = normalizeRelativePath(beatmapsDir.relativize(osuPath));
            String id = "file:" + relPath;
            Path parentDir = osuPath.getParent();
            String bgFilename = OsuBeatmapParser.extractBackgroundFilename(content);

            Optional<BeatmapSummary> parsed = OsuBeatmapParser.parseStandardSummary(
                content,
                id,
                audioFilename -> resolveFileAudioRef(parentDir, audioFilename),
                osuPath,
                null,
                false
            );
            if (parsed.isPresent()) {
                out.add(parsed.get());
                bgMap.put(id, bgFilename);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Skipping malformed .osu file: " + osuPath, e);
        }
    }

    private static AudioSourceRef resolveZipAudioRef(
        Path zipPath,
        String osuEntryName,
        String audioFilename,
        List<String> allEntryNames
    ) {
        if (audioFilename == null || audioFilename.isBlank()) {
            return null;
        }
        String matched = resolveZipRelativeEntry(osuEntryName, audioFilename, allEntryNames);
        if (matched != null) {
            return new AudioSourceRef.ZipEntryRef(zipPath, matched);
        }
        String normalizedAudio = audioFilename.trim().replace('\\', '/');
        String normalizedOsu = osuEntryName == null ? "" : osuEntryName.replace('\\', '/');
        int lastSlash = normalizedOsu.lastIndexOf('/');
        String prefix = lastSlash >= 0 ? normalizedOsu.substring(0, lastSlash + 1) : "";
        return new AudioSourceRef.ZipEntryRef(zipPath, prefix + normalizedAudio);
    }

    private static String resolveZipRelativeEntry(String baseEntryName, String relativeFilename, List<String> allEntryNames) {
        if (relativeFilename == null || relativeFilename.isBlank()) {
            return null;
        }
        String normalizedRel = relativeFilename.trim().replace('\\', '/');
        while (normalizedRel.startsWith("/")) {
            normalizedRel = normalizedRel.substring(1);
        }
        if (normalizedRel.isEmpty() || !isSafeZipEntryName(normalizedRel)) {
            return null;
        }
        String normalizedBase = baseEntryName == null ? "" : baseEntryName.replace('\\', '/');
        int lastSlash = normalizedBase.lastIndexOf('/');
        String prefix = lastSlash >= 0 ? normalizedBase.substring(0, lastSlash + 1) : "";
        String sameDirCandidate = prefix + normalizedRel;

        // 1. Exact match in same directory inside zip
        for (String entry : allEntryNames) {
            if (entry.replace('\\', '/').equals(sameDirCandidate)) {
                return entry;
            }
        }
        // 2. Case-insensitive match in same directory
        for (String entry : allEntryNames) {
            if (entry.replace('\\', '/').equalsIgnoreCase(sameDirCandidate)) {
                return entry;
            }
        }
        // 3. Exact or case-insensitive match from zip root
        for (String entry : allEntryNames) {
            if (entry.replace('\\', '/').equalsIgnoreCase(normalizedRel)) {
                return entry;
            }
        }
        // 4. Basename case-insensitive fallback
        String targetLeaf = leafOf(normalizedRel);
        for (String entry : allEntryNames) {
            if (leafOf(entry.replace('\\', '/')).equalsIgnoreCase(targetLeaf)) {
                return entry;
            }
        }
        return null;
    }

    private static AudioSourceRef resolveFileAudioRef(Path parentDir, String audioFilename) {
        if (parentDir == null || audioFilename == null || audioFilename.isBlank()) {
            return null;
        }
        Path normalizedParent = parentDir.toAbsolutePath().normalize();
        String cleaned = audioFilename.trim().replace('\\', '/');
        try {
            Path direct = normalizedParent.resolve(cleaned).normalize();
            if (!direct.startsWith(normalizedParent)) {
                return null;
            }
            if (Files.isRegularFile(direct)) {
                return new AudioSourceRef.FileRef(direct);
            }
            Path matched = resolveExistingRelativeIgnoreCase(normalizedParent, cleaned);
            if (matched != null) {
                return new AudioSourceRef.FileRef(matched.toAbsolutePath().normalize());
            }
            return new AudioSourceRef.FileRef(direct);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static boolean matchesQuery(BeatmapSummary summary, String lowerNeedle) {
        return containsIgnoreCase(summary.id(), lowerNeedle)
            || containsIgnoreCase(summary.metadata().title(), lowerNeedle)
            || containsIgnoreCase(summary.metadata().titleUnicode(), lowerNeedle)
            || containsIgnoreCase(summary.metadata().artist(), lowerNeedle)
            || containsIgnoreCase(summary.metadata().artistUnicode(), lowerNeedle)
            || containsIgnoreCase(summary.metadata().version(), lowerNeedle)
            || containsIgnoreCase(summary.metadata().fullDisplayName(), lowerNeedle);
    }

    private static boolean containsIgnoreCase(String text, String lowerNeedle) {
        return text != null && !text.isEmpty() && text.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    private static boolean isValidSafeZipArchive(Path zipPath) {
        try (ZipFile zip = openZipLenient(zipPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            boolean hasAnyEntry = false;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                hasAnyEntry = true;
                if (!isSafeZipEntryName(entry.getName())) {
                    return false;
                }
            }
            return hasAnyEntry;
        } catch (Exception e) {
            return false;
        }
    }

    private static ZipFile openZipLenient(Path zipPath) throws IOException {
        try {
            return new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException | IOException utf8Failure) {
            // Older .osz archives often use CP437 (DOS ZIP) or Latin-1 entry names
            try {
                return new ZipFile(zipPath.toFile(), Charset.forName("IBM437"));
            } catch (IllegalArgumentException | IOException cp437Failure) {
                return new ZipFile(zipPath.toFile(), StandardCharsets.ISO_8859_1);
            }
        }
    }

    private static ZipEntry findZipEntryLenient(ZipFile zipFile, String entryName) {
        ZipEntry exact = zipFile.getEntry(entryName);
        if (exact != null) {
            return exact;
        }
        String norm = entryName.replace('\\', '/');
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            if (e.getName().replace('\\', '/').equalsIgnoreCase(norm)) {
                return e;
            }
        }
        return null;
    }

    private static String readZipEntryText(ZipFile zipFile, ZipEntry entry) throws IOException {
        long declaredSize = entry.getSize();
        if (declaredSize > MAX_OSU_BYTES) {
            throw new IOException("Beatmap entry exceeds size limit: " + entry.getName());
        }
        try (InputStream in = zipFile.getInputStream(entry)) {
            byte[] bytes = in.readNBytes((int) MAX_OSU_BYTES + 1);
            if (bytes.length > MAX_OSU_BYTES) {
                throw new IOException("Beatmap entry exceeds size limit: " + entry.getName());
            }
            return decodeTextLenient(bytes);
        }
    }

    private static String readFileText(Path file) throws IOException {
        if (Files.size(file) > MAX_OSU_BYTES) {
            throw new IOException("Beatmap file exceeds size limit: " + file);
        }
        return decodeTextLenient(Files.readAllBytes(file));
    }

    private static String decodeTextLenient(byte[] bytes) {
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

    static boolean isSafeZipEntryName(String entryName) {
        if (entryName == null || entryName.isEmpty()) {
            return false;
        }
        if (entryName.startsWith("/") || entryName.startsWith("\\") || entryName.indexOf('\0') >= 0) {
            return false;
        }
        if (entryName.length() >= 2 && entryName.charAt(1) == ':') {
            return false;
        }
        Path dummyRoot = Path.of("zip_sandbox_root").toAbsolutePath().normalize();
        try {
            Path resolved = dummyRoot.resolve(entryName.replace('\\', '/')).normalize();
            return resolved.startsWith(dummyRoot) && !resolved.equals(dummyRoot);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private static String safeLeafName(Path fileNamePath) {
        if (fileNamePath == null) {
            return null;
        }
        String name = fileNamePath.toString().trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")
            || name.contains("/") || name.contains("\\") || name.indexOf('\0') >= 0) {
            return null;
        }
        return name;
    }

    private static Path resolveSafelyInside(Path baseDir, String leafName) {
        try {
            Path resolved = baseDir.resolve(leafName).normalize();
            if (!resolved.startsWith(baseDir) || resolved.equals(baseDir)) {
                return null;
            }
            return resolved;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static boolean hasAllowedLooseExtension(String lowerName) {
        for (String ext : IMPORTABLE_LOOSE_EXTENSIONS) {
            if (lowerName.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSameFileQuiet(Path a, Path b) {
        try {
            return Files.exists(b) && Files.isSameFile(a, b);
        } catch (IOException e) {
            return false;
        }
    }

    private static String normalizeRelativePath(Path rel) {
        return rel.toString().replace('\\', '/');
    }

    private static String leafOf(String normalizedPath) {
        int idx = normalizedPath.lastIndexOf('/');
        return idx >= 0 ? normalizedPath.substring(idx + 1) : normalizedPath;
    }
}
