package com.mcosu.audio;

import com.mcosu.audio.api.BuiltinMapSource;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.audio.api.SoundEffect;
import com.mcosu.audio.decode.AudioTrackLoader;
import com.mcosu.audio.decode.Mp3AudioDecoder;
import com.mcosu.audio.decode.OggAudioDecoder;
import com.mcosu.audio.decode.WavAudioDecoder;
import com.mcosu.audio.mixer.HitsoundSynth;
import com.mcosu.audio.mixer.PcmMixerAudioEngine;
import com.mcosu.builtin.BuiltinBeatmapPack;
import com.mcosu.core.model.AudioSourceRef;
import com.mcosu.core.model.HitSoundMask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Headless unit tests covering hitsound synthesis, custom skin hitsound swapping, PCM audio mixer
 * lifecycle & edge cases, WAV/MP3/OGG decoding & hardening, AudioTrackLoader (including
 * case-insensitive/ISO-8859-1 zip lookup and magic-byte sniffing), and all 5 built-in songs.
 */
class AudioAndBuiltinTest {

    @Test
    void hitsoundSynthGeneratesNonSilentStereoBuffersForEverySoundEffect() {
        for (SoundEffect effect : SoundEffect.values()) {
            short[] pcm = HitsoundSynth.synthesize(effect);
            assertNotNull(pcm, "Null PCM for " + effect);
            assertTrue(pcm.length >= 200 && pcm.length % 2 == 0,
                "Expected valid stereo PCM for " + effect + ", got length " + pcm.length);

            int peak = 0;
            double sumSq = 0.0;
            for (short s : pcm) {
                int abs = Math.abs((int) s);
                if (abs > peak) {
                    peak = abs;
                }
                sumSq += (double) s * s;
            }
            double rms = Math.sqrt(sumSq / pcm.length);
            assertTrue(peak > 1000, "Effect " + effect + " peak too low: " + peak);
            assertTrue(rms > 80.0, "Effect " + effect + " RMS too low: " + rms);
        }

        // Verify SLIDER_SLIDE wraps smoothly with no large discontinuity click at loop boundary
        short[] slide = HitsoundSynth.synthesize(SoundEffect.SLIDER_SLIDE);
        int lastL = slide[slide.length - 2];
        int firstL = slide[0];
        int lastR = slide[slide.length - 1];
        int firstR = slide[1];
        assertTrue(Math.abs(lastL - firstL) < 2500, "SLIDER_SLIDE left loop discontinuity too large");
        assertTrue(Math.abs(lastR - firstR) < 2500, "SLIDER_SLIDE right loop discontinuity too large");
    }

    @Test
    void allFiveBuiltinTracksSynthesizeCleanBoundedNonSilentPcmAndValidOsuCharts() {
        BuiltinBeatmapPack pack = new BuiltinBeatmapPack();
        List<BuiltinMapSource> maps = pack.getBuiltinMapSources();
        assertEquals(5, maps.size(), "Expected 5 built-in beatmaps");

        Set<String> expectedIds = Set.of(
            BuiltinBeatmapPack.ID_BLOCKY_SUNRISE,
            BuiltinBeatmapPack.ID_REDSTONE_PULSE,
            BuiltinBeatmapPack.ID_ENDER_DRIFT,
            BuiltinBeatmapPack.ID_NETHER_OVERDRIVE,
            BuiltinBeatmapPack.ID_DIAMOND_ASCENT
        );
        for (BuiltinMapSource map : maps) {
            assertTrue(expectedIds.contains(map.id()), "Unexpected built-in ID: " + map.id());
            assertEquals(map.id(), map.trackId());

            long startNs = System.nanoTime();
            PcmTrack track = pack.synthesizeTrack(map.trackId());
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            assertNotNull(track);
            assertEquals(PcmTrack.STANDARD_SAMPLE_RATE, track.sampleRate());
            assertEquals(0, track.interleavedStereo().length % 2);
            assertTrue(track.durationMs() >= 44_000.0 && track.durationMs() <= 75_000.0,
                "Unexpected duration for " + map.id() + ": " + track.durationMs() + " ms");
            assertTrue(elapsedMs < 3000L,
                "Synthesis too slow for " + map.id() + ": " + elapsedMs + " ms");

            // Check audio bounds & non-silence
            short[] pcm = track.interleavedStereo();
            int peak = 0;
            double sumSq = 0.0;
            for (short s : pcm) {
                int abs = Math.abs((int) s);
                if (abs > peak) {
                    peak = abs;
                }
                sumSq += (double) s * s;
            }
            double rms = Math.sqrt(sumSq / pcm.length);
            assertTrue(peak > 12_000, "Track " + map.id() + " peak too quiet: " + peak);
            assertTrue(rms > 1_200.0, "Track " + map.id() + " RMS too quiet: " + rms);

            // Validate .osu v14 structure and hit objects
            validateOsuV14Chart(map.id(), map.osuContent(), track.durationMs());
        }

        assertThrows(IllegalArgumentException.class, () -> pack.synthesizeTrack("nonexistent_track"));
    }

    @Test
    void wavAudioDecoderRoundTripsStereoMonoSilentAndRejectsCorruptHeaders() throws IOException {
        WavAudioDecoder decoder = new WavAudioDecoder();
        assertTrue(decoder.supports("Track.WAV"));
        assertTrue(decoder.supports("song.wave"));
        assertFalse(decoder.supports("song.mp3"));

        // 1. 44.1 kHz 16-bit stereo WAV round-trip
        int frames44k = 4410; // 100 ms
        byte[] stereoBytes = makeStereoToneBytes(frames44k, 440.0, 880.0);
        byte[] stereoWav = wrapPcmAsWav(stereoBytes, new AudioFormat(44100f, 16, 2, true, false), frames44k);
        PcmTrack decodedStereo = decoder.decode(new ByteArrayInputStream(stereoWav), "stereo.wav");
        assertEquals(44100, decodedStereo.sampleRate());
        assertEquals(frames44k, decodedStereo.frameCount());
        assertEquals((short) Math.round(Math.sin(2.0 * Math.PI * 440.0 * (100.0 / 44100.0)) * 20000.0),
            decodedStereo.interleavedStereo()[200]);

        // 2. 22.05 kHz 8-bit unsigned mono WAV -> resampled 44.1 kHz stereo
        int frames22k = 2205; // 100 ms
        byte[] mono8Bytes = new byte[frames22k];
        for (int i = 0; i < frames22k; i++) {
            double t = i / 22050.0;
            int u8 = (int) Math.round(128.0 + Math.sin(2.0 * Math.PI * 500.0 * t) * 100.0);
            mono8Bytes[i] = (byte) Math.clamp(u8, 0, 255);
        }
        byte[] monoWav = wrapPcmAsWav(mono8Bytes, new AudioFormat(22050f, 8, 1, false, false), frames22k);
        PcmTrack decodedMono = decoder.decode(new ByteArrayInputStream(monoWav), "mono8.wav");
        assertEquals(44100, decodedMono.sampleRate());
        assertEquals(4410, decodedMono.frameCount(), 2);
        assertEquals(decodedMono.interleavedStereo()[400], decodedMono.interleavedStereo()[401]);
        assertTrue(Math.abs(decodedMono.interleavedStereo()[400]) > 500 || Math.abs(decodedMono.interleavedStereo()[420]) > 500);

        // 3. Valid 0-frame silent WAV (common in osu! skins to mute default sounds)
        byte[] emptyWav = wrapPcmAsWav(new byte[0], new AudioFormat(44100f, 16, 2, true, false), 0);
        PcmTrack silent = decoder.decode(new ByteArrayInputStream(emptyWav), "silent.wav");
        assertTrue(silent.isEmpty());
        assertEquals(44100, silent.sampleRate());

        // 4. Corrupt headers throw clean checked IOException across all 3 decoders
        byte[] garbage = "NOT_AN_AUDIO_FILE_1234567890".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> decoder.decode(new ByteArrayInputStream(garbage), "corrupt.wav"));
        assertThrows(IOException.class, () -> new Mp3AudioDecoder().decode(new ByteArrayInputStream(garbage), "corrupt.mp3"));
        assertThrows(IOException.class, () -> new OggAudioDecoder().decode(new ByteArrayInputStream(garbage), "corrupt.ogg"));
    }

    @Test
    void audioTrackLoaderSupportsBuiltinFileZipFallbackMagicSniffingAndDecodeSoundEffect(@TempDir Path tempDir)
        throws Exception {
        BuiltinBeatmapPack pack = new BuiltinBeatmapPack();

        int frames = 2205;
        byte[] wavBytes = wrapPcmAsWav(makeStereoToneBytes(frames, 660.0, 660.0),
            new AudioFormat(44100f, 16, 2, true, false), frames);

        Path wavFile = tempDir.resolve("sample.wav");
        Files.write(wavFile, wavBytes);

        // Misnamed WAV saved as .mp3 (real .osz archives frequently misname formats)
        Path misnamedMp3 = tempDir.resolve("misnamed.mp3");
        Files.write(misnamedMp3, wavBytes);

        // Oversized 6-second WAV to verify 5-second decodeSoundEffect cap
        int sixSecFrames = 6 * 44100;
        byte[] longWavBytes = wrapPcmAsWav(makeStereoToneBytes(sixSecFrames, 330.0, 330.0),
            new AudioFormat(44100f, 16, 2, true, false), sixSecFrames);
        Path longSkinSfx = tempDir.resolve("long-hit.wav");
        Files.write(longSkinSfx, longWavBytes);

        // Corrupt skin sound file
        Path corruptSkinSfx = tempDir.resolve("corrupt.wav");
        Files.writeString(corruptSkinSfx, "RIFF_CORRUPT_HEADER_DATA");

        // Case-insensitive + non-UTF-8 (ISO-8859-1) zip archive test
        Path oszFile = tempDir.resolve("testmap.osz");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(oszFile), StandardCharsets.ISO_8859_1)) {
            zos.putNextEntry(new ZipEntry("Audio/MyTrack.WAV"));
            zos.write(wavBytes);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("Café/Song_É.wav"));
            zos.write(wavBytes);
            zos.closeEntry();
        }

        try (AudioTrackLoader loader = new AudioTrackLoader(pack)) {
            PcmTrack fromFile = loader.loadSync(new AudioSourceRef.FileRef(wavFile));
            assertEquals(frames, fromFile.frameCount());

            // Magic-byte sniffing decodes WAV stored with .mp3 extension
            PcmTrack fromMisnamed = loader.loadSync(new AudioSourceRef.FileRef(misnamedMp3));
            assertEquals(frames, fromMisnamed.frameCount());

            // Case-insensitive & basename fallback inside ISO-8859-1 zip
            PcmTrack fromZip = loader.loadSync(new AudioSourceRef.ZipEntryRef(oszFile, "mytrack.wav"));
            assertEquals(frames, fromZip.frameCount());

            PcmTrack fromLatinZip = loader.loadSync(new AudioSourceRef.ZipEntryRef(oszFile, "song_é.wav"));
            assertEquals(frames, fromLatinZip.frameCount());

            // decodeSoundEffect: valid, capped at 5s, misnamed, corrupt, missing
            Optional<PcmTrack> sfxOk = loader.decodeSoundEffect(wavFile);
            assertTrue(sfxOk.isPresent());
            assertEquals(frames, sfxOk.get().frameCount());

            Optional<PcmTrack> sfxCapped = loader.decodeSoundEffect(longSkinSfx);
            assertTrue(sfxCapped.isPresent());
            assertEquals(5 * 44100, sfxCapped.get().frameCount());

            Optional<PcmTrack> sfxMisnamed = loader.decodeSoundEffect(misnamedMp3);
            assertTrue(sfxMisnamed.isPresent());

            assertTrue(loader.decodeSoundEffect(corruptSkinSfx).isEmpty());
            assertTrue(loader.decodeSoundEffect(tempDir.resolve("missing.wav")).isEmpty());
            assertTrue(loader.decodeSoundEffect(null).isEmpty());

            // Async built-in load + cache hit
            AudioSourceRef builtinRef = new AudioSourceRef.BuiltinRef(BuiltinBeatmapPack.ID_BLOCKY_SUNRISE);
            PcmTrack asyncTrack = loader.loadAsync(builtinRef).get(5, TimeUnit.SECONDS);
            assertNotNull(asyncTrack);
            assertFalse(asyncTrack.isEmpty());
            assertSame(asyncTrack, loader.loadSync(builtinRef));
        }
    }

    @Test
    void customSkinHitsoundSwappingAndFallbackWorksThreadSafely() {
        try (PcmMixerAudioEngine engine = new PcmMixerAudioEngine()) {
            short[] defaultHitNormal = engine.getActiveEffectBuffer(SoundEffect.HIT_NORMAL);
            short[] defaultWhistle = engine.getActiveEffectBuffer(SoundEffect.HIT_WHISTLE);
            short[] defaultSlide = engine.getActiveEffectBuffer(SoundEffect.SLIDER_SLIDE);
            assertTrue(defaultHitNormal.length > 0);
            assertTrue(defaultWhistle.length > 0);
            assertTrue(defaultSlide.length > 0);

            // Custom 44.1 kHz HIT_NORMAL + 22.05 kHz HIT_CLAP (resampled) + empty silent SLIDER_SLIDE override
            PcmTrack customNormal = makeToneTrack(40.0, 900.0);
            PcmTrack customClap22k = new PcmTrack(new short[220 * 2], 22050);
            Map<SoundEffect, PcmTrack> skinEffects = new EnumMap<>(SoundEffect.class);
            skinEffects.put(SoundEffect.HIT_NORMAL, customNormal);
            skinEffects.put(SoundEffect.HIT_CLAP, customClap22k);
            skinEffects.put(SoundEffect.SLIDER_SLIDE, PcmTrack.silence(0, 44100));

            engine.setSliderSlideActive(true, 0.7f);
            engine.setCustomEffects(skinEffects);

            // Replaced HIT_NORMAL, resampled HIT_CLAP, muted SLIDER_SLIDE, untouched HIT_WHISTLE
            assertEquals(customNormal.interleavedStereo().length,
                engine.getActiveEffectBuffer(SoundEffect.HIT_NORMAL).length);
            assertEquals(customNormal.interleavedStereo()[10],
                engine.getActiveEffectBuffer(SoundEffect.HIT_NORMAL)[10]);
            assertEquals(440 * 2, engine.getActiveEffectBuffer(SoundEffect.HIT_CLAP).length);
            assertEquals(0, engine.getActiveEffectBuffer(SoundEffect.SLIDER_SLIDE).length);
            assertSame(defaultWhistle, engine.getActiveEffectBuffer(SoundEffect.HIT_WHISTLE));

            // Playing effects & muted slider slide must not throw
            engine.playHitSounds(HitSoundMask.NORMAL | HitSoundMask.CLAP | HitSoundMask.WHISTLE, 0.8f);
            engine.setSliderSlideActive(true, 0.6f);

            // Restore defaults
            engine.resetDefaultEffects();
            assertSame(defaultHitNormal, engine.getActiveEffectBuffer(SoundEffect.HIT_NORMAL));
            assertSame(defaultSlide, engine.getActiveEffectBuffer(SoundEffect.SLIDER_SLIDE));
            engine.setSliderSlideActive(false, 0.0f);
        }
    }

    @Test
    void pcmMixerAudioEnginePlaybackLifecycleAndEdgeCasesWorkHeadlessly() throws InterruptedException {
        PcmTrack tone = makeToneTrack(2000.0, 440.0);
        try (PcmMixerAudioEngine engine = new PcmMixerAudioEngine()) {
            engine.setVolumes(0.6f, 0.7f, 0.8f);

            // Edge cases: null / empty track, negative / NaN / past-EOF play & seek must never throw
            engine.loadTrack(null);
            engine.play(-500.0, 1.0);
            assertFalse(engine.isPlaying());
            assertTrue(engine.getPlaybackPositionMs().isEmpty());
            engine.seekMs(-100.0);
            engine.seekMs(Double.NaN);

            engine.loadTrack(PcmTrack.silence(0, 44100));
            engine.play(0.0, 1.0);
            assertFalse(engine.isPlaying());
            engine.pause();
            engine.resume();
            assertFalse(engine.isPlaying());

            // Valid track lifecycle
            engine.loadTrack(tone);
            assertFalse(engine.isPlaying());
            assertTrue(engine.getPlaybackPositionMs().isEmpty());

            // Play starting past track duration stops cleanly
            engine.play(99_999.0, 1.0);
            assertFalse(engine.isPlaying());

            // Negative & NaN startMs clamp cleanly to 0
            engine.play(-250.0, 1.0);
            assertTrue(engine.isPlaying());
            assertTrue(engine.getPlaybackPositionMs().orElse(-1.0) >= 0.0);
            engine.seekMs(-50.0);
            assertTrue(engine.getPlaybackPositionMs().orElse(-1.0) >= 0.0);

            // Play at 1.0x from 100 ms
            engine.play(100.0, 1.0);
            assertTrue(engine.isPlaying());
            OptionalDouble posStart = engine.getPlaybackPositionMs();
            assertTrue(posStart.isPresent());
            assertTrue(posStart.getAsDouble() >= 95.0);

            // Trigger polyphonic hitsounds + slider slide
            engine.playHitSounds(HitSoundMask.NORMAL | HitSoundMask.WHISTLE | HitSoundMask.CLAP, 0.8f);
            engine.playEffect(SoundEffect.SLIDER_TICK, 0.7f);
            engine.setSliderSlideActive(true, 0.6f);

            // Poll with a bounded deadline so live Windows DirectSound buffer-prime wakeups cannot flake
            OptionalDouble posAfter = OptionalDouble.empty();
            long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(800L);
            while (System.nanoTime() < deadlineNs) {
                Thread.sleep(20L);
                posAfter = engine.getPlaybackPositionMs();
                if (posAfter.isPresent() && posAfter.getAsDouble() > posStart.getAsDouble()) {
                    break;
                }
            }
            assertTrue(posAfter.isPresent());
            assertTrue(posAfter.getAsDouble() > posStart.getAsDouble(),
                "Expected playback position to advance: start=" + posStart.getAsDouble()
                    + " after=" + posAfter.getAsDouble());

            // Pause
            engine.pause();
            assertFalse(engine.isPlaying());
            assertTrue(engine.getPlaybackPositionMs().isEmpty());

            // Resume
            engine.resume();
            assertTrue(engine.isPlaying());
            OptionalDouble posResumed = engine.getPlaybackPositionMs();
            assertTrue(posResumed.isPresent());
            assertTrue(posResumed.getAsDouble() >= posAfter.getAsDouble() - 35.0);

            // Seek and test DT (1.5x) / HT (0.75x) rates
            engine.seekMs(500.0);
            engine.play(500.0, 1.5);
            assertTrue(engine.isPlaying());
            Thread.sleep(45L);
            assertTrue(engine.getPlaybackPositionMs().orElse(0.0) >= 500.0);

            engine.play(250.0, 0.75);
            assertTrue(engine.isPlaying());
            engine.setSliderSlideActive(false, 0.0f);

            // Stop & idempotent close
            engine.stop();
            assertFalse(engine.isPlaying());
            assertTrue(engine.getPlaybackPositionMs().isEmpty());
            engine.close();
            engine.close();
        }
    }

    @Test
    void oggAudioDecoderDecodesValidVorbisRepeatedlyWithoutHeapCorruption() throws IOException {
        byte[] oggBytes = Base64.getDecoder().decode(TEST_OGG_440HZ_B64);
        OggAudioDecoder decoder = new OggAudioDecoder();
        assertTrue(decoder.supports("audio.ogg"));
        assertTrue(decoder.supports("TRACK.OGA"));

        // Run multiple consecutive native STBVorbis decodes to verify LibCStdlib.nfree(memAddress0(decoded))
        // frees the exact malloc base pointer without Windows 0xc0000374 STATUS_HEAP_CORRUPTION.
        for (int i = 0; i < 10; i++) {
            try {
                PcmTrack track = decoder.decode(new ByteArrayInputStream(oggBytes), "test_tone.ogg");
                assertEquals(PcmTrack.STANDARD_SAMPLE_RATE, track.sampleRate());
                assertTrue(track.frameCount() >= 4000 && track.frameCount() <= 7000,
                    "Unexpected OGG frame count: " + track.frameCount());
                int peak = 0;
                for (short s : track.interleavedStereo()) {
                    peak = Math.max(peak, Math.abs((int) s));
                }
                assertTrue(peak > 1_500, "Decoded OGG tone peak too low: " + peak);
            } catch (IOException e) {
                boolean missingNatives = e.getMessage() != null
                    && e.getMessage().contains("LWJGL STBVorbis natives");
                assumeFalse(missingNatives, "Skipping native STBVorbis test (LWJGL natives not on classpath)");
                throw e;
            }
        }
    }

    @Test
    void mp3AudioDecoderDecodesRealId3Mp3AndToleratesTrailingJunk() throws IOException {
        byte[] mp3Bytes = Base64.getDecoder().decode(TEST_MP3_440HZ_B64);
        Mp3AudioDecoder decoder = new Mp3AudioDecoder();
        assertTrue(decoder.supports("Song.MP3"));

        PcmTrack clean = decoder.decode(new ByteArrayInputStream(mp3Bytes), "test_tone.mp3");
        assertEquals(PcmTrack.STANDARD_SAMPLE_RATE, clean.sampleRate());
        assertTrue(clean.frameCount() >= 4000, "Unexpected MP3 frame count: " + clean.frameCount());
        int peak = 0;
        for (short s : clean.interleavedStereo()) {
            peak = Math.max(peak, Math.abs((int) s));
        }
        assertTrue(peak > 1_500, "Decoded MP3 tone peak too low: " + peak);

        // Append trailing corrupt bytes (simulating broken ID3v1 / truncated tail in real .osz archives)
        byte[] withJunk = new byte[mp3Bytes.length + 64];
        System.arraycopy(mp3Bytes, 0, withJunk, 0, mp3Bytes.length);
        for (int i = mp3Bytes.length; i < withJunk.length; i++) {
            withJunk[i] = (byte) (0xA5 ^ i);
        }
        PcmTrack tolerant = decoder.decode(new ByteArrayInputStream(withJunk), "trailing_junk.mp3");
        assertEquals(PcmTrack.STANDARD_SAMPLE_RATE, tolerant.sampleRate());
        assertTrue(tolerant.frameCount() >= 4000);
    }

    @Test
    void audioTrackLoaderDeduplicatesConcurrentAsyncLoads() throws Exception {
        AtomicInteger synthCalls = new AtomicInteger(0);
        CountDownLatch gate = new CountDownLatch(1);
        PcmTrack stubTrack = makeToneTrack(100.0, 440.0);

        com.mcosu.audio.api.BuiltinTrackProvider slowProvider = new com.mcosu.audio.api.BuiltinTrackProvider() {
            @Override
            public List<BuiltinMapSource> getBuiltinMapSources() {
                return List.of();
            }

            @Override
            public PcmTrack synthesizeTrack(String trackId) {
                synthCalls.incrementAndGet();
                try {
                    gate.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return stubTrack;
            }
        };

        try (AudioTrackLoader loader = new AudioTrackLoader(slowProvider)) {
            AudioSourceRef ref = new AudioSourceRef.BuiltinRef("dedup_test");
            CompletableFuture<PcmTrack> f1 = loader.loadAsync(ref);
            CompletableFuture<PcmTrack> f2 = loader.loadAsync(ref);
            CompletableFuture<PcmTrack> f3 = loader.loadAsync(ref);
            assertSame(f1, f2, "Concurrent loadAsync calls for identical ref must share in-flight future");
            assertSame(f1, f3);

            gate.countDown();
            PcmTrack result = f1.get(5, TimeUnit.SECONDS);
            assertSame(stubTrack, result);
            assertEquals(1, synthCalls.get(), "Track should be decoded/synthesized exactly once");
        }
    }

    // 100% original synthetic 0.12s 440 Hz stereo 44.1 kHz Ogg Vorbis tone (4,381 bytes)
    private static final String TEST_OGG_440HZ_B64 =
        "T2dnUwACAAAAAAAAAABCdrgNAAAAAKOmHcoBHgF2b3JiaXMAAAAAAkSsAAAAAAAAAPoAAAAAAAC4AU9nZ1MAAAAAAAAAAAAA"
        + "Qna4DQEAAABmJ0cDEED//////////////////8EDdm9yYmlzDQAAAExhdmY2My4xNi4xMDABAAAAHwAAAGVuY29kZXI9TGF2"
        + "YzYzLjI0LjEwMCBsaWJ2b3JiaXMBBXZvcmJpcyFCQ1YBAAABABhjVClGmVLSSokZc5QxRplikkqJpYQWQkidcxRTqTnXnGus"
        + "ubUghBAaU1ApBZlSjlJpGWOQKQWZUhBLSSV0EjonnWMQW0nB1phri0G2HIQNmlJMKcSUUopCCBlTjCnFlFJKQgcldA465hxT"
        + "jkooQbicc6u1lpZji6l0kkrnJGRMQkgphZJKB6VTTkJINZbWUikdc1JSakHoIIQQQrYghA2C0JBVAAABAMBAEBqyCgBQAAAQ"
        + "iqEYigKEhqwCADIAAASgKI7iKI4jOZJjSRYQGrIKAAACABAAAMBwFEmRFMmxJEvSLEvTRFFVfdU2VVX2dV3XdV3XdSA0ZBUA"
        + "AAEAQEinmaUaIMIMZBgIDVkFACAAAABGKMIQA0JDVgEAAAEAAGIoOYgmtOZ8c46DZjloKsXmdHAi1eZJbirm5pxzzjknm3PG"
        + "OOecc4pyZjFoJrTmnHMSg2YpaCa05pxznsTmQWuqtOacc8Y5p4NxRhjnnHOatOZBajbW5pxzFrSmOWouxeaccyLl5kltLtXm"
        + "nHPOOeecc84555xzqhenc3BOOOecc6L25lpuQhfnnHM+Gad7c0I455xzzjnnnHPOOeecc4LQkFUAABAAAEEYNoZxpyBIn6OB"
        + "GEWIacikB92jwyRoDHIKqUejo5FS6iCUVMZJKZ0gNGQVAAAIAAAhhBRSSCGFFFJIIYUUUoghhhhiyCmnnIIKKqmkoooyyiyz"
        + "zDLLLLPMMuuws8467DDEEEMMrbQSS0211VhjrbnnnGsO0lpprbXWSimllFJKKQgNWQUAgAAAEAgZZJBBRiGFFFKIIaaccsop"
        + "qKACQkNWAQCAAAACAAAAPMlzREd0REd0REd0REd0RMdzPEeUREmUREm0TMvUTE8VVdWVXVvWZd32bWEXdt33dd/3dePXhWFZ"
        + "lmVZlmVZlmVZlmVZlmVZgtCQVQAACAAAgBBCCCGFFFJIIaUYY8wx56CTUEIgNGQVAAAIACAAAADAURzFcSRHciTJkixJkzRL"
        + "szzN0zxN9ERRFE3TVEVXdEXdtEXZlE3XdE3ZdFVZtV1Ztm3Z1m1flm3f933f933f933f933f93UdCA1ZBQBIAADoSI6kSIqk"
        + "SI7jOJIkAaEhqwAAGQAAAQAoiqM4juNIkiRJlqRJnuVZomZqpmd6qqgCoSGrAABAAAABAAAAAAAomuIppuIpouI5oiNKomVa"
        + "oqZqriibsuu6ruu6ruu6ruu6ruu6ruu6ruu6ruu6ruu6ruu6ruu6ruu6LhAasgoAkAAA0JEcyZEcSZEUSZEcyQFCQ1YBADIA"
        + "AAIAcAzHkBTJsSxL0zzN0zxN9ERP9ExPFV3RBUJDVgEAgAAAAgAAAAAAMCTDUixHczRJlFRLtVRNtVRLFVVPVVVVVVVVVVVV"
        + "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVNU3TNE0gNGQlABAFAAA6Sy3W2iuAlIJWg2gQZBBz75BTTmIQomLMQcxBdRBCab3H"
        + "zDEGreZYMYSYxFgzhxSD0gKhISsEgNAMAIMkAZKmAZKmAQAAAAAAAIDkaYAmioAmigAAAAAAAAAgaRqgiSKgiSIAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJKmAZ4pApooAgAA"
        + "AAAAAIAmioBoqoComgAAAAAAAACgiSIgqiIgmioAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJKmAZooAp4oAgAAAAAAAIAmioComoAoqgAAAAAAAACgiSYgmiogqiYAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIAAAIAABwCAAAuh0JAVAUCcAIDBcSwLAAAcSdIsAABwJEvTAADA0jRR"
        + "BAAAS9NEEQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABA"
        + "AADAgAMAQIAJZaDQkJUAQBQAgEExPA1gWQDLAmgaQNMAngfwPIAoAgABAAAFDgAAATZoSiwOUGjISgAgCgDAoCiWZVmeB03T"
        + "NFGEpmmaKELTNE8UoWmaJooQRc8zTXii55kmTFMUTROIomkKAAAocAAACLBBU2JxgEJDVgIAIQEABkexLE/zPM8TRdNUVWia"
        + "54miKIqmaaoqNM3zRFEUTdM0VRWa5nmiKIqmqaqqCk3zPFEURdNUVVWF54miKJqmaaqq68LzRFEUTdM0VdV1IYqiaJqmqaqq"
        + "67pAFE3TNFVVVV0XiKJpmqaquq4sA1E0TdNUVdeVZWCaqqqqquu6sgxQTVVVVdeVZYCquqrruq4sA1RVdV3XlWUZ4Lqu68qy"
        + "bNsAXNd1Zdm2BQAAHDgAAAQYQScZVRZhowkXHoBCQ1YEAFEAAIAxTCmmlGFMQighNIpJCCmETEpKqZVUQUglpVIqCKmkVEpG"
        + "paWUUsoglFJSKhWEVEoqpQAAsAMHALADC6HQkJUAQB4AAEGIUowxxpyUUinGnHNOSqkUY845J6VkjDHnnJNSMsaYc85JKR1z"
        + "zjnnpJSMOeecc1JK55xzzjkppZTOOeeclFJKCJ1zTkoppXPOOScAAKjAAQAgwEaRzQlGggoNWQkApAIAGBzHsjRN0zxPFDVJ"
        + "0jTP8zxRNE1NsjTN8zxPFE2T53meKIqiaaoqz/M8URRF01RVriuKpmmaqqqqZFkURdE0VVV1YZqmqaqq6rowTVFUVdV1Xciy"
        + "aaqq68oybNs0VdV1ZRmoqqrKriwD11VV15VlAQDgCQ4AQAU2rI5wUjQWWGjISgAgAwCAIAQhpRRCSimElFIIKaUQEgAAMOAA"
        + "ABBgQhkoNGRFABAnAAAgJKWCTkoloZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSiml"
        + "lFJKKaWUUkoppZRSSimllFJKKaWTUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUklJKKaWU"
        + "UkoppZRSSimllFJKKaWUUkoppZRSSimllFJJKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJK"
        + "KaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSiml"
        + "lFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRS"
        + "SimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZQKANCNcADQfTChDBQashIASAUAAIxRijEIqcVW"
        + "IcSYcxJaa61CiDHnJLSUYs+YcxBKaS22njHHIJSSWou9lM5JSa21GHsqHaOSUksx9t5LKSWl2GLsvaeQQo4txth7zzGlFlur"
        + "sfdeY0qx1Rhj7733GGOrsdbee+8xtlZrjgUAYDY4AEAk2LA6wknRWGChISsBgJAAAMIYpRhjzDnnnHNOSskYc85BCCGEEEop"
        + "GWPMOQghhBBCKSVjzjkHIYRQQiilZMw56CCEUEIopZTOOQcdhBBCCaWUkjHnIIQQQgmllFI65yCEEEIopYRUSimdgxBCKCGE"
        + "UkpJKYQQQgihhFBSKSmFEEIIIYRQQkolpRBCCCGEEEpIpaSUUgghhBBCCKWUlFIKJZQQQiihpJJKKaWEEEoIoaRUUiqplBJC"
        + "CCWEkkpKKZVUSighhFIAAMCBAwBAgBF0klFlETaacOEBKDRkJQAQBQAAGQcdlJYbgJBy1FqHHIQUWwuRQwxajJ1yjEFKKWSQ"
        + "McaklZJCxxik1GJLoYMUe8+5ldQCAAAgCAAIMAEEBggKvhACYgwAQBAiM0RCYRUsMCiDBod5APAAESERACQmKNIuLqDLABd0"
        + "cdeBEIIQhCAWB1BAAg5OuOGJNzzhBifoFJU6EAAAAACABQB4AABAKICIiGauwuICI0Njg6PD4wNEAAAAAACwAOADAAAJASIi"
        + "mrkKiwuMDI0Njg6PD5AAAEAAAQAAAAAQQAACAgIAAAAAAAEAAAACAk9nZ1MABKwUAAAAAAAAQna4DQIAAADOm52RBx9GMTMw"
        + "OnBk348/K9n348+KJuqNiYMAiBEZP7/8snGz2WxWVRUBekleg7vkedgC56QKLslrcJc8D1vgnFSB1QEQAAAAAAAAAAAAAAAA"
        + "IMsAACLNyMnNP5D8mdkka3EWd7uj3TANU1RUTp7sDL5ZPtWblP6ICXZuVbBZPtWblP6ICXZuVQAtqDdUAAAAAAAAAAAAAAAA"
        + "AACAAyYAAAC+WT7Vm5R+iwl27hewWT7Vm5R+iwl27hcArQAAAAAAAAAAAAAAAAAAABUAgM1NnG0AAAC+WT6Vm5T2iAN2bivY"
        + "LJ/KTUp7xAE7txVAC5pkHQAAAAAAAAAAAAAAAAAABIg2AAC+WT6tm5S5xAvmScvNZvm0blLmEi+YJy03VgMAAAAAAAAAAAAA"
        + "AAAAAFUAgAzTwsIUWlW7zUHtqgAAXsh9ZvdrHgEcoJD7zO7XPAI4gMu0wR+JCAEBAAAAIEZSNIgmxaKRaGCwSJNsZk5GJTm5"
        + "+QcY8Fvu8Mn7LRzOfr6tk/Fbh8Mn77dwuPPnWziZ/fptnYzfcodP3m+5k50/38LJ+Mmtkz4BiiMCFEQuAA==";

    // 100% original synthetic 0.12s 440 Hz stereo 44.1 kHz MP3 with ID3v2 + LAME Info header (1,506 bytes)
    private static final String TEST_MP3_440HZ_B64 =
        "SUQzBAAAAAAAI1RTU0UAAAAPAAADTGF2ZjYzLjE2LjEwMAAAAAAAAAAAAAAA//tQZAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        + "AAAAAAAAAAAASW5mbwAAAA8AAAAGAAAFtQBISEhISEhISEhISEhISEhIbW1tbW1tbW1tbW1tbW1tbW2SkpKSkpKSkpKSkpKS"
        + "kpKStra2tra2tra2tra2tra2trbb29vb29vb29vb29vb29vb2/////////////////////8AAAAATGF2YzYzLjI0AAAAAAAA"
        + "AAAAAAAAJAQUAAAAAAAABbUajiXXAAAAAAAAAAAAAAAAAAAAAP/7UGQAAAGPB1PVMCAMAAANIKAAAQuArTc5xQAAAAA0gwAA"
        + "AAAAWLlbSAEsSzOM4EAEAaEx+7b9wfPggCAIawf1AgCByXB8P4gBCDju/o8/ynn+U9/QABmAAhhBhAAAYbIxiH1JGGL8AvQx"
        + "+fjdxRCoAOlBx8TywIbKY/DhhsOOd11tgGgCfACiCBu/AWECDaDb/iCArAUhVBt/8RJEPhWIR7/+KpEPh8Qj0e/1A0JQkDQg"
        + "DAEAXMAYBcwUAYwICkYD4PRte6FmqQYuYyQfZhb/+1JkDw3xrQjGD3gABAAADSDgAAEG3CEUDftiQAAANIAAAATA/mCWDIYL"
        + "IKxgxgjGAiAdPX6Xn/7esMJDmICRmZ6bpJGJOPab/npZvlj3mJYFIcGzmeopmh4Zq6mMiq1JfgDgD+e6Rrur34v/elKv+z6K"
        + "IAxEWMUJTJUQ0yZMDLCADFxEBYxZ8H0MC4AgTPkjABzSnDaTTOCV7S0OflfkvJ/r/////1pEGJiJmxwbvGmJcO0cFfXBv8Du"
        + "GJqE+cIyGeIxmZ+Zk8GLCy15ZXBNv//7UmQvDfGlB8WLf9CQAAANIAAAAQa4IRQN+2JAAAA0gAAABGfd2/R/Xp/9n+rXZXUg"
        + "DEBcxUkMiRzSZwwMIINMWLQbzFZAgEwK8CEMwXMKCNMZNvIM+GXrLrPfy/0eQSvMUDjOTU3qEMTUcc4VuITgjHJMToJo4VlM"
        + "7RzMD4y97MVGV0SuwDn3M+7p/in+5P/v+j/qMD0BswCQBzAYCOMOAQwxmjDDSi3qNf0B4wGAJzAEAUCAABIAIYBTMBQAEv27"
        + "8/gM/9RABEAAAAYB6MOG//tSZFAN8XYIxYt/0JAAAA0gAAABBqghFA37YkAAADSAAAAEZAwIARDFxZyAQTpjUhSGkgI0OgEm"
        + "5UHQSgQnBQEYEBQjwN0+GAtU6K8a8BSmFAP4BQsBguOz/EpiojJB6n/gWCDaDVAuAx//Nw547RBMPfLX/+QckSeHAH0JIXB/"
        + "/+QRcYZOi4xYzxB////NS8TgthWHAiAALR+Px8Px+Px8NgAEBp8go+BjgUQpmGBSAR45Q7sOsAUgt5HJLpS4WPh04XOBiMom"
        + "LP4ciIRC2h7/+1JkdIABlgjGBXgACAAADSCgAAEPfTUeueoAAAAANIMAAADojdZqQ4vJ/DVAxgm8fAlIXCcMj5iil+LGNMWQ"
        + "K3GNGeIiUTFB1omX8ZEbYsggA5ZDBliCjvUtSnXr/5bJwi5RLB3asZVMQU1FNC4wVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV"
        + "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV"
        + "Vf/7UmRzgAPzQdzuNiAEAAANIMAAAAAAAaQcAAAgAAA0g4AABFVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV"
        + "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV"
        + "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVV";

    private static void validateOsuV14Chart(String id, String content, double trackDurationMs) {
        assertTrue(content.startsWith("osu file format v14"), id + " missing v14 header");
        assertTrue(content.contains("[General]"), id + " missing [General]");
        assertTrue(content.contains("[Metadata]"), id + " missing [Metadata]");
        assertTrue(content.contains("[Difficulty]"), id + " missing [Difficulty]");
        assertTrue(content.contains("[TimingPoints]"), id + " missing [TimingPoints]");
        assertTrue(content.contains("[HitObjects]"), id + " missing [HitObjects]");

        String[] lines = content.split("\\R");
        String section = "";
        int uninheritedCount = 0;
        int objectCount = 0;
        int sliderCount = 0;
        int spinnerCount = 0;
        double sliderMultiplier = 1.4;
        double baseBeatLengthMs = 500.0;
        List<double[]> timingPoints = new java.util.ArrayList<>();
        double prevStartMs = -1.0;
        double prevEndMs = -1.0;
        double maxEndMs = 0.0;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line;
                continue;
            }
            if ("[Difficulty]".equals(section) && line.startsWith("SliderMultiplier:")) {
                sliderMultiplier = Double.parseDouble(line.substring("SliderMultiplier:".length()).trim());
            } else if ("[TimingPoints]".equals(section)) {
                String[] parts = line.split(",");
                assertTrue(parts.length >= 8, id + " invalid timing line: " + line);
                double tpTime = Double.parseDouble(parts[0]);
                double tpBeatLen = Double.parseDouble(parts[1]);
                boolean uninherited = "1".equals(parts[6]);
                if (uninherited) {
                    uninheritedCount++;
                    baseBeatLengthMs = tpBeatLen;
                }
                timingPoints.add(new double[]{tpTime, tpBeatLen, uninherited ? 1.0 : 0.0});
            } else if ("[HitObjects]".equals(section)) {
                String[] parts = line.split(",");
                assertTrue(parts.length >= 5, id + " invalid hit object line: " + line);
                int x = Integer.parseInt(parts[0]);
                int y = Integer.parseInt(parts[1]);
                double t = Double.parseDouble(parts[2]);
                int type = Integer.parseInt(parts[3]);

                assertTrue(x >= 56 && x <= 456, id + " x out of safe playfield: " + x);
                assertTrue(y >= 48 && y <= 336, id + " y out of safe playfield: " + y);
                assertTrue(t > prevStartMs, id + " non-increasing hit timestamp: " + t + " <= " + prevStartMs);
                assertTrue(t >= prevEndMs + 40.0,
                    id + " hit object at " + t + "ms overlaps previous object ending at " + prevEndMs + "ms");
                prevStartMs = t;
                double objEndMs = t;

                if ((type & 2) != 0) {
                    sliderCount++;
                    assertTrue(parts.length >= 8, id + " slider missing fields: " + line);
                    String curve = parts[5];
                    assertTrue(curve.startsWith("L|") || curve.startsWith("B|") || curve.startsWith("P|"),
                        id + " unexpected curve spec: " + curve);
                    String[] curvePts = curve.split("\\|");
                    for (int k = 1; k < curvePts.length; k++) {
                        String[] xy = curvePts[k].split(":");
                        int cx = Integer.parseInt(xy[0]);
                        int cy = Integer.parseInt(xy[1]);
                        assertTrue(cx >= 56 && cx <= 456 && cy >= 48 && cy <= 336,
                            id + " slider control point out of safe playfield: " + curvePts[k]);
                    }
                    int slides = Integer.parseInt(parts[6]);
                    double pixelLen = Double.parseDouble(parts[7]);
                    assertTrue(slides >= 1 && pixelLen > 10.0, id + " invalid slider params: " + line);

                    double sv = 1.0;
                    for (double[] tp : timingPoints) {
                        if (tp[0] <= t + 0.5) {
                            sv = (tp[2] > 0.5 || tp[1] >= 0.0) ? 1.0 : Math.clamp(-100.0 / tp[1], 0.1, 10.0);
                        }
                    }
                    double spanDurationMs = (pixelLen / (sliderMultiplier * 100.0 * sv)) * baseBeatLengthMs;
                    objEndMs = t + spanDurationMs * slides;
                } else if ((type & 8) != 0) {
                    spinnerCount++;
                    assertTrue(parts.length >= 6, id + " spinner missing endTime: " + line);
                    double endT = Double.parseDouble(parts[5]);
                    assertTrue(endT > t + 500.0, id + " spinner too short: " + line);
                    objEndMs = endT;
                }
                prevEndMs = objEndMs;
                maxEndMs = Math.max(maxEndMs, objEndMs);
                objectCount++;
            }
        }

        assertTrue(uninheritedCount >= 1, id + " needs at least 1 uninherited timing point");
        assertTrue(objectCount >= 40, id + " has too few hit objects: " + objectCount);
        assertTrue(sliderCount >= 4, id + " should include sliders: " + sliderCount);
        assertTrue(spinnerCount >= 1, id + " should include at least 1 spinner");
        assertTrue(maxEndMs < trackDurationMs,
            id + " last hit object (" + maxEndMs + "ms) exceeds audio duration (" + trackDurationMs + "ms)");
    }

    private static byte[] makeStereoToneBytes(int frames, double freqL, double freqR) {
        byte[] bytes = new byte[frames * 4];
        for (int i = 0; i < frames; i++) {
            double t = i / 44100.0;
            short l = (short) Math.round(Math.sin(2.0 * Math.PI * freqL * t) * 20000.0);
            short r = (short) Math.round(Math.sin(2.0 * Math.PI * freqR * t) * 16000.0);
            bytes[i * 4] = (byte) (l & 0xFF);
            bytes[i * 4 + 1] = (byte) ((l >>> 8) & 0xFF);
            bytes[i * 4 + 2] = (byte) (r & 0xFF);
            bytes[i * 4 + 3] = (byte) ((r >>> 8) & 0xFF);
        }
        return bytes;
    }

    private static byte[] wrapPcmAsWav(byte[] rawPcm, AudioFormat format, long frameLength) throws IOException {
        try (AudioInputStream ais = new AudioInputStream(new ByteArrayInputStream(rawPcm), format, frameLength);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            AudioSystem.write(ais, AudioFileFormat.Type.WAVE, baos);
            return baos.toByteArray();
        }
    }

    private static PcmTrack makeToneTrack(double durationMs, double freqHz) {
        int frames = (int) Math.round((durationMs / 1000.0) * PcmTrack.STANDARD_SAMPLE_RATE);
        short[] pcm = new short[frames * 2];
        for (int i = 0; i < frames; i++) {
            short v = (short) Math.round(Math.sin(2.0 * Math.PI * freqHz * i / PcmTrack.STANDARD_SAMPLE_RATE) * 14000.0);
            pcm[i * 2] = v;
            pcm[i * 2 + 1] = v;
        }
        return new PcmTrack(pcm, PcmTrack.STANDARD_SAMPLE_RATE);
    }
}
