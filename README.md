# MC osu! (`mcosu`)

Play authentic **osu!standard** rhythm gameplay right inside a Minecraft GUI screen — complete with hit circles, smooth Bézier / Perfect-circle / Catmull / Linear sliders with ticks and reverse arrows, spinners, sub-millisecond audio-synced timing, mods, built-in original songs, and custom `.osu` / `.osz` beatmap loading!

## Features
- **Play anywhere in Minecraft:**
  - **Osu Arcade Cabinet (`mcosu:osu_arcade`)** — craftable glowing arcade block you place in your base and right-click to play.
  - **Osu Tablet (`mcosu:osu_tablet`)** — craftable handheld pen tablet you right-click from your hotbar.
  - **Keybind:** press **`K`** (configurable in Minecraft Controls -> *MC osu!*).
  - **Client commands:** `/osu`, `/osu play <query>`, `/osu reload`, `/osu folder`, `/osu skins`.
- **5 Built-in Original Beatmaps (Easy → Expert):** Procedurally synthesized stereo music & hitsounds + musical charts ready out of the box with zero downloads.
- **Custom `.osu` & `.osz` Beatmap Support:** Drop `.osz` archives or `.osu` beatmap folders into `<gamedir>/osu_beatmaps/` (or drag-and-drop `.osz`/`.osu` files directly onto the Song Select screen!). Renders dimmed beatmap backgrounds (JPG/PNG), supports optional beatmap video backgrounds (`[Events]` video via `ffmpeg` on PATH, toggling cleanly in Options with graceful static-image fallback), and decodes WAV, OGG Vorbis (via LWJGL STBVorbis), and MP3 (via JLayer).
- **Full osu! Skin Support (`.osk` & Skin Folders):** Ships with 3 original built-in skins (**MC osu! Neon**, **Classic**, **Pro Minimal**) and supports real osu! `.osk` archives and skin folders placed in `<gamedir>/osu_skins/` or dragged onto Song Select — honoring `skin.ini`, `@2x` HD sprites, animated-first skin frames, alpha/cluster cropping for real-world skins (e.g., WhiteCat), full UI/HUD skinning (`scorebar-*`, `score-*`, `combo-*`, `menu-button-background`, `menu-back`, `play-skip`, `selection-mod-*`, `ranking-*`, `pause-*`, `inputoverlay-*`), and custom hitsounds.
- **Authentic osu!standard UI & Mechanics:** Real osu! collapsible Beatmapset Song Select carousel (1 card per song, click to expand difficulties, live search, **8 original osu! sort modes** — Title, Artist, Creator, Difficulty, BPM, Length, Date Added, Rank Achieved — with Asc/Desc toggle, **in-game beatmap/beatmapset deletion** via right-click / `Delete` key / `Delete` button with confirmation modal, dimmed beatmap backgrounds, top-5 local leaderboards, Mods `F1`, Random `F2`, Skin Picker, and Options with toggleable Playfield Border & Video Backgrounds); exact AR/CS/OD/HP formulas, sub-ms PLL audio-synced clock (not limited to 20 TPS), Hit Error Bar, Skip Intro (`Space`), slider follow-circle hysteresis & tail leniency, spinners, dual-channel `Z`/`X` + `LMB`/`RMB` controls, mods (`NF`, `EZ`, `HT`, `HR`, `DT`, `AT`), pause/retry, and a full Ranking screen with Unstable Rate (`UR`) and chronological Hit Error Scatter Graph.

## Requirements
- **Minecraft:** Java Edition `26.3`
- **Mod Loader:** Fabric Loader `>=0.19.5` (tested on `0.20.1`)
- **Dependencies:** Fabric API (`0.165.0+26.3` or compatible `26.3` release)
- **Java:** Java 25+

## Installation
1. Install Fabric Loader (`>=0.19.5`) and Fabric API for Minecraft `26.3`.
2. Download or build `mcosu-<version>.jar` (`./gradlew build`) and copy it into your Minecraft instance's `mods/` folder.
3. Launch Minecraft, press **`K`** (or run `/osu`, or craft an **Osu Arcade Cabinet** / **Osu Tablet**), and start clicking circles!

## Controls (Gameplay)
- **Aim:** Mouse cursor
- **Hit / Hold:** `Z` / `X` (configurable) or `Left Click` / `Right Click`
- **Skip Intro:** `Space` (during long song intros)
- **Pause:** `ESC`
- **Quick Retry:** `R` (while paused) or `Ctrl+R`
- **Song Select Shortcuts:** `F1` Mods, `F2` Random, `Delete` or Right-click to delete imported beatmaps, drag-and-drop `.osz`/`.osu` beatmaps or `.osk` skins

## Building from Source
```bash
./gradlew build
./gradlew test
./gradlew runClient
```

## Uninstall & Logs
- Remove `mcosu-*.jar` from `mods/`. User beatmaps live in `<gamedir>/osu_beatmaps/`, skins in `<gamedir>/osu_skins/`, config in `<gamedir>/config/mcosu.json`, and scores in `<gamedir>/mcosu_scores.json`.
- Client logs are located in `<gamedir>/logs/latest.log`.

## Credits & Disclosure
- Built with [Fabric](https://fabricmc.net/) and [Fabric API](https://github.com/FabricMC/fabric).
- MP3 decoding powered by [JLayer](https://github.com/umjammer/jlayer) (`javazoom:jlayer:1.0.1`, LGPL); OGG decoding via Minecraft's bundled LWJGL `STBVorbis`.
- All built-in beatmaps, synthesized music/hitsounds, code, and block/item pixel art are 100% original — no copyrighted osu! assets or beatmaps are included.
- Built with AI coding agents (Antigravity swarm) following the [universal-modder](https://github.com/rehan-remade/universal-modder) workflow.

## License
MIT — see [LICENSE](LICENSE).
