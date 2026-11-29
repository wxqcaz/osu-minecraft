package com.mcosu.client.render;

import com.mcosu.McOsuMod;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.audio.api.SoundEffect;
import com.mcosu.audio.decode.AudioTrackLoader;
import com.mcosu.core.model.Grade;
import com.mcosu.core.model.Mod;
import com.mcosu.core.skin.SkinDescriptor;
import com.mcosu.core.skin.SkinIni;
import com.mcosu.core.skin.SkinManager;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Active GPU-backed osu! skin supporting 3 built-in styles plus full user .osk/folder skins
 * across Gameplay, Song Select, Pause/Fail overlays, and Results. Handles osu!'s animated-over-static
 * precedence, blank 1x1 detection, alpha-bounds cropping, largest-cluster ranking emblem cropping,
 * @2x scaling, and clean GPU texture release on switch/shutdown.
 */
public final class OsuSkin implements AutoCloseable {
    private static final AtomicLong SKIN_GEN = new AtomicLong(1);
    private static final int MAX_SPRITE_DIM = 512;
    private static final int MAX_UI_DIM = 768;
    private static final int MAX_OVERLAY_DIM = 1024;

    public record Sprite(
        Identifier textureId,
        int texWidth,
        int texHeight,
        int logicalWidth,
        int logicalHeight,
        boolean custom,
        boolean is2x
    ) {
        public float aspectRatio() {
            return logicalHeight > 0 ? ((float) logicalWidth / logicalHeight) : 1.0f;
        }
    }

    private record LoadOutcome(Sprite sprite, boolean foundBlank) {}

    private final SkinDescriptor descriptor;
    private final SkinIni ini;
    private final OsuTextureAtlas fallbackAtlas;
    private final List<Identifier> customTextureIds = new ArrayList<>();
    private final String texPrefix;

    // Gameplay core elements
    public final Sprite hitCircle;
    public final Sprite hitCircleOverlay;
    public final Sprite approachCircle;
    public final Sprite sliderBall;
    public final Sprite sliderFollowCircle;
    public final Sprite reverseArrow;
    public final Sprite sliderTick;
    public final Sprite cursor;
    public final Sprite cursorTrail;
    public final Sprite cursorMiddle; // nullable
    public final Sprite followPoint;
    public final Sprite spinnerRing;
    public final Sprite spinnerApproach;
    public final Sprite[] defaultDigits = new Sprite[10];

    // Gameplay hit popups (hit300 may be null if skin intentionally ships 1x1 blank hit300!)
    public final Sprite hit300;
    public final Sprite hit100;
    public final Sprite hit50;
    public final Sprite hitMiss;

    // Results hit badges (ALWAYS non-null & non-blank — falls back to crisp SDF badges if skin has 1x1 blank!)
    public final Sprite resultsHit300;
    public final Sprite resultsHit100;
    public final Sprite resultsHit50;
    public final Sprite resultsHitMiss;

    // Skinnable Score & Combo bitmap fonts (optional per skin)
    public final Sprite[] scoreDigits = new Sprite[10];
    public final Sprite scoreComma;
    public final Sprite scoreDot;
    public final Sprite scorePercent;
    public final Sprite[] comboDigits = new Sprite[10];
    public final Sprite comboX;
    private final boolean hasScoreFont;
    private final boolean hasComboFont;

    // Skinnable Gameplay HUD & Overlays (optional per skin)
    public final Sprite scorebarBg;
    public final Sprite scorebarColour;
    public final Sprite inputOverlayBg;
    public final Sprite inputOverlayKey;
    public final Sprite playSkip;
    public final Sprite pauseOverlay;
    public final Sprite pauseContinue;
    public final Sprite pauseRetry;
    public final Sprite pauseBack;
    public final Sprite failBackground;

    // Skinnable Results & Song Select UI elements (optional per skin)
    public final EnumMap<Grade, Sprite> rankingGrades = new EnumMap<>(Grade.class);
    public final EnumMap<Grade, Sprite> rankingSmallGrades = new EnumMap<>(Grade.class);
    public final Sprite rankingPerfect;
    public final Sprite menuButtonBg;
    public final Sprite menuBack;
    public final EnumMap<Mod, Sprite> modIcons = new EnumMap<>(Mod.class);
    public final Sprite selectionModsIcon;
    public final Sprite selectionRandomIcon;
    public final Sprite selectionOptionsIcon;
    public final Sprite starIcon;

    private boolean closed;

    public OsuSkin(SkinDescriptor descriptor, SkinManager skinManager) {
        this.descriptor = descriptor;
        this.ini = descriptor != null && descriptor.ini() != null ? descriptor.ini() : SkinIni.defaults();
        String style = (descriptor != null && descriptor.builtin()) ? descriptor.builtinStyle() : "neon";
        this.fallbackAtlas = new OsuTextureAtlas(style);
        this.texPrefix = "dynamic/skin_" + SKIN_GEN.getAndIncrement() + "/";

        // --- Gameplay Core ---
        this.hitCircle = loadOrFallback(skinManager, false, new String[]{"hitcircle"}, ImageDecoder.CropMode.NONE, fallbackAtlas.hitCircle, OsuTextureAtlas.CIRCLE_TEX_SIZE);
        this.hitCircleOverlay = loadOrFallback(skinManager, false, new String[]{"hitcircleoverlay"}, ImageDecoder.CropMode.NONE, fallbackAtlas.hitCircleOverlay, OsuTextureAtlas.CIRCLE_TEX_SIZE);
        this.approachCircle = loadOrFallback(skinManager, false, new String[]{"approachcircle"}, ImageDecoder.CropMode.NONE, fallbackAtlas.approachCircle, OsuTextureAtlas.CIRCLE_TEX_SIZE);
        this.sliderBall = loadOrFallback(skinManager, true, new String[]{"sliderb"}, ImageDecoder.CropMode.NONE, fallbackAtlas.sliderBall, OsuTextureAtlas.CIRCLE_TEX_SIZE);
        this.sliderFollowCircle = loadOrFallback(skinManager, true, new String[]{"sliderfollowcircle"}, ImageDecoder.CropMode.NONE, fallbackAtlas.sliderFollowCircle, OsuTextureAtlas.CIRCLE_TEX_SIZE);
        this.reverseArrow = loadOrFallback(skinManager, false, new String[]{"reversearrow"}, ImageDecoder.CropMode.ALPHA_BOUNDS, fallbackAtlas.reverseArrow, OsuTextureAtlas.MEDIUM_TEX_SIZE);
        this.sliderTick = loadOrFallback(skinManager, false, new String[]{"sliderscorepoint"}, ImageDecoder.CropMode.NONE, fallbackAtlas.sliderTick, OsuTextureAtlas.SMALL_TEX_SIZE);
        this.cursor = loadOrFallback(skinManager, false, new String[]{"cursor"}, ImageDecoder.CropMode.NONE, fallbackAtlas.cursor, OsuTextureAtlas.MEDIUM_TEX_SIZE);
        this.cursorTrail = loadOrFallback(skinManager, false, new String[]{"cursortrail"}, ImageDecoder.CropMode.NONE, fallbackAtlas.cursorTrail, OsuTextureAtlas.SMALL_TEX_SIZE);
        this.cursorMiddle = loadOptionalNonBlank(skinManager, false, new String[]{"cursormiddle"}, ImageDecoder.CropMode.NONE, MAX_SPRITE_DIM);

        // Followpoint: scan animation frames and pick the FIRST non-blank frame (skips WhiteCat's empty frame 0!)
        this.followPoint = loadFirstNonBlankAnimOrFallback(skinManager, "followpoint", fallbackAtlas.softCircle, OsuTextureAtlas.SMALL_TEX_SIZE);

        this.spinnerRing = loadOrFallback(
            skinManager, false, new String[]{"spinner-circle", "spinner-middle", "spinner-bottom"},
            ImageDecoder.CropMode.NONE, fallbackAtlas.spinnerRing, OsuTextureAtlas.CIRCLE_TEX_SIZE
        );
        this.spinnerApproach = loadOrFallback(
            skinManager, false, new String[]{"spinner-approachcircle"},
            ImageDecoder.CropMode.NONE, fallbackAtlas.approachCircle, OsuTextureAtlas.CIRCLE_TEX_SIZE
        );

        String digitPrefix = ini.hitCirclePrefix();
        for (int d = 0; d <= 9; d++) {
            String[] names = digitPrefix.equalsIgnoreCase("default")
                ? new String[]{"default-" + d}
                : new String[]{digitPrefix + "-" + d, "default-" + d};
            this.defaultDigits[d] = loadOrFallback(skinManager, false, names, ImageDecoder.CropMode.NONE, fallbackAtlas.defaultDigits[d], OsuTextureAtlas.MEDIUM_TEX_SIZE);
        }

        // --- Hit Judgements (animated *-0 priority + alpha-crop; blank hit300 hidden in gameplay, SDF fallback in Results!) ---
        Sprite fallback300 = proceduralSprite(fallbackAtlas.hit300, OsuTextureAtlas.MEDIUM_TEX_SIZE);
        Sprite fallback100 = proceduralSprite(fallbackAtlas.hit100, OsuTextureAtlas.MEDIUM_TEX_SIZE);
        Sprite fallback50 = proceduralSprite(fallbackAtlas.hit50, OsuTextureAtlas.MEDIUM_TEX_SIZE);
        Sprite fallbackMiss = proceduralSprite(fallbackAtlas.hitMiss, OsuTextureAtlas.MEDIUM_TEX_SIZE);

        LoadOutcome out300 = loadWithBlankStatus(skinManager, true, new String[]{"hit300"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        if (out300.sprite != null) {
            this.hit300 = out300.sprite;
            this.resultsHit300 = out300.sprite;
        } else if (out300.foundBlank) {
            // Standard pro-skin trick: intentionally blank hit300 hides 300s during gameplay, never on Results!
            this.hit300 = null;
            this.resultsHit300 = fallback300;
        } else {
            this.hit300 = fallback300;
            this.resultsHit300 = fallback300;
        }

        LoadOutcome out100 = loadWithBlankStatus(skinManager, true, new String[]{"hit100"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.hit100 = out100.sprite != null ? out100.sprite : fallback100;
        this.resultsHit100 = out100.sprite != null ? out100.sprite : fallback100;

        LoadOutcome out50 = loadWithBlankStatus(skinManager, true, new String[]{"hit50"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.hit50 = out50.sprite != null ? out50.sprite : fallback50;
        this.resultsHit50 = out50.sprite != null ? out50.sprite : fallback50;

        LoadOutcome outMiss = loadWithBlankStatus(skinManager, true, new String[]{"hit0"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.hitMiss = outMiss.sprite != null ? outMiss.sprite : fallbackMiss;
        this.resultsHitMiss = outMiss.sprite != null ? outMiss.sprite : fallbackMiss;

        // --- Score & Combo Bitmap Fonts ---
        String scorePref = ini.scorePrefix();
        boolean allScoreDigits = true;
        for (int d = 0; d <= 9; d++) {
            String[] names = scorePref.equalsIgnoreCase("score")
                ? new String[]{"score-" + d}
                : new String[]{scorePref + "-" + d, "score-" + d};
            this.scoreDigits[d] = loadOptionalNonBlank(skinManager, false, names, ImageDecoder.CropMode.NONE, MAX_SPRITE_DIM);
            if (this.scoreDigits[d] == null) {
                allScoreDigits = false;
            }
        }
        this.scoreComma = loadOptionalNonBlank(skinManager, false, new String[]{scorePref + "-comma", "score-comma"}, ImageDecoder.CropMode.NONE, MAX_SPRITE_DIM);
        this.scoreDot = loadOptionalNonBlank(skinManager, false, new String[]{scorePref + "-dot", "score-dot"}, ImageDecoder.CropMode.NONE, MAX_SPRITE_DIM);
        this.scorePercent = loadOptionalNonBlank(skinManager, false, new String[]{scorePref + "-percent", "score-percent"}, ImageDecoder.CropMode.NONE, MAX_SPRITE_DIM);
        this.hasScoreFont = allScoreDigits;

        String comboPref = ini.comboPrefix();
        boolean allComboDigits = true;
        if (comboPref.equalsIgnoreCase(scorePref) && allScoreDigits) {
            System.arraycopy(this.scoreDigits, 0, this.comboDigits, 0, 10);
        } else {
            for (int d = 0; d <= 9; d++) {
                String[] names = comboPref.equalsIgnoreCase("score")
                    ? new String[]{"score-" + d}
                    : new String[]{comboPref + "-" + d, scorePref + "-" + d, "score-" + d};
                this.comboDigits[d] = loadOptionalNonBlank(skinManager, false, names, ImageDecoder.CropMode.NONE, MAX_SPRITE_DIM);
                if (this.comboDigits[d] == null) {
                    allComboDigits = false;
                }
            }
        }
        this.comboX = loadOptionalNonBlank(skinManager, false, new String[]{comboPref + "-x", scorePref + "-x", "score-x"}, ImageDecoder.CropMode.NONE, MAX_SPRITE_DIM);
        this.hasComboFont = allComboDigits;

        // --- Gameplay HUD & Overlays ---
        this.scorebarBg = loadOptionalNonBlank(skinManager, false, new String[]{"scorebar-bg"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_UI_DIM);
        this.scorebarColour = loadOptionalNonBlank(skinManager, true, new String[]{"scorebar-colour"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_UI_DIM);
        this.inputOverlayBg = loadOptionalNonBlank(skinManager, false, new String[]{"inputoverlay-background"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.inputOverlayKey = loadOptionalNonBlank(skinManager, false, new String[]{"inputoverlay-key"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.playSkip = loadOptionalNonBlank(skinManager, true, new String[]{"play-skip"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_UI_DIM);

        this.pauseOverlay = loadOptionalNonBlank(skinManager, false, new String[]{"pause-overlay"}, ImageDecoder.CropMode.NONE, MAX_OVERLAY_DIM);
        this.pauseContinue = loadOptionalNonBlank(skinManager, false, new String[]{"pause-continue"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.pauseRetry = loadOptionalNonBlank(skinManager, false, new String[]{"pause-retry"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.pauseBack = loadOptionalNonBlank(skinManager, false, new String[]{"pause-back"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        this.failBackground = loadOptionalNonBlank(skinManager, false, new String[]{"fail-background"}, ImageDecoder.CropMode.NONE, MAX_OVERLAY_DIM);

        // --- Ranking Emblems (LARGEST_CLUSTER fixes WhiteCat ranking-C!) & Small Badges ---
        putClusterGrade(skinManager, Grade.SS, "ranking-X", "ranking-XH");
        putClusterGrade(skinManager, Grade.S, "ranking-S", "ranking-SH");
        putClusterGrade(skinManager, Grade.A, "ranking-A");
        putClusterGrade(skinManager, Grade.B, "ranking-B");
        putClusterGrade(skinManager, Grade.C, "ranking-C");
        putClusterGrade(skinManager, Grade.D, "ranking-D");

        putSmallGrade(skinManager, Grade.SS, "ranking-X-small", "ranking-XH-small");
        putSmallGrade(skinManager, Grade.S, "ranking-S-small", "ranking-SH-small");
        putSmallGrade(skinManager, Grade.A, "ranking-A-small");
        putSmallGrade(skinManager, Grade.B, "ranking-B-small");
        putSmallGrade(skinManager, Grade.C, "ranking-C-small");
        putSmallGrade(skinManager, Grade.D, "ranking-D-small");

        this.rankingPerfect = loadOptionalNonBlank(skinManager, false, new String[]{"ranking-perfect"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_UI_DIM);

        // --- Song Select Modular Assets (never megacanvas templates!) ---
        Sprite btnBg = loadOptionalNonBlank(skinManager, false, new String[]{"menu-button-background"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_UI_DIM);
        this.menuButtonBg = (btnBg != null && btnBg.aspectRatio() >= 1.8f && btnBg.aspectRatio() <= 12.0f) ? btnBg : null;
        this.menuBack = loadOptionalNonBlank(skinManager, true, new String[]{"menu-back"}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_UI_DIM);

        putModIcon(skinManager, Mod.NO_FAIL, "selection-mod-nofail");
        putModIcon(skinManager, Mod.EASY, "selection-mod-easy");
        putModIcon(skinManager, Mod.HALF_TIME, "selection-mod-halftime");
        putModIcon(skinManager, Mod.HARD_ROCK, "selection-mod-hardrock");
        putModIcon(skinManager, Mod.DOUBLE_TIME, "selection-mod-doubletime");
        putModIcon(skinManager, Mod.AUTO, "selection-mod-autoplay");

        this.selectionModsIcon = loadCompactUiIcon(skinManager, "selection-mods-over");
        this.selectionRandomIcon = loadCompactUiIcon(skinManager, "selection-random-over");
        this.selectionOptionsIcon = loadCompactUiIcon(skinManager, "selection-options-over");
        this.starIcon = loadCompactUiIcon(skinManager, "star2", "star");
    }

    public SkinDescriptor descriptor() {
        return descriptor;
    }

    public SkinIni ini() {
        return ini;
    }

    public OsuTextureAtlas fallbackAtlas() {
        return fallbackAtlas;
    }

    public boolean hasScoreFont() {
        return hasScoreFont;
    }

    public boolean hasComboFont() {
        return hasComboFont;
    }

    public int resolveComboColor(int beatmapComboColorArgb, int comboSlotIndex) {
        List<Integer> skinColors = ini.comboColors();
        if (skinColors != null && !skinColors.isEmpty()) {
            int slot = Math.floorMod(comboSlotIndex, skinColors.size());
            return UiDrawHelper.ensureOpaqueAlpha(skinColors.get(slot));
        }
        return UiDrawHelper.ensureOpaqueAlpha(beatmapComboColorArgb);
    }

    public int sliderBorderArgb() {
        return ini.sliderBorder().map(UiDrawHelper::ensureOpaqueAlpha).orElse(0xFFFFFFFF);
    }

    public Optional<Integer> sliderTrackOverride() {
        return ini.sliderTrackOverride().map(UiDrawHelper::ensureOpaqueAlpha);
    }

    public int sliderBallTint(int comboColorArgb) {
        if (ini.sliderBall().isPresent()) {
            return UiDrawHelper.ensureOpaqueAlpha(ini.sliderBall().get());
        }
        if (ini.allowSliderBallTint()) {
            return UiDrawHelper.ensureOpaqueAlpha(comboColorArgb);
        }
        return sliderBall.custom() ? 0xFFFFFFFF : UiDrawHelper.lerpColor(comboColorArgb, 0xFFFFFFFF, 0.55f);
    }

    public int inputOverlayTextArgb() {
        return ini.inputOverlayText().map(UiDrawHelper::ensureOpaqueAlpha).orElse(0xFFFFFFFF);
    }

    public int songSelectActiveTextArgb() {
        return ini.songSelectActiveText().map(UiDrawHelper::ensureOpaqueAlpha).orElse(0xFFFFFFFF);
    }

    public int songSelectInactiveTextArgb() {
        return ini.songSelectInactiveText().map(UiDrawHelper::ensureOpaqueAlpha).orElse(0xFFD8E4FF);
    }

    public Sprite rankingGradeSprite(Grade grade) {
        return grade == null ? null : rankingGrades.get(grade);
    }

    public Sprite rankingSmallGradeSprite(Grade grade) {
        return grade == null ? null : rankingSmallGrades.get(grade);
    }

    public Sprite modIcon(Mod mod) {
        return mod == null ? null : modIcons.get(mod);
    }

    /**
     * Loads any custom hitsound/UI audio files present in a user skin (including 0-frame silent WAVs).
     */
    public static Map<SoundEffect, PcmTrack> loadCustomSounds(
        SkinManager skinManager,
        SkinDescriptor skin,
        AudioTrackLoader loader
    ) {
        EnumMap<SoundEffect, PcmTrack> overrides = new EnumMap<>(SoundEffect.class);
        if (skinManager == null || skin == null || skin.builtin() || loader == null) {
            return overrides;
        }
        loadSound(skinManager, skin, loader, overrides, SoundEffect.HIT_NORMAL, "normal-hitnormal", "soft-hitnormal", "drum-hitnormal");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.HIT_WHISTLE, "normal-hitwhistle", "soft-hitwhistle", "drum-hitwhistle");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.HIT_FINISH, "normal-hitfinish", "soft-hitfinish", "drum-hitfinish");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.HIT_CLAP, "normal-hitclap", "soft-hitclap", "drum-hitclap");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.SLIDER_TICK, "normal-slidertick", "soft-slidertick", "drum-slidertick");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.SLIDER_SLIDE, "normal-sliderslide", "soft-sliderslide", "drum-sliderslide");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.COMBO_BREAK, "combobreak");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.SPINNER_BONUS, "spinnerbonus");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.FAIL, "failsound");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.UI_CLICK, "menuhit", "click-short-confirm");
        loadSound(skinManager, skin, loader, overrides, SoundEffect.UI_HOVER, "menuclick", "click-short");
        return overrides;
    }

    private static void loadSound(
        SkinManager skinManager,
        SkinDescriptor skin,
        AudioTrackLoader loader,
        Map<SoundEffect, PcmTrack> out,
        SoundEffect effect,
        String... candidates
    ) {
        Optional<Path> resolved = skinManager.resolveSound(skin, candidates);
        if (resolved.isPresent()) {
            loader.decodeSoundEffect(resolved.get()).ifPresent(pcm -> out.put(effect, pcm));
        }
    }

    private static Sprite proceduralSprite(Identifier id, int size) {
        return new Sprite(id, size, size, size, size, false, false);
    }

    private void putClusterGrade(SkinManager skinManager, Grade grade, String... names) {
        Sprite sprite = loadOptionalNonBlank(skinManager, false, names, ImageDecoder.CropMode.LARGEST_CLUSTER, MAX_UI_DIM);
        if (sprite != null) {
            rankingGrades.put(grade, sprite);
        }
    }

    private void putSmallGrade(SkinManager skinManager, Grade grade, String... names) {
        Sprite sprite = loadOptionalNonBlank(skinManager, false, names, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        if (sprite != null) {
            rankingSmallGrades.put(grade, sprite);
        }
    }

    private void putModIcon(SkinManager skinManager, Mod mod, String name) {
        Sprite sprite = loadOptionalNonBlank(skinManager, false, new String[]{name}, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        if (sprite != null) {
            modIcons.put(mod, sprite);
        }
    }

    private Sprite loadCompactUiIcon(SkinManager skinManager, String... names) {
        Sprite sprite = loadOptionalNonBlank(skinManager, false, names, ImageDecoder.CropMode.ALPHA_BOUNDS, MAX_SPRITE_DIM);
        if (sprite != null && sprite.aspectRatio() >= 0.4f && sprite.aspectRatio() <= 3.5f) {
            return sprite;
        }
        return null;
    }

    private Sprite loadOrFallback(
        SkinManager skinManager,
        boolean preferFirstFrame,
        String[] names,
        ImageDecoder.CropMode cropMode,
        Identifier fallbackId,
        int fallbackSize
    ) {
        Sprite custom = loadOptionalNonBlank(skinManager, preferFirstFrame, names, cropMode, MAX_SPRITE_DIM);
        if (custom != null) {
            return custom;
        }
        return proceduralSprite(fallbackId, fallbackSize);
    }

    private Sprite loadFirstNonBlankAnimOrFallback(
        SkinManager skinManager,
        String baseName,
        Identifier fallbackId,
        int fallbackSize
    ) {
        if (skinManager != null && descriptor != null && !descriptor.builtin()) {
            List<SkinManager.ResolvedTexture> frames = skinManager.resolveAnimationFrames(descriptor, baseName, 64);
            for (SkinManager.ResolvedTexture rt : frames) {
                ImageDecoder.DecodedPixels decoded = ImageDecoder.decodePixels(rt.path(), MAX_SPRITE_DIM, MAX_SPRITE_DIM, ImageDecoder.CropMode.ALPHA_BOUNDS);
                if (decoded != null && !decoded.blank()) {
                    Sprite uploaded = uploadDecodedSprite(baseName, decoded, rt.is2x());
                    if (uploaded != null) {
                        return uploaded;
                    }
                }
            }
        }
        return proceduralSprite(fallbackId, fallbackSize);
    }

    private Sprite loadOptionalNonBlank(
        SkinManager skinManager,
        boolean preferFirstFrame,
        String[] names,
        ImageDecoder.CropMode cropMode,
        int maxDim
    ) {
        return loadWithBlankStatus(skinManager, preferFirstFrame, names, cropMode, maxDim).sprite;
    }

    private LoadOutcome loadWithBlankStatus(
        SkinManager skinManager,
        boolean preferFirstFrame,
        String[] names,
        ImageDecoder.CropMode cropMode,
        int maxDim
    ) {
        if (skinManager == null || descriptor == null || descriptor.builtin() || names == null) {
            return new LoadOutcome(null, false);
        }
        boolean sawBlank = false;
        for (String name : names) {
            Optional<SkinManager.ResolvedTexture> found = preferFirstFrame
                ? skinManager.resolveTextureOrFirstFrame(descriptor, name)
                : skinManager.resolveTexture(descriptor, name);
            if (found.isEmpty()) {
                continue;
            }
            SkinManager.ResolvedTexture rt = found.get();
            ImageDecoder.DecodedPixels decoded = ImageDecoder.decodePixels(rt.path(), maxDim, maxDim, cropMode);
            if (decoded == null) {
                continue;
            }
            if (decoded.blank()) {
                sawBlank = true;
                continue;
            }
            Sprite uploaded = uploadDecodedSprite(name, decoded, rt.is2x());
            if (uploaded != null) {
                return new LoadOutcome(uploaded, false);
            }
        }
        return new LoadOutcome(null, sawBlank);
    }

    private Sprite uploadDecodedSprite(String name, ImageDecoder.DecodedPixels decoded, boolean is2x) {
        NativeImage nativeImg = ImageDecoder.toNativeImage(decoded);
        if (nativeImg == null) {
            return null;
        }
        String cleanKey = sanitizeIdSegment(name);
        Identifier id = Identifier.fromNamespaceAndPath(
            McOsuMod.MOD_ID,
            texPrefix + cleanKey + "_" + customTextureIds.size()
        );
        TextureManager tm = Minecraft.getInstance().getTextureManager();
        tm.register(id, new UiDrawHelper.LinearDynamicTexture(id.toString(), nativeImg));
        customTextureIds.add(id);

        int logicalW = is2x ? Math.max(1, decoded.rawWidth() / 2) : decoded.rawWidth();
        int logicalH = is2x ? Math.max(1, decoded.rawHeight() / 2) : decoded.rawHeight();
        return new Sprite(id, decoded.width(), decoded.height(), logicalW, logicalH, true, is2x);
    }

    private static String sanitizeIdSegment(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? "tex" : sb.toString();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null) {
            TextureManager tm = mc.getTextureManager();
            for (Identifier id : customTextureIds) {
                try {
                    tm.release(id);
                } catch (Exception ignored) {
                }
            }
        }
        customTextureIds.clear();
        fallbackAtlas.close();
    }
}
