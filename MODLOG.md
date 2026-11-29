# MC osu! (`mcosu`) — MODLOG

## Project Overview
- **Mod Name:** MC osu!
- **Mod ID:** `mcosu`
- **Base Package:** `com.mcosu`
- **Goal:** Playable osu!standard rhythm game inside a Minecraft GUI Screen (accessible via Osu Arcade block, Osu Tablet item, keybind, and `/osu` client command), shipping original built-in procedural beatmaps + synthesized audio and loading user-supplied `.osu`/`.osz` beatmaps from `<gamedir>/osu_beatmaps/`.

## Target & Environment (Confirmed)
- **Host Game:** Minecraft Java Edition **26.3** (unobfuscated, Mojang names, LWJGL 3.4.3 / SDL3, OpenGL + Vulkan)
- **Mod Loader:** Fabric Loader **0.20.1** (`fabric.mod.json` requires `>=0.19.5`)
- **Fabric API:** **0.165.0+26.3** (tested with Fabric API `0.165.0+26.3` and `0.166.2+26.3`)
- **Build Toolchain:** Gradle **9.7.1**, non-remapping Fabric Loom `net.fabricmc.fabric-loom` (`1.18.4`, no `mappings` line, plain `implementation`, `jar` output), **Java 25** (`options.release = 25`), JUnit 5 (`useJUnitPlatform()`)
- **Development Environment:** Java 25 JDK (`JAVA_HOME`), OpenGL 3.3+ GPU, optional `ffmpeg` on `PATH` for beatmap video backgrounds
- **Keybind & Audio Notes:**
  - `O` is bound to `key.friends` in MC 26.3; default mod keybind uses the unbound key `K`.
  - osu! audio uses a dedicated `javax.sound.sampled` low-latency PCM mixer with in-screen Master/Music/SFX volume sliders so gameplay audio stays independent of Minecraft's music slider.

## Chosen Route & Rationale (Universal Modder)
- **Route:** Mashup Pattern 5 — **Reimplementation (headless rules engine inside real Minecraft host)** (`universal-modder/skills/mashup-mods/SKILL.md`).
  - Pure-Java osu!standard core (`.osu`/`.osz` parser, slider curve math, sub-ms audio-synced engine, scoring/HP/AR/CS/OD, built-in music/beatmap synthesizer) with zero `net.minecraft.*` imports.
  - Thin Fabric 26.3 client screen/renderer/input/audio adapter + in-world block/item/keybind/command integration.
  - Never hooks, patches, or injects into osu!lazer (which has online auth/leaderboards).

## Safety, Licensing & Publish Hygiene (`um publish check`)
- **No copyrighted/third-party game files:** Never ship osu! assets, copyrighted beatmaps, copyrighted MP3/OGG songs, Minecraft assets, or decompiled code in this repo or jar.
- **Original built-in content:** Built-in beatmaps and audio tracks are procedurally generated original compositions; user beatmaps are loaded at runtime from `<gamedir>/osu_beatmaps/`.
- **Save & profile safety:** Develop and test strictly in the Gradle Loom `run/` lab directory. Before ever installing into a user Modrinth profile, back it up with `um backup create` and get explicit user approval.
- **Process & input hygiene:** Kill processes by exact PID only (`um win kill <pid>`). Ask before driving mouse/keyboard (`um win drive`).
- **Pre-release lint:** Run `um publish check .` before sharing/packaging and resolve all FAILs (no game files, leaked keys, `.env`) and WARNs (no decompiler names, no hardcoded user paths, include README with AI & library credits).

## Verification Oracles
1. **Oracle 1 — Headless pure-Java tests (`./gradlew test`):** Parser, slider curve math, timing/OD/AR/CS/HP, gameplay engine, AUTO full-combo verification on built-in beatmaps, audio decoder/mixer.
2. **Oracle 2 — Real MC 26.3 client (`./gradlew runClient` / scripted autotest + screenshots):** Verify block/item/command/keybind, song select screen, live gameplay rendering (circles, sliders, spinners, cursor, HUD), results screen, and visually inspect captured PNGs; check `run/logs/latest.log` for zero errors.
3. **Oracle 3 — Publish lint:** `um publish check .` with 0 FAILs.

## Log
- **2026-11-27 (env-scout):** Completed Universal Modder & local environment recon. Initialized git repo and scaffolded MC 26.3 Fabric project (`mcosu`).
- **2026-11-27 (env-scout):** Verified `./gradlew build` (`BUILD SUCCESSFUL`, Fabric Loom `1.18.4`, Gradle `9.7.1`, JDK `25.0.5.1`, JUnit 5 `SanityTest` passing, `build/libs/mcosu-0.1.0.jar` built). Extracted verified MC 26.3 + Fabric API `0.165.0+26.3` + LWJGL `3.4.3` signatures via `javap` into `docs/MC_26_3_API.md`.
- **2026-11-27 (env-scout):** Added `javazoom:jlayer:1.0.1` (LGPL pure-Java MP3 decoder, zero transitive deps, JiJ-bundled via Fabric `include`) to `build.gradle`. Verified Phase 0 contracts (`osu-designer`, 28 pure-Java files across `com.mcosu.core.model`, `com.mcosu.audio.api`, `com.mcosu.core.engine`) compile and pass `./gradlew compileJava test` (`BUILD SUCCESSFUL` in 16s). Ready for Phase 1 parallel workers.
- **2026-11-28 (env-scout):** Completed Phase 1 MC 26.3 integration & original assets (`McOsuMod`, `OsuArcadeBlock`, `OsuTabletItem`, `McOsuClientMod`, `OsuClientCommands`, `fabric.mod.json`, MC 26.3 blockstate/models/items/lang/recipes/loot_table JSONs, 6 original procedural PNG textures visually verified, `LICENSE`, `README.md`). Waiting for coordinator signal to run Phase 2 Gradle build & tests.
- **2026-11-28 (env-scout):** Phase 2 `.\gradlew.bat clean build --console=plain` **BUILD SUCCESSFUL** (20s) after integrating fixes `#31` (`osu-designer`) and `#32` (`ui-dev`). Oracle 1 headless JUnit 5 suite: **33/33 PASSED** (including `BuiltinAutoPlayIntegrationTest` 100% Auto SS across all 5 built-in beatmaps + DT/HR). Handed off to `verifier` for Phase B Oracles (1, 2 live MC 26.3 autotest + screenshots, 3 `um publish check`).
- **2026-11-28 (env-scout):** Rebuilt after `ui-dev`'s Oracle 2 polish fixes (`#37`): `.\gradlew.bat build --console=plain` **BUILD SUCCESSFUL** (17s), **33/33 PASSED**, fresh `build/libs/mcosu-0.1.0.jar` ready for final `@verifier` Oracle 2/3 confirmation.
- **2026-11-28 (env-scout):** Wave 2 Crash Triage (`#49`) — diagnosed and reproduced instant Windows `0xc0000374` (`STATUS_HEAP_CORRUPTION`) crash when playing imported `.ogg` beatmaps: `OggAudioDecoder` called `decoded.get(raw)` (advancing `ShortBuffer.position()` to the end of the buffer) and then passed `decoded` to `LibCStdlib.free(decoded)` (which uses `MemoryUtil.memAddressSafe` = `base + position * 2`, freeing past the end of the C heap allocation!). Routed exact fix (`LibCStdlib.nfree(MemoryUtil.memAddress0(decoded))`, avoiding `MemoryUtil.memFree` which targets `jemalloc`) to `audio-dev`.
- **2026-11-28 (env-scout):** Wave 2 MC integration & build — added `/osu skins` subcommand and combined reload feedback to `OsuClientCommands.java`, updated `en_us.json` and `README.md` for `.osk`/folder skins and real osu! UI overhaul. Ran `.\gradlew.bat clean build --console=plain`: **BUILD SUCCESSFUL** (20s), **44/44 JUnit 5 tests PASSED** (including `oggAudioDecoderDecodesValidVorbisRepeatedlyWithoutHeapCorruption`, `SkinManagerTest`, `OsuBeatmapParserTest`, `OsuGameEngineTest`, `AudioAndBuiltinTest`, `BuiltinAutoPlayIntegrationTest`). Handed off to `verifier` for Wave 2 Oracles 1–3 + real imported `.osz`/`.ogg`/`bg.jpg` proof.
- **2026-11-28 (env-scout):** Wave 3 recon & build — audited WhiteCat skin (`1,445` PNGs; identified `1x1` dummy `hit300`/`100`/`50`/`0` vs animated `*-0` priority and `ranking-C` `2216x1200` off-center canvas with stray dash) and confirmed `ffmpeg` 9.1 + real `.osz` `[Events]` `Video,0,"out.avi"` (`h264 1280x720`). Updated `README.md` & `MODLOG.md` for Wave 3 and ran `.\gradlew.bat clean build --console=plain`: **BUILD SUCCESSFUL** (20s), **46/46 JUnit 5 tests PASSED**, `build/libs/mcosu-0.1.0.jar` (`618,456 B`). Handed off to `verifier` for Wave 3 Oracles 1–3 + real WhiteCat/video/grouping verification.
- **2026-11-28 (env-scout):** Wave 4 docs & build — documented 8-mode osu! beatmap sorting (`Title`, `Artist`, `Creator`, `Difficulty`, `BPM`, `Length`, `Date Added`, `Rank Achieved` + Asc/Desc) and safe imported beatmap/beatmapset deletion (right-click, `Delete` key, bottom `Delete` button + confirmation modal, built-in protection) in `README.md` & `MODLOG.md`. Ran `.\gradlew.bat clean build --console=plain` (after `audio-dev` hardened `AudioAndBuiltinTest` DirectSound timing poll `#85`): **BUILD SUCCESSFUL** (24s), **48/48 JUnit 5 tests PASSED**, `build/libs/mcosu-0.1.0.jar` (`634,606 B`). Handed off to `verifier` for Wave 4 Oracles 1–3.
- **2026-11-28 (env-scout):** Wave 5 build — made built-in songs deletable via `.deleted_builtins.txt` persistence (active `Delete` button / right-click / `Delete` key + confirmation modal + zero-map empty state) and restorable via `Restore Built-ins (N)` in Options. Ran `.\gradlew.bat clean build --console=plain`: **BUILD SUCCESSFUL** (30s), **48/48 JUnit 5 tests PASSED**, `build/libs/mcosu-0.1.0.jar` (`637,012 B`). Handed off to `verifier` for Wave 5 Oracles 1–3.
- **2026-11-29 (env-scout):** Modrinth/release compliance & attribution update — added `THIRD_PARTY_LICENSES.txt` (root + bundled in `src/main/resources/` for JLayer 1.0.1 LGPL-2.1 notice), updated `fabric.mod.json` (`RhythmScreen`, author `wxqcaz`, GitHub `contact` links, non-affiliation description while keeping `id: "mcosu"`), updated `en_us.json` to trademark-safe `RhythmScreen` display names, and documented optional local `ffmpeg` subprocess + non-affiliation in `README.md`.
