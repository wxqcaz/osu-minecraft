package com.mcosu.client;

import com.mcosu.McOsuMod;
import com.mcosu.audio.api.OsuAudioEngine;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.audio.api.SoundEffect;
import com.mcosu.audio.decode.AudioTrackLoader;
import com.mcosu.audio.mixer.PcmMixerAudioEngine;
import com.mcosu.builtin.BuiltinBeatmapPack;
import com.mcosu.client.render.BackgroundTextureCache;
import com.mcosu.client.render.OsuPlayfieldRenderer;
import com.mcosu.client.render.OsuSkin;
import com.mcosu.client.screen.OsuPlayScreen;
import com.mcosu.client.screen.OsuSongSelectScreen;
import com.mcosu.core.model.BeatmapSummary;
import com.mcosu.core.model.ModSet;
import com.mcosu.core.parser.BeatmapLibrary;
import com.mcosu.core.skin.SkinDescriptor;
import com.mcosu.core.skin.SkinManager;
import com.mcosu.core.storage.OsuConfig;
import com.mcosu.core.storage.ScoreStore;
import com.mojang.blaze3d.Blaze3D;
import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLMouse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * Central client runtime facade wiring together beatmaps, skins, backgrounds, audio,
 * storage, renderer, Minecraft 26.3 screens, and optional automated visual verification.
 */
public final class OsuClientRuntime {
    private static volatile boolean initialized;
    private static volatile boolean shutDown;
    private static Path gameDir;
    private static Path configPath;
    private static OsuConfig config;
    private static ScoreStore scoreStore;
    private static BuiltinBeatmapPack builtinPack;
    private static BeatmapLibrary library;
    private static SkinManager skinManager;
    private static AudioTrackLoader trackLoader;
    private static OsuAudioEngine audioEngine;
    private static OsuPlayfieldRenderer sharedRenderer;
    private static BackgroundTextureCache backgroundCache;
    private static OsuSkin activeSkin;
    private static OsuAutotestRunner autotestRunner;

    private static ModSet selectedMods = ModSet.empty();
    private static String lastSelectedBeatmapId;

    private OsuClientRuntime() {}

    /**
     * Initializes the MC osu! client subsystems. Idempotent / lazy-safe if called multiple times.
     */
    public static synchronized void init(Path rootGameDir) {
        if (initialized) {
            return;
        }
        Path resolved = rootGameDir;
        if (resolved == null) {
            Minecraft mc = Minecraft.getInstance();
            resolved = (mc != null && mc.gameDirectory != null)
                ? mc.gameDirectory.toPath()
                : Path.of(".");
        }
        gameDir = resolved;
        configPath = gameDir.resolve("config").resolve("mcosu.json");
        Path scoresPath = gameDir.resolve("mcosu_scores.json");
        Path beatmapsDir = gameDir.resolve("osu_beatmaps");
        Path skinsDir = gameDir.resolve("osu_skins");

        try {
            Files.createDirectories(beatmapsDir);
            Files.createDirectories(skinsDir);
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Could not create osu directories: {}", e.getMessage());
        }

        config = OsuConfig.load(configPath);
        scoreStore = new ScoreStore(scoresPath);
        scoreStore.load();

        builtinPack = new BuiltinBeatmapPack();
        library = new BeatmapLibrary(beatmapsDir, builtinPack);
        library.reload();

        skinManager = new SkinManager(skinsDir);
        skinManager.reload();

        trackLoader = new AudioTrackLoader(builtinPack);
        audioEngine = new PcmMixerAudioEngine();
        applyAudioVolumes();
        applySkinSounds(skinManager.findById(config.selectedSkin));

        backgroundCache = new BackgroundTextureCache(library);

        if (Boolean.getBoolean("mcosu.autotest") && autotestRunner == null) {
            autotestRunner = new OsuAutotestRunner();
            McOsuMod.LOGGER.info("[MCOSU-AUTOTEST] Autotest runner enabled");
        }

        shutDown = false;
        initialized = true;
        McOsuMod.LOGGER.info(
            "MC osu! runtime initialized ({} beatmaps in {}, {} skins in {})",
            library.listAll().size(),
            beatmapsDir,
            skinManager.listAll().size(),
            skinsDir
        );
    }

    private static void ensureInitialized() {
        if (!initialized) {
            Minecraft mc = Minecraft.getInstance();
            Path dir = (mc != null && mc.gameDirectory != null) ? mc.gameDirectory.toPath() : Path.of(".");
            init(dir);
        }
    }

    /**
     * Opens the osu! Song Select screen cleanly and pauses Minecraft's background music.
     */
    public static void openSongSelect() {
        ensureInitialized();
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        stopMcMusic();
        ensureOsCursorVisible();
        mc.gui.setScreen(new OsuSongSelectScreen());
    }

    /**
     * Finds the first matching beatmap and launches gameplay directly.
     */
    public static boolean playMatching(String query) {
        ensureInitialized();
        Optional<BeatmapSummary> found = library.findFirstMatching(query);
        if (found.isEmpty()) {
            return false;
        }
        startMap(found.get(), selectedMods, false);
        return true;
    }

    /**
     * Reloads both BeatmapLibrary and SkinManager (and re-applies the active skin).
     * Returns the total beatmap count.
     */
    public static int reloadLibrary() {
        ensureInitialized();
        library.reload();
        skinManager.reload();
        if (activeSkin != null) {
            rebuildActiveSkinOnRenderThread(config.selectedSkin);
        } else {
            applySkinSounds(skinManager.findById(config.selectedSkin));
        }
        return library.listAll().size();
    }

    /**
     * Reloads SkinManager and refreshes the active skin textures & hitsounds.
     */
    public static synchronized int reloadSkins() {
        ensureInitialized();
        skinManager.reload();
        rebuildActiveSkinOnRenderThread(config.selectedSkin);
        return skinManager.listAll().size();
    }

    /**
     * Selects and activates a skin by ID (persisting to config, rebuilding GPU textures cleanly,
     * clearing slider sprite cache, and swapping custom skin hitsounds).
     */
    public static synchronized SkinDescriptor selectSkin(String skinId) {
        ensureInitialized();
        SkinDescriptor chosen = skinManager.findById(skinId);
        config.selectedSkin = chosen.id();
        saveConfig();
        rebuildActiveSkinOnRenderThread(chosen.id());
        McOsuMod.LOGGER.info("MC osu! active skin switched to '{}' ({})", chosen.name(), chosen.id());
        return chosen;
    }

    private static void rebuildActiveSkinOnRenderThread(String skinId) {
        SkinDescriptor desc = skinManager.findById(skinId);
        applySkinSounds(desc);

        OsuSkin oldSkin = activeSkin;
        activeSkin = new OsuSkin(desc, skinManager);
        if (oldSkin != null) {
            try {
                oldSkin.close();
            } catch (Exception ignored) {
            }
        }
        if (sharedRenderer != null) {
            sharedRenderer.resetSessionState();
        }
    }

    private static void applySkinSounds(SkinDescriptor desc) {
        if (audioEngine == null) {
            return;
        }
        try {
            if (desc == null || desc.builtin()) {
                audioEngine.resetDefaultEffects();
                return;
            }
            Map<SoundEffect, PcmTrack> custom = OsuSkin.loadCustomSounds(skinManager, desc, trackLoader);
            if (custom.isEmpty()) {
                audioEngine.resetDefaultEffects();
            } else {
                audioEngine.setCustomEffects(custom);
            }
        } catch (Throwable t) {
            McOsuMod.LOGGER.warn("Failed loading custom skin hitsounds: {}", t.getMessage());
            audioEngine.resetDefaultEffects();
        }
    }

    /**
     * Returns the `<gameDir>/osu_beatmaps/` directory path.
     */
    public static Path getBeatmapsDir() {
        ensureInitialized();
        return library.getBeatmapsDir();
    }

    /**
     * Returns the `<gameDir>/osu_skins/` directory path.
     */
    public static Path getSkinsDir() {
        ensureInitialized();
        return skinManager.getSkinsDir();
    }

    /**
     * Called every client tick from McOsuClientMod. Drives OsuAutotestRunner only when enabled.
     */
    public static void onClientTick(Minecraft mc) {
        if (mc == null || shutDown) {
            return;
        }
        if (Boolean.getBoolean("mcosu.autotest")) {
            if (!initialized) {
                init(mc.gameDirectory.toPath());
            }
            if (autotestRunner != null) {
                autotestRunner.onClientTick(mc);
            }
        }
    }

    public static boolean isInitialized() {
        return initialized && !shutDown;
    }

    /**
     * Stops audio playback cleanly ONLY if the runtime is currently active; never re-initializes during shutdown.
     */
    public static void stopAudioIfInitialized() {
        OsuAudioEngine engine = audioEngine;
        if (!initialized || shutDown || engine == null) {
            return;
        }
        try {
            engine.setSliderSlideActive(false, 0.0f);
            engine.stop();
        } catch (Exception ignored) {
        }
    }

    /**
     * Stops active audio playback, clears decoded audio & background caches so OS file handles
     * on .osz / loose beatmap files are released cleanly before deletion on disk.
     */
    public static void prepareForBeatmapDelete() {
        stopAudioIfInitialized();
        if (!initialized || shutDown) {
            return;
        }
        try {
            if (trackLoader != null) {
                trackLoader.clearCache();
            }
        } catch (Exception ignored) {
        }
        try {
            if (backgroundCache != null) {
                backgroundCache.clear();
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Persists config ONLY if the runtime is currently active; never re-initializes during shutdown.
     */
    public static void saveConfigIfInitialized() {
        OsuConfig cfg = config;
        Path path = configPath;
        if (!initialized || shutDown || cfg == null || path == null) {
            return;
        }
        try {
            cfg.save(path);
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error saving config: {}", e.getMessage());
        }
    }

    /**
     * Cleanly shuts down audio, textures, skins, background cache, and persists config & scores.
     */
    public static synchronized void shutdown() {
        shutDown = true;
        ensureOsCursorVisible();
        if (!initialized) {
            return;
        }
        try {
            if (audioEngine != null) {
                audioEngine.setSliderSlideActive(false, 0.0f);
                audioEngine.stop();
                audioEngine.close();
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error closing audio engine: {}", e.getMessage());
        } finally {
            audioEngine = null;
        }

        try {
            if (trackLoader != null) {
                trackLoader.close();
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error closing audio track loader: {}", e.getMessage());
        } finally {
            trackLoader = null;
        }

        try {
            if (sharedRenderer != null) {
                sharedRenderer.close();
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error closing playfield renderer: {}", e.getMessage());
        } finally {
            sharedRenderer = null;
        }

        try {
            if (activeSkin != null) {
                activeSkin.close();
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error closing active skin: {}", e.getMessage());
        } finally {
            activeSkin = null;
        }

        try {
            if (backgroundCache != null) {
                backgroundCache.close();
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error closing background cache: {}", e.getMessage());
        } finally {
            backgroundCache = null;
        }

        try {
            if (config != null && configPath != null) {
                config.save(configPath);
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error saving config: {}", e.getMessage());
        }

        try {
            if (scoreStore != null) {
                scoreStore.save();
            }
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Error saving scores: {}", e.getMessage());
        }

        initialized = false;
    }

    // --- Screen & Renderer Accessors ---

    public static BeatmapLibrary getLibrary() {
        ensureInitialized();
        return library;
    }

    public static SkinManager getSkinManager() {
        ensureInitialized();
        return skinManager;
    }

    public static synchronized OsuSkin getActiveSkin() {
        ensureInitialized();
        if (activeSkin == null) {
            SkinDescriptor desc = skinManager.findById(config.selectedSkin);
            activeSkin = new OsuSkin(desc, skinManager);
        }
        return activeSkin;
    }

    public static BackgroundTextureCache getBackgroundCache() {
        ensureInitialized();
        if (backgroundCache == null) {
            backgroundCache = new BackgroundTextureCache(library);
        }
        return backgroundCache;
    }

    public static OsuAudioEngine getAudioEngine() {
        ensureInitialized();
        return audioEngine;
    }

    public static AudioTrackLoader getTrackLoader() {
        ensureInitialized();
        return trackLoader;
    }

    public static OsuConfig getConfig() {
        ensureInitialized();
        return config;
    }

    public static void saveConfig() {
        ensureInitialized();
        if (config != null && configPath != null) {
            config.save(configPath);
        }
    }

    public static ScoreStore getScoreStore() {
        ensureInitialized();
        return scoreStore;
    }

    public static ModSet getSelectedMods() {
        return selectedMods;
    }

    public static void setSelectedMods(ModSet mods) {
        selectedMods = mods == null ? ModSet.empty() : mods;
    }

    public static String getLastSelectedBeatmapId() {
        return lastSelectedBeatmapId;
    }

    public static void setLastSelectedBeatmapId(String beatmapId) {
        lastSelectedBeatmapId = beatmapId;
    }

    public static OsuPlayfieldRenderer getOrCreateRenderer() {
        ensureInitialized();
        if (sharedRenderer == null) {
            sharedRenderer = new OsuPlayfieldRenderer();
        }
        return sharedRenderer;
    }

    public static String getLocalPlayerName() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getUser() != null && mc.getUser().getName() != null && !mc.getUser().getName().isBlank()) {
                return mc.getUser().getName();
            }
        } catch (Throwable ignored) {
        }
        return "Player";
    }

    public static void stopMcMusic() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getMusicManager() != null) {
            mc.getMusicManager().stopPlaying();
        }
    }

    public static void openBeatmapsFolder() {
        Path dir = getBeatmapsDir();
        try {
            Files.createDirectories(dir);
            Blaze3D.openPath(dir);
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Failed to open beatmaps folder {}: {}", dir, e.getMessage());
        }
    }

    public static void openSkinsFolder() {
        Path dir = getSkinsDir();
        try {
            Files.createDirectories(dir);
            Blaze3D.openPath(dir);
        } catch (Exception e) {
            McOsuMod.LOGGER.warn("Failed to open skins folder {}: {}", dir, e.getMessage());
        }
    }

    public static void startMap(BeatmapSummary summary, ModSet mods) {
        startMap(summary, mods, false);
    }

    public static void startMap(BeatmapSummary summary, ModSet mods, boolean autotestMode) {
        ensureInitialized();
        if (summary == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        lastSelectedBeatmapId = summary.id();
        stopMcMusic();
        if (audioEngine != null) {
            audioEngine.setSliderSlideActive(false, 0.0f);
            audioEngine.stop();
        }
        applyAudioVolumes();
        mc.gui.setScreen(new OsuPlayScreen(summary, mods == null ? ModSet.empty() : mods, autotestMode));
    }

    public static void applyAudioVolumes() {
        if (audioEngine != null && config != null) {
            audioEngine.setVolumes(config.masterVolume, config.musicVolume, config.effectsVolume);
        }
    }

    public static void playUiClick() {
        if (audioEngine != null) {
            audioEngine.playEffect(SoundEffect.UI_CLICK, 0.75f);
        }
    }

    public static void playUiHover() {
        if (audioEngine != null) {
            audioEngine.playEffect(SoundEffect.UI_HOVER, 0.45f);
        }
    }

    public static void ensureOsCursorVisible() {
        try {
            SDLMouse.SDL_ShowCursor();
        } catch (Throwable ignored) {
        }
    }
}
