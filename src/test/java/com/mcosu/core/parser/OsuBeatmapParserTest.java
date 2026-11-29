package com.mcosu.core.parser;

import com.mcosu.audio.api.BuiltinMapSource;
import com.mcosu.audio.api.BuiltinTrackProvider;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.core.model.AudioSourceRef;
import com.mcosu.core.model.Beatmap;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.CurveType;
import com.mcosu.core.model.DifficultySettings;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.HitObject;
import com.mcosu.core.model.SliderTick;
import com.mcosu.core.model.TimingPoint;
import com.mcosu.core.model.Vec2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OsuBeatmapParserTest {
    private static final double EPS = 1e-3;

    @Test
    void parsesFullV14BeatmapMetadataColoursTimingSlidersTicksAndSpinner() {
        // Includes UTF-8 BOM, CRLF line endings, // comments, Kiai, SV green line, reverse slider with edgeSounds, spinner
        String osu = "\uFEFFosu file format v14\r\n"
            + "// comment line\r\n"
            + "\r\n"
            + "[General]\r\n"
            + "AudioFilename: song.mp3\r\n"
            + "AudioLeadIn: 1500\r\n"
            + "PreviewTime: 12000\r\n"
            + "StackLeniency: 0.7\r\n"
            + "Mode: 0\r\n"
            + "\r\n"
            + "[Metadata]\r\n"
            + "Title: Re:Craft\r\n"
            + "Artist: Pixel Synth\r\n"
            + "Creator: Tester\r\n"
            + "Version: Hard\r\n"
            + "Source: Minecraft\r\n"
            + "Tags: osu fabric\r\n"
            + "\r\n"
            + "[Difficulty]\r\n"
            + "HPDrainRate: 5.5\r\n"
            + "CircleSize: 4\r\n"
            + "OverallDifficulty: 7\r\n"
            + "ApproachRate: 8\r\n"
            + "SliderMultiplier: 1.5\r\n"
            + "SliderTickRate: 1\r\n"
            + "\r\n"
            + "[Events]\r\n"
            + "//Background and Video events\r\n"
            + "0,0,\"bg.jpg\",0,0\r\n"
            + "\r\n"
            + "[TimingPoints]\r\n"
            + "// 120 BPM (500ms/beat)\r\n"
            + "0,500,4,1,0,100,1,0\r\n"
            + "// 2x SV green line with kiai\r\n"
            + "2000,-50,4,1,0,100,0,1\r\n"
            + "\r\n"
            + "[Colours]\r\n"
            + "Combo1 : 255,100,150\r\n"
            + "Combo2 : 60,200,255\r\n"
            + "Combo3 : 255,220,40\r\n"
            + "\r\n"
            + "[HitObjects]\r\n"
            + "// Circle 0: new combo, color 0, combo #1\r\n"
            + "100,100,1000,5,2\r\n"
            + "// Circle 1: same combo, color 0, combo #2\r\n"
            + "200,100,1500,1,0\r\n"
            + "// Slider 2 at t=2000 under 2x SV: SM=1.5, SV=2.0 -> 300px/beat (500ms).\r\n"
            + "// pixelLength=450 -> spanDurationMs = 450 / (1.5*100*2.0) * 500 = 750ms, 2 slides -> endTime=3500.\r\n"
            + "// tickInterval = 500/1 = 500ms -> 1 tick at +500ms (progress 2/3) on span 0, mirrored at +250ms (progress 1/3 -> same physical pos) on span 1!\r\n"
            + "// type = 2 (slider) | 4 (newCombo) | (1 << 4) (colorSkip=1) = 22 -> advances color by 1+1 = 2!\r\n"
            + "50,200,2000,22,1,L|500:200,2,450,2|4|8\r\n"
            + "// Spinner 3: t=4000..5500\r\n"
            + "256,192,4000,12,0,5500\r\n";

        Beatmap map = OsuBeatmapParser.parseFull(osu, "test-v14", new AudioSourceRef.BuiltinRef("trk"));

        assertEquals("Re:Craft", map.metadata().title());
        assertEquals("Pixel Synth", map.metadata().artist());
        assertEquals("Hard", map.metadata().version());
        assertEquals("song.mp3", map.audioFilename());
        assertEquals("bg.jpg", map.backgroundFilename());
        assertEquals(1500, map.audioLeadInMs());
        assertEquals(12000, map.previewTimeMs());
        assertEquals(0.7, map.stackLeniency(), EPS);

        assertEquals(5.5, map.difficulty().hpDrainRate(), EPS);
        assertEquals(4.0, map.difficulty().circleSize(), EPS);
        assertEquals(7.0, map.difficulty().overallDifficulty(), EPS);
        assertEquals(8.0, map.difficulty().approachRate(), EPS);
        assertEquals(1.5, map.difficulty().sliderMultiplier(), EPS);

        assertEquals(3, map.comboColors().size());
        assertEquals(0xFFFF6496, map.comboColors().get(0));
        assertEquals(0xFF3CC8FF, map.comboColors().get(1));
        assertEquals(0xFFFFDC28, map.comboColors().get(2));

        assertEquals(2, map.timingPoints().size());
        TimingPoint red = map.uninheritedTimingPointAt(2000);
        assertEquals(120.0, red.bpm(), EPS);
        TimingPoint green = map.timingPointAt(2000);
        assertFalse(green.uninherited());
        assertEquals(2.0, green.svMultiplier(), EPS);
        assertTrue(green.isKiai());

        assertEquals(4, map.hitObjects().size());
        HitObject.HitCircle c0 = assertInstanceOf(HitObject.HitCircle.class, map.hitObjects().get(0));
        assertEquals(1, c0.comboNumber());
        assertEquals(0, c0.comboColorIndex());
        assertEquals(2, c0.hitSound());

        HitObject.HitCircle c1 = assertInstanceOf(HitObject.HitCircle.class, map.hitObjects().get(1));
        assertEquals(2, c1.comboNumber());
        assertEquals(0, c1.comboColorIndex());

        HitObject.SliderObject slider = assertInstanceOf(HitObject.SliderObject.class, map.hitObjects().get(2));
        assertEquals(CurveType.LINEAR, slider.curveType());
        assertEquals(1, slider.comboNumber());
        assertEquals(2, slider.comboColorIndex(), "NewCombo + colorSkip=1 should advance color 0 -> 2");
        assertEquals(750.0, slider.spanDurationMs(), EPS);
        assertEquals(3500.0, slider.endTimeMs(), EPS);
        assertEquals(2, slider.slides());
        assertEquals(List.of(2, 4, 8), slider.edgeSounds());
        // Even slide count (2) returns slider ball to startPos (50, 200)
        assertEquals(50.0, slider.endPos().x(), EPS);
        assertEquals(200.0, slider.endPos().y(), EPS);

        // Verify forward tick and mirrored reverse tick share exact physical position (x = 50 + 300 = 350)
        assertEquals(2, slider.ticks().size());
        SliderTick tick0 = slider.ticks().get(0);
        SliderTick tick1 = slider.ticks().get(1);
        assertEquals(0, tick0.spanIndex());
        assertEquals(2500.0, tick0.timeMs(), EPS);
        assertEquals(350.0, tick0.position().x(), 0.2);

        assertEquals(1, tick1.spanIndex());
        assertEquals(3000.0, tick1.timeMs(), EPS);
        assertEquals(350.0, tick1.position().x(), 0.2);

        HitObject.SpinnerObject spinner = assertInstanceOf(HitObject.SpinnerObject.class, map.hitObjects().get(3));
        assertEquals(4000.0, spinner.startTimeMs(), EPS);
        assertEquals(5500.0, spinner.endTimeMs(), EPS);

        assertEquals(4, map.summary().objectCount());
        assertEquals(2, map.summary().circleCount());
        assertEquals(1, map.summary().sliderCount());
        assertEquals(1, map.summary().spinnerCount());
        assertEquals(120.0, map.summary().dominantBpm(), EPS);
    }

    @Test
    void excludesSliderTicksWithin10MsOfSpanEndAndFallsBackApproachRateAndEdgeSounds() {
        // Legacy v5 map: omits ApproachRate (must fallback to OverallDifficulty=6.5), omits [Colours], omits edgeSounds
        String legacyOsu = """
            osu file format v5

            [General]
            AudioFilename: legacy.mp3

            [Metadata]
            Title: Legacy Map
            Artist: Oldschool
            Version: Normal

            [Difficulty]
            HPDrainRate: 4
            CircleSize: 4
            OverallDifficulty: 6.5
            SliderMultiplier: 1.0
            SliderTickRate: 1

            [TimingPoints]
            0,500,4,1,0,100

            [HitObjects]
            100,100,1000,2,4,L|300:100,1,101
            """;
        // SM=1.0, SV=1.0, beatLength=500ms -> pixelLength=101 -> spanDurationMs = 505ms.
        // First tick would be at 500ms, only 5ms (< 10ms) from span end -> MUST BE EXCLUDED!
        Beatmap map = OsuBeatmapParser.parseFull(legacyOsu, "legacy", null);

        assertEquals(6.5, map.difficulty().approachRate(), EPS, "Missing ApproachRate should fallback to OD");
        assertEquals(Beatmap.DEFAULT_COMBO_COLORS, map.comboColors());

        HitObject.SliderObject slider = assertInstanceOf(HitObject.SliderObject.class, map.hitObjects().get(0));
        assertEquals(505.0, slider.spanDurationMs(), EPS);
        assertTrue(slider.ticks().isEmpty(), "Tick within <10ms of span end must be excluded");
        assertEquals(List.of(4, 4), slider.edgeSounds(), "Missing edgeSounds should fallback to object hitSound");
    }

    @Test
    void stackLeniencyOffsetsStackedCirclesByRadiusDividedByTen() {
        // CS 4 -> circleRadius = 54.4 - 4.48 * 4 = 36.48 -> stackOffset = 3.648
        String stackedOsu = """
            osu file format v14

            [General]
            StackLeniency: 0.7

            [Difficulty]
            CircleSize: 4
            ApproachRate: 5

            [TimingPoints]
            0,500,4,1,0,100,1,0

            [HitObjects]
            256,192,1000,1,0
            256,192,1100,1,0
            256,192,1200,1,0
            """;

        Beatmap map = OsuBeatmapParser.parseFull(stackedOsu, "stack-test", null);
        double expectedOffset = (54.4 - 4.48 * 4.0) / 10.0;

        Vec2 p0 = map.hitObjects().get(0).startPos();
        Vec2 p1 = map.hitObjects().get(1).startPos();
        Vec2 p2 = map.hitObjects().get(2).startPos();

        assertEquals(256.0 - 2.0 * expectedOffset, p0.x(), EPS);
        assertEquals(192.0 - 2.0 * expectedOffset, p0.y(), EPS);
        assertEquals(256.0 - 1.0 * expectedOffset, p1.x(), EPS);
        assertEquals(192.0 - 1.0 * expectedOffset, p1.y(), EPS);
        assertEquals(256.0, p2.x(), EPS);
        assertEquals(192.0, p2.y(), EPS);
    }

    @Test
    void starRatingIsMonotonicAcrossSpeedSpacingAndCircleSize() {
        List<HitObject> easyObjects = generateCirclePattern(60, 520.0, 95.0);
        List<HitObject> normalObjects = generateCirclePattern(90, 320.0, 140.0);
        List<HitObject> hardObjects = generateCirclePattern(120, 200.0, 185.0);
        List<HitObject> insaneObjects = generateCirclePattern(150, 165.0, 225.0);
        List<HitObject> expertObjects = generateCirclePattern(180, 145.0, 285.0);

        double srEasy = StarRatingCalculator.calculate(new DifficultySettings(3, 3.0, 3, 4.5, 1.4, 1), easyObjects);
        double srNormal = StarRatingCalculator.calculate(new DifficultySettings(4, 3.5, 5, 6.0, 1.4, 1), normalObjects);
        double srHard = StarRatingCalculator.calculate(new DifficultySettings(5, 4.0, 7, 7.8, 1.6, 1), hardObjects);
        double srInsane = StarRatingCalculator.calculate(new DifficultySettings(6, 4.2, 8, 9.0, 1.8, 1), insaneObjects);
        double srExpert = StarRatingCalculator.calculate(new DifficultySettings(7, 4.5, 9, 9.5, 2.0, 1), expertObjects);

        assertTrue(srEasy > 0.7 && srEasy < 1.9, "Easy SR expected ~1.0-1.5★, got " + srEasy);
        assertTrue(srNormal > srEasy + 0.5, "Normal SR (" + srNormal + ") should exceed Easy (" + srEasy + ")");
        assertTrue(srHard > srNormal + 0.6, "Hard SR (" + srHard + ") should exceed Normal (" + srNormal + ")");
        assertTrue(srInsane > srHard + 0.5, "Insane SR (" + srInsane + ") should exceed Hard (" + srHard + ")");
        assertTrue(srExpert > srInsane + 0.5, "Expert SR (" + srExpert + ") should exceed Insane (" + srInsane + ")");
        assertTrue(srExpert >= 5.2, "Expert SR expected >= 5.2★, got " + srExpert);

        // Smaller circles (higher CS) on identical pattern must yield strictly higher SR
        double srLargeCircles = StarRatingCalculator.calculate(new DifficultySettings(5, 2.0, 5, 7, 1.4, 1), hardObjects);
        double srSmallCircles = StarRatingCalculator.calculate(new DifficultySettings(5, 6.0, 5, 7, 1.4, 1), hardObjects);
        assertTrue(srSmallCircles > srLargeCircles, "Higher CS should increase star rating");
    }

    @Test
    void beatmapLibraryLoadsBuiltinsOszArchivesLooseFilesFiltersNonStandardAndImportsSafely(@TempDir Path tempDir) throws IOException {
        Path libraryDir = tempDir.resolve("osu_beatmaps");
        Path stagingDir = tempDir.resolve("dropped");
        Files.createDirectories(stagingDir);

        // Create a valid .osz archive containing 1 osu!standard map + 1 osu!mania map (Mode: 3 -> must be filtered) + audio
        Path validOsz = stagingDir.resolve("custom_pack.osz");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(validOsz), StandardCharsets.UTF_8)) {
            writeZipEntry(zos, "Alpha - Custom Track [Insane].osu", simpleOsu("Custom Track", "Alpha", "Insane", "Track.MP3", 0, 180.0));
            writeZipEntry(zos, "Alpha - Custom Track [4K Mania].osu", simpleOsu("Custom Track", "Alpha", "4K Mania", "Track.MP3", 3, 180.0));
            writeZipEntry(zos, "track.mp3", "dummy-mp3-bytes");
        }

        // Create a malicious zip-slip .osz archive -> must be rejected by importFiles
        Path evilOsz = stagingDir.resolve("evil_slip.osz");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(evilOsz), StandardCharsets.UTF_8)) {
            writeZipEntry(zos, "../../outside.osu", simpleOsu("Evil", "Hacker", "Bad", "a.mp3", 0, 120.0));
        }

        // Create a loose .osu + .wav pair
        Path looseOsu = stagingDir.resolve("LooseSong.osu");
        Path looseWav = stagingDir.resolve("loose.wav");
        Files.writeString(looseOsu, simpleOsu("Zeta Loose", "Indie", "Normal", "loose.wav", 0, 130.0), StandardCharsets.UTF_8);
        Files.writeString(looseWav, "RIFF", StandardCharsets.UTF_8);

        // Put a corrupted .osz directly into libraryDir to ensure reload() skips it gracefully without crashing
        Files.createDirectories(libraryDir);
        Files.writeString(libraryDir.resolve("corrupted.osz"), "not-a-valid-zip-file", StandardCharsets.UTF_8);

        BuiltinTrackProvider stubBuiltins = new BuiltinTrackProvider() {
            @Override
            public List<BuiltinMapSource> getBuiltinMapSources() {
                return List.of(
                    new BuiltinMapSource("builtin-hard", "trk-hard", simpleOsu("Builtin Hard", "MC", "Hard", "", 0, 170.0)),
                    new BuiltinMapSource("builtin-easy", "trk-easy", simpleOsu("Builtin Easy", "MC", "Easy", "", 0, 110.0))
                );
            }

            @Override
            public PcmTrack synthesizeTrack(String trackId) {
                return new PcmTrack(new short[0], 44100);
            }
        };

        BeatmapLibrary library = new BeatmapLibrary(libraryDir, stubBuiltins);
        int imported = library.importFiles(List.of(validOsz, evilOsz, looseOsu, looseWav));

        assertEquals(3, imported, "Should import valid .osz + loose .osu + loose .wav, rejecting zip-slip .osz");
        assertFalse(Files.exists(libraryDir.resolve("evil_slip.osz")), "Zip-slip archive must not be copied");

        List<BeatmapSummary> all = library.listAll();
        // Expect 2 built-ins + 1 standard map from .osz (mania filtered!) + 1 loose .osu = 4
        assertEquals(4, all.size());

        // Built-ins come first, sorted by star rating ascending (Easy before Hard)
        assertTrue(all.get(0).builtin());
        assertTrue(all.get(1).builtin());
        assertTrue(all.get(0).starRating() <= all.get(1).starRating());

        // User maps come next, sorted by title ("Custom Track" before "Zeta Loose")
        assertFalse(all.get(2).builtin());
        assertEquals("Custom Track", all.get(2).metadata().title());
        assertEquals("Zeta Loose", all.get(3).metadata().title());

        // Verify ZipEntryRef resolved case-insensitively ("Track.MP3" -> "track.mp3")
        AudioSourceRef.ZipEntryRef zipAudio = assertInstanceOf(AudioSourceRef.ZipEntryRef.class, all.get(2).audioRef());
        assertEquals("track.mp3", zipAudio.entryName());

        // Verify FileRef resolved for loose .osu
        AudioSourceRef.FileRef fileAudio = assertInstanceOf(AudioSourceRef.FileRef.class, all.get(3).audioRef());
        assertTrue(Files.isRegularFile(fileAudio.filePath()));

        // Verify findFirstMatching (case-insensitive substring)
        Optional<BeatmapSummary> match = library.findFirstMatching("custom");
        assertTrue(match.isPresent());
        assertEquals("Custom Track", match.get().metadata().title());

        // Verify loadFull works for built-in, .osz zip entry, and loose file
        Beatmap loadedBuiltin = library.loadFull(all.get(0));
        assertFalse(loadedBuiltin.hitObjects().isEmpty());

        Beatmap loadedZip = library.loadFull(all.get(2));
        assertEquals("Custom Track", loadedZip.metadata().title());
        assertFalse(loadedZip.hitObjects().isEmpty());

        Beatmap loadedLoose = library.loadFull(all.get(3));
        assertEquals("Zeta Loose", loadedLoose.metadata().title());
        assertFalse(loadedLoose.hitObjects().isEmpty());
    }

    @Test
    void handlesHostileQuirkyOsuFilesWithoutCrashing() {
        String hostile = """
            osu file format v14

            [General]
            AudioFilename: quirky.mp3
            AudioLeadIn: -200
            StackLeniency: 5.0
            Mode: 0

            [Metadata]
            Title: Quirky Imported Map
            Artist: Edge Cases
            Version: Chaos

            [Difficulty]
            HPDrainRate: -2
            CircleSize: 15
            OverallDifficulty: 6
            SliderMultiplier: 0
            SliderTickRate: -1

            [Events]
            0,0,unquoted_bg.png,0,0

            [TimingPoints]
            -100,0,4,1,0,100,1,0
            0,-50,4,1,0,100,1,0

            [HitObjects]
            // Float coordinates, negative timestamp
            256.5,192.25,-50.5,1,0
            // Slider with malformed extra colon token (x:y:extra), huge slides (50000 -> capped), huge pixelLength (999999 -> capped)
            100.5,100.5,500.25,2,0,B|200.5:150.25:99|300:100,50000,999999
            // Slider with 0 slides and negative pixelLength
            200,200,1000,2,0,L|250:200,0,-50
            // Spinner with endTime < startTime
            256,192,2000,8,0,1500
            // Garbage line ignored cleanly
            not,valid,at,all
            """;

        Beatmap map = OsuBeatmapParser.parseFull(hostile, "hostile", null);

        assertEquals("unquoted_bg.png", map.backgroundFilename());
        assertEquals(0, map.audioLeadInMs());
        assertEquals(1.0, map.stackLeniency(), EPS);
        assertEquals(1.4, map.difficulty().sliderMultiplier(), EPS);
        assertEquals(1.0, map.difficulty().sliderTickRate(), EPS);
        assertEquals(4, map.hitObjects().size());

        HitObject.HitCircle c0 = assertInstanceOf(HitObject.HitCircle.class, map.hitObjects().get(0));
        assertEquals(-50.5, c0.startTimeMs(), EPS);
        assertEquals(256.5, c0.startPos().x(), EPS);

        HitObject.SliderObject s1 = assertInstanceOf(HitObject.SliderObject.class, map.hitObjects().get(1));
        assertEquals(1000, s1.slides(), "Absurd slides should be capped at 1000");
        assertTrue(s1.pixelLength() <= 10_000.0, "Absurd pixelLength should be capped");
        assertEquals(3, s1.controlPoints().size(), "Malformed x:y:extra control point should still parse x:y");
        assertTrue(s1.ticks().size() <= 2000, "Total slider ticks must be bounded");
        assertFalse(Double.isNaN(s1.endPos().x()));

        HitObject.SliderObject s2 = assertInstanceOf(HitObject.SliderObject.class, map.hitObjects().get(2));
        assertEquals(1, s2.slides());
        assertEquals(0.0, s2.pixelLength(), EPS);
        assertEquals(0.0, s2.spanDurationMs(), EPS);

        HitObject.SpinnerObject sp = assertInstanceOf(HitObject.SpinnerObject.class, map.hitObjects().get(3));
        assertEquals(2000.0, sp.endTimeMs(), EPS, "Spinner endTime < startTime should clamp to startTime");

        // Empty [HitObjects] & missing [TimingPoints]
        String emptyMap = """
            osu file format v14
            [Metadata]
            Title: Empty
            [HitObjects]
            """;
        Beatmap empty = OsuBeatmapParser.parseFull(emptyMap, "empty", null);
        assertTrue(empty.hitObjects().isEmpty());
        assertFalse(empty.timingPoints().isEmpty());
        assertEquals(0.0, empty.summary().starRating(), EPS);
    }

    @Test
    void loadsBackgroundBytesFromOszAndLooseBeatmapsCaseInsensitively(@TempDir Path tempDir) throws IOException {
        Path libDir = tempDir.resolve("beatmaps");
        Files.createDirectories(libDir);

        byte[] zipBgBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3, 4};
        byte[] looseBgBytes = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x10, 0x20};

        // .osz with background referenced as "Sub\\BG.PNG" in [Events] while zip has "sub/bg.png"
        Path oszPath = libDir.resolve("bg_pack.osz");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(oszPath), StandardCharsets.UTF_8)) {
            String osuWithBg = "osu file format v14\n[General]\nAudioFilename: song.mp3\nMode: 0\n"
                + "[Metadata]\nTitle: Zip BG Song\nArtist: Art\nVersion: Normal\n"
                + "[Events]\n0,0,\"Sub\\BG.PNG\",0,0\n"
                + "[TimingPoints]\n0,500,4,1,0,100,1,0\n"
                + "[HitObjects]\n256,192,1000,1,0\n";
            writeZipEntry(zos, "map.osu", osuWithBg);
            zos.putNextEntry(new ZipEntry("sub/bg.png"));
            zos.write(zipBgBytes);
            zos.closeEntry();
        }

        // Loose directory with Latin-1 character in .osu file + unquoted background image
        Path looseDir = libDir.resolve("loose_song");
        Files.createDirectories(looseDir);
        String looseOsu = "osu file format v14\n[General]\nAudioFilename: a.wav\nMode: 0\n"
            + "[Metadata]\nTitle: Caf\u00E9 Loose\nArtist: Art\nVersion: Easy\n"
            + "[Events]\n0,0,cover.jpg,0,0\n"
            + "[TimingPoints]\n0,500,4,1,0,100,1,0\n"
            + "[HitObjects]\n256,192,1000,1,0\n";
        // Write using ISO-8859-1 bytes to verify non-UTF-8 tolerance
        Files.write(looseDir.resolve("song.osu"), looseOsu.getBytes(StandardCharsets.ISO_8859_1));
        Files.write(looseDir.resolve("COVER.JPG"), looseBgBytes);

        BeatmapLibrary library = new BeatmapLibrary(libDir, null);
        library.reload();

        assertEquals(2, library.listAll().size());
        BeatmapSummary zipSummary = library.findFirstMatching("Zip BG Song").orElseThrow();
        BeatmapSummary looseSummary = library.findFirstMatching("Loose").orElseThrow();

        byte[] loadedZipBg = library.loadBackgroundBytes(zipSummary).orElseThrow();
        assertEquals(zipBgBytes.length, loadedZipBg.length);
        assertEquals(zipBgBytes[0], loadedZipBg[0]);

        byte[] loadedLooseBg = library.loadBackgroundBytes(looseSummary).orElseThrow();
        assertEquals(looseBgBytes.length, loadedLooseBg.length);
        assertEquals(looseBgBytes[0], loadedLooseBg[0]);
    }

    @Test
    void parsesVideoEventsExtractsCachedOszVideoAndGroupsBeatmapSets(@TempDir Path tempDir) throws IOException {
        Path libDir = tempDir.resolve("beatmaps");
        Files.createDirectories(libDir);

        byte[] zipVideoPayload = "fake-mp4-video-stream-bytes-1234567890".getBytes(StandardCharsets.UTF_8);
        byte[] looseVideoPayload = "fake-avi-loose-video".getBytes(StandardCharsets.UTF_8);

        // 1. Multi-difficulty .osz with Video event (quoted, negative offset, trailing 0,0)
        Path oszPath = libDir.resolve("2363269_pack.osz");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(oszPath), StandardCharsets.UTF_8)) {
            String diffHard = osuWithVideo("Kislorod", "CUPSIZE", "Hard", "audio.ogg", "Video,-1250,\"mv.mp4\",0,0", 190.0, 26);
            String diffEasy = osuWithVideo("Kislorod", "CUPSIZE", "Easy", "audio.ogg", "1,-1250,\"MV.MP4\"", 115.0, 12);
            writeZipEntry(zos, "CUPSIZE - Kislorod [Hard].osu", diffHard);
            writeZipEntry(zos, "CUPSIZE - Kislorod [Easy].osu", diffEasy);
            zos.putNextEntry(new ZipEntry("mv.mp4"));
            zos.write(zipVideoPayload);
            zos.closeEntry();
        }

        // 2. Subfolder loose beatmapset with 2 difficulties + sibling unquoted video
        Path subFolder = libDir.resolve("SubfolderSet");
        Files.createDirectories(subFolder);
        Files.writeString(
            subFolder.resolve("song_easy.osu"),
            osuWithVideo("Alpha Song", "ArtistA", "Easy", "a.mp3", "Video,500,clip.avi", 120.0, 10),
            StandardCharsets.UTF_8
        );
        Files.writeString(
            subFolder.resolve("song_insane.osu"),
            osuWithVideo("Alpha Song", "ArtistA", "Insane", "a.mp3", "1,500,clip.avi,0,0", 180.0, 24),
            StandardCharsets.UTF_8
        );
        Files.write(subFolder.resolve("CLIP.AVI"), looseVideoPayload);

        // 3. Root-level loose maps sharing artist|title|creator -> grouped together
        Files.writeString(
            libDir.resolve("root_a.osu"),
            osuWithVideo("Root Song", "Solo", "Normal", "r.wav", "", 130.0, 12),
            StandardCharsets.UTF_8
        );
        Files.writeString(
            libDir.resolve("root_b.osu"),
            osuWithVideo("Root Song", "Solo", "Hard", "r.wav", "", 165.0, 20),
            StandardCharsets.UTF_8
        );

        BuiltinTrackProvider builtins = new BuiltinTrackProvider() {
            @Override
            public List<BuiltinMapSource> getBuiltinMapSources() {
                return List.of(
                    new BuiltinMapSource("b-hard", "t-hard", simpleOsu("Builtin Hard", "MC", "Hard", "", 0, 175.0)),
                    new BuiltinMapSource("b-easy", "t-easy", simpleOsu("Builtin Easy", "MC", "Easy", "", 0, 110.0))
                );
            }

            @Override
            public PcmTrack synthesizeTrack(String trackId) {
                return new PcmTrack(new short[0], 44100);
            }
        };

        BeatmapLibrary library = new BeatmapLibrary(libDir, builtins);
        library.reload();

        // Verify listGrouped ordering: built-in sets first (ascending minStars), then user sets alphabetically by title
        List<BeatmapSetGroup> groups = library.listGrouped();
        assertEquals(5, groups.size());
        assertTrue(groups.get(0).builtin());
        assertEquals("builtin:b-easy", groups.get(0).setId());
        assertEquals(1, groups.get(0).difficulties().size());
        assertTrue(groups.get(1).builtin());
        assertEquals("builtin:b-hard", groups.get(1).setId());

        // User sets sorted alphabetically: "Alpha Song" -> "Kislorod" -> "Root Song"
        BeatmapSetGroup alpha = groups.get(2);
        BeatmapSetGroup kislorod = groups.get(3);
        BeatmapSetGroup root = groups.get(4);

        assertEquals("Alpha Song", alpha.title());
        assertEquals(2, alpha.difficulties().size());
        assertEquals("Easy", alpha.difficulties().get(0).metadata().version());
        assertEquals("Insane", alpha.difficulties().get(1).metadata().version());
        assertTrue(alpha.minStars() <= alpha.maxStars());

        assertEquals("Kislorod", kislorod.title());
        assertEquals(2, kislorod.difficulties().size());
        assertEquals("Easy", kislorod.difficulties().get(0).metadata().version());
        assertEquals("Hard", kislorod.difficulties().get(1).metadata().version());

        assertEquals("Root Song", root.title());
        assertEquals(2, root.difficulties().size());

        // Verify [Events] Video parsing on both BeatmapSummary and full Beatmap + extractVideoInfo
        BeatmapSummary zipEasy = kislorod.difficulties().get(0);
        assertTrue(zipEasy.hasVideo());
        assertEquals("MV.MP4", zipEasy.videoFilename());
        assertEquals(-1250, zipEasy.videoOffsetMs());

        Beatmap loadedZipEasy = library.loadFull(zipEasy);
        assertEquals("MV.MP4", loadedZipEasy.videoFilename());
        assertEquals(-1250, loadedZipEasy.videoOffsetMs());

        OsuBeatmapParser.VideoInfo extracted = OsuBeatmapParser.extractVideoInfo(
            "[Events]\n0,0,\"bg.jpg\",0,0\nVideo,2400,\"intro,cut.mp4\",0,0\n"
        );
        assertTrue(extracted.isPresent());
        assertEquals("intro,cut.mp4", extracted.filename());
        assertEquals(2400, extracted.offsetMs());

        // Resolve video from .osz -> extracted into .video_cache and reused on second call
        BeatmapLibrary.VideoAsset zipAsset1 = library.resolveVideoAsset(zipEasy).orElseThrow();
        assertEquals(-1250, zipAsset1.offsetMs());
        assertTrue(zipAsset1.file().startsWith(libDir.resolve(".video_cache")));
        assertEquals(zipVideoPayload.length, Files.size(zipAsset1.file()));

        BeatmapLibrary.VideoAsset zipAsset2 = library.resolveVideoAsset(zipEasy).orElseThrow();
        assertEquals(zipAsset1.file(), zipAsset2.file(), "Second resolve should reuse cached video file");

        // Resolve video from loose subfolder (case-insensitive clip.avi -> CLIP.AVI)
        BeatmapLibrary.VideoAsset looseAsset = library.resolveVideoAsset(alpha.difficulties().get(0)).orElseThrow();
        assertEquals(500, looseAsset.offsetMs());
        assertTrue(Files.isSameFile(subFolder.resolve("CLIP.AVI"), looseAsset.file()));
        assertEquals(looseVideoPayload.length, Files.size(looseAsset.file()));

        // Maps without video return Optional.empty()
        assertTrue(library.resolveVideoAsset(root.difficulties().get(0)).isEmpty());
        assertTrue(library.resolveVideoAsset(groups.get(0).representative()).isEmpty());
    }

    @Test
    void sortsBeatmapSetsAcrossAll8SortModesAscAndDesc(@TempDir Path tempDir) throws IOException {
        Path libDir = tempDir.resolve("beatmaps");
        Files.createDirectories(libDir);

        // User set 1: Title="Zephyr", Artist="Alpha", Creator="MapperZ", fast 200 BPM, short 10 objs, newest mtime
        Path set1Dir = libDir.resolve("set1");
        Files.createDirectories(set1Dir);
        Path set1File = set1Dir.resolve("zephyr.osu");
        Files.writeString(set1File, osuCustom("Zephyr", "Alpha", "MapperZ", "Insane", 200.0, 10), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(set1File, FileTime.fromMillis(3_000_000L));

        // User set 2: Title="Aurora", Artist="Zeta", Creator="MapperA", slow 100 BPM, long 40 objs, middle mtime
        Path set2Dir = libDir.resolve("set2");
        Files.createDirectories(set2Dir);
        Path set2File = set2Dir.resolve("aurora.osu");
        Files.writeString(set2File, osuCustom("Aurora", "Zeta", "MapperA", "Normal", 100.0, 40), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(set2File, FileTime.fromMillis(2_000_000L));

        // User set 3: Title="Mirage", Artist="Mid", Creator="MapperM", medium 150 BPM, 20 objs, oldest user mtime
        Path set3Dir = libDir.resolve("set3");
        Files.createDirectories(set3Dir);
        Path set3File = set3Dir.resolve("mirage.osu");
        Files.writeString(set3File, osuCustom("Mirage", "Mid", "MapperM", "Hard", 150.0, 20), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(set3File, FileTime.fromMillis(1_000_000L));

        // Built-in set: Title="Blocky", Artist="Builtin", Creator="Core", 120 BPM, 15 objs, dateAdded=0L
        BuiltinTrackProvider builtins = new BuiltinTrackProvider() {
            @Override
            public List<BuiltinMapSource> getBuiltinMapSources() {
                return List.of(new BuiltinMapSource("b-1", "t-1", osuCustom("Blocky", "Builtin", "Core", "Easy", 120.0, 15)));
            }

            @Override
            public PcmTrack synthesizeTrack(String trackId) {
                return new PcmTrack(new short[0], 44100);
            }
        };

        BeatmapLibrary library = new BeatmapLibrary(libDir, builtins);
        library.reload();

        // Enum lookup sanity
        assertEquals(BeatmapSortMode.DATE_ADDED, BeatmapSortMode.fromNameOrDefault("Date Added", BeatmapSortMode.TITLE));
        assertEquals(BeatmapSortMode.RANK_ACHIEVED, BeatmapSortMode.fromNameOrDefault("rank_achieved", BeatmapSortMode.TITLE));
        assertEquals(BeatmapSortMode.BPM, BeatmapSortMode.fromNameOrDefault("unknown", BeatmapSortMode.BPM));

        // 1. TITLE asc / desc
        assertEquals(List.of("Aurora", "Blocky", "Mirage", "Zephyr"),
            titlesOf(library.listGrouped(BeatmapSortMode.TITLE, true, id -> Optional.empty())));
        assertEquals(List.of("Zephyr", "Mirage", "Blocky", "Aurora"),
            titlesOf(library.listGrouped(BeatmapSortMode.TITLE, false, id -> Optional.empty())));

        // 2. ARTIST asc / desc: Alpha, Builtin, Mid, Zeta
        assertEquals(List.of("Zephyr", "Blocky", "Mirage", "Aurora"),
            titlesOf(library.listGrouped(BeatmapSortMode.ARTIST, true, id -> Optional.empty())));
        assertEquals(List.of("Aurora", "Mirage", "Blocky", "Zephyr"),
            titlesOf(library.listGrouped(BeatmapSortMode.ARTIST, false, id -> Optional.empty())));

        // 3. CREATOR asc / desc: Core, MapperA, MapperM, MapperZ
        assertEquals(List.of("Blocky", "Aurora", "Mirage", "Zephyr"),
            titlesOf(library.listGrouped(BeatmapSortMode.CREATOR, true, id -> Optional.empty())));
        assertEquals(List.of("Zephyr", "Mirage", "Aurora", "Blocky"),
            titlesOf(library.listGrouped(BeatmapSortMode.CREATOR, false, id -> Optional.empty())));

        // 4. DIFFICULTY asc / desc
        List<BeatmapSetGroup> diffAsc = library.listGrouped(BeatmapSortMode.DIFFICULTY, true, id -> Optional.empty());
        List<BeatmapSetGroup> diffDesc = library.listGrouped(BeatmapSortMode.DIFFICULTY, false, id -> Optional.empty());
        for (int i = 1; i < diffAsc.size(); i++) {
            assertTrue(diffAsc.get(i - 1).minStars() <= diffAsc.get(i).minStars());
            assertTrue(diffDesc.get(i - 1).minStars() >= diffDesc.get(i).minStars());
        }

        // 5. BPM asc / desc: 100 (Aurora), 120 (Blocky), 150 (Mirage), 200 (Zephyr)
        assertEquals(List.of("Aurora", "Blocky", "Mirage", "Zephyr"),
            titlesOf(library.listGrouped(BeatmapSortMode.BPM, true, id -> Optional.empty())));
        assertEquals(List.of("Zephyr", "Mirage", "Blocky", "Aurora"),
            titlesOf(library.listGrouped(BeatmapSortMode.BPM, false, id -> Optional.empty())));

        // 6. LENGTH asc / desc: Zephyr (10@200bpm=3.7s) < Blocky (15@120bpm=8s) < Mirage (20@150bpm=8.6s) < Aurora (40@100bpm=24.4s)
        assertEquals(List.of("Zephyr", "Blocky", "Mirage", "Aurora"),
            titlesOf(library.listGrouped(BeatmapSortMode.LENGTH, true, id -> Optional.empty())));
        assertEquals(List.of("Aurora", "Mirage", "Blocky", "Zephyr"),
            titlesOf(library.listGrouped(BeatmapSortMode.LENGTH, false, id -> Optional.empty())));

        // 7. DATE_ADDED asc / desc: Builtin (0) < Mirage (1M) < Aurora (2M) < Zephyr (3M)
        assertEquals(List.of("Blocky", "Mirage", "Aurora", "Zephyr"),
            titlesOf(library.listGrouped(BeatmapSortMode.DATE_ADDED, true, id -> Optional.empty())));
        assertEquals(List.of("Zephyr", "Aurora", "Mirage", "Blocky"),
            titlesOf(library.listGrouped(BeatmapSortMode.DATE_ADDED, false, id -> Optional.empty())));

        // 8. RANK_ACHIEVED asc (SS -> A -> C -> Unplayed) & desc (C -> A -> SS -> Unplayed)
        String auroraId = library.findFirstMatching("Aurora").orElseThrow().id();
        String mirageId = library.findFirstMatching("Mirage").orElseThrow().id();
        String zephyrId = library.findFirstMatching("Zephyr").orElseThrow().id();
        Map<String, Grade> grades = Map.of(
            mirageId, Grade.SS,
            zephyrId, Grade.A,
            auroraId, Grade.C
            // Blocky intentionally unplayed -> always grouped at bottom
        );
        assertEquals(List.of("Mirage", "Zephyr", "Aurora", "Blocky"),
            titlesOf(library.listGrouped(BeatmapSortMode.RANK_ACHIEVED, true, id -> Optional.ofNullable(grades.get(id)))));
        assertEquals(List.of("Aurora", "Zephyr", "Mirage", "Blocky"),
            titlesOf(library.listGrouped(BeatmapSortMode.RANK_ACHIEVED, false, id -> Optional.ofNullable(grades.get(id)))));
    }

    @Test
    void deletesOszWithVideoCacheLooseFoldersSingleDiffsAndRejectsBuiltinsAndTraversal(@TempDir Path tempDir) throws IOException {
        Path libDir = tempDir.resolve("beatmaps");
        Files.createDirectories(libDir);

        // External file outside beatmapsDir (must NEVER be deleted via crafted path traversal)
        Path outsideFile = tempDir.resolve("outside_secret.osu");
        Files.writeString(outsideFile, osuCustom("Outside", "Sec", "C", "Easy", 120.0, 5), StandardCharsets.UTF_8);

        // 1. .osz with video
        Path oszFile = libDir.resolve("pack_vid.osz");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(oszFile), StandardCharsets.UTF_8)) {
            writeZipEntry(zos, "map.osu", osuWithVideo("OszVideo", "Art", "Hard", "a.ogg", "Video,0,\"bg.mp4\"", 150.0, 12));
            writeZipEntry(zos, "bg.mp4", "video-bytes-for-delete-test");
        }

        // 2. Subfolder set with 2 loose diffs
        Path subDir = libDir.resolve("LooseFolder");
        Files.createDirectories(subDir);
        Path subDiff1 = subDir.resolve("d1.osu");
        Path subDiff2 = subDir.resolve("d2.osu");
        Files.writeString(subDiff1, osuCustom("FolderSong", "Art", "C", "Easy", 120.0, 10), StandardCharsets.UTF_8);
        Files.writeString(subDiff2, osuCustom("FolderSong", "Art", "C", "Hard", 160.0, 15), StandardCharsets.UTF_8);

        // 3. Another subfolder set to test whole-folder set deletion
        Path delFolder = libDir.resolve("DeleteWholeFolder");
        Files.createDirectories(delFolder);
        Files.writeString(delFolder.resolve("only.osu"), osuCustom("WholeFolderSong", "Art", "C", "Normal", 130.0, 10), StandardCharsets.UTF_8);
        Files.writeString(delFolder.resolve("audio.wav"), "RIFF", StandardCharsets.UTF_8);

        BuiltinTrackProvider builtins = new BuiltinTrackProvider() {
            @Override
            public List<BuiltinMapSource> getBuiltinMapSources() {
                return List.of(new BuiltinMapSource("b-safe", "t-safe", osuCustom("SafeBuiltin", "MC", "MC", "Easy", 120.0, 10)));
            }

            @Override
            public PcmTrack synthesizeTrack(String trackId) {
                return new PcmTrack(new short[0], 44100);
            }
        };

        BeatmapLibrary library = new BeatmapLibrary(libDir, builtins);
        library.reload();

        // Built-in songs can be deleted persistently and restored cleanly
        BeatmapSetGroup builtinGroup = library.listGrouped().stream().filter(BeatmapSetGroup::builtin).findFirst().orElseThrow();
        assertFalse(library.canDeleteDifficultyIndividually(builtinGroup.representative()));
        assertEquals(0, library.getDeletedBuiltinCount());
        assertTrue(library.deleteBeatmapSet(builtinGroup));
        assertEquals(1, library.getDeletedBuiltinCount());
        assertTrue(library.findFirstMatching("SafeBuiltin").isEmpty());
        assertTrue(Files.isRegularFile(libDir.resolve(".deleted_builtins.txt")));

        // Deletion persists across a brand-new BeatmapLibrary instance
        BeatmapLibrary freshInstance = new BeatmapLibrary(libDir, builtins);
        freshInstance.reload();
        assertEquals(1, freshInstance.getDeletedBuiltinCount());
        assertTrue(freshInstance.findFirstMatching("SafeBuiltin").isEmpty());

        // restoreBuiltinMaps() brings deleted built-ins back and removes marker file
        assertEquals(1, freshInstance.restoreBuiltinMaps());
        assertEquals(0, freshInstance.getDeletedBuiltinCount());
        assertTrue(freshInstance.findFirstMatching("SafeBuiltin").isPresent());
        assertFalse(Files.exists(libDir.resolve(".deleted_builtins.txt")));

        // Also verify deleteDifficulty works on a built-in summary, then restore for subsequent checks
        BeatmapSummary restoredBuiltin = freshInstance.findFirstMatching("SafeBuiltin").orElseThrow();
        assertTrue(freshInstance.deleteDifficulty(restoredBuiltin));
        assertEquals(1, freshInstance.getDeletedBuiltinCount());
        assertEquals(1, freshInstance.restoreBuiltinMaps());
        library.reload();
        assertEquals(0, library.getDeletedBuiltinCount());

        // Extract cached video for .osz, then delete .osz set -> both .osz AND cached video removed!
        BeatmapSetGroup oszGroup = library.listGrouped().stream()
            .filter(g -> g.title().equals("OszVideo")).findFirst().orElseThrow();
        assertFalse(library.canDeleteDifficultyIndividually(oszGroup.representative()), "Entries inside .osz cannot be deleted individually");
        assertFalse(library.deleteDifficulty(oszGroup.representative()));

        Path cachedVideo = library.resolveVideoAsset(oszGroup.representative()).orElseThrow().file();
        assertTrue(Files.isRegularFile(cachedVideo));

        assertTrue(library.deleteBeatmapSet(oszGroup));
        assertFalse(Files.exists(oszFile), ".osz archive should be deleted");
        assertFalse(Files.exists(cachedVideo), "Matching .video_cache file should be deleted with .osz");
        assertTrue(library.findFirstMatching("OszVideo").isEmpty());

        // Delete whole loose subfolder set
        BeatmapSetGroup wholeFolderGroup = library.listGrouped().stream()
            .filter(g -> g.title().equals("WholeFolderSong")).findFirst().orElseThrow();
        assertTrue(library.deleteBeatmapSet(wholeFolderGroup));
        assertFalse(Files.exists(delFolder), "Loose beatmapset subfolder should be removed recursively");

        // Delete single difficulties one-by-one from LooseFolder; deleting the last removes the empty folder
        BeatmapSetGroup folderGroup = library.listGrouped().stream()
            .filter(g -> g.title().equals("FolderSong")).findFirst().orElseThrow();
        assertEquals(2, folderGroup.difficulties().size());
        BeatmapSummary firstDiff = folderGroup.difficulties().get(0);
        assertTrue(library.canDeleteDifficultyIndividually(firstDiff));
        assertTrue(library.deleteDifficulty(firstDiff));
        assertTrue(Files.isDirectory(subDir), "Subfolder should remain while second diff still exists");

        BeatmapSummary remainingDiff = library.findFirstMatching("FolderSong").orElseThrow();
        assertTrue(library.deleteDifficulty(remainingDiff));
        assertFalse(Files.exists(subDir), "Empty subfolder should be cleaned up after deleting final diff");

        // Reject path-traversal deletion attempts outside beatmapsDir
        BeatmapSummary craftedOutside = new BeatmapSummary(
            "evil",
            builtinGroup.representative().metadata(),
            DifficultySettings.DEFAULT,
            1.0, 120.0, 120.0, 120.0, 5000L, 0, 5, 5, 0, 0,
            false, null, outsideFile, null
        );
        BeatmapSetGroup craftedGroup = new BeatmapSetGroup(
            "evil-set", "Outside", "Sec", "C", false,
            1.0, 1.0, 120.0, 120.0, 5000L, craftedOutside, List.of(craftedOutside), 0L
        );
        assertFalse(library.deleteDifficulty(craftedOutside));
        assertFalse(library.deleteBeatmapSet(craftedGroup));
        assertTrue(Files.isRegularFile(outsideFile), "File outside beatmapsDir must NEVER be deleted");
    }

    private static List<String> titlesOf(List<BeatmapSetGroup> groups) {
        return groups.stream().map(BeatmapSetGroup::title).toList();
    }

    private static String osuCustom(String title, String artist, String creator, String version, double bpm, int objectCount) {
        double beatMs = 60000.0 / bpm;
        StringBuilder sb = new StringBuilder();
        sb.append("osu file format v14\n\n")
            .append("[General]\nAudioFilename: audio.mp3\nMode: 0\n\n")
            .append("[Metadata]\nTitle:").append(title)
            .append("\nArtist:").append(artist)
            .append("\nCreator:").append(creator)
            .append("\nVersion:").append(version)
            .append("\n\n[Difficulty]\nHPDrainRate:5\nCircleSize:4\nOverallDifficulty:5\nApproachRate:7\nSliderMultiplier:1.4\nSliderTickRate:1\n\n")
            .append("[TimingPoints]\n0,").append(beatMs).append(",4,1,0,100,1,0\n\n")
            .append("[HitObjects]\n");
        for (int i = 0; i < objectCount; i++) {
            int x = (i % 2 == 0) ? 120 : 390;
            int y = (i % 4 < 2) ? 100 : 280;
            int t = (int) Math.round(1000.0 + i * beatMs);
            sb.append(x).append(",").append(y).append(",").append(t).append(",").append(i == 0 ? 5 : 1).append(",0\n");
        }
        return sb.toString();
    }

    private static String osuWithVideo(
        String title,
        String artist,
        String version,
        String audioFile,
        String videoEventLine,
        double bpm,
        int objectCount
    ) {
        double beatMs = 60000.0 / bpm;
        StringBuilder sb = new StringBuilder();
        sb.append("osu file format v14\n\n")
            .append("[General]\n")
            .append("AudioFilename: ").append(audioFile).append("\n")
            .append("Mode: 0\n\n")
            .append("[Metadata]\n")
            .append("Title:").append(title).append("\n")
            .append("Artist:").append(artist).append("\n")
            .append("Creator:Mapper\n")
            .append("Version:").append(version).append("\n\n")
            .append("[Difficulty]\n")
            .append("HPDrainRate:5\n")
            .append("CircleSize:4\n")
            .append("OverallDifficulty:5\n")
            .append("ApproachRate:7\n")
            .append("SliderMultiplier:1.4\n")
            .append("SliderTickRate:1\n\n")
            .append("[Events]\n")
            .append("0,0,\"bg.jpg\",0,0\n");
        if (videoEventLine != null && !videoEventLine.isBlank()) {
            sb.append(videoEventLine).append("\n");
        }
        sb.append("\n[TimingPoints]\n")
            .append("0,").append(beatMs).append(",4,1,0,100,1,0\n\n")
            .append("[HitObjects]\n");
        for (int i = 0; i < objectCount; i++) {
            int x = (i % 2 == 0) ? 120 : 390;
            int y = (i % 4 < 2) ? 100 : 280;
            int t = (int) Math.round(1000.0 + i * beatMs);
            sb.append(x).append(",").append(y).append(",").append(t).append(",").append(i == 0 ? 5 : 1).append(",0\n");
        }
        return sb.toString();
    }

    private static List<HitObject> generateCirclePattern(int count, double spacingMs, double jumpPx) {
        List<HitObject> list = new ArrayList<>(count);
        double x = 100.0;
        double y = 192.0;
        for (int i = 0; i < count; i++) {
            double angle = (i % 4) * (Math.PI / 2.0) + 0.35;
            double nextX = Math.clamp(256.0 + Math.cos(angle) * (jumpPx * 0.5), 40.0, 472.0);
            double nextY = Math.clamp(192.0 + Math.sin(angle) * (jumpPx * 0.5), 40.0, 344.0);
            if (i > 0) {
                Vec2 prev = list.get(i - 1).startPos();
                double dx = nextX - prev.x();
                double dy = nextY - prev.y();
                double d = Math.hypot(dx, dy);
                if (d > 1e-6) {
                    x = prev.x() + (dx / d) * jumpPx;
                    y = prev.y() + (dy / d) * jumpPx;
                }
            }
            list.add(new HitObject.HitCircle(i, 1000.0 + i * spacingMs, new Vec2(x, y), i == 0, i + 1, 0, 0));
        }
        return list;
    }

    private static String simpleOsu(String title, String artist, String version, String audioFile, int mode, double bpm) {
        double beatMs = 60000.0 / bpm;
        StringBuilder sb = new StringBuilder();
        sb.append("osu file format v14\n\n")
            .append("[General]\n")
            .append("AudioFilename: ").append(audioFile).append("\n")
            .append("Mode: ").append(mode).append("\n\n")
            .append("[Metadata]\n")
            .append("Title:").append(title).append("\n")
            .append("Artist:").append(artist).append("\n")
            .append("Creator:Test\n")
            .append("Version:").append(version).append("\n\n")
            .append("[Difficulty]\n")
            .append("HPDrainRate:5\n")
            .append("CircleSize:4\n")
            .append("OverallDifficulty:5\n")
            .append("ApproachRate:7\n")
            .append("SliderMultiplier:1.4\n")
            .append("SliderTickRate:1\n\n")
            .append("[TimingPoints]\n")
            .append("0,").append(beatMs).append(",4,1,0,100,1,0\n\n")
            .append("[HitObjects]\n");
        for (int i = 0; i < 20; i++) {
            int x = (i % 2 == 0) ? 140 : 370;
            int y = (i % 4 < 2) ? 120 : 260;
            int t = (int) Math.round(1000.0 + i * beatMs);
            sb.append(x).append(",").append(y).append(",").append(t).append(",").append(i == 0 ? 5 : 1).append(",0\n");
        }
        return sb.toString();
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
