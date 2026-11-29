package com.mcosu.core.engine;

import com.mcosu.core.model.AudioSourceRef;
import com.mcosu.core.model.Beatmap;
import com.mcosu.core.model.BeatmapMetadata;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.CurveType;
import com.mcosu.core.model.DifficultySettings;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.HitObject;
import com.mcosu.core.model.HitSoundMask;
import com.mcosu.core.model.Judgement;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.model.ScoreRecord;
import com.mcosu.core.model.SliderPath;
import com.mcosu.core.model.SliderTick;
import com.mcosu.core.model.TimingPoint;
import com.mcosu.core.model.Vec2;
import com.mcosu.core.storage.OsuConfig;
import com.mcosu.core.storage.ScoreStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OsuGameEngineTest {
    private static final long MS_TO_NS = 1_000_000L;

    @Test
    void difficultyFormulasMatchOsuStandard() {
        DifficultySettings raw = new DifficultySettings(5.0, 4.0, 5.0, 5.0, 1.4, 1.0);

        DifficultyStats nm = DifficultyStats.from(raw, ModSet.empty());
        assertEquals(54.4 - 4.48 * 4.0, nm.circleRadius(), 1e-6);
        assertEquals(1200.0, nm.preemptMs(), 1e-6);
        assertEquals(800.0, nm.fadeInMs(), 1e-6);
        assertEquals(50.0, nm.hitWindow300Ms(), 1e-6);
        assertEquals(100.0, nm.hitWindow100Ms(), 1e-6);
        assertEquals(150.0, nm.hitWindow50Ms(), 1e-6);

        DifficultyStats ar9 = DifficultyStats.from(new DifficultySettings(5, 4, 8, 9, 1.4, 1.0), ModSet.empty());
        assertEquals(600.0, ar9.preemptMs(), 1e-6);
        assertEquals(400.0, ar9.fadeInMs(), 1e-6);
        assertEquals(32.0, ar9.hitWindow300Ms(), 1e-6);

        DifficultyStats ez = DifficultyStats.from(raw, ModSet.of(Mod.EASY));
        assertEquals(2.0, ez.effectiveCS(), 1e-6);
        assertEquals(2.5, ez.effectiveAR(), 1e-6);
        assertEquals(1500.0, ez.preemptMs(), 1e-6);

        DifficultyStats hr = DifficultyStats.from(new DifficultySettings(8, 8, 8, 8, 1.4, 1.0), ModSet.of(Mod.HARD_ROCK));
        assertEquals(10.0, hr.effectiveCS(), 1e-6);
        assertEquals(10.0, hr.effectiveAR(), 1e-6);
        assertEquals(450.0, hr.preemptMs(), 1e-6);
        assertEquals(new Vec2(100, 284), hr.transformPos(new Vec2(100, 100)));
    }

    @Test
    void circleJudgementWindows300_100_50_AndAutoMiss() {
        List<HitObject> objs = List.of(
            new HitObject.HitCircle(0, 1000, new Vec2(150, 150), true, 1, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(1, 2000, new Vec2(250, 150), false, 2, 0, HitSoundMask.WHISTLE),
            new HitObject.HitCircle(2, 3000, new Vec2(350, 150), false, 3, 0, HitSoundMask.CLAP),
            new HitObject.HitCircle(3, 4000, new Vec2(256, 250), false, 4, 0, HitSoundMask.FINISH)
        );
        Beatmap map = buildTestBeatmap("circles", new DifficultySettings(3, 4, 5, 5, 1.4, 1.0), objs);
        List<Judgement> recorded = new ArrayList<>();
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.empty(), 0.0, new EngineEvents() {
            @Override
            public void onJudgement(int objectIndex, Judgement judgement, Vec2 position, double timingErrorMs) {
                recorded.add(judgement);
            }
        });

        engine.start(0L);
        advanceToSongMs(engine, 1020.0); // +20ms -> 300
        engine.onKeyPress(InputChannel.K1, 150, 150);
        engine.onKeyRelease(InputChannel.K1);

        advanceToSongMs(engine, 2075.0); // +75ms -> 100
        engine.onKeyPress(InputChannel.K2, 250, 150);
        engine.onKeyRelease(InputChannel.K2);

        advanceToSongMs(engine, 3130.0); // +130ms -> 50
        engine.onKeyPress(InputChannel.K1, 350, 150);
        engine.onKeyRelease(InputChannel.K1);

        advanceToSongMs(engine, 5300.0);

        assertEquals(List.of(Judgement.HIT_300, Judgement.HIT_100, Judgement.HIT_50, Judgement.MISS), recorded);
        assertEquals(PlayState.COMPLETED, engine.getState());
        PlayResult result = engine.buildResult();
        assertEquals(1, result.count300());
        assertEquals(1, result.count100());
        assertEquals(1, result.count50());
        assertEquals(1, result.countMiss());
        assertEquals(3, result.maxCombo());
        assertEquals((300.0 + 100.0 + 50.0) / 1200.0, result.accuracy(), 1e-6);
    }

    @Test
    void hitErrorBarTelemetryRecordsSignedEarlyAndLateClicksAndExpires() {
        List<HitObject> objs = List.of(
            new HitObject.HitCircle(0, 1000, new Vec2(150, 150), true, 1, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(1, 2000, new Vec2(250, 150), false, 2, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(2, 8000, new Vec2(350, 150), false, 3, 0, HitSoundMask.NORMAL)
        );
        Beatmap map = buildTestBeatmap("hit_errors", new DifficultySettings(2, 4, 5, 5, 1.4, 1.0), objs);
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.empty(), 0.0, EngineEvents.NOOP);

        engine.start(0L);
        // Click 18ms EARLY on circle 0
        advanceToSongMs(engine, 982.0);
        engine.onKeyPress(InputChannel.K1, 150, 150);
        engine.onKeyRelease(InputChannel.K1);

        // Click 64ms LATE on circle 1
        advanceToSongMs(engine, 2064.0);
        engine.onKeyPress(InputChannel.K2, 250, 150);
        engine.onKeyRelease(InputChannel.K2);

        RenderState snap = engine.snapshot();
        assertEquals(50.0, snap.hitWindow300(), 1e-6);
        assertEquals(100.0, snap.hitWindow100(), 1e-6);
        assertEquals(150.0, snap.hitWindow50(), 1e-6);
        assertEquals(120.0, snap.currentBpm(), 1e-6);
        assertEquals(2, snap.hitErrorTicks().size());
        assertEquals(-18.0, snap.hitErrorTicks().get(0).errorMs(), 1e-3);
        assertEquals(Judgement.HIT_300, snap.hitErrorTicks().get(0).judgement());
        assertEquals(64.0, snap.hitErrorTicks().get(1).errorMs(), 1e-3);
        assertEquals(Judgement.HIT_100, snap.hitErrorTicks().get(1).judgement());

        // Advance past 5000ms lifetime for circle 0's error tick (982 + 5000 = 5982), while circle 1's stays alive until 7064
        advanceToSongMs(engine, 6500.0);
        RenderState afterExpire = engine.snapshot();
        assertEquals(1, afterExpire.hitErrorTicks().size());
        assertEquals(64.0, afterExpire.hitErrorTicks().get(0).errorMs(), 1e-3);
    }

    @Test
    void skipIntroJumpsBeforeFirstObjectAndDisablesOncePastCutoff() {
        List<HitObject> objs = List.of(
            new HitObject.HitCircle(0, 10_000.0, new Vec2(256, 192), true, 1, 0, HitSoundMask.NORMAL)
        );
        Beatmap map = buildTestBeatmap("long_intro", new DifficultySettings(3, 4, 5, 5, 1.4, 1.0), objs);
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.empty(), 0.0, EngineEvents.NOOP);

        engine.start(0L);
        advanceToSongMs(engine, 500.0);
        assertTrue(engine.canSkipIntro(), "10s intro at 500ms must be skippable");
        RenderState beforeSkip = engine.snapshot();
        assertTrue(beforeSkip.canSkipIntro());
        assertEquals(8200.0, beforeSkip.skipTargetMs(), 1e-6);

        long skipNowNs = Math.round((500.0 + 1500.0) * MS_TO_NS);
        OptionalDouble jumped = engine.skipIntro(skipNowNs);
        assertTrue(jumped.isPresent());
        assertEquals(8200.0, jumped.getAsDouble(), 1e-6);
        assertEquals(8200.0, engine.getSongTimeMs(), 1e-6);
        assertFalse(engine.canSkipIntro(), "Cannot skip again once already within 2.2s of first object");
        assertTrue(engine.skipIntro(skipNowNs).isEmpty());
    }

    @Test
    void sliderHysteresisTicksRepeatsAnd36msTailLeniency() {
        SliderPath linear = simpleLinearPath(new Vec2(100, 192), new Vec2(300, 192));
        List<SliderTick> ticks = List.of(
            new SliderTick(1250.0, new Vec2(200, 192), 0),
            new SliderTick(1750.0, new Vec2(200, 192), 1)
        );
        HitObject.SliderObject slider = new HitObject.SliderObject(
            0, 1000.0, 2000.0, new Vec2(100, 192), new Vec2(100, 192),
            true, 1, 0, HitSoundMask.NORMAL, CurveType.LINEAR,
            List.of(new Vec2(100, 192), new Vec2(300, 192)), 2, 200.0, 500.0,
            linear, ticks, List.of(HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.FINISH)
        );
        Beatmap map = buildTestBeatmap("slider_test", new DifficultySettings(3, 4, 5, 5, 1.4, 1.0), List.of(slider));

        AtomicInteger tickCount = new AtomicInteger();
        AtomicBoolean slideWasActive = new AtomicBoolean();
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.empty(), 0.0, new EngineEvents() {
            @Override
            public void onSliderTick(float volume) {
                tickCount.incrementAndGet();
            }

            @Override
            public void onSliderSlideActive(boolean active, float volume) {
                if (active) slideWasActive.set(true);
            }
        });

        engine.start(0L);
        double csRadius = engine.getDifficultyStats().circleRadius();

        advanceToSongMs(engine, 1000.0);
        engine.onKeyPress(InputChannel.K1, 100, 192);

        double offset = csRadius * 1.8;
        for (double t = 1020.0; t <= 1960.0; t += 20.0) {
            double elapsed = t - 1000.0;
            int span = elapsed < 500.0 ? 0 : 1;
            double p = span == 0 ? (elapsed / 500.0) : ((elapsed - 500.0) / 500.0);
            Vec2 ball = linear.positionAtSpan(span, p);
            engine.onCursorMove(ball.x(), ball.y() + offset);
            advanceToSongMs(engine, t);
        }

        Vec2 ballAt1975 = linear.positionAtSpan(1, (1975.0 - 1500.0) / 500.0);
        engine.onCursorMove(ballAt1975.x(), ballAt1975.y() + offset);
        advanceToSongMs(engine, 1975.0);
        engine.onKeyRelease(InputChannel.K1);
        advanceToSongMs(engine, 3300.0);

        assertEquals(2, tickCount.get(), "Both slider ticks should be hit via 2.4x follow-circle hysteresis");
        assertTrue(slideWasActive.get(), "Slider slide audio should have activated");
        PlayResult res = engine.buildResult();
        assertEquals(PlayState.COMPLETED, engine.getState());
        assertEquals(1, res.count300(), "36ms tail leniency should award 300 on early release at 1975ms");
        assertEquals(5, res.maxCombo(), "head + 2 ticks + 1 repeat + tail = 5 combo");
        assertEquals(Grade.SS, res.grade());
    }

    @Test
    void sliderBreakResetsComboAndFiresComboBreakEvent() {
        List<HitObject> objs = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            objs.add(new HitObject.HitCircle(i, 500 + i * 100, new Vec2(256, 192), i == 0, i + 1, 0, HitSoundMask.NORMAL));
        }
        SliderPath linear = simpleLinearPath(new Vec2(100, 192), new Vec2(300, 192));
        objs.add(new HitObject.SliderObject(
            20, 3000, 3600, new Vec2(100, 192), new Vec2(300, 192),
            true, 1, 1, HitSoundMask.NORMAL, CurveType.LINEAR,
            List.of(new Vec2(100, 192), new Vec2(300, 192)), 1, 200.0, 600.0,
            linear, List.of(new SliderTick(3300, new Vec2(200, 192), 0)), List.of(1, 1)
        ));
        Beatmap map = buildTestBeatmap("sliderbreak", new DifficultySettings(2, 4, 5, 5, 1.4, 1.0), objs);
        AtomicInteger comboBreaks = new AtomicInteger();
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.empty(), 0.0, new EngineEvents() {
            @Override
            public void onComboBreak() {
                comboBreaks.incrementAndGet();
            }
        });

        engine.start(0L);
        for (int i = 0; i < 20; i++) {
            advanceToSongMs(engine, 500 + i * 100);
            engine.onKeyPress(InputChannel.K1, 256, 192);
            engine.onKeyRelease(InputChannel.K1);
        }
        assertEquals(20, engine.snapshot().combo());

        advanceToSongMs(engine, 3000.0);
        engine.onKeyPress(InputChannel.K1, 100, 192);
        engine.onKeyRelease(InputChannel.K1);

        advanceToSongMs(engine, 3350.0);
        assertEquals(0, engine.snapshot().combo(), "Missing slider tick must reset combo");
        assertEquals(1, comboBreaks.get(), "Combo >= 20 break must trigger comboBreak event");
    }

    @Test
    void spinnerWrapAroundAndBonusScore() {
        HitObject.SpinnerObject spinner = new HitObject.SpinnerObject(0, 1000.0, 3000.0, true, 1, 0, HitSoundMask.FINISH);
        Beatmap map = buildTestBeatmap("spinner_test", new DifficultySettings(3, 4, 5, 5, 1.4, 1.0), List.of(spinner));

        AtomicInteger bonuses = new AtomicInteger();
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.empty(), 0.0, new EngineEvents() {
            @Override
            public void onSpinnerBonus() {
                bonuses.incrementAndGet();
            }
        });

        engine.start(0L);
        advanceToSongMs(engine, 1000.0);
        engine.onKeyPress(InputChannel.K1, 320, 192);

        int steps = 200;
        for (int i = 1; i <= steps; i++) {
            double t = 1000.0 + (2000.0 * i) / steps;
            double angle = (10.0 * 2.0 * Math.PI * i) / steps;
            engine.onCursorMove(256.0 + Math.cos(angle) * 60.0, 192.0 + Math.sin(angle) * 60.0);
            advanceToSongMs(engine, t);
        }
        engine.onKeyRelease(InputChannel.K1);
        advanceToSongMs(engine, 4300.0);

        assertEquals(PlayState.COMPLETED, engine.getState());
        assertEquals(1, engine.buildResult().count300());
        assertTrue(bonuses.get() >= 4, "Should earn multiple +1000 spinner bonuses beyond required rotations");
        assertTrue(engine.buildResult().score() >= 4000L);
    }

    @Test
    void hardRockFlipsCoordinatesAndNoFailPreventsFail() {
        List<HitObject> objs = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            objs.add(new HitObject.HitCircle(i, 500 + i * 250, new Vec2(200, 80), i == 0, i + 1, 0, HitSoundMask.NORMAL));
        }
        Beatmap map = buildTestBeatmap("hr_nf", new DifficultySettings(9, 4, 5, 5, 1.4, 1.0), objs);

        OsuGameEngine hrEngine = new OsuGameEngine(map, ModSet.of(Mod.HARD_ROCK), 0.0, EngineEvents.NOOP);
        hrEngine.start(0L);
        advanceToSongMs(hrEngine, 500.0);
        assertEquals(304.0, hrEngine.snapshot().circles().get(0).pos().y(), 1e-6);
        hrEngine.onKeyPress(InputChannel.K1, 200, 304);
        hrEngine.onKeyRelease(InputChannel.K1);
        assertEquals(1, hrEngine.snapshot().count300());

        AtomicBoolean failed = new AtomicBoolean();
        OsuGameEngine failEngine = new OsuGameEngine(map, ModSet.empty(), 0.0, new EngineEvents() {
            @Override
            public void onFail() {
                failed.set(true);
            }
        });
        failEngine.start(0L);
        for (double t = 0; t <= 6000; t += 50) {
            advanceToSongMs(failEngine, t);
        }
        assertEquals(PlayState.FAILED, failEngine.getState());
        assertTrue(failed.get());
        assertEquals(Grade.F, failEngine.buildResult().grade());

        OsuGameEngine nfEngine = new OsuGameEngine(map, ModSet.of(Mod.NO_FAIL), 0.0, EngineEvents.NOOP);
        nfEngine.start(0L);
        for (double t = 0; t <= 6000; t += 50) {
            advanceToSongMs(nfEngine, t);
        }
        assertEquals(PlayState.COMPLETED, nfEngine.getState());
        assertTrue(nfEngine.buildResult().passed());
    }

    @Test
    void autoPilotAchievesPerfectSSFullComboAcrossCirclesSlidersAndSpinners() {
        SliderPath linear = simpleLinearPath(new Vec2(120, 120), new Vec2(360, 260));
        List<HitObject> objs = List.of(
            new HitObject.HitCircle(0, 500, new Vec2(120, 120), true, 1, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(1, 700, new Vec2(220, 180), false, 2, 0, HitSoundMask.NORMAL),
            new HitObject.SliderObject(
                2, 950, 1950, new Vec2(120, 120), new Vec2(120, 120),
                false, 3, 0, HitSoundMask.NORMAL, CurveType.LINEAR,
                List.of(new Vec2(120, 120), new Vec2(360, 260)), 2, 277.8, 500.0,
                linear,
                List.of(new SliderTick(1200, linear.positionAtSpan(0, 0.5), 0),
                        new SliderTick(1700, linear.positionAtSpan(1, 0.5), 1)),
                List.of(1, 2, 4)
            ),
            new HitObject.HitCircle(3, 2100, new Vec2(400, 120), true, 1, 1, HitSoundMask.CLAP),
            new HitObject.SpinnerObject(4, 2400, 3800, true, 1, 2, HitSoundMask.FINISH)
        );
        Beatmap map = buildTestBeatmap("auto_ss", new DifficultySettings(6, 4.5, 8, 9, 1.4, 1.0), objs);
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.of(Mod.AUTO, Mod.DOUBLE_TIME), 0.0, EngineEvents.NOOP);

        engine.start(0L);
        long nowNs = 0L;
        long stepNs = Math.round(1_000_000_000.0 / 120.0);
        for (int frame = 0; frame < 1500 && engine.getState() == PlayState.PLAYING; frame++) {
            nowNs += stepNs;
            engine.update(nowNs, OptionalDouble.empty());
        }

        assertEquals(PlayState.COMPLETED, engine.getState());
        PlayResult res = engine.buildResult();
        assertEquals(Grade.SS, res.grade());
        assertEquals(1.0, res.accuracy(), 1e-9);
        assertEquals(5, res.count300());
        assertEquals(0, res.countMiss());
        assertTrue(res.isFullCombo());
        assertEquals(map.maxPossibleCombo(), res.maxCombo());
    }

    @Test
    void hostileImportedMapsHandledCleanly_EmptyNegativeNaNZeroDurationAnd3000ObjectPerf() {
        // 1. Empty hitObjects list completes cleanly without IOB
        Beatmap emptyMap = buildTestBeatmap("empty_map", DifficultySettings.DEFAULT, List.of());
        OsuGameEngine emptyEngine = new OsuGameEngine(emptyMap, ModSet.empty(), 0.0, EngineEvents.NOOP);
        emptyEngine.start(0L);
        assertFalse(emptyEngine.canSkipIntro());
        advanceToSongMs(emptyEngine, 2500.0);
        assertEquals(PlayState.COMPLETED, emptyEngine.getState());
        assertEquals(Grade.SS, emptyEngine.buildResult().grade());

        // 2. Negative timestamps, NaN coords, zero spanDuration slider, null SliderPath, and zero-duration spinner
        List<HitObject> hostile = List.of(
            new HitObject.HitCircle(0, -1000.0, new Vec2(Double.NaN, Double.POSITIVE_INFINITY), true, 1, 0, 1),
            new HitObject.SliderObject(
                1, -500.0, -500.0, new Vec2(200, 200), new Vec2(200, 200),
                false, 2, 0, 1, CurveType.LINEAR, List.of(new Vec2(200, 200)), 1, 0.0, 0.0,
                null, List.of(), List.of()
            ),
            new HitObject.SpinnerObject(2, 500.0, 400.0, true, 1, 1, 1) // end < start!
        );
        Beatmap hostileMap = buildTestBeatmap("hostile", DifficultySettings.DEFAULT, hostile);
        OsuGameEngine hostileEngine = new OsuGameEngine(hostileMap, ModSet.of(Mod.AUTO), 0.0, EngineEvents.NOOP);
        hostileEngine.start(0L);
        // Clock lead-in must start at min(0, -1000) - 1500 = -2500ms!
        assertEquals(-2500.0, hostileEngine.getSongTimeMs(), 1e-6);

        long nowNs = 0L;
        for (int i = 0; i < 600 && hostileEngine.getState() == PlayState.PLAYING; i++) {
            nowNs += 10L * MS_TO_NS;
            hostileEngine.update(nowNs, OptionalDouble.empty());
            RenderState snap = hostileEngine.snapshot();
            assertTrue(Double.isFinite(snap.cursorPos().x()) && Double.isFinite(snap.cursorPos().y()));
        }
        assertEquals(PlayState.COMPLETED, hostileEngine.getState());

        // 3. 3,000-object marathon beatmap performance & O(visible) snapshot check
        List<HitObject> marathon = new ArrayList<>(3000);
        for (int i = 0; i < 3000; i++) {
            marathon.add(new HitObject.HitCircle(
                i,
                500.0 + i * 100.0,
                new Vec2(80.0 + (i % 10) * 35.0, 80.0 + ((i / 10) % 7) * 35.0),
                i % 8 == 0,
                (i % 8) + 1,
                (i / 8) % 4,
                HitSoundMask.NORMAL
            ));
        }
        Beatmap marathonMap = buildTestBeatmap("marathon_3000", new DifficultySettings(4, 4, 6, 9, 1.4, 1.0), marathon);
        OsuGameEngine marathonEngine = new OsuGameEngine(marathonMap, ModSet.of(Mod.AUTO), 0.0, EngineEvents.NOOP);
        marathonEngine.start(0L);

        long startWall = System.nanoTime();
        long simNs = 0L;
        long stepNs = 20L * MS_TO_NS; // 50Hz stepping over 300s (~15,150 updates + snapshots)
        int snapshotsTaken = 0;
        while (marathonEngine.getState() == PlayState.PLAYING && snapshotsTaken < 20_000) {
            simNs += stepNs;
            marathonEngine.update(simNs, OptionalDouble.empty());
            RenderState snap = marathonEngine.snapshot();
            assertTrue(snap.circles().size() < 40, "Only visible window should be emitted, got " + snap.circles().size());
            snapshotsTaken++;
        }
        long elapsedMs = (System.nanoTime() - startWall) / 1_000_000L;
        assertEquals(PlayState.COMPLETED, marathonEngine.getState());
        assertEquals(Grade.SS, marathonEngine.buildResult().grade());
        assertEquals(3000, marathonEngine.buildResult().count300());
        assertTrue(elapsedMs < 3000L, "3,000-object marathon simulation + snapshots took too long: " + elapsedMs + "ms");
    }

    @Test
    void configAndScoreStoreTop5LeaderboardAndLegacyCompat(@TempDir Path tempDir) throws Exception {
        // OsuConfig round-trip including Wave 2 fields (selectedSkin, showHitErrorBar, showKeyOverlay)
        Path cfgPath = tempDir.resolve("config/mcosu.json");
        OsuConfig cfg = new OsuConfig();
        cfg.masterVolume = 0.65f;
        cfg.musicVolume = 0.55f;
        cfg.effectsVolume = 0.92f;
        cfg.audioOffsetMs = -18.5;
        cfg.backgroundDim = 0.85f;
        cfg.disableMouseButtons = true;
        cfg.k1Scancode = 29;
        cfg.k2Scancode = 27;
        cfg.selectedSkin = "user:My \"Cool\" Skin";
        cfg.showHitErrorBar = false;
        cfg.showKeyOverlay = false;
        cfg.showPlayfieldBorder = true;
        cfg.enableVideoBackgrounds = false;
        cfg.beatmapSortMode = "DATE_ADDED";
        cfg.beatmapSortAscending = false;
        cfg.save(cfgPath);

        OsuConfig loaded = OsuConfig.load(cfgPath);
        assertEquals(0.65f, loaded.masterVolume, 1e-3f);
        assertEquals(0.55f, loaded.musicVolume, 1e-3f);
        assertEquals(0.92f, loaded.effectsVolume, 1e-3f);
        assertEquals(-18.5, loaded.audioOffsetMs, 1e-2);
        assertEquals(0.85f, loaded.backgroundDim, 1e-3f);
        assertTrue(loaded.disableMouseButtons);
        assertEquals(29, loaded.k1Scancode);
        assertEquals(27, loaded.k2Scancode);
        assertEquals("user:My \"Cool\" Skin", loaded.selectedSkin);
        assertFalse(loaded.showHitErrorBar);
        assertFalse(loaded.showKeyOverlay);
        assertTrue(loaded.showPlayfieldBorder);
        assertFalse(loaded.enableVideoBackgrounds);
        assertEquals("DATE_ADDED", loaded.beatmapSortMode);
        assertFalse(loaded.beatmapSortAscending);

        // Legacy OsuConfig without new fields falls back cleanly to defaults
        Path legacyCfgPath = tempDir.resolve("config/legacy.json");
        Files.writeString(legacyCfgPath, "{\"masterVolume\": 0.5}", StandardCharsets.UTF_8);
        OsuConfig legacyLoaded = OsuConfig.load(legacyCfgPath);
        assertEquals(OsuConfig.DEFAULT_SKIN, legacyLoaded.selectedSkin);
        assertTrue(legacyLoaded.showHitErrorBar);
        assertTrue(legacyLoaded.showKeyOverlay);
        assertFalse(legacyLoaded.showPlayfieldBorder);
        assertTrue(legacyLoaded.enableVideoBackgrounds);
        assertEquals("DIFFICULTY", legacyLoaded.beatmapSortMode);
        assertTrue(legacyLoaded.beatmapSortAscending);

        // ScoreStore top-5 leaderboard + PB + unranked/failed filtering
        Path scoresPath = tempDir.resolve("mcosu_scores.json");
        ScoreStore store = new ScoreStore(scoresPath);
        PlayResult autoRun = new PlayResult("builtin:sunrise", 999999, 1.0, 100, 100, 50, 0, 0, 0, Grade.SS, ModSet.of(Mod.AUTO), true, 1000L);
        assertFalse(store.recordResult(autoRun, "Bot"), "AUTO mod scores must not be persisted");

        PlayResult failRun = new PlayResult("builtin:sunrise", 50000, 0.8, 20, 100, 20, 5, 0, 5, Grade.F, ModSet.empty(), false, 1100L);
        assertFalse(store.recordResult(failRun, "Steve"), "Failed runs must not be persisted");

        // Record 7 ranked runs -> only top 5 kept in descending score order
        long[] scores = {100_000, 250_000, 180_000, 320_000, 90_000, 210_000, 150_000};
        String[] names = {"A", "B", "C", "TopPlayer", "E", "F", "G"};
        for (int i = 0; i < scores.length; i++) {
            PlayResult r = new PlayResult("builtin:sunrise", scores[i], 0.95 + i * 0.005, 80 + i, 100, 45, 4, 1, 0, Grade.S, ModSet.of(Mod.DOUBLE_TIME), true, 2000L + i);
            boolean newPb = store.recordResult(r, names[i]);
            assertEquals(i == 0 || i == 1 || i == 3, newPb, "Unexpected PB flag at index " + i);
        }

        ScoreStore reloaded = new ScoreStore(scoresPath);
        reloaded.load();
        ScoreRecord pb = reloaded.getBest("builtin:sunrise").orElseThrow();
        assertEquals(320_000L, pb.bestScore());
        assertEquals(Grade.S, pb.bestGrade());
        assertEquals("DT", pb.modsCode());

        List<ScoreStore.LeaderboardEntry> board = reloaded.getLeaderboard("builtin:sunrise");
        assertEquals(5, board.size());
        assertEquals(320_000L, board.get(0).score());
        assertEquals("TopPlayer", board.get(0).playerName());
        assertEquals(250_000L, board.get(1).score());
        assertEquals(210_000L, board.get(2).score());
        assertEquals(180_000L, board.get(3).score());
        assertEquals(150_000L, board.get(4).score());
        assertEquals(45, board.get(0).count300());
        assertEquals(4, board.get(0).count100());
        assertEquals(1, board.get(0).count50());
        assertEquals(0, board.get(0).countMiss());

        // Legacy mcosu_scores.json (only "scores" array) backfills 1-entry leaderboard cleanly
        Path legacyScoresPath = tempDir.resolve("legacy_scores.json");
        Files.writeString(legacyScoresPath, """
            {
              "scores": [
                {
                  "beatmapId": "legacy_map",
                  "bestScore": 77777,
                  "bestAccuracy": 0.985,
                  "bestCombo": 42,
                  "bestGrade": "S",
                  "modsCode": "HR",
                  "achievedAtEpochMs": 9999
                }
              ]
            }
            """, StandardCharsets.UTF_8);
        ScoreStore legacyStore = new ScoreStore(legacyScoresPath);
        legacyStore.load();
        assertEquals(77777L, legacyStore.getBest("legacy_map").orElseThrow().bestScore());
        assertEquals(1, legacyStore.getLeaderboard("legacy_map").size());
        assertEquals("Player", legacyStore.getLeaderboard("legacy_map").get(0).playerName());
    }

    @Test
    void buildPlayStatsComputesExactUnstableRateAvgOffsetEmptyAndDownsampling() {
        // 1. Empty play
        Beatmap emptyMap = buildTestBeatmap("stats_empty", DifficultySettings.DEFAULT, List.of());
        OsuGameEngine emptyEngine = new OsuGameEngine(emptyMap, ModSet.empty(), 0.0, EngineEvents.NOOP);
        PlayStats emptyStats = emptyEngine.buildPlayStats();
        assertEquals(0.0, emptyStats.unstableRate(), 1e-6);
        assertEquals(0.0, emptyStats.avgErrorMs(), 1e-6);
        assertEquals(0.0, emptyStats.maxEarlyMs(), 1e-6);
        assertEquals(0.0, emptyStats.maxLateMs(), 1e-6);
        assertEquals(0, emptyStats.judgedObjectCount());
        assertEquals(0, emptyStats.errorSamplesMs().length);
        assertFalse(emptyStats.hasTimingData());

        // 2. Exact UR math: errors = [-20, -10, +10, +20] -> mean = 0, var = 250, UR = 10 * sqrt(250)
        // Plus 1 missed circle (should increment judgedObjectCount to 5 without distorting UR!)
        List<HitObject> objs = List.of(
            new HitObject.HitCircle(0, 1000, new Vec2(150, 150), true, 1, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(1, 2000, new Vec2(200, 150), false, 2, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(2, 3000, new Vec2(250, 150), false, 3, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(3, 4000, new Vec2(300, 150), false, 4, 0, HitSoundMask.NORMAL),
            new HitObject.HitCircle(4, 5000, new Vec2(350, 150), false, 5, 0, HitSoundMask.NORMAL)
        );
        Beatmap map = buildTestBeatmap("stats_ur", new DifficultySettings(2, 4, 5, 5, 1.4, 1.0), objs);
        OsuGameEngine engine = new OsuGameEngine(map, ModSet.empty(), 0.0, EngineEvents.NOOP);
        engine.start(0L);

        double[] offsets = {-20.0, -10.0, 10.0, 20.0};
        for (int i = 0; i < offsets.length; i++) {
            advanceToSongMs(engine, (i + 1) * 1000.0 + offsets[i]);
            engine.onKeyPress(InputChannel.K1, 150 + i * 50, 150);
            engine.onKeyRelease(InputChannel.K1);
        }
        // Let object 4 auto-miss and finish
        advanceToSongMs(engine, 6500.0);

        PlayStats stats = engine.buildPlayStats();
        assertEquals(10.0 * Math.sqrt(250.0), stats.unstableRate(), 1e-3);
        assertEquals(0.0, stats.avgErrorMs(), 1e-3);
        assertEquals(-20.0, stats.maxEarlyMs(), 1e-3);
        assertEquals(20.0, stats.maxLateMs(), 1e-3);
        assertEquals(5, stats.judgedObjectCount());
        assertEquals(4, stats.errorSamplesMs().length);
        assertTrue(stats.hasTimingData());

        // 3. Downsampling caps chronological error graph at 160 samples on a 250-circle play
        List<HitObject> many = new ArrayList<>(250);
        for (int i = 0; i < 250; i++) {
            many.add(new HitObject.HitCircle(i, 500.0 + i * 100.0, new Vec2(256, 192), i == 0, i + 1, 0, HitSoundMask.NORMAL));
        }
        Beatmap manyMap = buildTestBeatmap("stats_downsample", new DifficultySettings(2, 4, 5, 5, 1.4, 1.0), many);
        OsuGameEngine manyEngine = new OsuGameEngine(manyMap, ModSet.empty(), 0.0, EngineEvents.NOOP);
        manyEngine.start(0L);
        for (int i = 0; i < 250; i++) {
            double err = (i % 2 == 0) ? -12.0 : 18.0;
            advanceToSongMs(manyEngine, 500.0 + i * 100.0 + err);
            manyEngine.onKeyPress(InputChannel.K1, 256, 192);
            manyEngine.onKeyRelease(InputChannel.K1);
        }
        PlayStats manyStats = manyEngine.buildPlayStats();
        assertEquals(PlayStats.MAX_GRAPH_SAMPLES, manyStats.errorSamplesMs().length);
        assertEquals(3.0, manyStats.avgErrorMs(), 1e-3);
        assertEquals(150.0, manyStats.unstableRate(), 1e-3); // half -12, half +18 -> mean 3, dev +/-15 -> UR 150
        assertEquals(-12.0, manyStats.errorSamplesMs()[0], 1e-3);
        assertEquals(18.0, manyStats.errorSamplesMs()[PlayStats.MAX_GRAPH_SAMPLES - 1], 1e-3);
    }

    private static void advanceToSongMs(OsuGameEngine engine, double targetSongMs) {
        long wallNs = Math.round((targetSongMs + 1500.0) * MS_TO_NS);
        engine.update(wallNs, OptionalDouble.empty());
    }

    private static Beatmap buildTestBeatmap(String id, DifficultySettings diff, List<HitObject> objs) {
        BeatmapMetadata meta = new BeatmapMetadata("Test", "Test", "Artist", "Artist", "Mapper", "Hard", "", "");
        AudioSourceRef audio = new AudioSourceRef.BuiltinRef("test");
        BeatmapSummary summary = new BeatmapSummary(
            id, meta, diff, 2.5, 120, 120, 120, 5000, 0,
            objs.size(), objs.size(), 0, 0, true, audio, null, null
        );
        return new Beatmap(
            id, meta, diff, 0, 0, 0.7, "test.wav", "",
            Beatmap.DEFAULT_COMBO_COLORS, List.of(TimingPoint.DEFAULT), objs, audio, summary
        );
    }

    private static SliderPath simpleLinearPath(Vec2 a, Vec2 b) {
        double len = a.dist(b);
        double angle = Math.atan2(b.y() - a.y(), b.x() - a.x());
        return new SliderPath() {
            @Override
            public List<Vec2> sampledPoints() {
                return List.of(a, b);
            }

            @Override
            public double pixelLength() {
                return len;
            }

            @Override
            public Vec2 positionAt(double progress01) {
                return a.lerp(b, Math.clamp(progress01, 0.0, 1.0));
            }

            @Override
            public double tangentAngleAt(double progress01) {
                return angle;
            }
        };
    }
}
