package com.mcosu.builtin;

import com.mcosu.audio.api.BuiltinMapSource;
import com.mcosu.audio.api.BuiltinTrackProvider;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.core.model.DifficultySettings;
import com.mcosu.core.model.HitSoundMask;

import java.util.List;
import java.util.Locale;

/**
 * Provides 5 original, catchy procedural songs and matching {@code .osu} v14 charts spanning
 * Easy (115 BPM) through Expert (192 BPM) with zero copyrighted material.
 */
public final class BuiltinBeatmapPack implements BuiltinTrackProvider {
    public static final String ID_BLOCKY_SUNRISE = "blocky_sunrise";
    public static final String ID_REDSTONE_PULSE = "redstone_pulse";
    public static final String ID_ENDER_DRIFT = "ender_drift";
    public static final String ID_NETHER_OVERDRIVE = "nether_overdrive";
    public static final String ID_DIAMOND_ASCENT = "diamond_ascent";

    private static final double OFFSET_MS = 500.0;

    private final List<BuiltinMapSource> mapSources;

    public BuiltinBeatmapPack() {
        this.mapSources = List.of(
            new BuiltinMapSource(ID_BLOCKY_SUNRISE, ID_BLOCKY_SUNRISE, buildBlockySunriseOsu()),
            new BuiltinMapSource(ID_REDSTONE_PULSE, ID_REDSTONE_PULSE, buildRedstonePulseOsu()),
            new BuiltinMapSource(ID_ENDER_DRIFT, ID_ENDER_DRIFT, buildEnderDriftOsu()),
            new BuiltinMapSource(ID_NETHER_OVERDRIVE, ID_NETHER_OVERDRIVE, buildNetherOverdriveOsu()),
            new BuiltinMapSource(ID_DIAMOND_ASCENT, ID_DIAMOND_ASCENT, buildDiamondAscentOsu())
        );
    }

    @Override
    public List<BuiltinMapSource> getBuiltinMapSources() {
        return mapSources;
    }

    @Override
    public PcmTrack synthesizeTrack(String trackId) {
        if (trackId == null) {
            throw new IllegalArgumentException("trackId must not be null");
        }
        return switch (trackId.trim().toLowerCase(Locale.ROOT)) {
            case ID_BLOCKY_SUNRISE -> synthBlockySunrise();
            case ID_REDSTONE_PULSE -> synthRedstonePulse();
            case ID_ENDER_DRIFT -> synthEnderDrift();
            case ID_NETHER_OVERDRIVE -> synthNetherOverdrive();
            case ID_DIAMOND_ASCENT -> synthDiamondAscent();
            default -> throw new IllegalArgumentException("Unknown built-in trackId: " + trackId);
        };
    }

    // =========================================================================
    // 1. BLOCKY SUNRISE — Easy, 115 BPM, C Major (~49s, 92 beats)
    //    Bright, cheerful daytime groove: C - G - Am - F
    // =========================================================================

    private static PcmTrack synthBlockySunrise() {
        double bpm = 115.0;
        int totalBeats = 92;
        double totalSec = OFFSET_MS / 1000.0 + (totalBeats + 4) * (60.0 / bpm);
        SynthSequencer seq = new SynthSequencer(bpm, OFFSET_MS, totalSec);

        // Chords: C Maj, G Maj, A Min, F Maj
        int[][] chords = {
            {60, 64, 67}, // C
            {59, 62, 67}, // G
            {57, 60, 64}, // Am
            {57, 60, 65}  // F
        };
        int[] bassRoots = {48, 43, 45, 41}; // C3, G2, A2, F2

        // Catchy upbeat 16-beat verse melody (quarter & half-beat steps)
        int[] verseMel = {
            72, -1, 74, 76, 79, -1, 76, -1,   // C bar
            74, -1, 71, 74, 76, -1, 74, -1,   // G bar
            72, -1, 69, 72, 76, -1, 74, 72,   // Am bar
            74, -1, 72, -1, 69, -1, 67, -1    // F bar
        };
        // Soaring 16-beat chorus melody (brighter & higher)
        int[] chorusMel = {
            76, 79, 84, -1, 83, 79, 76, -1,   // C bar
            74, 79, 83, -1, 81, 79, 74, -1,   // G bar
            76, 81, 84, -1, 83, 81, 76, 79,   // Am bar
            81, -1, 79, 76, 74, -1, 72, -1    // F bar
        };

        for (int bar = 0; bar < 22; bar++) {
            double b0 = bar * 4.0;
            int ci = bar % 4;
            int[] chord = chords[ci];
            int root = bassRoots[ci];

            boolean isIntro = bar < 2;
            boolean isChorus = (bar >= 10 && bar < 18);
            boolean isOutro = bar >= 20;

            // Warm pad chords on every bar
            seq.addPadChord(b0, 3.85, chord, isChorus ? 0.24f : 0.18f, !isIntro);

            // Friendly bouncy bass
            if (!isIntro) {
                seq.addBass(b0, 0.9, root, 0.30f, 0.20f, false);
                seq.addBass(b0 + 1.5, 0.45, root + 12, 0.20f, 0.24f, false);
                seq.addBass(b0 + 2.0, 0.9, root, 0.28f, 0.20f, false);
                seq.addBass(b0 + 3.0, 0.85, root + 7, 0.22f, 0.22f, false);
            }

            // Drums: warm pop groove
            if (isIntro) {
                for (int q = 0; q < 4; q++) {
                    seq.addClosedHat(b0 + q, 0.14f, 0.1f);
                }
            } else if (!isOutro) {
                seq.addKick(b0, 0.56f, false);
                seq.addSnare(b0 + 1.0, 0.36f);
                seq.addKick(b0 + 2.0, 0.54f, false);
                seq.addSnare(b0 + 3.0, 0.38f);
                if (isChorus) {
                    seq.addClap(b0 + 1.0, 0.24f);
                    seq.addClap(b0 + 3.0, 0.24f);
                    if (bar == 10 || bar == 14) {
                        seq.addCrash(b0, 0.34f);
                    }
                }
                for (int e = 0; e < 8; e++) {
                    float hatGain = (e % 2 == 0) ? 0.17f : 0.11f;
                    if (isChorus && e == 6) {
                        seq.addOpenHat(b0 + e * 0.5, 0.18f, -0.25f);
                    } else {
                        seq.addClosedHat(b0 + e * 0.5, hatGain, (e % 2 == 0) ? 0.2f : -0.2f);
                    }
                }
            }

            // Sparkling bell arpeggio
            if (bar >= 2 && !isOutro) {
                for (int e = 0; e < 8; e++) {
                    int note = chord[e % 3] + (e >= 4 ? 12 : 0);
                    float pan = (e % 2 == 0) ? -0.35f : 0.35f;
                    seq.addArpPluck(b0 + e * 0.5, 0.42, note, SynthSequencer.Wave.BELL,
                        isChorus ? 0.17f : 0.12f, pan, 0.24f);
                }
            }

            // Lead melody
            if (bar >= 2 && bar < 20) {
                int[] mel = isChorus ? chorusMel : verseMel;
                int offset = (bar % 4) * 8;
                for (int s = 0; s < 8; s++) {
                    int note = mel[offset + s];
                    if (note > 0) {
                        double dur = (s + 1 < 8 && mel[offset + s + 1] < 0) ? 0.90 : 0.45;
                        seq.addLead(b0 + s * 0.5, dur, note,
                            isChorus ? SynthSequencer.Wave.SOFT_SQUARE : SynthSequencer.Wave.BELL,
                            isChorus ? 0.30f : 0.26f, 0.0f, isChorus ? 0.42f : 0.35f, 0.26f);
                    }
                }
            }

            // Gentle riser before Kiai chorus
            if (bar == 9) {
                seq.addRiser(b0 + 2.0, 2.0, 0.22f);
            }
        }

        // Warm final tonic chord at beat 84 (matches ending spinner)
        seq.addCrash(84.0, 0.36f);
        seq.addPadChord(84.0, 6.0, new int[]{60, 64, 67, 72}, 0.28f, false);
        seq.addBass(84.0, 5.5, 48, 0.32f, 0.18f, false);
        seq.addLead(84.0, 4.0, 84, SynthSequencer.Wave.BELL, 0.28f, 0.0f, 0.35f, 0.30f);

        return seq.render(0.75, 0.30f, 0.24f);
    }

    private static String buildBlockySunriseOsu() {
        double bpm = 115.0;
        DifficultySettings diff = new DifficultySettings(3.0, 3.0, 3.0, 4.5, 1.2, 1.0);
        List<int[]> colors = List.of(
            new int[]{255, 198, 70},  // Sunrise Gold
            new int[]{88, 206, 255},  // Sky Cyan
            new int[]{255, 124, 134}, // Warm Coral
            new int[]{116, 224, 132}  // Meadow Green
        );

        ChartPatternBuilder b = new ChartPatternBuilder(
            "Blocky Sunrise", "McOsu Sound Team", "Easy",
            "easy upbeat daylight chill", ID_BLOCKY_SUNRISE,
            bpm, OFFSET_MS, diff, (int) Math.round(OFFSET_MS + 40.0 * (60000.0 / bpm)), colors
        );

        // Kiai glow on chorus (beats 40..72)
        b.addInheritedTiming(40.0, 1.10, 92, true);
        b.addInheritedTiming(72.0, 1.00, 82, false);

        // Intro (beats 4..8): gentle welcoming 4-note arc
        b.arcPhrase(4.0, 1.0, 4, 256, 192, 110, 70, Math.PI * 0.85, -0.52, true, HitSoundMask.WHISTLE);

        // Verse 1 (beats 8..40): smooth quarter-note arcs & gentle 1-beat linear sliders
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 8.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);
            double dir = flip ? -1.0 : 1.0;

            b.circle(p0, flip ? 360 : 152, 132, true, HitSoundMask.NORMAL);
            b.circle(p0 + 1.0, flip ? 304 : 208, 178, false, HitSoundMask.CLAP);
            b.circle(p0 + 2.0, flip ? 236 : 276, 224, false, HitSoundMask.NORMAL);
            b.linearSlider(p0 + 3.0, flip ? 176 : 336, 248, flip ? -0.3 : Math.PI + 0.3,
                1.0, 1, false, HitSoundMask.WHISTLE, HitSoundMask.NORMAL, HitSoundMask.CLAP);

            b.circle(p0 + 5.0, flip ? 168 : 344, 136, true, HitSoundMask.NORMAL);
            b.linearSlider(p0 + 6.0, flip ? 344 : 168, 136, Math.PI * 0.5,
                1.5, 1, false, HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);
        }

        // Kiai Chorus (beats 40..72): joyful flowing diamond & sweeping linear/arc sliders
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 40.0 + phrase * 8.0;
            boolean alt = (phrase % 2 == 1);
            b.polygonJump(p0, 1.0, 256, 192, 118, 86, 4, 4, alt ? Math.PI * 0.25 : 0.0, 1,
                true, HitSoundMask.FINISH, HitSoundMask.CLAP);
            b.arcSlider(p0 + 4.0, alt ? 360 : 152, 148, alt ? Math.PI * 0.75 : Math.PI * 0.25,
                alt ? -1.1 : 1.1, 1.5, 1, true, HitSoundMask.WHISTLE, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.circle(p0 + 6.0, 256, alt ? 268 : 116, false, HitSoundMask.NORMAL);
            b.circle(p0 + 7.0, alt ? 168 : 344, 192, false, HitSoundMask.CLAP);
        }

        // Gentle wind-down (beats 72..82)
        b.arcPhrase(72.0, 1.0, 4, 256, 192, 115, 78, -Math.PI * 0.75, 0.52, true, HitSoundMask.NORMAL);
        b.linearSlider(76.0, 168, 252, 0.0, 2.0, 1, true, HitSoundMask.WHISTLE, HitSoundMask.NORMAL, HitSoundMask.FINISH);
        b.circle(79.0, 344, 148, false, HitSoundMask.CLAP);
        b.circle(80.5, 256, 192, false, HitSoundMask.WHISTLE);

        // Joyful ending spinner (beats 84..89 -> ~2.6s)
        b.spinner(84.0, 89.0, true, HitSoundMask.FINISH);

        return b.build();
    }

    // =========================================================================
    // 2. REDSTONE PULSE — Normal, 132 BPM, A Minor (~55s, 120 beats)
    //    Bouncy electro-synthpop: Am - F - C - G
    // =========================================================================

    private static PcmTrack synthRedstonePulse() {
        double bpm = 132.0;
        int totalBeats = 120;
        double totalSec = OFFSET_MS / 1000.0 + (totalBeats + 5) * (60.0 / bpm);
        SynthSequencer seq = new SynthSequencer(bpm, OFFSET_MS, totalSec);

        int[][] chords = {
            {57, 60, 64}, // Am
            {53, 57, 60}, // F
            {60, 64, 67}, // C
            {55, 59, 62}  // G
        };
        int[] bassRoots = {45, 41, 48, 43}; // A2, F2, C3, G2

        int[] verseMel = {
            69, -1, 72, 74, 76, -1, 72, -1,
            74, -1, 72, 69, 72, -1, 69, -1,
            76, -1, 79, 76, 74, -1, 72, -1,
            74, 76, 74, -1, 71, -1, 67, -1
        };
        int[] chorusMel = {
            81, -1, 79, 76, 79, 81, 84, -1,
            81, -1, 77, 76, 77, 81, 79, -1,
            79, -1, 76, 72, 76, 79, 84, -1,
            83, 81, 79, -1, 76, 74, 71, -1
        };

        for (int bar = 0; bar < 28; bar++) {
            double b0 = bar * 4.0;
            int ci = bar % 4;
            int[] chord = chords[ci];
            int root = bassRoots[ci];

            boolean isIntro = bar < 2;
            boolean isChorus1 = (bar >= 10 && bar < 18);
            boolean isChorus2 = (bar >= 22 && bar < 28);
            boolean isChorus = isChorus1 || isChorus2;

            // Chords: silky pad in verse, pumping supersaw in chorus
            if (isChorus) {
                seq.addSupersawChord(b0, 3.85, chord, 0.22f, true);
            } else {
                seq.addPadChord(b0, 3.85, chord, 0.17f, !isIntro);
            }

            // Pumping octave synthpop bass
            if (!isIntro) {
                for (int e = 0; e < 8; e++) {
                    int n = (e % 2 == 0) ? root : root + 12;
                    seq.addBass(b0 + e * 0.5, 0.42, n, (e % 2 == 0) ? 0.30f : 0.21f,
                        isChorus ? 0.30f : 0.22f, true);
                }
            }

            // 4-on-the-floor electro drums
            if (isIntro) {
                for (int q = 0; q < 4; q++) {
                    seq.addKick(b0 + q, 0.42f, false);
                    seq.addClosedHat(b0 + q + 0.5, 0.15f, 0.25f);
                }
            } else {
                for (int q = 0; q < 4; q++) {
                    seq.addKick(b0 + q, 0.62f, false);
                    seq.addOpenHat(b0 + q + 0.5, isChorus ? 0.20f : 0.13f, (q % 2 == 0) ? -0.3f : 0.3f);
                }
                seq.addSnare(b0 + 1.0, 0.42f);
                seq.addClap(b0 + 1.0, 0.28f);
                seq.addSnare(b0 + 3.0, 0.44f);
                seq.addClap(b0 + 3.0, 0.30f);

                if (bar == 10 || bar == 14 || bar == 22 || bar == 26) {
                    seq.addCrash(b0, 0.38f);
                }
                // Fill on bar 9 & bar 21
                if (bar == 9 || bar == 21) {
                    seq.addRiser(b0 + 1.0, 3.0, 0.26f);
                    seq.addSnare(b0 + 2.5, 0.35f);
                    seq.addTomHigh(b0 + 3.0, 0.38f, -0.3f);
                    seq.addTomLow(b0 + 3.5, 0.40f, 0.3f);
                }
            }

            // Bouncy 1/8th redstone arpeggio
            if (bar >= 2) {
                for (int e = 0; e < 8; e++) {
                    int arpNote = chord[e % 3] + ((e % 4 == 3) ? 12 : 0);
                    seq.addArpPluck(b0 + e * 0.5, 0.38, arpNote, SynthSequencer.Wave.SOFT_SQUARE,
                        isChorus ? 0.17f : 0.12f, (e % 2 == 0) ? -0.45f : 0.45f, 0.28f);
                }
            }

            // Lead melody
            if (bar >= 2) {
                int[] mel = isChorus ? chorusMel : verseMel;
                int off = (bar % 4) * 8;
                for (int s = 0; s < 8; s++) {
                    int note = mel[off + s];
                    if (note > 0) {
                        double dur = (s + 1 < 8 && mel[off + s + 1] < 0) ? 0.85 : 0.44;
                        seq.addLead(b0 + s * 0.5, dur, note,
                            isChorus ? SynthSequencer.Wave.BRIGHT_SAW : SynthSequencer.Wave.SOFT_SQUARE,
                            isChorus ? 0.30f : 0.25f, 0.0f, isChorus ? 0.48f : 0.36f, 0.30f);
                    }
                }
            }
        }

        // Finale hit at beat 112 (spinner climax)
        seq.addCrash(112.0, 0.42f);
        seq.addSupersawChord(112.0, 6.0, new int[]{57, 60, 64, 69}, 0.28f, false);
        seq.addBass(112.0, 5.5, 45, 0.34f, 0.20f, false);
        seq.addLead(112.0, 4.5, 81, SynthSequencer.Wave.BRIGHT_SAW, 0.28f, 0.0f, 0.42f, 0.34f);

        return seq.render(0.75, 0.34f, 0.26f);
    }

    private static String buildRedstonePulseOsu() {
        double bpm = 132.0;
        DifficultySettings diff = new DifficultySettings(4.5, 3.5, 5.0, 6.0, 1.4, 1.0);
        List<int[]> colors = List.of(
            new int[]{255, 68, 92},   // Redstone Crimson
            new int[]{255, 186, 58},  // Pulse Amber
            new int[]{64, 224, 255},  // Circuit Cyan
            new int[]{238, 96, 255}   // Neon Magenta
        );

        ChartPatternBuilder b = new ChartPatternBuilder(
            "Redstone Pulse", "McOsu Sound Team", "Normal",
            "normal synthpop redstone pulse", ID_REDSTONE_PULSE,
            bpm, OFFSET_MS, diff, (int) Math.round(OFFSET_MS + 40.0 * (60000.0 / bpm)), colors
        );

        b.addInheritedTiming(40.0, 1.15, 95, true);
        b.addInheritedTiming(72.0, 1.00, 85, false);
        b.addInheritedTiming(88.0, 1.20, 98, true);
        b.addInheritedTiming(112.0, 1.00, 90, false);

        // Intro (beats 4..8)
        b.circle(4.0, 160, 192, true, HitSoundMask.NORMAL);
        b.circle(5.0, 256, 128, false, HitSoundMask.CLAP);
        b.circle(6.0, 352, 192, false, HitSoundMask.NORMAL);
        b.circle(7.0, 256, 256, false, HitSoundMask.CLAP);

        // Verse 1 (beats 8..40): bouncy 1/2 doubles + Bezier & Perfect sliders
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 8.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.circle(p0, flip ? 372 : 140, 128, true, HitSoundMask.NORMAL);
            b.circle(p0 + 1.0, flip ? 300 : 212, 160, false, HitSoundMask.CLAP);
            b.circle(p0 + 1.5, flip ? 248 : 264, 192, false, HitSoundMask.WHISTLE); // 1/2 double
            b.bezierSlider(p0 + 2.0, flip ? 188 : 324, 224, flip ? -0.45 : Math.PI + 0.45,
                flip ? -46 : 46, 1.5, 1, false, HitSoundMask.NORMAL, HitSoundMask.NORMAL, HitSoundMask.CLAP);

            b.circle(p0 + 4.0, flip ? 156 : 356, 124, true, HitSoundMask.NORMAL);
            b.circle(p0 + 5.0, 256, 108, false, HitSoundMask.CLAP);
            b.arcSlider(p0 + 6.0, flip ? 340 : 172, 152, Math.PI * 0.5, flip ? 1.15 : -1.15,
                1.0, 1, false, HitSoundMask.WHISTLE, HitSoundMask.NORMAL, HitSoundMask.CLAP);
        }

        // Kiai Chorus 1 (beats 40..72): energetic repeat sliders + crisp jumps + doubles
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 40.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.circle(p0, flip ? 396 : 116, 120, true, HitSoundMask.FINISH);
            b.circle(p0 + 1.0, flip ? 280 : 232, 268, false, HitSoundMask.CLAP);
            b.circle(p0 + 1.5, flip ? 228 : 284, 240, false, HitSoundMask.NORMAL);
            b.arcSlider(p0 + 2.0, flip ? 148 : 364, 210, flip ? -0.6 : Math.PI + 0.6,
                flip ? -1.05 : 1.05, 1.0, 2, false, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE); // 2-slide reverse!

            b.polygonJump(p0 + 4.5, 0.5, 256, 192, 124, 82, 3, 3, flip ? Math.PI / 6.0 : -Math.PI / 2.0,
                1, true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.bezierSlider(p0 + 6.0, flip ? 364 : 148, 260, flip ? Math.PI : 0.0,
                flip ? 52 : -52, 1.5, 1, false, HitSoundMask.NORMAL, HitSoundMask.NORMAL, HitSoundMask.FINISH);
        }

        // Bridge (beats 72..88): flowing arcs building tension
        for (int phrase = 0; phrase < 2; phrase++) {
            double p0 = 72.0 + phrase * 8.0;
            b.arcPhrase(p0, 1.0, 4, 256, 192, 130, 88, phrase * Math.PI, 0.68, true, HitSoundMask.WHISTLE);
            b.linearSlider(p0 + 4.0, phrase == 0 ? 148 : 364, 152, phrase == 0 ? 0.25 : Math.PI - 0.25,
                1.5, 1, true, HitSoundMask.NORMAL, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.circle(p0 + 6.0, 256, 260, false, HitSoundMask.CLAP);
            b.circle(p0 + 6.5, phrase == 0 ? 336 : 176, 224, false, HitSoundMask.NORMAL);
            b.circle(p0 + 7.0, phrase == 0 ? 368 : 144, 156, false, HitSoundMask.CLAP);
            b.circle(p0 + 7.5, 256, 116, false, HitSoundMask.WHISTLE);
        }

        // Final Kiai Chorus 2 (beats 88..112)
        for (int phrase = 0; phrase < 3; phrase++) {
            double p0 = 88.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);
            b.polygonJump(p0, 1.0, 256, 192, 134, 92, 4, 4, flip ? 0.3 : -0.3, 1,
                true, HitSoundMask.FINISH, HitSoundMask.CLAP);
            b.arcSlider(p0 + 4.0, flip ? 372 : 140, 140, flip ? Math.PI * 0.65 : Math.PI * 0.35,
                flip ? -1.2 : 1.2, 1.0, 2, true, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.FINISH);
            b.circle(p0 + 6.5, 256, flip ? 268 : 116, false, HitSoundMask.NORMAL);
            b.circle(p0 + 7.0, flip ? 168 : 344, 192, false, HitSoundMask.CLAP);
            b.circle(p0 + 7.5, 256, 192, false, HitSoundMask.WHISTLE);
        }

        // Ending spinner (beats 112..118 -> ~2.7s)
        b.spinner(112.0, 118.0, true, HitSoundMask.FINISH);

        return b.build();
    }

    // =========================================================================
    // 3. ENDER DRIFT — Hard, 152 BPM, F# Minor (~60s, 152 beats)
    //    Driving neon synthwave: F#m - D - A - E
    // =========================================================================

    private static PcmTrack synthEnderDrift() {
        double bpm = 152.0;
        int totalBeats = 152;
        double totalSec = OFFSET_MS / 1000.0 + (totalBeats + 6) * (60.0 / bpm);
        SynthSequencer seq = new SynthSequencer(bpm, OFFSET_MS, totalSec);

        // F#m, D, A, E
        int[][] chords = {
            {54, 57, 61}, // F#m
            {50, 54, 57}, // D
            {57, 61, 64}, // A
            {52, 56, 59}  // E
        };
        int[] bassRoots = {42, 38, 45, 40}; // F#2, D2, A2, E2

        int[] verseMel = {
            66, -1, 69, 73, 76, -1, 73, 69,
            74, -1, 73, 69, 66, -1, 69, -1,
            73, -1, 76, 81, 80, -1, 76, 73,
            76, 74, 73, -1, 71, -1, 68, -1
        };
        int[] chorusMel = {
            78, 81, 85, -1, 83, 81, 78, 76,
            78, -1, 81, 78, 74, -1, 73, 74,
            76, 81, 85, -1, 88, 85, 81, 76,
            80, 83, 80, 76, 74, 73, 71, -1
        };

        for (int bar = 0; bar < 36; bar++) {
            double b0 = bar * 4.0;
            int ci = bar % 4;
            int[] chord = chords[ci];
            int root = bassRoots[ci];

            boolean isIntro = bar < 2;
            boolean isBreak = (bar >= 18 && bar < 20); // mid-song spinner buildup!
            boolean isChorus1 = (bar >= 10 && bar < 18);
            boolean isChorus2 = (bar >= 20 && bar < 36);
            boolean isChorus = isChorus1 || isChorus2;

            // Synthwave pads & supersaws
            if (isBreak) {
                seq.addPadChord(b0, 3.9, chord, 0.25f, false);
                seq.addRiser(b0, 4.0, 0.24f);
            } else if (isChorus) {
                seq.addSupersawChord(b0, 3.85, chord, 0.24f, true);
            } else {
                seq.addPadChord(b0, 3.85, chord, 0.18f, true);
            }

            // Driving 1/8th retro-synthwave saw bass
            if (!isBreak) {
                for (int e = 0; e < 8; e++) {
                    int n = (e == 3 || e == 7) ? root + 12 : root;
                    seq.addBass(b0 + e * 0.5, 0.42, n, isChorus ? 0.32f : 0.26f,
                        isChorus ? 0.34f : 0.25f, true);
                }
            }

            // Drums
            if (isIntro) {
                for (int q = 0; q < 4; q++) {
                    seq.addKick(b0 + q, 0.50f, false);
                }
                seq.addSnare(b0 + 3.0, 0.36f);
                seq.addSnare(b0 + 3.5, 0.38f);
            } else if (isBreak) {
                // Snare roll buildup at end of break
                if (bar == 19) {
                    for (int s = 0; s < 8; s++) {
                        seq.addSnare(b0 + 2.0 + s * 0.25, 0.20f + s * 0.04f);
                    }
                }
            } else {
                for (int q = 0; q < 4; q++) {
                    seq.addKick(b0 + q, 0.64f, false);
                    seq.addClosedHat(b0 + q + 0.5, isChorus ? 0.20f : 0.14f, (q % 2 == 0) ? -0.35f : 0.35f);
                }
                seq.addSnare(b0 + 1.0, 0.46f);
                seq.addClap(b0 + 1.0, 0.28f);
                seq.addSnare(b0 + 3.0, 0.48f);
                seq.addClap(b0 + 3.0, 0.30f);

                if (bar == 10 || bar == 20 || bar == 28) {
                    seq.addCrash(b0, 0.42f);
                }
                // 3-note 1/4 drum fill on every 4th bar
                if (bar % 4 == 3 && !isIntro) {
                    seq.addTomHigh(b0 + 3.25, 0.36f, -0.35f);
                    seq.addTomHigh(b0 + 3.50, 0.38f, 0.0f);
                    seq.addTomLow(b0 + 3.75, 0.42f, 0.35f);
                }
            }

            // Fast 1/8th shimmering synthwave arpeggio
            if (bar >= 2 && !isBreak) {
                for (int e = 0; e < 8; e++) {
                    int note = chord[e % 3] + ((e >= 4) ? 12 : 0);
                    seq.addArpPluck(b0 + e * 0.5, 0.36, note, SynthSequencer.Wave.WARM_SAW,
                        isChorus ? 0.17f : 0.13f, (e % 2 == 0) ? -0.5f : 0.5f, 0.30f);
                }
            }

            // Lead melody
            if (bar >= 2 && !isBreak) {
                int[] mel = isChorus ? chorusMel : verseMel;
                int off = (bar % 4) * 8;
                for (int s = 0; s < 8; s++) {
                    int note = mel[off + s];
                    if (note > 0) {
                        double dur = (s + 1 < 8 && mel[off + s + 1] < 0) ? 0.85 : 0.44;
                        seq.addLead(b0 + s * 0.5, dur, note,
                            isChorus ? SynthSequencer.Wave.BRIGHT_SAW : SynthSequencer.Wave.WARM_SAW,
                            isChorus ? 0.32f : 0.26f, 0.0f, isChorus ? 0.52f : 0.38f, 0.32f);
                    }
                }
            }
        }

        // Final chord resolution at beat 144
        seq.addCrash(144.0, 0.44f);
        seq.addSupersawChord(144.0, 7.0, new int[]{54, 57, 61, 66}, 0.28f, false);
        seq.addBass(144.0, 6.5, 42, 0.34f, 0.22f, false);
        seq.addLead(144.0, 5.0, 78, SynthSequencer.Wave.BRIGHT_SAW, 0.30f, 0.0f, 0.45f, 0.35f);

        return seq.render(0.75, 0.36f, 0.27f);
    }

    private static String buildEnderDriftOsu() {
        double bpm = 152.0;
        DifficultySettings diff = new DifficultySettings(5.5, 4.0, 7.0, 7.8, 1.6, 1.0);
        List<int[]> colors = List.of(
            new int[]{182, 86, 255},  // Ender Violet
            new int[]{255, 88, 206},  // Chorus Magenta
            new int[]{56, 232, 218},  // Void Teal
            new int[]{120, 178, 255}  // Starlight Blue
        );

        ChartPatternBuilder b = new ChartPatternBuilder(
            "Ender Drift", "McOsu Sound Team", "Hard",
            "hard synthwave jumps bursts ender", ID_ENDER_DRIFT,
            bpm, OFFSET_MS, diff, (int) Math.round(OFFSET_MS + 80.0 * (60000.0 / bpm)), colors
        );

        b.addInheritedTiming(40.0, 1.15, 95, true);
        b.addInheritedTiming(72.0, 1.00, 82, false);
        b.addInheritedTiming(80.0, 1.25, 100, true);
        b.addInheritedTiming(144.0, 1.00, 90, false);

        // Intro (beats 4..8)
        b.polygonJump(4.0, 1.0, 256, 192, 128, 86, 4, 4, 0.0, 1, true, HitSoundMask.NORMAL, HitSoundMask.CLAP);

        // Verse 1 (beats 8..40): synthwave triangles + sweeping sliders + 3-note drum-fill bursts
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 8.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.polygonJump(p0, 0.5, 256, 192, 138, 92, 3, 3, flip ? Math.PI : 0.0, 1,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.arcSlider(p0 + 2.0, flip ? 380 : 132, 132, flip ? Math.PI * 0.65 : Math.PI * 0.35,
                flip ? -1.15 : 1.15, 1.5, 1, false, HitSoundMask.WHISTLE, HitSoundMask.NORMAL, HitSoundMask.CLAP);

            b.circle(p0 + 4.0, flip ? 140 : 372, 260, true, HitSoundMask.NORMAL);
            b.circle(p0 + 4.5, 256, 124, false, HitSoundMask.CLAP);
            b.circle(p0 + 5.0, flip ? 372 : 140, 260, false, HitSoundMask.NORMAL);
            b.bezierSlider(p0 + 5.5, 256, 152, flip ? Math.PI : 0.0, flip ? -45 : 45,
                1.0, 1, false, HitSoundMask.NORMAL, HitSoundMask.NORMAL, HitSoundMask.CLAP);

            // 3-note 1/4 drum-fill burst! (beats +7.25, +7.50, +7.75)
            b.curvedStream(p0 + 7.25, 0.25, 3, flip ? 180 : 332, 192, flip ? 0.2 : Math.PI - 0.2,
                flip ? 0.35 : -0.35, 34.0, true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Kiai Chorus 1 (beats 40..72): wide diamond jumps + reverse sliders + triples
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 40.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.polygonJump(p0, 0.5, 256, 192, 156, 108, 4, 4, flip ? Math.PI * 0.25 : 0.0, 1,
                true, HitSoundMask.FINISH, HitSoundMask.CLAP);
            b.bezierSlider(p0 + 2.0, flip ? 388 : 124, 138, flip ? Math.PI * 0.85 : Math.PI * 0.15,
                flip ? 54 : -54, 1.0, 2, false, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);

            b.polygonJump(p0 + 4.5, 0.5, 256, 192, 148, 102, 4, 4, flip ? 0.15 : -0.15, 1,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.curvedStream(p0 + 6.75, 0.25, 3, flip ? 344 : 168, 240, flip ? Math.PI + 0.3 : -0.3,
                0.28, 34.0, false, HitSoundMask.WHISTLE, HitSoundMask.FINISH);
        }

        // Mid-song buildup Spinner (beats 72..78 -> ~2.37s) into huge Kiai drop!
        b.spinner(72.0, 78.0, true, HitSoundMask.FINISH);

        // Kiai Chorus 2 / Finale (beats 80..144): soaring jumps, sweeping arcs, 3-note bursts
        for (int phrase = 0; phrase < 8; phrase++) {
            double p0 = 80.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);
            double rot = phrase * 0.42;

            b.polygonJump(p0, 0.5, 256, 192, 162, 112, 4, 4, rot, 1,
                true, HitSoundMask.FINISH, HitSoundMask.CLAP);
            b.arcSlider(p0 + 2.0, flip ? 380 : 132, flip ? 260 : 124,
                flip ? -Math.PI * 0.65 : Math.PI * 0.35, flip ? 1.2 : -1.2,
                1.5, 1, false, HitSoundMask.WHISTLE, HitSoundMask.NORMAL, HitSoundMask.CLAP);

            b.circle(p0 + 4.0, flip ? 116 : 396, 118, true, HitSoundMask.NORMAL);
            b.circle(p0 + 4.5, flip ? 388 : 124, 266, false, HitSoundMask.CLAP);
            b.circle(p0 + 5.0, 256, 98, false, HitSoundMask.WHISTLE);
            b.circle(p0 + 5.5, flip ? 132 : 380, 266, false, HitSoundMask.CLAP);
            b.linearSlider(p0 + 6.0, flip ? 380 : 132, 144, flip ? Math.PI : 0.0,
                0.75, 1, false, HitSoundMask.NORMAL, HitSoundMask.NORMAL, HitSoundMask.CLAP);

            b.curvedStream(p0 + 7.25, 0.25, 3, 256, flip ? 256 : 128, flip ? -Math.PI * 0.5 : Math.PI * 0.5,
                flip ? 0.32 : -0.32, 34.0, true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Climax finish spinner (beats 145..150)
        b.spinner(145.0, 150.0, true, HitSoundMask.FINISH);

        return b.build();
    }

    // =========================================================================
    // 4. NETHER OVERDRIVE — Insane, 175 BPM, D Minor (~62s, 180 beats)
    //    High-octane DnB / Rave anthem: Dm - Bb - C - A
    // =========================================================================

    private static PcmTrack synthNetherOverdrive() {
        double bpm = 175.0;
        int totalBeats = 180;
        double totalSec = OFFSET_MS / 1000.0 + (totalBeats + 6) * (60.0 / bpm);
        SynthSequencer seq = new SynthSequencer(bpm, OFFSET_MS, totalSec);

        // Dm, Bb, C, A
        int[][] chords = {
            {62, 65, 69}, // Dm
            {58, 62, 65}, // Bb
            {60, 64, 67}, // C
            {57, 61, 64}  // A
        };
        int[] bassRoots = {38, 34, 36, 45}; // D2, Bb1, C2, A2

        int[] verseMel = {
            74, -1, 77, 81, 79, -1, 77, 74,
            70, -1, 74, 77, 79, -1, 77, 74,
            72, -1, 76, 79, 81, -1, 79, 76,
            77, 76, 74, -1, 73, -1, 69, -1
        };
        int[] chorusMel = {
            86, 81, 77, 81, 86, -1, 84, 81,
            82, 77, 74, 77, 82, -1, 81, 77,
            84, 79, 76, 79, 84, -1, 82, 79,
            81, 79, 77, 76, 73, 76, 81, -1
        };

        for (int bar = 0; bar < 43; bar++) {
            double b0 = bar * 4.0;
            int ci = bar % 4;
            int[] chord = chords[ci];
            int root = bassRoots[ci];

            boolean isIntro = bar < 2;
            boolean isChorus1 = (bar >= 10 && bar < 22);
            boolean isBreak = (bar >= 22 && bar < 26);
            boolean isChorus2 = (bar >= 26 && bar < 43);
            boolean isChorus = isChorus1 || isChorus2;

            // Aggressive rave supersaws in chorus, atmospheric pads in break
            if (isChorus) {
                seq.addSupersawChord(b0, 1.85, chord, 0.24f, true);
                seq.addSupersawChord(b0 + 2.0, 1.85, chord, 0.24f, true);
            } else {
                seq.addPadChord(b0, 3.85, chord, 0.20f, !isBreak);
            }

            // Energetic DnB bassline
            if (!isBreak) {
                seq.addBass(b0, 0.9, root, 0.34f, 0.32f, false);
                seq.addBass(b0 + 1.0, 0.45, root + 12, 0.24f, 0.36f, false);
                seq.addBass(b0 + 1.5, 0.45, root, 0.28f, 0.32f, false);
                seq.addBass(b0 + 2.0, 0.45, root + 7, 0.26f, 0.34f, false);
                seq.addBass(b0 + 2.5, 0.9, root, 0.34f, 0.34f, false);
                seq.addBass(b0 + 3.5, 0.45, root + 12, 0.26f, 0.38f, false);
            } else {
                seq.addBass(b0, 3.8, root, 0.26f, 0.18f, false);
            }

            // Authentic Drum & Bass breakbeat (kick on 0 & 2.5, tight snare on 1 & 3!)
            if (isIntro) {
                for (int e = 0; e < 8; e++) {
                    seq.addClosedHat(b0 + e * 0.5, 0.17f, (e % 2 == 0) ? -0.3f : 0.3f);
                }
                seq.addKick(b0, 0.55f, true);
                seq.addSnare(b0 + 2.0, 0.40f);
            } else if (isBreak) {
                if (bar == 25) {
                    seq.addRiser(b0, 4.0, 0.30f);
                    for (int s = 0; s < 8; s++) {
                        seq.addSnare(b0 + 2.0 + s * 0.25, 0.22f + s * 0.04f);
                    }
                }
            } else {
                seq.addKick(b0, 0.66f, true);
                seq.addSnare(b0 + 1.0, 0.50f);
                seq.addClap(b0 + 1.0, 0.26f);
                seq.addKick(b0 + 2.5, 0.64f, true);
                seq.addSnare(b0 + 3.0, 0.52f);
                seq.addClap(b0 + 3.0, 0.28f);

                for (int e = 0; e < 8; e++) {
                    if (e % 4 == 2) {
                        seq.addOpenHat(b0 + e * 0.5, 0.18f, -0.35f);
                    } else {
                        seq.addClosedHat(b0 + e * 0.5, 0.16f, (e % 2 == 0) ? 0.35f : -0.35f);
                    }
                }

                if (bar == 10 || bar == 18 || bar == 26 || bar == 34) {
                    seq.addCrash(b0, 0.44f);
                }

                // 5-note 1/4 snare roll fill every 4th bar (syncs with 5-note streams!)
                if (bar % 4 == 3) {
                    for (int k = 0; k < 5; k++) {
                        seq.addSnare(b0 + 2.75 + k * 0.25, 0.30f + k * 0.05f);
                    }
                }
            }

            // Blazing 1/8th & 1/4 rave arps
            if (bar >= 2 && !isBreak) {
                for (int e = 0; e < 8; e++) {
                    int n = chord[e % 3] + (e >= 4 ? 12 : 0);
                    seq.addArpPluck(b0 + e * 0.5, 0.32, n, SynthSequencer.Wave.BRIGHT_SAW,
                        isChorus ? 0.18f : 0.13f, (e % 2 == 0) ? -0.55f : 0.55f, 0.28f);
                }
            }

            // Lead synth
            if (bar >= 2 && !isBreak) {
                int[] mel = isChorus ? chorusMel : verseMel;
                int off = (bar % 4) * 8;
                for (int s = 0; s < 8; s++) {
                    int note = mel[off + s];
                    if (note > 0) {
                        double dur = (s + 1 < 8 && mel[off + s + 1] < 0) ? 0.80 : 0.42;
                        seq.addLead(b0 + s * 0.5, dur, note, SynthSequencer.Wave.BRIGHT_SAW,
                            isChorus ? 0.33f : 0.27f, 0.0f, isChorus ? 0.56f : 0.42f, 0.30f);
                    }
                }
            }
        }

        // Explosive final chord at beat 172
        seq.addCrash(172.0, 0.48f);
        seq.addSupersawChord(172.0, 7.0, new int[]{62, 65, 69, 74}, 0.30f, false);
        seq.addBass(172.0, 6.5, 38, 0.36f, 0.24f, false);
        seq.addLead(172.0, 5.0, 86, SynthSequencer.Wave.BRIGHT_SAW, 0.32f, 0.0f, 0.52f, 0.35f);

        return seq.render(0.75, 0.35f, 0.26f);
    }

    private static String buildNetherOverdriveOsu() {
        double bpm = 175.0;
        DifficultySettings diff = new DifficultySettings(6.5, 4.2, 8.0, 9.0, 1.8, 1.0);
        List<int[]> colors = List.of(
            new int[]{255, 92, 42},   // Magma Orange
            new int[]{255, 206, 56},  // Blaze Gold
            new int[]{255, 42, 88},   // Nether Crimson
            new int[]{68, 238, 255}   // Soulfire Cyan
        );

        ChartPatternBuilder b = new ChartPatternBuilder(
            "Nether Overdrive", "McOsu Sound Team", "Insane",
            "insane dnb rave jumps streams nether", ID_NETHER_OVERDRIVE,
            bpm, OFFSET_MS, diff, (int) Math.round(OFFSET_MS + 40.0 * (60000.0 / bpm)), colors
        );

        b.addInheritedTiming(40.0, 1.25, 98, true);
        b.addInheritedTiming(88.0, 1.00, 84, false);
        b.addInheritedTiming(104.0, 1.32, 100, true);
        b.addInheritedTiming(172.0, 1.00, 92, false);

        // Intro (beats 4..8)
        b.polygonJump(4.0, 0.5, 256, 192, 142, 96, 6, 3, -Math.PI * 0.5, 1,
            true, HitSoundMask.NORMAL, HitSoundMask.CLAP);

        // Verse 1 (beats 8..40): fast 1/2 jumps + fast reverse sliders + 5-note 1/4 streams
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 8.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.polygonJump(p0, 0.5, 256, 192, 158, 108, 4, 4, flip ? 0.35 : -0.35, 1,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.linearSlider(p0 + 2.0, flip ? 396 : 116, 118, flip ? Math.PI * 0.72 : Math.PI * 0.28,
                0.75, 2, false, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE); // Fast reverse slider!

            b.polygonJump(p0 + 4.0, 0.5, 256, 192, 166, 114, 5, 5, flip ? Math.PI : 0.0, 2,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP); // Star jump!

            // 5-note 1/4 stream on snare roll (beats +6.75..+7.75)
            b.curvedStream(p0 + 6.75, 0.25, 5, flip ? 148 : 364, flip ? 256 : 128,
                flip ? -0.25 : Math.PI + 0.25, flip ? -0.24 : 0.24, 32.0,
                true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Kiai Overdrive 1 (beats 40..88): relentless rave jumps + tech reverse sliders + 5-note streams
        for (int phrase = 0; phrase < 6; phrase++) {
            double p0 = 40.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.polygonJump(p0, 0.5, 256, 192, 174, 118, 6, 4, phrase * 0.45, 1,
                true, HitSoundMask.FINISH, HitSoundMask.CLAP);
            b.arcSlider(p0 + 3.0, flip ? 388 : 124, 256, flip ? -Math.PI * 0.6 : -Math.PI * 0.4,
                flip ? 1.15 : -1.15, 0.75, 2, false, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.FINISH);

            b.circle(p0 + 5.0, flip ? 108 : 404, 108, true, HitSoundMask.NORMAL);
            b.circle(p0 + 5.5, flip ? 404 : 108, 276, false, HitSoundMask.CLAP);
            b.circle(p0 + 6.0, 256, 92, false, HitSoundMask.WHISTLE);

            b.curvedStream(p0 + 6.75, 0.25, 5, flip ? 356 : 156, 148,
                flip ? Math.PI - 0.35 : 0.35, flip ? -0.26 : 0.26, 32.0,
                true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Break (beats 88..104): sweeping Bezier calm -> tension buildup jumps
        b.bezierSlider(88.0, 128, 132, 0.20, 56, 1.0, 2, true, HitSoundMask.WHISTLE,
            HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);
        b.bezierSlider(92.0, 384, 252, Math.PI + 0.20, -56, 1.0, 2, true, HitSoundMask.WHISTLE,
            HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);
        b.polygonJump(96.0, 0.5, 256, 192, 140, 96, 8, 4, 0.0, 1,
            true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
        b.curvedStream(100.5, 0.25, 5, 152, 232, -0.35, 0.25, 32.0,
            true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        b.circle(102.5, 372, 136, false, HitSoundMask.CLAP);
        b.circle(103.0, 140, 248, false, HitSoundMask.CLAP);
        b.circle(103.5, 256, 112, false, HitSoundMask.FINISH);

        // Final Kiai Overdrive 2 (beats 104..172)
        for (int phrase = 0; phrase < 8; phrase++) {
            double p0 = 104.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.polygonJump(p0, 0.5, 256, 192, 178, 122, 5, 5, phrase * 0.55, 2,
                true, HitSoundMask.FINISH, HitSoundMask.CLAP);
            b.bezierSlider(p0 + 2.5, flip ? 392 : 120, flip ? 268 : 116,
                flip ? Math.PI + 0.35 : 0.35, flip ? -55 : 55, 0.75, 2, false, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);

            b.polygonJump(p0 + 4.5, 0.5, 256, 192, 170, 116, 4, 4, flip ? 0.4 : -0.4, 1,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.curvedStream(p0 + 6.75, 0.25, 5, flip ? 140 : 372, 232,
                flip ? -0.30 : Math.PI + 0.30, flip ? 0.25 : -0.25, 32.0,
                true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Pre-climax flourish (beats 168..170.5)
        b.circle(168.0, 124, 112, true, HitSoundMask.FINISH);
        b.circle(168.5, 388, 272, false, HitSoundMask.CLAP);
        b.circle(169.0, 388, 112, false, HitSoundMask.CLAP);
        b.circle(169.5, 124, 272, false, HitSoundMask.CLAP);
        b.circle(170.0, 256, 192, false, HitSoundMask.FINISH);

        // Climax spinner (beats 172..178 -> ~2.05s)
        b.spinner(172.0, 178.0, true, HitSoundMask.FINISH);

        return b.build();
    }

    // =========================================================================
    // 5. DIAMOND ASCENT — Expert, 192 BPM, E Minor (~65s, 208 beats)
    //    Epic final-boss artcore / orchestral-trance arpeggio finale:
    //    Em - C - D - Bm / G - D - C - B7
    // =========================================================================

    private static PcmTrack synthDiamondAscent() {
        double bpm = 192.0;
        int totalBeats = 208;
        double totalSec = OFFSET_MS / 1000.0 + (totalBeats + 8) * (60.0 / bpm);
        SynthSequencer seq = new SynthSequencer(bpm, OFFSET_MS, totalSec);

        // 8-bar epic chord progression: Em - C - D - Bm - G - D - C - B7
        int[][] chords = {
            {64, 67, 71}, // Em
            {60, 64, 67}, // C
            {62, 66, 69}, // D
            {59, 62, 66}, // Bm
            {67, 71, 74}, // G
            {62, 66, 69}, // D
            {60, 64, 67}, // C
            {59, 63, 66}  // B (harmonic minor dominant lift!)
        };
        int[] bassRoots = {40, 36, 38, 35, 43, 38, 36, 35};

        // Virtuosic classical-trance boss melodies
        int[] verseMel = {
            76, 79, 83, 79, 76, 74, 71, -1,
            72, 76, 79, 76, 72, 71, 67, -1,
            74, 78, 81, 78, 74, 72, 69, -1,
            71, 74, 78, 83, 81, 78, 74, -1,
            79, 83, 86, 83, 79, 78, 74, -1,
            74, 78, 81, 86, 84, 81, 78, -1,
            76, 79, 84, 83, 79, 76, 72, -1,
            75, 78, 83, 87, 83, 78, 75, -1
        };
        int[] chorusMel = {
            88, 86, 83, 79, 83, 86, 88, 91,
            84, 83, 79, 76, 79, 83, 84, 88,
            86, 84, 81, 78, 81, 84, 86, 90,
            83, 86, 90, 86, 83, 81, 78, -1,
            91, 90, 86, 83, 86, 90, 91, 95,
            90, 88, 86, 81, 86, 88, 90, 86,
            84, 83, 79, 76, 84, 83, 79, 84,
            87, 83, 78, 83, 87, 90, 95, -1
        };

        for (int bar = 0; bar < 49; bar++) {
            double b0 = bar * 4.0;
            int ci = bar % 8;
            int[] chord = chords[ci];
            int root = bassRoots[ci];

            boolean isIntro = bar < 2;
            boolean isChorus1 = (bar >= 10 && bar < 26);
            boolean isBreak = (bar >= 26 && bar < 30);
            boolean isChorus2 = (bar >= 30 && bar < 49);
            boolean isChorus = isChorus1 || isChorus2;

            // Soaring orchestral-trance supersaws & shimmering pads
            if (isChorus) {
                seq.addSupersawChord(b0, 3.85, chord, 0.25f, true);
            } else {
                seq.addPadChord(b0, 3.85, chord, 0.21f, !isBreak);
            }

            // Galloping 192 BPM boss bassline
            if (!isBreak) {
                for (int e = 0; e < 8; e++) {
                    int n = (e % 2 == 1) ? root + 12 : root;
                    seq.addBass(b0 + e * 0.5, 0.42, n, isChorus ? 0.34f : 0.27f,
                        isChorus ? 0.36f : 0.26f, true);
                }
            } else {
                seq.addBass(b0, 3.8, root, 0.28f, 0.18f, false);
            }

            // Blistering artcore / happy-hardcore percussion
            if (isIntro) {
                for (int q = 0; q < 4; q++) {
                    seq.addKick(b0 + q, 0.56f, true);
                }
            } else if (isBreak) {
                if (bar == 29) {
                    seq.addRiser(b0, 4.0, 0.32f);
                    for (int s = 0; s < 8; s++) {
                        seq.addSnare(b0 + 2.0 + s * 0.25, 0.24f + s * 0.04f);
                    }
                }
            } else {
                for (int q = 0; q < 4; q++) {
                    seq.addKick(b0 + q, 0.66f, true);
                    seq.addOpenHat(b0 + q + 0.5, isChorus ? 0.20f : 0.14f, (q % 2 == 0) ? -0.4f : 0.4f);
                }
                seq.addSnare(b0 + 1.0, 0.48f);
                seq.addClap(b0 + 1.0, 0.30f);
                seq.addSnare(b0 + 3.0, 0.50f);
                seq.addClap(b0 + 3.0, 0.32f);

                if (bar == 10 || bar == 18 || bar == 30 || bar == 38 || bar == 46) {
                    seq.addCrash(b0, 0.46f);
                }

                // 7-note 1/4 stream drum roll every 4th bar in chorus!
                if (isChorus && bar % 4 == 3) {
                    for (int k = 0; k < 7; k++) {
                        seq.addSnare(b0 + 2.25 + k * 0.25, 0.26f + k * 0.04f);
                    }
                }
            }

            // Sparkling rapid crystal arpeggios (1/4 notes at 192 BPM = 12.8 notes/sec!)
            if (bar >= 2 && !isBreak) {
                int steps = isChorus ? 16 : 8;
                double stepDur = 4.0 / steps;
                for (int s = 0; s < steps; s++) {
                    int idx = s % 4;
                    int note = (idx == 3) ? chord[0] + 12 : chord[idx];
                    float pan = -0.55f + (1.10f * idx) / 3.0f;
                    seq.addArpPluck(b0 + s * stepDur, stepDur * 0.85, note, SynthSequencer.Wave.BELL,
                        isChorus ? 0.16f : 0.14f, pan, 0.30f);
                }
            }

            // Epic boss melody
            if (bar >= 2 && !isBreak) {
                int[] mel = isChorus ? chorusMel : verseMel;
                int off = ci * 8;
                for (int s = 0; s < 8; s++) {
                    int note = mel[off + s];
                    if (note > 0) {
                        double dur = (s + 1 < 8 && mel[off + s + 1] < 0) ? 0.80 : 0.44;
                        seq.addLead(b0 + s * 0.5, dur, note, SynthSequencer.Wave.BRIGHT_SAW,
                            isChorus ? 0.32f : 0.27f, 0.0f, isChorus ? 0.58f : 0.44f, 0.32f);
                    }
                }
            }
        }

        // Grand crystalline finale at beat 196 (climax spinner!)
        seq.addCrash(196.0, 0.50f);
        seq.addSupersawChord(196.0, 9.0, new int[]{64, 67, 71, 76}, 0.32f, false);
        seq.addBass(196.0, 8.5, 40, 0.38f, 0.24f, false);
        seq.addLead(196.0, 7.0, 88, SynthSequencer.Wave.BELL, 0.32f, 0.0f, 0.54f, 0.38f);

        return seq.render(0.75, 0.38f, 0.28f);
    }

    private static String buildDiamondAscentOsu() {
        double bpm = 192.0;
        DifficultySettings diff = new DifficultySettings(7.0, 4.5, 8.8, 9.5, 2.0, 1.0);
        List<int[]> colors = List.of(
            new int[]{74, 244, 255},  // Diamond Aqua
            new int[]{210, 240, 255}, // Crystal Ice
            new int[]{82, 255, 168},  // Emerald Mint
            new int[]{190, 120, 255}  // Royal Amethyst
        );

        ChartPatternBuilder b = new ChartPatternBuilder(
            "Diamond Ascent", "McOsu Sound Team", "Expert",
            "expert boss arpeggio streams jumps diamond", ID_DIAMOND_ASCENT,
            bpm, OFFSET_MS, diff, (int) Math.round(OFFSET_MS + 120.0 * (60000.0 / bpm)), colors
        );

        b.addInheritedTiming(40.0, 1.25, 98, true);
        b.addInheritedTiming(104.0, 1.00, 85, false);
        b.addInheritedTiming(120.0, 1.35, 100, true);
        b.addInheritedTiming(196.0, 1.00, 94, false);

        // Intro (beats 4..8)
        b.polygonJump(4.0, 0.5, 256, 192, 162, 108, 6, 3, -Math.PI * 0.5, 1,
            true, HitSoundMask.NORMAL, HitSoundMask.CLAP);

        // Verse 1 (beats 8..40): crisp jumps + tech curved sliders + 5-note bursts
        for (int phrase = 0; phrase < 4; phrase++) {
            double p0 = 8.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            b.polygonJump(p0, 0.5, 256, 192, 174, 118, 4, 4, flip ? 0.25 : -0.25, 1,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.arcSlider(p0 + 2.0, flip ? 404 : 108, 128, flip ? Math.PI * 0.65 : Math.PI * 0.35,
                flip ? -1.3 : 1.3, 0.75, 2, false, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);

            b.polygonJump(p0 + 4.0, 0.5, 256, 192, 180, 124, 4, 4, flip ? 0.65 : -0.65, 1,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.curvedStream(p0 + 6.5, 0.25, 5, flip ? 132 : 380, 192, flip ? -0.35 : Math.PI + 0.35,
                flip ? 0.26 : -0.26, 30.0, true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Kiai Boss Section 1 (beats 40..104): wide cross-screen jumps + 7-note 1/4 streams + tech sliders
        for (int phrase = 0; phrase < 8; phrase++) {
            double p0 = 40.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            // Wide cross-screen jump quartet
            b.circle(p0, flip ? 424 : 88, 84, true, HitSoundMask.FINISH);
            b.circle(p0 + 0.5, flip ? 88 : 424, 300, false, HitSoundMask.CLAP);
            b.circle(p0 + 1.0, flip ? 416 : 96, 292, false, HitSoundMask.WHISTLE);
            b.circle(p0 + 1.5, flip ? 96 : 416, 92, false, HitSoundMask.CLAP);

            // Tech Bezier reverse slider
            b.bezierSlider(p0 + 2.0, flip ? 396 : 116, 136, flip ? Math.PI + 0.2 : 0.2,
                flip ? 58 : -58, 0.75, 2, true, HitSoundMask.WHISTLE,
                HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.FINISH);

            // Star jump + 7-note 1/4 curved stream (beats +6.25..+7.75)!
            b.polygonJump(p0 + 4.0, 0.5, 256, 192, 184, 126, 4, 5, phrase * 0.55, 2,
                true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
            b.curvedStream(p0 + 6.25, 0.25, 7, flip ? 364 : 148, flip ? 260 : 124,
                flip ? Math.PI - 0.30 : 0.30, flip ? -0.24 : 0.24, 30.0,
                true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Dramatic Break (beats 104..120): sweeping sliders + escalating jump buildup
        b.arcSlider(104.0, 124, 132, 0.22, 1.20, 1.0, 2, true, HitSoundMask.WHISTLE,
            HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.FINISH);
        b.arcSlider(108.0, 388, 252, Math.PI + 0.22, -1.20, 1.0, 2, true, HitSoundMask.WHISTLE,
            HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.FINISH);
        b.polygonJump(112.0, 0.5, 256, 192, 168, 116, 8, 4, 0.25, 1,
            true, HitSoundMask.NORMAL, HitSoundMask.CLAP);
        b.curvedStream(116.5, 0.25, 7, 140, 240, -0.40, 0.24, 30.0,
            true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        b.circle(118.75, 396, 112, false, HitSoundMask.CLAP);
        b.circle(119.25, 116, 272, false, HitSoundMask.FINISH);

        // Final Kiai Boss Climax (beats 120..196): 9 phrases of cross-screen jumps, tech sliders, 7-note streams!
        for (int phrase = 0; phrase < 9; phrase++) {
            double p0 = 120.0 + phrase * 8.0;
            boolean flip = (phrase % 2 == 1);

            // Wide star/cross-screen jumps
            b.polygonJump(p0, 0.5, 256, 192, 186, 128, 5, 5, phrase * 0.48, 2,
                true, HitSoundMask.FINISH, HitSoundMask.CLAP);

            // Tech slider (alternating Perfect arc & Bezier)
            if (flip) {
                b.arcSlider(p0 + 2.5, 400, 124, Math.PI * 0.72, -1.35, 0.75, 2, false, HitSoundMask.WHISTLE,
                    HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);
            } else {
                b.bezierSlider(p0 + 2.5, 112, 260, -0.25, 62, 0.75, 2, false, HitSoundMask.WHISTLE,
                    HitSoundMask.NORMAL, HitSoundMask.CLAP, HitSoundMask.WHISTLE);
            }

            // High-speed wide 3-jump into 7-note 1/4 stream
            b.circle(p0 + 4.5, flip ? 92 : 420, 88, true, HitSoundMask.NORMAL);
            b.circle(p0 + 5.0, flip ? 420 : 92, 296, false, HitSoundMask.CLAP);
            b.circle(p0 + 5.5, 256, 84, false, HitSoundMask.WHISTLE);

            b.curvedStream(p0 + 6.25, 0.25, 7, flip ? 148 : 364, 152,
                flip ? 0.35 : Math.PI - 0.35, flip ? 0.25 : -0.25, 30.0,
                true, HitSoundMask.CLAP, HitSoundMask.FINISH);
        }

        // Final pre-climax flourish (beats 192..195)
        b.circle(192.0, 96, 96, true, HitSoundMask.FINISH);
        b.circle(192.5, 416, 288, false, HitSoundMask.CLAP);
        b.circle(193.0, 416, 96, false, HitSoundMask.CLAP);
        b.circle(193.5, 96, 288, false, HitSoundMask.CLAP);
        b.circle(194.0, 256, 192, false, HitSoundMask.FINISH);

        // Grand finale spinner climax (beats 196..204 -> ~2.5s)
        b.spinner(196.0, 204.0, true, HitSoundMask.FINISH);

        return b.build();
    }
}
