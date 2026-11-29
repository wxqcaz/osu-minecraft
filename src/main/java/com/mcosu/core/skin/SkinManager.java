package com.mcosu.core.skin;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Discovers, imports ({@code .osk}), indexes, and resolves textures &amp; hitsounds for
 * built-in and user-installed osu! skins stored in {@code <gameDir>/osu_skins/}.
 */
public final class SkinManager {
    private static final Logger LOGGER = Logger.getLogger(SkinManager.class.getName());

    public static final String BUILTIN_NEON_ID = "builtin:neon";
    public static final String BUILTIN_CLASSIC_ID = "builtin:classic";
    public static final String BUILTIN_PRO_ID = "builtin:pro";
    public static final String DEFAULT_SKIN_ID = BUILTIN_NEON_ID;

    private static final int MAX_INDEX_DEPTH = 4;
    private static final int MAX_OSK_FILES = 2500;
    private static final long MAX_OSK_SINGLE_FILE_BYTES = 32L * 1024L * 1024L;
    private static final long MAX_OSK_TOTAL_BYTES = 256L * 1024L * 1024L;
    private static final String[] SOUND_EXTENSIONS = {".wav", ".ogg", ".mp3"};

    public record ResolvedTexture(Path path, boolean is2x) {}

    private static final List<SkinDescriptor> BUILTIN_SKINS = List.of(
        new SkinDescriptor(
            BUILTIN_NEON_ID,
            "MC osu! Neon",
            "MC osu!",
            true,
            "neon",
            null,
            new SkinIni(
                "MC osu! Neon",
                "MC osu!",
                "latest",
                true,
                true,
                true,
                true,
                false,
                true,
                List.of(0xFFFF66AA, 0xFF44DDFF, 0xFFFFCC33, 0xFF66EE77),
                Optional.of(0xFFFFFFFF),
                Optional.empty(),
                Optional.empty(),
                Optional.of(0xFFFFFFFF),
                "default",
                -2,
                "score",
                0,
                "score",
                0
            )
        ),
        new SkinDescriptor(
            BUILTIN_CLASSIC_ID,
            "Classic osu!",
            "MC osu!",
            true,
            "classic",
            null,
            new SkinIni(
                "Classic osu!",
                "MC osu!",
                "2.5",
                true,
                true,
                true,
                true,
                false,
                true,
                List.of(0xFFFFC000, 0xFF00CA00, 0xFF127CFF, 0xFFF21839),
                Optional.of(0xFFFFFFFF),
                Optional.empty(),
                Optional.empty(),
                Optional.of(0xFFFFFFFF),
                "default",
                -2,
                "score",
                0,
                "score",
                0
            )
        ),
        new SkinDescriptor(
            BUILTIN_PRO_ID,
            "Pro Minimal",
            "MC osu!",
            true,
            "pro",
            null,
            new SkinIni(
                "Pro Minimal",
                "MC osu!",
                "latest",
                true,
                false,
                false,
                true,
                false,
                true,
                List.of(0xFF55DDFF, 0xFFFF55AA, 0xFFFFFFFF, 0xFFAAFF55),
                Optional.of(0xFFD0D4DC),
                Optional.of(0xFF14161E),
                Optional.of(0xFFFFFFFF),
                Optional.of(0xFFFFFFFF),
                "default",
                -2,
                "score",
                0,
                "score",
                0
            )
        )
    );

    private final Path skinsDir;

    private volatile List<SkinDescriptor> skins = BUILTIN_SKINS;
    private volatile Map<String, SkinDescriptor> skinsById = mapById(BUILTIN_SKINS);
    private volatile Map<String, Map<String, Path>> fileIndexBySkinId = Map.of();

    public SkinManager(Path skinsDir) {
        this.skinsDir = Objects.requireNonNull(skinsDir, "skinsDir").toAbsolutePath().normalize();
    }

    public Path getSkinsDir() {
        return skinsDir;
    }

    /**
     * Ensures {@code skinsDir} exists, safely auto-extracts any {@code .osk} archives placed
     * directly in {@code skinsDir}, registers the 3 built-in skins, and scans all user skin folders.
     */
    public synchronized void reload() {
        try {
            Files.createDirectories(skinsDir);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Failed to create skins directory: " + skinsDir, e);
        }

        if (Files.isDirectory(skinsDir)) {
            autoExtractDroppedOskArchives();
        }

        List<SkinDescriptor> userSkins = new ArrayList<>();
        Map<String, Map<String, Path>> newFileIndexes = new HashMap<>();

        if (Files.isDirectory(skinsDir)) {
            try (Stream<Path> children = Files.list(skinsDir)) {
                List<Path> dirs = children
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(Files::isDirectory)
                    .toList();

                for (Path dir : dirs) {
                    Path leaf = dir.getFileName();
                    if (leaf == null) {
                        continue;
                    }
                    String folderName = leaf.toString();
                    if (folderName.isBlank() || folderName.startsWith(".")) {
                        continue;
                    }
                    try {
                        Map<String, Path> fileIndex = indexSkinDirectory(dir);
                        SkinIni ini = loadSkinIni(fileIndex);
                        String id = "user:" + folderName;
                        String displayName = !ini.name().isBlank() ? ini.name() : folderName;
                        SkinDescriptor descriptor = new SkinDescriptor(
                            id,
                            displayName,
                            ini.author(),
                            false,
                            "",
                            dir.toAbsolutePath().normalize(),
                            ini
                        );
                        userSkins.add(descriptor);
                        newFileIndexes.put(id, fileIndex);
                    } catch (Exception e) {
                        LOGGER.log(Level.WARNING, "Skipping unreadable skin folder: " + dir, e);
                    }
                }
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Error listing skins directory: " + skinsDir, e);
            }
        }

        userSkins.sort(Comparator
            .comparing((SkinDescriptor s) -> s.name().toLowerCase(Locale.ROOT))
            .thenComparing(SkinDescriptor::id));

        List<SkinDescriptor> combined = new ArrayList<>(BUILTIN_SKINS.size() + userSkins.size());
        combined.addAll(BUILTIN_SKINS);
        combined.addAll(userSkins);

        this.skins = List.copyOf(combined);
        this.skinsById = mapById(combined);
        this.fileIndexBySkinId = Map.copyOf(newFileIndexes);
    }

    public List<SkinDescriptor> listAll() {
        return skins;
    }

    public SkinDescriptor findById(String id) {
        if (id != null && !id.isBlank()) {
            SkinDescriptor found = skinsById.get(id);
            if (found != null) {
                return found;
            }
            for (SkinDescriptor s : skins) {
                if (s.id().equalsIgnoreCase(id) || s.name().equalsIgnoreCase(id)) {
                    return s;
                }
            }
        }
        return skinsById.getOrDefault(DEFAULT_SKIN_ID, BUILTIN_SKINS.get(0));
    }

    /**
     * Safely extracts an {@code .osk} archive into {@code skinsDir/<cleanName>/} with zip-slip
     * and zip-bomb protection, unwrapping a single nested root folder if present, reloads,
     * and returns the imported {@link SkinDescriptor}.
     */
    public synchronized Optional<SkinDescriptor> importOsk(Path oskFile) throws IOException {
        Files.createDirectories(skinsDir);
        if (oskFile == null) {
            return Optional.empty();
        }
        Path source = oskFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source) || Files.isSymbolicLink(source)) {
            return Optional.empty();
        }
        Path fileNamePath = source.getFileName();
        if (fileNamePath == null) {
            return Optional.empty();
        }

        String cleanName = sanitizeSkinFolderName(stripOskExtension(fileNamePath.toString()));
        Path targetDir = resolveSafelyInside(skinsDir, cleanName);
        if (targetDir == null) {
            return Optional.empty();
        }

        if (!extractOskSafely(source, targetDir)) {
            return Optional.empty();
        }

        reload();
        return Optional.ofNullable(skinsById.get("user:" + cleanName));
    }

    /**
     * Resolves a skin texture by base name (case-insensitive), preferring {@code @2x.png} over
     * {@code .png}, with fallback to {@code .jpg}/{@code .jpeg}. Safely supports prefix paths
     * containing {@code /} or {@code \}.
     */
    public Optional<ResolvedTexture> resolveTexture(SkinDescriptor skin, String baseName) {
        if (skin == null || skin.builtin() || skin.skinDir() == null || baseName == null || baseName.isBlank()) {
            return Optional.empty();
        }
        String normalized = normalizeAssetBaseName(baseName);
        if (normalized == null) {
            return Optional.empty();
        }
        // Strip accidental extension or @2x suffix if caller passed one
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            lower = lower.substring(0, lower.length() - 4);
        } else if (lower.endsWith(".jpg")) {
            lower = lower.substring(0, lower.length() - 4);
        } else if (lower.endsWith(".jpeg")) {
            lower = lower.substring(0, lower.length() - 5);
        }
        if (lower.endsWith("@2x")) {
            lower = lower.substring(0, lower.length() - 3);
        }
        if (lower.isEmpty()) {
            return Optional.empty();
        }

        Map<String, Path> index = getOrBuildIndex(skin);
        Path match = lookupExisting(index, lower + "@2x.png");
        if (match != null) {
            return Optional.of(new ResolvedTexture(match, true));
        }
        match = lookupExisting(index, lower + ".png");
        if (match != null) {
            return Optional.of(new ResolvedTexture(match, false));
        }
        match = lookupExisting(index, lower + "@2x.jpg");
        if (match != null) {
            return Optional.of(new ResolvedTexture(match, true));
        }
        match = lookupExisting(index, lower + ".jpg");
        if (match != null) {
            return Optional.of(new ResolvedTexture(match, false));
        }
        match = lookupExisting(index, lower + "@2x.jpeg");
        if (match != null) {
            return Optional.of(new ResolvedTexture(match, true));
        }
        match = lookupExisting(index, lower + ".jpeg");
        if (match != null) {
            return Optional.of(new ResolvedTexture(match, false));
        }
        return Optional.empty();
    }

    /**
     * Resolves a skin texture following osu!'s animated-over-static precedence:
     * checks {@code <baseName>-0}, then {@code <baseName>0}, then un-numbered {@code <baseName>}.
     * This ensures skins like WhiteCat (which ship 1x1 transparent {@code hit100.png} alongside
     * real animated {@code hit100-0@2x.png}) resolve the real artwork instead of the 1x1 dummy.
     */
    public Optional<ResolvedTexture> resolveTextureOrFirstFrame(SkinDescriptor skin, String baseName) {
        if (skin == null || skin.builtin() || skin.skinDir() == null || baseName == null || baseName.isBlank()) {
            return Optional.empty();
        }
        String normalized = normalizeAssetBaseName(baseName);
        if (normalized == null) {
            return Optional.empty();
        }
        String cleanBase = stripTextureSuffix(normalized);
        if (cleanBase.isEmpty()) {
            return Optional.empty();
        }
        Optional<ResolvedTexture> hyphenZero = resolveTexture(skin, cleanBase + "-0");
        if (hyphenZero.isPresent()) {
            return hyphenZero;
        }
        Optional<ResolvedTexture> plainZero = resolveTexture(skin, cleanBase + "0");
        if (plainZero.isPresent()) {
            return plainZero;
        }
        return resolveTexture(skin, cleanBase);
    }

    /**
     * Resolves sequential animation frames ({@code <baseName>-0..N} or {@code <baseName>0..N}),
     * falling back to a 1-element list with un-numbered {@code <baseName>} if not animated.
     * Useful when frame 0 is an empty fade-in frame (e.g. {@code followpoint-0.png}).
     */
    public List<ResolvedTexture> resolveAnimationFrames(SkinDescriptor skin, String baseName, int maxFrames) {
        if (skin == null || skin.builtin() || skin.skinDir() == null
            || baseName == null || baseName.isBlank() || maxFrames <= 0) {
            return List.of();
        }
        String normalized = normalizeAssetBaseName(baseName);
        if (normalized == null) {
            return List.of();
        }
        String cleanBase = stripTextureSuffix(normalized);
        if (cleanBase.isEmpty()) {
            return List.of();
        }

        int limit = Math.min(maxFrames, 256);
        Optional<ResolvedTexture> hyphen0 = resolveTexture(skin, cleanBase + "-0");
        if (hyphen0.isPresent()) {
            return collectFrames(skin, cleanBase + "-", hyphen0.get(), limit);
        }
        Optional<ResolvedTexture> plain0 = resolveTexture(skin, cleanBase + "0");
        if (plain0.isPresent()) {
            return collectFrames(skin, cleanBase, plain0.get(), limit);
        }
        return resolveTexture(skin, cleanBase).map(List::of).orElse(List.of());
    }

    private List<ResolvedTexture> collectFrames(
        SkinDescriptor skin,
        String prefix,
        ResolvedTexture frame0,
        int limit
    ) {
        List<ResolvedTexture> frames = new ArrayList<>();
        frames.add(frame0);
        for (int i = 1; i < limit; i++) {
            Optional<ResolvedTexture> next = resolveTexture(skin, prefix + i);
            if (next.isEmpty()) {
                break;
            }
            frames.add(next.get());
        }
        return List.copyOf(frames);
    }

    private static String stripTextureSuffix(String normalized) {
        String lower = normalized.toLowerCase(Locale.ROOT);
        int end = normalized.length();
        if (lower.endsWith(".png") || lower.endsWith(".jpg")) {
            end -= 4;
            lower = lower.substring(0, end);
        } else if (lower.endsWith(".jpeg")) {
            end -= 5;
            lower = lower.substring(0, end);
        }
        if (lower.endsWith("@2x")) {
            end -= 3;
        }
        return normalized.substring(0, Math.max(0, end));
    }

    /**
     * Resolves a skin hitsound/effect file across candidate base names in priority order,
     * checking {@code .wav}, {@code .ogg}, and {@code .mp3} case-insensitively.
     */
    public Optional<Path> resolveSound(SkinDescriptor skin, String... candidateBaseNames) {
        if (skin == null || skin.builtin() || skin.skinDir() == null
            || candidateBaseNames == null || candidateBaseNames.length == 0) {
            return Optional.empty();
        }
        Map<String, Path> index = getOrBuildIndex(skin);
        for (String candidate : candidateBaseNames) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            String normalized = normalizeAssetBaseName(candidate);
            if (normalized == null) {
                continue;
            }
            String lower = normalized.toLowerCase(Locale.ROOT);
            for (String ext : SOUND_EXTENSIONS) {
                if (lower.endsWith(ext)) {
                    lower = lower.substring(0, lower.length() - ext.length());
                    break;
                }
            }
            if (lower.isEmpty()) {
                continue;
            }
            for (String ext : SOUND_EXTENSIONS) {
                Path found = lookupExisting(index, lower + ext);
                if (found != null) {
                    return Optional.of(found);
                }
            }
        }
        return Optional.empty();
    }

    private void autoExtractDroppedOskArchives() {
        try (Stream<Path> children = Files.list(skinsDir)) {
            List<Path> oskFiles = children
                .filter(p -> !Files.isSymbolicLink(p))
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName() != null && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".osk"))
                .toList();

            for (Path osk : oskFiles) {
                String cleanName = sanitizeSkinFolderName(stripOskExtension(osk.getFileName().toString()));
                Path targetDir = resolveSafelyInside(skinsDir, cleanName);
                if (targetDir == null) {
                    continue;
                }
                if (Files.isDirectory(targetDir) && !isDirectoryEmptyQuiet(targetDir)) {
                    continue;
                }
                try {
                    extractOskSafely(osk, targetDir);
                } catch (Exception e) {
                    LOGGER.log(Level.WARNING, "Skipping malformed .osk archive in skinsDir: " + osk, e);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Error scanning .osk files in skins directory: " + skinsDir, e);
        }
    }

    private static boolean extractOskSafely(Path oskFile, Path targetDir) throws IOException {
        try (ZipFile zipFile = openZipLenient(oskFile)) {
            List<ZipEntry> fileEntries = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            long declaredTotal = 0L;

            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String rawName = entry.getName();
                if (!isSafeZipEntryName(rawName)) {
                    LOGGER.log(Level.WARNING, "Rejected zip-slip entry in .osk: " + rawName);
                    return false;
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String norm = rawName.replace('\\', '/');
                if (norm.startsWith("__MACOSX/") || norm.endsWith("/.DS_Store") || norm.equals(".DS_Store")) {
                    continue;
                }
                fileEntries.add(entry);
                if (fileEntries.size() > MAX_OSK_FILES) {
                    LOGGER.log(Level.WARNING, "Rejected .osk exceeding file count limit: " + oskFile);
                    return false;
                }
                long size = entry.getSize();
                if (size > MAX_OSK_SINGLE_FILE_BYTES) {
                    LOGGER.log(Level.WARNING, "Rejected oversized entry in .osk: " + rawName);
                    return false;
                }
                if (size > 0) {
                    declaredTotal += size;
                    if (declaredTotal > MAX_OSK_TOTAL_BYTES) {
                        LOGGER.log(Level.WARNING, "Rejected oversized .osk archive: " + oskFile);
                        return false;
                    }
                }
            }

            if (fileEntries.isEmpty()) {
                return false;
            }

            String commonPrefix = detectSingleNestedRootFolder(fileEntries);
            Path normalizedTarget = targetDir.toAbsolutePath().normalize();
            Files.createDirectories(normalizedTarget);

            long writtenTotal = 0L;
            byte[] buf = new byte[8192];

            for (ZipEntry entry : fileEntries) {
                String rel = entry.getName().replace('\\', '/');
                if (!commonPrefix.isEmpty() && rel.startsWith(commonPrefix)) {
                    rel = rel.substring(commonPrefix.length());
                }
                if (rel.isEmpty() || !isSafeZipEntryName(rel)) {
                    continue;
                }
                Path dest = normalizedTarget.resolve(rel).normalize();
                if (!dest.startsWith(normalizedTarget) || dest.equals(normalizedTarget)) {
                    return false;
                }
                Path parent = dest.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }

                long entryWritten = 0L;
                try (InputStream in = zipFile.getInputStream(entry);
                     OutputStream out = Files.newOutputStream(dest)) {
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        entryWritten += read;
                        writtenTotal += read;
                        if (entryWritten > MAX_OSK_SINGLE_FILE_BYTES || writtenTotal > MAX_OSK_TOTAL_BYTES) {
                            throw new IOException("Extracted .osk exceeded size safety limit");
                        }
                        out.write(buf, 0, read);
                    }
                }
            }
            return true;
        } catch (IllegalArgumentException e) {
            LOGGER.log(Level.WARNING, "Invalid zip encoding in .osk: " + oskFile, e);
            return false;
        }
    }

    private static String detectSingleNestedRootFolder(List<ZipEntry> fileEntries) {
        String candidateRoot = null;
        for (ZipEntry entry : fileEntries) {
            String norm = entry.getName().replace('\\', '/');
            int slash = norm.indexOf('/');
            if (slash <= 0 || slash == norm.length() - 1) {
                // Found a file directly at zip root -> do not unwrap
                return "";
            }
            String root = norm.substring(0, slash + 1);
            if (candidateRoot == null) {
                candidateRoot = root;
            } else if (!candidateRoot.equals(root)) {
                return "";
            }
        }
        return candidateRoot == null ? "" : candidateRoot;
    }

    private Map<String, Path> getOrBuildIndex(SkinDescriptor skin) {
        Map<String, Path> cached = fileIndexBySkinId.get(skin.id());
        if (cached != null) {
            return cached;
        }
        if (skin.skinDir() == null || !Files.isDirectory(skin.skinDir())) {
            return Map.of();
        }
        try {
            return indexSkinDirectory(skin.skinDir());
        } catch (IOException e) {
            return Map.of();
        }
    }

    private static Map<String, Path> indexSkinDirectory(Path skinDir) throws IOException {
        Path normalizedRoot = skinDir.toAbsolutePath().normalize();
        Map<String, Path> index = new HashMap<>();
        try (Stream<Path> walk = Files.walk(normalizedRoot, MAX_INDEX_DEPTH)) {
            walk.filter(p -> !Files.isSymbolicLink(p))
                .filter(Files::isRegularFile)
                .forEach(file -> {
                    Path rel = normalizedRoot.relativize(file);
                    String key = rel.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                    index.putIfAbsent(key, file);
                });
        }
        return Map.copyOf(index);
    }

    private static SkinIni loadSkinIni(Map<String, Path> fileIndex) {
        Path iniPath = lookupExisting(fileIndex, "skin.ini");
        if (iniPath == null) {
            return SkinIni.defaults();
        }
        try {
            return SkinIni.parse(iniPath);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to parse skin.ini at " + iniPath + ", using defaults", e);
            return SkinIni.defaults();
        }
    }

    private static Path lookupExisting(Map<String, Path> index, String lowerRelPath) {
        Path candidate = index.get(lowerRelPath);
        if (candidate != null && Files.isRegularFile(candidate)) {
            return candidate;
        }
        return null;
    }

    private static String normalizeAssetBaseName(String raw) {
        String norm = raw.trim().replace('\\', '/');
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        if (norm.isEmpty() || norm.indexOf('\0') >= 0 || norm.indexOf(':') >= 0) {
            return null;
        }
        String[] segments = norm.split("/");
        StringBuilder cleaned = new StringBuilder();
        for (String seg : segments) {
            if (seg.isEmpty() || seg.equals(".")) {
                continue;
            }
            if (seg.equals("..")) {
                return null;
            }
            if (!cleaned.isEmpty()) {
                cleaned.append('/');
            }
            cleaned.append(seg);
        }
        return cleaned.isEmpty() ? null : cleaned.toString();
    }

    private static ZipFile openZipLenient(Path zipPath) throws IOException {
        try {
            return new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException | IOException utf8Failure) {
            try {
                return new ZipFile(zipPath.toFile(), Charset.forName("IBM437"));
            } catch (IllegalArgumentException | IOException cp437Failure) {
                return new ZipFile(zipPath.toFile(), StandardCharsets.ISO_8859_1);
            }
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
        Path dummyRoot = Path.of("osk_sandbox_root").toAbsolutePath().normalize();
        try {
            Path resolved = dummyRoot.resolve(entryName.replace('\\', '/')).normalize();
            return resolved.startsWith(dummyRoot) && !resolved.equals(dummyRoot);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private static String stripOskExtension(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".osk") || lower.endsWith(".zip")) {
            return filename.substring(0, filename.length() - 4);
        }
        return filename;
    }

    private static String sanitizeSkinFolderName(String raw) {
        if (raw == null) {
            return "imported_skin";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == '<' || c == '>' || c == ':' || c == '"'
                || c == '/' || c == '\\' || c == '|' || c == '?' || c == '*') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        while (cleaned.endsWith(".") || cleaned.endsWith(" ")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1);
        }
        cleaned = cleaned.trim();
        if (cleaned.isEmpty() || cleaned.equals(".") || cleaned.equals("..")) {
            return "imported_skin";
        }
        if (cleaned.length() > 96) {
            cleaned = cleaned.substring(0, 96).trim();
        }
        return cleaned.isEmpty() ? "imported_skin" : cleaned;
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

    private static boolean isDirectoryEmptyQuiet(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.findAny().isEmpty();
        } catch (IOException e) {
            return true;
        }
    }

    private static Map<String, SkinDescriptor> mapById(List<SkinDescriptor> list) {
        Map<String, SkinDescriptor> map = new HashMap<>(list.size() * 2);
        for (SkinDescriptor s : list) {
            map.put(s.id(), s);
        }
        return Map.copyOf(map);
    }
}
