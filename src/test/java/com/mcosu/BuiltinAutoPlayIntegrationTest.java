package com.mcosu;

import com.mcosu.audio.api.PcmTrack;
import com.mcosu.audio.decode.AudioTrackLoader;
import com.mcosu.builtin.BuiltinBeatmapPack;
import com.mcosu.core.engine.EngineEvents;
import com.mcosu.core.engine.OsuGameEngine;
import com.mcosu.core.engine.PlayState;
import com.mcosu.core.model.Beatmap;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.parser.BeatmapLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java end-to-end integration test exercising BuiltinBeatmapPack -> OsuBeatmapParser/BeatmapLibrary
 * -> AudioTrackLoader -> OsuGameEngine (Mod.AUTO at 120Hz) across all 5 built-in beatmaps.
 */
class BuiltinAutoPlayIntegrationTest {
    private static final long FRAME_STEP_NS = Math.round(1_000_000_000.0 / 120.0);
    private static final int MAX_SIMULATION_FRAMES = 25_000;

    @Test
    void allFiveBuiltinMapsLoadParseSynthesizeAndPassAutoSS(@TempDir Path tempDir) throws Exception {
        BuiltinBeatmapPack pack = new BuiltinBeatmapPack();
        BeatmapLibrary library = new BeatmapLibrary(tempDir.resolve("osu_beatmaps"), pack);
        library.reload();

        List<BeatmapSummary> all = library.listAll();
        assertEquals(5, all.size(), "Expected all 5 built-in beatmaps to load cleanly");

        Set<String> titles = new HashSet<>();
        Set<String> versions = new HashSet<>();
        Map<String, BeatmapSummary> byId = new HashMap<>();

        for (BeatmapSummary summary : all) {
            assertTrue(summary.builtin(), "Summary should be marked built-in: " + summary.id());
            assertTrue(summary.starRating() > 0.0 && Double.isFinite(summary.starRating()),
                "Star rating must be positive and finite for " + summary.id());
            assertTrue(summary.objectCount() > 0, "Beatmap must have hit objects: " + summary.id());
            assertTrue(titles.add(summary.metadata().displayTitle()),
                "Built-in titles must be distinct: " + summary.metadata().displayTitle());
            assertTrue(versions.add(summary.metadata().displayVersion()),
                "Built-in difficulty versions must be distinct: " + summary.metadata().displayVersion());
            byId.put(summary.id(), summary);
        }

        // Verify expected Easy -> Normal -> Hard -> Insane -> Expert progression & strict star monotonicity
        List<String> expectedOrder = List.of(
            BuiltinBeatmapPack.ID_BLOCKY_SUNRISE,
            BuiltinBeatmapPack.ID_REDSTONE_PULSE,
            BuiltinBeatmapPack.ID_ENDER_DRIFT,
            BuiltinBeatmapPack.ID_NETHER_OVERDRIVE,
            BuiltinBeatmapPack.ID_DIAMOND_ASCENT
        );
        double prevStars = 0.0;
        for (String id : expectedOrder) {
            BeatmapSummary summary = byId.get(id);
            assertNotNull(summary, "Missing built-in beatmap id: " + id);
            assertTrue(summary.starRating() > prevStars,
                String.format("Expected strictly increasing star ratings: %s (%.2f★) should exceed %.2f★",
                    id, summary.starRating(), prevStars));
            prevStars = summary.starRating();
        }

        try (AudioTrackLoader loader = new AudioTrackLoader(pack)) {
            for (String id : expectedOrder) {
                BeatmapSummary summary = byId.get(id);
                Beatmap beatmap = library.loadFull(summary);
                assertFalse(beatmap.hitObjects().isEmpty(), "Parsed hitObjects empty for " + id);

                // Verify synthesized audio track loads cleanly via AudioTrackLoader and is non-silent
                PcmTrack track = loader.loadSync(beatmap.audioRef());
                assertNotNull(track, "Audio track must not be null for " + id);
                assertFalse(track.isEmpty(), "Audio track must not be empty for " + id);
                assertEquals(PcmTrack.STANDARD_SAMPLE_RATE, track.sampleRate(), "Expected 44.1kHz PCM for " + id);
                assertTrue(track.durationMs() > 30_000.0, "Expected >30s song duration for " + id);
                assertTrue(hasNonSilentAudio(track), "Audio track appears silent for " + id);

                // Run full deterministic 120Hz Mod.AUTO simulation
                PlayResult result = runAutoSimulation(beatmap, ModSet.of(Mod.AUTO));
                assertPerfectAutoSS(id + " [AUTO]", beatmap, result);
            }

            // Also verify AUTO + DOUBLE_TIME + HARD_ROCK end-to-end on a slider/spinner-rich map
            Beatmap dtHrMap = library.loadFull(byId.get(BuiltinBeatmapPack.ID_REDSTONE_PULSE));
            PlayResult dtHrResult = runAutoSimulation(
                dtHrMap,
                ModSet.of(Mod.AUTO, Mod.DOUBLE_TIME, Mod.HARD_ROCK)
            );
            assertPerfectAutoSS("redstone_pulse [AUTO+DT+HR]", dtHrMap, dtHrResult);
        }
    }

    private static PlayResult runAutoSimulation(Beatmap beatmap, ModSet mods) {
        OsuGameEngine engine = new OsuGameEngine(beatmap, mods, 0.0, EngineEvents.NOOP);
        long nowNanos = 0L;
        engine.start(nowNanos);

        for (int frame = 0; frame < MAX_SIMULATION_FRAMES && engine.getState() == PlayState.PLAYING; frame++) {
            nowNanos += FRAME_STEP_NS;
            engine.update(nowNanos, OptionalDouble.empty());
        }

        assertEquals(PlayState.COMPLETED, engine.getState(),
            "Engine did not reach COMPLETED within step budget for " + beatmap.id() + " (" + mods + ")");
        return engine.buildResult();
    }

    private static void assertPerfectAutoSS(String label, Beatmap beatmap, PlayResult result) {
        assertTrue(result.passed(), label + ": expected passed=true");
        assertEquals(Grade.SS, result.grade(), label + ": expected Grade.SS");
        assertEquals(1.0, result.accuracy(), 1e-6, label + ": expected 1.0 normalized accuracy");
        assertEquals(100.0, result.accuracyPercent(), 1e-4, label + ": expected 100.0% accuracy");
        assertEquals(beatmap.hitObjects().size(), result.count300(), label + ": all objects must be 300");
        assertEquals(0, result.count100(), label + ": expected 0 x 100");
        assertEquals(0, result.count50(), label + ": expected 0 x 50");
        assertEquals(0, result.countMiss(), label + ": expected 0 misses");
        assertEquals(result.beatmapMaxCombo(), result.maxCombo(), label + ": expected full beatmap max combo");
        assertTrue(result.isFullCombo(), label + ": expected isFullCombo()=true");
        assertTrue(result.score() > 0L, label + ": expected positive score");
    }

    private static boolean hasNonSilentAudio(PcmTrack track) {
        short[] samples = track.interleavedStereo();
        int peak = 0;
        for (int i = 0; i < samples.length; i += 17) {
            int abs = Math.abs((int) samples[i]);
            if (abs > peak) {
                peak = abs;
            }
        }
        return peak > 2000;
    }
}
