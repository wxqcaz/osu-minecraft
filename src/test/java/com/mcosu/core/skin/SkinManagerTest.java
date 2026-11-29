package com.mcosu.core.skin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkinManagerTest {
    @Test
    void parsesFullSkinIniWithBomCrlfCommentsAndLegacyTypo() {
        String raw = "\uFEFF// Full osu! skin.ini\r\n"
            + "[General]\r\n"
            + "Name: WhiteCat 2.0 // pro skin\r\n"
            + "Author: Cyperdark\r\n"
            + "Version: 2.7\r\n"
            + "SliderBallFlip: 0\r\n"
            + "CursorRotate: 0\r\n"
            + "CursorExpand: 1\r\n"
            + "CursorCentre: 1\r\n"
            + "AllowSliderBallTint: 1\r\n"
            + "HitCircleOverlayAboveNumer: 0\r\n"
            + "\r\n"
            + "[Colours]\r\n"
            + "Combo1: 255, 80, 120 // pink\r\n"
            + "Combo2: 60,200,255\r\n"
            + "SliderBorder: 240,240,240\r\n"
            + "SliderTrackOverride: 18, 22, 30\r\n"
            + "SliderBall: 255,255,255\r\n"
            + "InputOverlayText: 20,20,20\r\n"
            + "SongSelectActiveText: 255, 255, 240\r\n"
            + "SongSelectInactiveText: 180, 190, 210\r\n"
            + "\r\n"
            + "[Fonts]\r\n"
            + "HitCirclePrefix: digits\\default\r\n"
            + "HitCircleOverlap: 4\r\n"
            + "ScorePrefix: score\r\n"
            + "ScoreOverlap: 2\r\n"
            + "ComboPrefix: combo\r\n"
            + "ComboOverlap: -3\r\n";

        SkinIni ini = SkinIni.parse(raw);

        assertEquals("WhiteCat 2.0", ini.name());
        assertEquals("Cyperdark", ini.author());
        assertEquals("2.7", ini.version());
        assertFalse(ini.sliderBallFlip());
        assertFalse(ini.cursorRotate());
        assertTrue(ini.cursorExpand());
        assertTrue(ini.cursorCentre());
        assertTrue(ini.allowSliderBallTint());
        assertFalse(ini.hitCircleOverlayAboveNumber(), "Legacy osu! typo HitCircleOverlayAboveNumer should be supported");

        assertEquals(List.of(0xFFFF5078, 0xFF3CC8FF), ini.comboColors());
        assertEquals(Optional.of(0xFFF0F0F0), ini.sliderBorder());
        assertEquals(Optional.of(0xFF12161E), ini.sliderTrackOverride());
        assertEquals(Optional.of(0xFFFFFFFF), ini.sliderBall());
        assertEquals(Optional.of(0xFF141414), ini.inputOverlayText());
        assertEquals(Optional.of(0xFFFFFFF0), ini.songSelectActiveText());
        assertEquals(Optional.of(0xFFB4BED2), ini.songSelectInactiveText());

        assertEquals("digits\\default", ini.hitCirclePrefix());
        assertEquals(4, ini.hitCircleOverlap());
        assertEquals("score", ini.scorePrefix());
        assertEquals(2, ini.scoreOverlap());
        assertEquals("combo", ini.comboPrefix());
        assertEquals(-3, ini.comboOverlap());
    }

    @Test
    void registersBuiltinsImportsOskUnwrapsNestedFolderResolvesTexturesAndSounds(@TempDir Path tempDir) throws IOException {
        Path skinsDir = tempDir.resolve("osu_skins");
        Path dropDir = tempDir.resolve("dropped");
        Files.createDirectories(dropDir);

        // Create an .osk wrapped inside a single root folder with @2x textures, subfolder digits, jpg overlay, and hitsounds
        Path validOsk = dropDir.resolve("ProPack.osk");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(validOsk), StandardCharsets.UTF_8)) {
            writeEntry(zos, "ProPackRoot/Skin.INI", "[General]\nName: Pro Pack\nAuthor: SkinMaker\n[Fonts]\nHitCirclePrefix: nums/default\n");
            writeEntry(zos, "ProPackRoot/HitCircle.png", "1x-png");
            writeEntry(zos, "ProPackRoot/hitcircle@2x.PNG", "2x-png");
            writeEntry(zos, "ProPackRoot/cursor.png", "1x-cursor");
            writeEntry(zos, "ProPackRoot/pause-overlay.jpg", "jpg-overlay");
            writeEntry(zos, "ProPackRoot/menu-back-0@2x.png", "menu-back-frame-0");
            writeEntry(zos, "ProPackRoot/sliderb0.png", "slider-ball-frame-0");
            writeEntry(zos, "ProPackRoot/hit100.png", "dummy-1x1");
            writeEntry(zos, "ProPackRoot/hit100-0@2x.png", "real-hit100-frame-0");
            writeEntry(zos, "ProPackRoot/followpoint-0.png", "fp-hyphen-0");
            writeEntry(zos, "ProPackRoot/followpoint-1.png", "fp-hyphen-1");
            writeEntry(zos, "ProPackRoot/followpoint0.png", "fp-0");
            writeEntry(zos, "ProPackRoot/nums/default-1@2x.png", "digit-1-2x");
            writeEntry(zos, "ProPackRoot/Normal-HitNormal.ogg", "ogg-sound");
            writeEntry(zos, "ProPackRoot/soft-hitnormal.wav", "wav-sound");
            writeEntry(zos, "ProPackRoot/normal-hitclap.mp3", "mp3-sound");
        }

        // Create a zip-slip malicious .osk -> must be rejected cleanly
        Path evilOsk = dropDir.resolve("evil.osk");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(evilOsk), StandardCharsets.UTF_8)) {
            writeEntry(zos, "../../pwned.txt", "nope");
        }

        // Also place a direct .osk inside skinsDir to test auto-extraction during reload()
        Files.createDirectories(skinsDir);
        Path autoOsk = skinsDir.resolve("AutoExtracted.osk");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(autoOsk), StandardCharsets.UTF_8)) {
            writeEntry(zos, "skin.ini", "[General]\nName: Auto Skin\nAuthor: Auto\n");
            writeEntry(zos, "cursor@2x.png", "cursor2x");
        }

        SkinManager manager = new SkinManager(skinsDir);
        manager.reload();

        // 3 built-ins + 1 auto-extracted user skin
        assertEquals(4, manager.listAll().size());
        assertEquals(SkinManager.BUILTIN_NEON_ID, manager.listAll().get(0).id());
        assertEquals(SkinManager.BUILTIN_CLASSIC_ID, manager.listAll().get(1).id());
        assertEquals(SkinManager.BUILTIN_PRO_ID, manager.listAll().get(2).id());
        assertEquals("Auto Skin", manager.listAll().get(3).name());

        // Unknown ID falls back to builtin:neon
        assertEquals(SkinManager.BUILTIN_NEON_ID, manager.findById("does-not-exist").id());

        // Zip-slip .osk must be rejected without writing outside skinsDir
        assertTrue(manager.importOsk(evilOsk).isEmpty());
        assertFalse(Files.exists(tempDir.resolve("pwned.txt")));

        // Import valid nested .osk
        Optional<SkinDescriptor> importedOpt = manager.importOsk(validOsk);
        assertTrue(importedOpt.isPresent());
        SkinDescriptor imported = importedOpt.get();
        assertEquals("user:ProPack", imported.id());
        assertEquals("Pro Pack", imported.name());
        assertEquals("SkinMaker", imported.author());
        assertFalse(imported.builtin());
        // Verify single nested root folder was unwrapped so skin.ini lives directly in skinsDir/ProPack/
        assertTrue(Files.isRegularFile(imported.skinDir().resolve("Skin.INI")));

        // Texture resolution prefers @2x.png over .png (case-insensitive)
        SkinManager.ResolvedTexture hc = manager.resolveTexture(imported, "hitcircle").orElseThrow();
        assertTrue(hc.is2x());
        assertEquals("hitcircle@2x.PNG", hc.path().getFileName().toString());

        // Falls back to 1x .png when @2x absent
        SkinManager.ResolvedTexture cur = manager.resolveTexture(imported, "cursor").orElseThrow();
        assertFalse(cur.is2x());
        assertEquals("cursor.png", cur.path().getFileName().toString());

        // Supports .jpg fallback for overlays/backgrounds
        SkinManager.ResolvedTexture pause = manager.resolveTexture(imported, "pause-overlay").orElseThrow();
        assertFalse(pause.is2x());
        assertEquals("pause-overlay.jpg", pause.path().getFileName().toString());

        // Supports subfolder prefixes with both / and \ and rejects traversal
        SkinManager.ResolvedTexture digitSlash = manager.resolveTexture(imported, "nums/default-1").orElseThrow();
        SkinManager.ResolvedTexture digitBackslash = manager.resolveTexture(imported, "nums\\default-1").orElseThrow();
        assertTrue(digitSlash.is2x());
        assertEquals(digitSlash.path(), digitBackslash.path());
        assertTrue(manager.resolveTexture(imported, "../escape").isEmpty());

        // Animated first-frame resolution: -0 > 0 > un-numbered (WhiteCat dummy hit100.png must not mask hit100-0@2x.png!)
        SkinManager.ResolvedTexture exactCursor = manager.resolveTextureOrFirstFrame(imported, "cursor").orElseThrow();
        assertEquals("cursor.png", exactCursor.path().getFileName().toString());

        SkinManager.ResolvedTexture hit100 = manager.resolveTextureOrFirstFrame(imported, "hit100").orElseThrow();
        assertTrue(hit100.is2x());
        assertEquals("hit100-0@2x.png", hit100.path().getFileName().toString(), "Animated -0 frame must take priority over un-numbered dummy");

        SkinManager.ResolvedTexture menuBack = manager.resolveTextureOrFirstFrame(imported, "menu-back").orElseThrow();
        assertTrue(menuBack.is2x());
        assertEquals("menu-back-0@2x.png", menuBack.path().getFileName().toString());

        SkinManager.ResolvedTexture sliderBall = manager.resolveTextureOrFirstFrame(imported, "sliderb").orElseThrow();
        assertFalse(sliderBall.is2x());
        assertEquals("sliderb0.png", sliderBall.path().getFileName().toString());

        SkinManager.ResolvedTexture followPoint = manager.resolveTextureOrFirstFrame(imported, "followpoint").orElseThrow();
        assertEquals("followpoint-0.png", followPoint.path().getFileName().toString(), "-0 frame should take precedence over 0 frame");

        List<SkinManager.ResolvedTexture> fpFrames = manager.resolveAnimationFrames(imported, "followpoint", 10);
        assertEquals(2, fpFrames.size());
        assertEquals("followpoint-1.png", fpFrames.get(1).path().getFileName().toString());

        // Sound resolution checks candidates in priority order and .wav/.ogg/.mp3 extensions case-insensitively
        Path hitNormal = manager.resolveSound(imported, "normal-hitnormal", "soft-hitnormal").orElseThrow();
        assertEquals("Normal-HitNormal.ogg", hitNormal.getFileName().toString());

        Path softNormal = manager.resolveSound(imported, "drum-hitnormal", "soft-hitnormal").orElseThrow();
        assertEquals("soft-hitnormal.wav", softNormal.getFileName().toString());

        Path clap = manager.resolveSound(imported, "normal-hitclap").orElseThrow();
        assertEquals("normal-hitclap.mp3", clap.getFileName().toString());

        assertTrue(manager.resolveSound(imported, "nonexistent-sound").isEmpty());
    }

    private static void writeEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
