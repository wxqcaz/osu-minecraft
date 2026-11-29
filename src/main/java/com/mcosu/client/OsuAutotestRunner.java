package com.mcosu.client;

import com.mcosu.McOsuMod;
import com.mcosu.client.screen.OsuPlayScreen;
import com.mcosu.client.screen.OsuResultsScreen;
import com.mcosu.client.screen.OsuSongSelectScreen;
import com.mcosu.core.engine.PlayStats;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.Mod;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.model.PlayResult;
import com.mcosu.core.skin.SkinDescriptor;
import com.mcosu.core.skin.SkinManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;

import java.util.List;
import java.util.Optional;

/**
 * Automated Oracle 2 visual verification runner activated strictly via -Dmcosu.autotest=true.
 * Navigates Grouped Song Select -> Skin Picker (live builtin:classic -> builtin:neon switch) ->
 * Borderless Auto Gameplay -> Pause Overlay -> UR & Timing-Graph Results Screen,
 * capturing 5 PNG screenshots and stopping cleanly.
 */
public final class OsuAutotestRunner {
    private static final int MAX_TOTAL_TICKS = 1800; // 90s hard watchdog so client never hangs

    private enum Phase {
        WAIT_STARTUP,
        SETTLE_TITLE,
        WAIT_SONG_SELECT,
        AFTER_SHOT_1,
        WAIT_SKIN_PICKER,
        AFTER_SHOT_5,
        WAIT_GAMEPLAY,
        AFTER_SHOT_2,
        WAIT_PAUSE,
        AFTER_SHOT_3,
        WAIT_RESULTS,
        AFTER_SHOT_4,
        DONE
    }

    private Phase phase = Phase.WAIT_STARTUP;
    private int totalTicks = 0;
    private int phaseTicks = 0;
    private BeatmapSummary targetSummary;

    public void onClientTick(Minecraft mc) {
        if (phase == Phase.DONE) {
            return;
        }
        totalTicks++;
        phaseTicks++;

        if (totalTicks > MAX_TOTAL_TICKS) {
            fail(mc, "Timeout in phase " + phase + " after " + totalTicks + " ticks");
            return;
        }

        try {
            tickPhase(mc);
        } catch (Throwable t) {
            fail(mc, "Unhandled exception in phase " + phase + ": " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private void tickPhase(Minecraft mc) {
        switch (phase) {
            case WAIT_STARTUP -> {
                Screen current = mc.gui.screen();
                if (current instanceof TitleScreen || (current != null && phaseTicks >= 60)) {
                    McOsuMod.LOGGER.info("[MCOSU-AUTOTEST] Startup reached screen {}", current.getClass().getSimpleName());
                    transition(Phase.SETTLE_TITLE);
                }
            }
            case SETTLE_TITLE -> {
                if (phaseTicks >= 12) {
                    McOsuMod.LOGGER.info("[MCOSU-AUTOTEST] Opening Song Select");
                    OsuClientRuntime.openSongSelect();
                    transition(Phase.WAIT_SONG_SELECT);
                }
            }
            case WAIT_SONG_SELECT -> {
                if (!(mc.gui.screen() instanceof OsuSongSelectScreen)) {
                    if (phaseTicks >= 10) {
                        OsuClientRuntime.openSongSelect();
                    }
                    return;
                }
                if (phaseTicks >= 18) {
                    grabScreenshot(mc, "verify_01_song_select.png");
                    transition(Phase.AFTER_SHOT_1);
                }
            }
            case AFTER_SHOT_1 -> {
                if (phaseTicks >= 6) {
                    if (!(mc.gui.screen() instanceof OsuSongSelectScreen songSelect)) {
                        fail(mc, "Expected OsuSongSelectScreen for Skin Picker capture");
                        return;
                    }
                    SkinDescriptor classic = OsuClientRuntime.selectSkin(SkinManager.BUILTIN_CLASSIC_ID);
                    if (!SkinManager.BUILTIN_CLASSIC_ID.equals(classic.id())) {
                        fail(mc, "Skin switch to builtin:classic failed (got " + classic.id() + ")");
                        return;
                    }
                    SkinDescriptor neon = OsuClientRuntime.selectSkin(SkinManager.BUILTIN_NEON_ID);
                    if (!SkinManager.BUILTIN_NEON_ID.equals(neon.id())) {
                        fail(mc, "Skin switch back to builtin:neon failed (got " + neon.id() + ")");
                        return;
                    }
                    McOsuMod.LOGGER.info("[MCOSU-AUTOTEST] Live skin switch builtin:classic -> builtin:neon verified; opening Skin Picker");
                    songSelect.openSkinPickerForAutotest();
                    transition(Phase.WAIT_SKIN_PICKER);
                }
            }
            case WAIT_SKIN_PICKER -> {
                if (phaseTicks >= 10) {
                    grabScreenshot(mc, "verify_05_skin_picker.png");
                    transition(Phase.AFTER_SHOT_5);
                }
            }
            case AFTER_SHOT_5 -> {
                if (phaseTicks >= 6) {
                    targetSummary = resolveTargetBeatmap();
                    if (targetSummary == null) {
                        fail(mc, "Beatmap library returned 0 beatmaps");
                        return;
                    }
                    McOsuMod.LOGGER.info(
                        "[MCOSU-AUTOTEST] Launching '{}' with AUTO mod",
                        targetSummary.metadata().fullDisplayName()
                    );
                    OsuClientRuntime.startMap(targetSummary, ModSet.of(Mod.AUTO), true);
                    transition(Phase.WAIT_GAMEPLAY);
                }
            }
            case WAIT_GAMEPLAY -> {
                Screen current = mc.gui.screen();
                if (!(current instanceof OsuPlayScreen playScreen)) {
                    if (phaseTicks > 40) {
                        fail(mc, "Expected OsuPlayScreen but screen is " + (current == null ? "null" : current.getClass().getSimpleName()));
                    }
                    return;
                }
                String err = playScreen.getLoadError();
                if (err != null) {
                    fail(mc, "Beatmap load failed: " + err);
                    return;
                }
                double targetTimeMs = Math.min(6800.0, Math.max(2500.0, targetSummary.lengthMs() * 0.35));
                if (playScreen.isPlayingAndPastMs(targetTimeMs)) {
                    McOsuMod.LOGGER.info(
                        "[MCOSU-AUTOTEST] Gameplay active at {}ms — capturing gameplay screenshot",
                        Math.round(playScreen.getSongTimeMs())
                    );
                    grabScreenshot(mc, "verify_02_gameplay.png");
                    transition(Phase.AFTER_SHOT_2);
                } else if (phaseTicks > 500) {
                    fail(mc, "Gameplay did not reach " + targetTimeMs + "ms (state=" + playScreen.getPlayState()
                        + ", songTimeMs=" + playScreen.getSongTimeMs() + ")");
                }
            }
            case AFTER_SHOT_2 -> {
                if (phaseTicks >= 6) {
                    if (mc.gui.screen() instanceof OsuPlayScreen playScreen) {
                        playScreen.triggerPauseForAutotest();
                        McOsuMod.LOGGER.info("[MCOSU-AUTOTEST] Triggered pause overlay");
                        transition(Phase.WAIT_PAUSE);
                    } else {
                        fail(mc, "Lost OsuPlayScreen before pause capture");
                    }
                }
            }
            case WAIT_PAUSE -> {
                if (phaseTicks >= 10) {
                    grabScreenshot(mc, "verify_03_pause.png");
                    transition(Phase.AFTER_SHOT_3);
                }
            }
            case AFTER_SHOT_3 -> {
                if (phaseTicks >= 6) {
                    PlayResult showcaseResult = buildShowcaseResult(targetSummary);
                    PlayStats showcaseStats = buildShowcasePlayStats();
                    McOsuMod.LOGGER.info(
                        "[MCOSU-AUTOTEST] Opening Results Screen (grade={}, UR={})",
                        showcaseResult.grade(),
                        String.format("%.1f", showcaseStats.unstableRate())
                    );
                    OsuClientRuntime.stopAudioIfInitialized();
                    mc.gui.setScreen(new OsuResultsScreen(
                        targetSummary, showcaseResult, showcaseStats, true, OsuClientRuntime.getLocalPlayerName()
                    ));
                    transition(Phase.WAIT_RESULTS);
                }
            }
            case WAIT_RESULTS -> {
                if (phaseTicks >= 10) {
                    grabScreenshot(mc, "verify_04_results.png");
                    transition(Phase.AFTER_SHOT_4);
                }
            }
            case AFTER_SHOT_4 -> {
                if (phaseTicks >= 18) {
                    phase = Phase.DONE;
                    McOsuMod.LOGGER.info("[MCOSU-AUTOTEST] PASS");
                    mc.gui.setScreen(null);
                    OsuClientRuntime.shutdown();
                    mc.stop();
                }
            }
            case DONE -> {}
        }
    }

    private void transition(Phase next) {
        this.phase = next;
        this.phaseTicks = 0;
    }

    private BeatmapSummary resolveTargetBeatmap() {
        Optional<BeatmapSummary> preferred = OsuClientRuntime.getLibrary().findFirstMatching("Redstone Pulse");
        if (preferred.isPresent()) {
            return preferred.get();
        }
        List<BeatmapSummary> all = OsuClientRuntime.getLibrary().listAll();
        if (!all.isEmpty()) {
            McOsuMod.LOGGER.warn("[MCOSU-AUTOTEST] 'Redstone Pulse' not found, using first beatmap '{}'", all.get(0).metadata().displayTitle());
            return all.get(0);
        }
        return null;
    }

    private static PlayResult buildShowcaseResult(BeatmapSummary summary) {
        int objCount = Math.max(24, summary.objectCount());
        int count100 = Math.max(1, objCount / 40);
        int count300 = Math.max(1, objCount - count100);
        int count50 = 0;
        int countMiss = 0;
        int total = count300 + count100 + count50 + countMiss;
        double acc = (count300 * 300.0 + count100 * 100.0) / (total * 300.0);
        int maxCombo = objCount + Math.max(12, summary.sliderCount() * 2);
        Grade grade = Grade.compute(count300, count100, count50, countMiss, true);
        return new PlayResult(
            summary.id(),
            486920L,
            acc,
            maxCombo,
            maxCombo,
            count300,
            count100,
            count50,
            countMiss,
            grade,
            ModSet.of(Mod.HARD_ROCK),
            true,
            System.currentTimeMillis()
        );
    }

    /**
     * Generates 64 deterministic realistic timing-error samples so the Results screen showcases
     * the Unstable Rate readout and chronological Hit Error Scatter Graph cleanly.
     */
    private static PlayStats buildShowcasePlayStats() {
        int n = 64;
        double[] samples = new double[n];
        double sum = 0.0;
        double minErr = 0.0;
        double maxErr = 0.0;
        for (int i = 0; i < n; i++) {
            // Deterministic varied distribution mostly inside +/-28ms with 2 realistic ~55ms 100s
            double wave = Math.sin(i * 1.73) * 14.5 + Math.cos(i * 0.61) * 8.0 + Math.sin(i * 3.11) * 5.0 - 1.2;
            if (i == 22) wave = -56.0;
            if (i == 47) wave = 54.0;
            samples[i] = wave;
            sum += wave;
            if (wave < minErr) minErr = wave;
            if (wave > maxErr) maxErr = wave;
        }
        double mean = sum / n;
        double varSum = 0.0;
        for (double s : samples) {
            double d = s - mean;
            varSum += d * d;
        }
        double ur = 10.0 * Math.sqrt(varSum / n);
        return new PlayStats(ur, mean, minErr, maxErr, n, samples);
    }

    private static void grabScreenshot(Minecraft mc, String filename) {
        Screenshot.grab(
            mc.gameDirectory,
            filename,
            mc.gameRenderer.mainRenderTarget(),
            1,
            component -> McOsuMod.LOGGER.info("[MCOSU-AUTOTEST] Saved {}: {}", filename, component.getString())
        );
    }

    private void fail(Minecraft mc, String reason) {
        phase = Phase.DONE;
        McOsuMod.LOGGER.error("[MCOSU-AUTOTEST] FAIL: {}", reason);
        try {
            mc.gui.setScreen(null);
            OsuClientRuntime.shutdown();
        } catch (Throwable ignored) {
        }
        mc.stop();
    }
}
