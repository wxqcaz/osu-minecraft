package com.mcosu.audio.decode;

import com.mcosu.audio.api.AudioDecoder;
import com.mcosu.audio.api.BuiltinTrackProvider;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.core.model.AudioSourceRef;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Loads and decodes beatmap audio tracks (procedural built-ins, loose files, or .osz archive entries)
 * as well as custom osu! skin hitsound files, with magic-byte sniffing, UTF-8/ISO-8859-1 zip
 * fallback, an async daemon executor, and a bounded 1-track LRU cache.
 */
public final class AudioTrackLoader implements AutoCloseable {
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);
    private static final long MAX_EFFECT_FILE_BYTES = 16L * 1024L * 1024L;
    private static final int MAX_EFFECT_FRAMES = 5 * PcmTrack.STANDARD_SAMPLE_RATE; // 5-second cap

    private final BuiltinTrackProvider builtins;
    private final WavAudioDecoder wavDecoder;
    private final Mp3AudioDecoder mp3Decoder;
    private final OggAudioDecoder oggDecoder;
    private final List<AudioDecoder> decoders;
    private final ExecutorService executor;
    private final Object cacheLock = new Object();
    private final ConcurrentHashMap<AudioSourceRef, CompletableFuture<PcmTrack>> inFlight = new ConcurrentHashMap<>();

    private AudioSourceRef cachedRef;
    private PcmTrack cachedTrack;
    private volatile boolean closed = false;

    public AudioTrackLoader(BuiltinTrackProvider builtins) {
        this.builtins = builtins;
        this.wavDecoder = new WavAudioDecoder();
        this.mp3Decoder = new Mp3AudioDecoder();
        this.oggDecoder = new OggAudioDecoder();
        this.decoders = List.of(wavDecoder, mp3Decoder, oggDecoder);
        this.executor = Executors.newFixedThreadPool(2, runnable -> {
            Thread t = new Thread(runnable, "McOsu-AudioDecode-" + THREAD_COUNTER.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Loads and decodes the referenced audio track synchronously, populating the 1-track cache.
     */
    public PcmTrack loadSync(AudioSourceRef ref) throws IOException {
        Objects.requireNonNull(ref, "AudioSourceRef must not be null");

        synchronized (cacheLock) {
            if (ref.equals(cachedRef) && cachedTrack != null) {
                return cachedTrack;
            }
        }

        PcmTrack loaded = switch (ref) {
            case AudioSourceRef.BuiltinRef(String trackId) -> loadBuiltin(trackId);
            case AudioSourceRef.FileRef(Path filePath) -> loadFile(filePath);
            case AudioSourceRef.ZipEntryRef(Path zipPath, String entryName) -> loadZipEntry(zipPath, entryName);
        };

        synchronized (cacheLock) {
            if (!closed) {
                cachedRef = ref;
                cachedTrack = loaded;
            }
        }
        return loaded;
    }

    /**
     * Loads and decodes the referenced audio track asynchronously on a background daemon thread,
     * deduplicating concurrent in-flight loads for the same {@link AudioSourceRef}.
     * Never throws unchecked errors out of the worker thread.
     */
    public CompletableFuture<PcmTrack> loadAsync(AudioSourceRef ref) {
        Objects.requireNonNull(ref, "AudioSourceRef must not be null");
        synchronized (cacheLock) {
            if (ref.equals(cachedRef) && cachedTrack != null) {
                return CompletableFuture.completedFuture(cachedTrack);
            }
        }
        if (closed) {
            return CompletableFuture.failedFuture(new IOException("AudioTrackLoader is closed"));
        }

        CompletableFuture<PcmTrack> existing = inFlight.get(ref);
        if (existing != null) {
            return existing;
        }

        CompletableFuture<PcmTrack> created = new CompletableFuture<>();
        CompletableFuture<PcmTrack> raced = inFlight.putIfAbsent(ref, created);
        if (raced != null) {
            return raced;
        }

        if (closed) {
            inFlight.remove(ref, created);
            created.completeExceptionally(new IOException("AudioTrackLoader is closed"));
            return created;
        }

        try {
            executor.execute(() -> {
                try {
                    created.complete(loadSync(ref));
                } catch (IOException e) {
                    created.completeExceptionally(e);
                } catch (RuntimeException | LinkageError e) {
                    created.completeExceptionally(new IOException("Audio decode failed for " + ref, e));
                } finally {
                    inFlight.remove(ref, created);
                }
            });
        } catch (RejectedExecutionException e) {
            inFlight.remove(ref, created);
            created.completeExceptionally(new IOException("AudioTrackLoader executor unavailable", e));
        }
        return created;
    }

    /**
     * Decodes a custom skin hitsound file ({@code .wav}, {@code .ogg}, or {@code .mp3}) into a
     * 44.1 kHz stereo {@link PcmTrack} capped at 5 seconds. Swallows corrupt/unreadable audio
     * gracefully, returning {@link Optional#empty()}.
     */
    public Optional<PcmTrack> decodeSoundEffect(Path soundFile) {
        if (soundFile == null) {
            return Optional.empty();
        }
        try {
            if (!Files.isRegularFile(soundFile)) {
                return Optional.empty();
            }
            long size = Files.size(soundFile);
            if (size <= 0L || size > MAX_EFFECT_FILE_BYTES) {
                return Optional.empty();
            }
            byte[] bytes = Files.readAllBytes(soundFile);
            String filename = soundFile.getFileName() != null ? soundFile.getFileName().toString() : "effect";
            PcmTrack decoded = decodeBytesWithFallback(bytes, filename);
            return Optional.of(capEffectDuration(decoded));
        } catch (IOException | RuntimeException | LinkageError e) {
            return Optional.empty();
        }
    }

    public void clearCache() {
        synchronized (cacheLock) {
            cachedRef = null;
            cachedTrack = null;
        }
    }

    @Override
    public void close() {
        closed = true;
        clearCache();
        for (CompletableFuture<PcmTrack> pending : inFlight.values()) {
            pending.completeExceptionally(new IOException("AudioTrackLoader closed"));
        }
        inFlight.clear();
        executor.shutdownNow();
    }

    private PcmTrack loadBuiltin(String trackId) throws IOException {
        if (builtins == null) {
            throw new IOException("No BuiltinTrackProvider configured for built-in track: " + trackId);
        }
        try {
            PcmTrack track = builtins.synthesizeTrack(trackId);
            if (track == null) {
                throw new IOException("Built-in track not found: " + trackId);
            }
            return track;
        } catch (IllegalArgumentException e) {
            throw new IOException("Unknown built-in track: " + trackId, e);
        }
    }

    private PcmTrack loadFile(Path filePath) throws IOException {
        if (filePath == null || !Files.isRegularFile(filePath)) {
            throw new IOException("Audio file not found: " + filePath);
        }
        String filename = filePath.getFileName() != null ? filePath.getFileName().toString() : "";
        byte[] bytes = Files.readAllBytes(filePath);
        return decodeBytesWithFallback(bytes, filename);
    }

    private PcmTrack loadZipEntry(Path zipPath, String entryName) throws IOException {
        if (zipPath == null || !Files.isRegularFile(zipPath)) {
            throw new IOException("Archive not found: " + zipPath);
        }
        if (entryName == null || entryName.isBlank()) {
            throw new IOException("Empty zip audio entry name in: " + zipPath);
        }

        try (ZipFile zip = openZipWithCharsetFallback(zipPath)) {
            ZipEntry entry = findZipEntryCaseInsensitive(zip, entryName);
            if (entry == null) {
                throw new IOException("Audio entry '" + entryName + "' not found in archive: " + zipPath);
            }
            byte[] bytes;
            try (InputStream in = zip.getInputStream(entry)) {
                bytes = in.readAllBytes();
            }
            return decodeBytesWithFallback(bytes, entry.getName());
        } catch (IllegalArgumentException e) {
            throw new IOException("Malformed zip archive: " + zipPath, e);
        }
    }

    /**
     * Opens a .osz zip archive using UTF-8 first, falling back to ISO-8859-1 for legacy
     * Shift-JIS / CP437 / Windows-1252 archives that otherwise throw {@link IllegalArgumentException}.
     */
    private static ZipFile openZipWithCharsetFallback(Path zipPath) throws IOException {
        try {
            return new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8);
        } catch (ZipException | IllegalArgumentException utf8Failure) {
            try {
                return new ZipFile(zipPath.toFile(), StandardCharsets.ISO_8859_1);
            } catch (IllegalArgumentException isoFailure) {
                throw new IOException("Failed to open archive with UTF-8 or ISO-8859-1: " + zipPath, isoFailure);
            }
        }
    }

    /**
     * Sniffs magic bytes first (real osu! .osz files often misname .ogg as .mp3 or vice versa),
     * then falls back to filename extension and remaining decoders.
     */
    private PcmTrack decodeBytesWithFallback(byte[] bytes, String filename) throws IOException {
        if (bytes == null || bytes.length == 0) {
            throw new IOException("Empty audio stream: " + filename);
        }

        List<AudioDecoder> candidates = new ArrayList<>(3);
        AudioDecoder byMagic = sniffDecoderByMagic(bytes);
        if (byMagic != null) {
            candidates.add(byMagic);
        }
        AudioDecoder byExt = findDecoderByExtension(filename);
        if (byExt != null && !candidates.contains(byExt)) {
            candidates.add(byExt);
        }
        if (candidates.isEmpty()) {
            throw new IOException("Unsupported audio format (expected .wav, .mp3, or .ogg): " + filename);
        }
        for (AudioDecoder fallback : decoders) {
            if (!candidates.contains(fallback)) {
                candidates.add(fallback);
            }
        }

        IOException lastError = null;
        for (AudioDecoder decoder : candidates) {
            try {
                return decoder.decode(new ByteArrayInputStream(bytes), filename);
            } catch (IOException e) {
                lastError = e;
            } catch (RuntimeException | LinkageError e) {
                lastError = new IOException("Decoder " + decoder.getClass().getSimpleName()
                    + " failed for " + filename, e);
            }
        }
        throw lastError != null
            ? lastError
            : new IOException("Failed to decode audio: " + filename);
    }

    private AudioDecoder sniffDecoderByMagic(byte[] b) {
        if (b.length >= 12
            && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
            && b[8] == 'W' && b[9] == 'A' && b[10] == 'V' && b[11] == 'E') {
            return wavDecoder;
        }
        if (b.length >= 4 && b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') {
            return oggDecoder;
        }
        if (b.length >= 3 && b[0] == 'I' && b[1] == 'D' && b[2] == '3') {
            return mp3Decoder;
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0) {
            return mp3Decoder;
        }
        return null;
    }

    private AudioDecoder findDecoderByExtension(String filename) {
        if (filename == null || filename.isBlank()) {
            return null;
        }
        for (AudioDecoder decoder : decoders) {
            if (decoder.supports(filename)) {
                return decoder;
            }
        }
        return null;
    }

    private static PcmTrack capEffectDuration(PcmTrack track) {
        if (track == null || track.isEmpty()) {
            return PcmTrack.silence(0, PcmTrack.STANDARD_SAMPLE_RATE);
        }
        if (track.frameCount() <= MAX_EFFECT_FRAMES) {
            return track;
        }
        short[] capped = Arrays.copyOf(track.interleavedStereo(), MAX_EFFECT_FRAMES * 2);
        // Apply smooth 20 ms fade-out at truncation boundary to prevent clicks
        int fadeFrames = Math.min(MAX_EFFECT_FRAMES, (PcmTrack.STANDARD_SAMPLE_RATE * 20) / 1000);
        int fadeStart = MAX_EFFECT_FRAMES - fadeFrames;
        for (int i = fadeStart; i < MAX_EFFECT_FRAMES; i++) {
            float gain = (MAX_EFFECT_FRAMES - i) / (float) fadeFrames;
            capped[i * 2] = (short) Math.round(capped[i * 2] * gain);
            capped[i * 2 + 1] = (short) Math.round(capped[i * 2 + 1] * gain);
        }
        return new PcmTrack(capped, track.sampleRate());
    }

    private static ZipEntry findZipEntryCaseInsensitive(ZipFile zip, String requestedName) {
        // 1. Exact lookup
        ZipEntry exact = zip.getEntry(requestedName);
        if (exact != null && !exact.isDirectory()) {
            return exact;
        }

        // 2. Normalized path case-insensitive lookup, falling back to basename match
        String targetNorm = normalizeZipPath(requestedName);
        String targetBase = baseName(targetNorm);
        ZipEntry basenameFallback = null;

        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry candidate = entries.nextElement();
            if (candidate.isDirectory()) {
                continue;
            }
            String candNorm = normalizeZipPath(candidate.getName());
            if (candNorm.equals(targetNorm)) {
                return candidate;
            }
            if (basenameFallback == null && baseName(candNorm).equals(targetBase)) {
                basenameFallback = candidate;
            }
        }
        return basenameFallback;
    }

    private static String normalizeZipPath(String path) {
        String s = path.replace('\\', '/').trim();
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        return s.toLowerCase(Locale.ROOT);
    }

    private static String baseName(String normalizedPath) {
        int slash = normalizedPath.lastIndexOf('/');
        return slash >= 0 ? normalizedPath.substring(slash + 1) : normalizedPath;
    }
}
