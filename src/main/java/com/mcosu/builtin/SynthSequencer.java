package com.mcosu.builtin;

import com.mcosu.audio.api.PcmTrack;

/**
 * High-speed, zero-allocation-per-sample 44.1 kHz stereo musical synthesizer engine for
 * original built-in osu! tracks. Features band-limited wavetables, pre-rendered punchy drums,
 * sidechain-pumped bass, detuned stereo pads, shimmering arpeggios, expressive leads,
 * BPM-synced ping-pong stereo delay, and a transparent soft-limiting master bus.
 */
public final class SynthSequencer {
    public static final int SAMPLE_RATE = PcmTrack.STANDARD_SAMPLE_RATE;

    private static final int TABLE_SIZE = 2048;
    private static final int TABLE_MASK = TABLE_SIZE - 1;
    private static final double TWO_PI = Math.PI * 2.0;

    private static final float[] SIN_TABLE = new float[TABLE_SIZE];
    private static final float[] WARM_SAW_TABLE = new float[TABLE_SIZE];
    private static final float[] BRIGHT_SAW_TABLE = new float[TABLE_SIZE];
    private static final float[] SOFT_SQUARE_TABLE = new float[TABLE_SIZE];
    private static final float[] TRI_TABLE = new float[TABLE_SIZE];
    private static final float[] PAD_TABLE = new float[TABLE_SIZE];
    private static final float[] BELL_TABLE = new float[TABLE_SIZE];

    // Pre-rendered drum one-shots (rendered once at class load in <2 ms)
    private static final float[] DRUM_KICK_PUNCH;
    private static final float[] DRUM_KICK_DNB;
    private static final float[] DRUM_SNARE;
    private static final float[] DRUM_CLAP_L;
    private static final float[] DRUM_CLAP_R;
    private static final float[] DRUM_HAT_CLOSED;
    private static final float[] DRUM_HAT_OPEN;
    private static final float[] DRUM_CRASH_L;
    private static final float[] DRUM_CRASH_R;
    private static final float[] DRUM_TOM_HIGH;
    private static final float[] DRUM_TOM_LOW;

    static {
        initWavetables();
        DRUM_KICK_PUNCH = buildKick(158.0, 46.0, 0.24, 0.017);
        DRUM_KICK_DNB = buildKick(185.0, 52.0, 0.17, 0.011);
        DRUM_SNARE = buildSnare();
        float[][] claps = buildStereoClap();
        DRUM_CLAP_L = claps[0];
        DRUM_CLAP_R = claps[1];
        DRUM_HAT_CLOSED = buildHiHat(0.055, 0.013, 0x11A7L);
        DRUM_HAT_OPEN = buildHiHat(0.240, 0.068, 0x22B8L);
        float[][] crash = buildStereoCrash();
        DRUM_CRASH_L = crash[0];
        DRUM_CRASH_R = crash[1];
        DRUM_TOM_HIGH = buildTom(265.0, 145.0, 0.16);
        DRUM_TOM_LOW = buildTom(175.0, 92.0, 0.21);
    }

    public enum Wave {
        SINE,
        WARM_SAW,
        BRIGHT_SAW,
        SOFT_SQUARE,
        TRIANGLE,
        PAD,
        BELL
    }

    private final double bpm;
    private final double beatSec;
    private final double offsetSec;
    private final int totalFrames;
    private final float[] left;
    private final float[] right;
    private final float[] delaySendL;
    private final float[] delaySendR;

    public SynthSequencer(double bpm, double offsetMs, double totalDurationSec) {
        this.bpm = bpm;
        this.beatSec = 60.0 / bpm;
        this.offsetSec = offsetMs / 1000.0;
        this.totalFrames = Math.max(1, (int) Math.ceil(totalDurationSec * SAMPLE_RATE));
        this.left = new float[totalFrames];
        this.right = new float[totalFrames];
        this.delaySendL = new float[totalFrames];
        this.delaySendR = new float[totalFrames];
    }

    public double bpm() {
        return bpm;
    }

    public int beatToFrame(double beat) {
        return (int) Math.round((offsetSec + beat * beatSec) * SAMPLE_RATE);
    }

    public static double midiToFreq(int midi) {
        return 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
    }

    // --- Drums ---

    public void addKick(double beat, float gain, boolean dnbTight) {
        mixMonoBuffer(dnbTight ? DRUM_KICK_DNB : DRUM_KICK_PUNCH, beatToFrame(beat), gain, 0.0f);
    }

    public void addSnare(double beat, float gain) {
        mixMonoBuffer(DRUM_SNARE, beatToFrame(beat), gain, 0.0f);
    }

    public void addClap(double beat, float gain) {
        mixStereoBuffer(DRUM_CLAP_L, DRUM_CLAP_R, beatToFrame(beat), gain);
    }

    public void addClosedHat(double beat, float gain, float pan) {
        mixMonoBuffer(DRUM_HAT_CLOSED, beatToFrame(beat), gain, pan);
    }

    public void addOpenHat(double beat, float gain, float pan) {
        mixMonoBuffer(DRUM_HAT_OPEN, beatToFrame(beat), gain, pan);
    }

    public void addCrash(double beat, float gain) {
        mixStereoBuffer(DRUM_CRASH_L, DRUM_CRASH_R, beatToFrame(beat), gain);
    }

    public void addTomHigh(double beat, float gain, float pan) {
        mixMonoBuffer(DRUM_TOM_HIGH, beatToFrame(beat), gain, pan);
    }

    public void addTomLow(double beat, float gain, float pan) {
        mixMonoBuffer(DRUM_TOM_LOW, beatToFrame(beat), gain, pan);
    }

    /**
     * Adds a filtered white-noise sweep riser into a drop.
     */
    public void addRiser(double startBeat, double durationBeats, float gain) {
        int start = Math.max(0, beatToFrame(startBeat));
        int len = Math.max(1, (int) Math.round(durationBeats * beatSec * SAMPLE_RATE));
        int end = Math.min(totalFrames, start + len);
        long rng = 0x52495345L ^ ((long) start * 31L);
        float lpL = 0.0f;
        float lpR = 0.0f;
        float invLen = 1.0f / len;
        for (int i = start; i < end; i++) {
            float u = (i - start) * invLen;
            float env = u * u * (1.0f - Math.max(0.0f, (u - 0.94f) / 0.06f));
            rng = xorshift(rng);
            float nL = ((rng >>> 40) * (1.0f / (1L << 23)) - 1.0f);
            rng = xorshift(rng);
            float nR = ((rng >>> 40) * (1.0f / (1L << 23)) - 1.0f);
            float alpha = 0.02f + 0.45f * u * u;
            lpL += alpha * (nL - lpL);
            lpR += alpha * (nR - lpR);
            float g = gain * env;
            left[i] += lpL * g;
            right[i] += lpR * g;
        }
    }

    // --- Melodic / Harmonic Instruments ---

    /**
     * Warm punchy bass note: pure sub sine + filtered saw harmonic body + optional beat-synced sidechain ducking.
     */
    public void addBass(double startBeat, double durationBeats, int midi, float gain, float cutoff, boolean sidechain) {
        if (midi < 0) {
            return;
        }
        int start = beatToFrame(startBeat);
        int durFrames = Math.max(1, (int) Math.round(durationBeats * beatSec * SAMPLE_RATE));
        int relFrames = Math.max(64, (int) (0.040 * SAMPLE_RATE));
        int total = durFrames + relFrames;
        if (start >= totalFrames || start + total <= 0) {
            return;
        }

        double freq = midiToFreq(midi);
        double step = freq * TABLE_SIZE / SAMPLE_RATE;
        double phase = 0.0;

        int attFrames = Math.max(1, (int) (0.005 * SAMPLE_RATE));
        float invAtt = 1.0f / attFrames;
        float invRel = 1.0f / relFrames;
        float lp = 0.0f;
        float invBeatFrames = 1.0f / (float) (beatSec * SAMPLE_RATE);

        int i0 = Math.max(0, -start);
        int i1 = Math.min(total, totalFrames - start);
        phase += i0 * step;

        for (int i = i0; i < i1; i++) {
            float env;
            if (i < attFrames) {
                env = i * invAtt;
            } else if (i < durFrames) {
                env = 1.0f;
            } else {
                env = 1.0f - (i - durFrames) * invRel;
            }

            if (sidechain) {
                float beatFrac = ((start + i) * invBeatFrames) % 1.0f;
                if (beatFrac < 0.0f) {
                    beatFrac += 1.0f;
                }
                float duck = beatFrac < 0.24f ? (0.28f + 0.72f * (beatFrac / 0.24f)) : 1.0f;
                env *= duck;
            }

            int idx = ((int) phase) & TABLE_MASK;
            float sub = SIN_TABLE[idx];
            float saw = WARM_SAW_TABLE[idx];
            // Brief filter pluck on bass attack for crisp articulation
            float alpha = Math.min(0.65f, cutoff + (i < 2200 ? (1.0f - i / 2200.0f) * 0.22f : 0.0f));
            lp += alpha * (saw - lp);

            float s = (sub * 0.62f + lp * 0.58f) * env * gain;
            int out = start + i;
            left[out] += s;
            right[out] += s;
            phase += step;
        }
    }

    /**
     * Lush stereo detuned chord pad (3-4 notes voiced wide with gentle warmth).
     */
    public void addPadChord(double startBeat, double durationBeats, int[] midiNotes, float gain, boolean sidechain) {
        if (midiNotes == null || midiNotes.length == 0) {
            return;
        }
        float perNoteGain = gain / (float) Math.sqrt(midiNotes.length);
        for (int n = 0; n < midiNotes.length; n++) {
            float pan = midiNotes.length == 1 ? 0.0f : -0.45f + (0.90f * n) / (midiNotes.length - 1);
            addDetunedVoice(startBeat, durationBeats, midiNotes[n], Wave.PAD, perNoteGain, pan,
                0.045f, 0.16f, 0.0055, 0.16f, 0.20f, sidechain);
        }
    }

    /**
     * Punchy stereo supersaw chord stab (great for Kiai choruses!).
     */
    public void addSupersawChord(double startBeat, double durationBeats, int[] midiNotes, float gain, boolean sidechain) {
        if (midiNotes == null || midiNotes.length == 0) {
            return;
        }
        float perNoteGain = gain / (float) Math.sqrt(midiNotes.length);
        for (int n = 0; n < midiNotes.length; n++) {
            float pan = midiNotes.length == 1 ? 0.0f : -0.55f + (1.10f * n) / (midiNotes.length - 1);
            addDetunedVoice(startBeat, durationBeats, midiNotes[n], Wave.WARM_SAW, perNoteGain, pan,
                0.008f, 0.09f, 0.0065, 0.34f, 0.18f, sidechain);
        }
    }

    /**
     * Crisp sparkling arpeggio pluck with ping-pong stereo delay send.
     */
    public void addArpPluck(double startBeat, double durationBeats, int midi, Wave wave,
                            float gain, float pan, float delaySend) {
        if (midi < 0) {
            return;
        }
        int start = beatToFrame(startBeat);
        int durFrames = Math.max(1, (int) Math.round(durationBeats * beatSec * SAMPLE_RATE));
        int relFrames = Math.max(128, (int) (0.095 * SAMPLE_RATE));
        int total = durFrames + relFrames;
        if (start >= totalFrames || start + total <= 0) {
            return;
        }

        float[] table = tableFor(wave);
        double freq = midiToFreq(midi);
        double step1 = freq * TABLE_SIZE / SAMPLE_RATE;
        double step2 = (freq * 1.003) * TABLE_SIZE / SAMPLE_RATE;
        double p1 = 0.0;
        double p2 = 0.0;

        int attFrames = Math.max(1, (int) (0.0025 * SAMPLE_RATE));
        float invAtt = 1.0f / attFrames;
        float decayMul = (float) Math.exp(-1.0 / (Math.max(0.04, durationBeats * beatSec * 0.85) * SAMPLE_RATE));
        float envDecay = 1.0f;
        float lp = 0.0f;

        float panL = (float) Math.cos((pan + 1.0) * 0.25 * Math.PI);
        float panR = (float) Math.sin((pan + 1.0) * 0.25 * Math.PI);

        int i0 = Math.max(0, -start);
        int i1 = Math.min(total, totalFrames - start);
        p1 += i0 * step1;
        p2 += i0 * step2;

        for (int i = i0; i < i1; i++) {
            float env = (i < attFrames) ? (i * invAtt) : envDecay;
            if (i >= attFrames) {
                envDecay *= decayMul;
            }
            if (i >= durFrames) {
                env *= 1.0f - (i - durFrames) / (float) relFrames;
            }

            float raw = 0.55f * table[((int) p1) & TABLE_MASK] + 0.45f * table[((int) p2) & TABLE_MASK];
            float alpha = 0.14f + 0.44f * env;
            lp += alpha * (raw - lp);

            float sig = lp * env * gain;
            float sL = sig * panL;
            float sR = sig * panR;
            int out = start + i;
            left[out] += sL;
            right[out] += sR;
            if (delaySend > 0.0f) {
                delaySendL[out] += sL * delaySend;
                delaySendR[out] += sR * delaySend;
            }
            p1 += step1;
            p2 += step2;
        }
    }

    /**
     * Expressive melodic lead note with dual detuned oscillators, subtle vibrato, warm filter envelope,
     * and stereo delay send so main melodies soar clearly over the mix.
     */
    public void addLead(double startBeat, double durationBeats, int midi, Wave wave,
                        float gain, float pan, float brightness, float delaySend) {
        if (midi < 0) {
            return;
        }
        int start = beatToFrame(startBeat);
        int durFrames = Math.max(1, (int) Math.round(durationBeats * beatSec * SAMPLE_RATE));
        int relFrames = Math.max(200, (int) (0.095 * SAMPLE_RATE));
        int total = durFrames + relFrames;
        if (start >= totalFrames || start + total <= 0) {
            return;
        }

        float[] table = tableFor(wave);
        double freq = midiToFreq(midi);
        double step1 = freq * TABLE_SIZE / SAMPLE_RATE;
        double step2 = (freq * 1.0042) * TABLE_SIZE / SAMPLE_RATE;
        double vibStep = 5.4 * TABLE_SIZE / SAMPLE_RATE;
        double p1 = 0.0;
        double p2 = 0.0;
        double pVib = 0.0;

        int attFrames = Math.max(1, (int) (0.005 * SAMPLE_RATE));
        float invAtt = 1.0f / attFrames;
        float invRel = 1.0f / relFrames;
        float lp1 = 0.0f;
        float lp2 = 0.0f;

        float panL = (float) Math.cos((pan + 1.0) * 0.25 * Math.PI);
        float panR = (float) Math.sin((pan + 1.0) * 0.25 * Math.PI);

        int i0 = Math.max(0, -start);
        int i1 = Math.min(total, totalFrames - start);
        p1 += i0 * step1;
        p2 += i0 * step2;
        pVib += i0 * vibStep;

        for (int i = i0; i < i1; i++) {
            float env;
            if (i < attFrames) {
                env = i * invAtt;
            } else if (i < durFrames) {
                // Slight natural pluck decay to 0.78 sustain
                float t = (i - attFrames) / (float) Math.max(1, durFrames);
                env = 0.78f + 0.22f * Math.max(0.0f, 1.0f - t * 2.2f);
            } else {
                env = 0.78f * (1.0f - (i - durFrames) * invRel);
            }

            // Gentle delayed vibrato on sustained notes
            float vibDepth = i > 5500 ? Math.min(0.0045f, (i - 5500) * 0.00000045f) : 0.0f;
            double vibMod = 1.0 + vibDepth * SIN_TABLE[((int) pVib) & TABLE_MASK];

            float rawL = table[((int) p1) & TABLE_MASK];
            float rawR = table[((int) p2) & TABLE_MASK];
            float alpha = Math.min(0.75f, brightness + (i < 2400 ? (1.0f - i / 2400.0f) * 0.25f : 0.0f));
            lp1 += alpha * (rawL - lp1);
            lp2 += alpha * (rawR - lp2);

            float mixL = (lp1 * 0.72f + lp2 * 0.28f) * env * gain * panL;
            float mixR = (lp2 * 0.72f + lp1 * 0.28f) * env * gain * panR;

            int out = start + i;
            left[out] += mixL;
            right[out] += mixR;
            if (delaySend > 0.0f) {
                delaySendL[out] += mixL * delaySend;
                delaySendR[out] += mixR * delaySend;
            }

            p1 += step1 * vibMod;
            p2 += step2 * vibMod;
            pVib += vibStep;
        }
    }

    private void addDetunedVoice(double startBeat, double durationBeats, int midi, Wave wave,
                                 float gain, float pan, float attackSec, float releaseSec,
                                 double detuneRatio, float cutoff, float delaySend, boolean sidechain) {
        if (midi < 0) {
            return;
        }
        int start = beatToFrame(startBeat);
        int durFrames = Math.max(1, (int) Math.round(durationBeats * beatSec * SAMPLE_RATE));
        int relFrames = Math.max(128, (int) (releaseSec * SAMPLE_RATE));
        int total = durFrames + relFrames;
        if (start >= totalFrames || start + total <= 0) {
            return;
        }

        float[] table = tableFor(wave);
        double freq = midiToFreq(midi);
        double stepL = freq * (1.0 - detuneRatio * 0.5) * TABLE_SIZE / SAMPLE_RATE;
        double stepR = freq * (1.0 + detuneRatio * 0.5) * TABLE_SIZE / SAMPLE_RATE;
        double pL = 0.0;
        double pR = 0.0;

        int attFrames = Math.max(1, (int) (attackSec * SAMPLE_RATE));
        float invAtt = 1.0f / attFrames;
        float invRel = 1.0f / relFrames;
        float lpL = 0.0f;
        float lpR = 0.0f;
        float invBeatFrames = 1.0f / (float) (beatSec * SAMPLE_RATE);

        float panL = (float) Math.cos((pan + 1.0) * 0.25 * Math.PI);
        float panR = (float) Math.sin((pan + 1.0) * 0.25 * Math.PI);

        int i0 = Math.max(0, -start);
        int i1 = Math.min(total, totalFrames - start);
        pL += i0 * stepL;
        pR += i0 * stepR;

        for (int i = i0; i < i1; i++) {
            float env;
            if (i < attFrames) {
                env = i * invAtt;
            } else if (i < durFrames) {
                env = 1.0f;
            } else {
                env = 1.0f - (i - durFrames) * invRel;
            }

            if (sidechain) {
                float beatFrac = ((start + i) * invBeatFrames) % 1.0f;
                if (beatFrac < 0.0f) {
                    beatFrac += 1.0f;
                }
                float duck = beatFrac < 0.26f ? (0.35f + 0.65f * (beatFrac / 0.26f)) : 1.0f;
                env *= duck;
            }

            lpL += cutoff * (table[((int) pL) & TABLE_MASK] - lpL);
            lpR += cutoff * (table[((int) pR) & TABLE_MASK] - lpR);

            float sL = lpL * env * gain * panL;
            float sR = lpR * env * gain * panR;
            int out = start + i;
            left[out] += sL;
            right[out] += sR;
            if (delaySend > 0.0f) {
                delaySendL[out] += sL * delaySend;
                delaySendR[out] += sR * delaySend;
            }
            pL += stepL;
            pR += stepR;
        }
    }

    /**
     * Applies BPM-synced stereo ping-pong delay, smooth fade-out, transparent master soft-limiter,
     * and encodes into a 44.1 kHz 16-bit interleaved stereo {@link PcmTrack}.
     */
    public PcmTrack render(double delayBeats, float delayFeedback, float delayWet) {
        // 1. Stereo ping-pong delay pass (low-passed warm echoes)
        int delayFramesL = Math.max(64, (int) Math.round(delayBeats * beatSec * SAMPLE_RATE));
        int delayFramesR = Math.max(64, (int) Math.round(delayBeats * 1.5 * beatSec * SAMPLE_RATE));
        float[] bufL = new float[delayFramesL];
        float[] bufR = new float[delayFramesR];
        int ptrL = 0;
        int ptrR = 0;
        float filtL = 0.0f;
        float filtR = 0.0f;

        for (int i = 0; i < totalFrames; i++) {
            float dL = bufL[ptrL];
            float dR = bufR[ptrR];
            filtL += 0.28f * (dL - filtL);
            filtR += 0.28f * (dR - filtR);

            // Ping-pong cross-feed
            bufL[ptrL] = delaySendL[i] + filtR * delayFeedback;
            bufR[ptrR] = delaySendR[i] + filtL * delayFeedback;

            left[i] += filtL * delayWet;
            right[i] += filtR * delayWet;

            if (++ptrL >= delayFramesL) {
                ptrL = 0;
            }
            if (++ptrR >= delayFramesR) {
                ptrR = 0;
            }
        }

        // 2. Smooth 1.2s end fade-out + peak measurement
        int fadeFrames = Math.min(totalFrames, (int) (1.2 * SAMPLE_RATE));
        int fadeStart = totalFrames - fadeFrames;
        float peak = 0.001f;
        for (int i = 0; i < totalFrames; i++) {
            if (i >= fadeStart) {
                float f = (totalFrames - i) / (float) fadeFrames;
                left[i] *= f;
                right[i] *= f;
            }
            float a = Math.max(Math.abs(left[i]), Math.abs(right[i]));
            if (a > peak) {
                peak = a;
            }
        }

        // 3. Master normalization + warm transparent soft-limiter -> 16-bit interleaved stereo PCM
        float norm = Math.min(1.35f, 0.96f / peak);
        short[] pcm = new short[totalFrames * 2];
        for (int i = 0; i < totalFrames; i++) {
            float l = softLimit(left[i] * norm);
            float r = softLimit(right[i] * norm);
            pcm[i * 2] = (short) Math.clamp(Math.round(l * 32000.0f), Short.MIN_VALUE, Short.MAX_VALUE);
            pcm[i * 2 + 1] = (short) Math.clamp(Math.round(r * 32000.0f), Short.MIN_VALUE, Short.MAX_VALUE);
        }
        return new PcmTrack(pcm, SAMPLE_RATE);
    }

    private void mixMonoBuffer(float[] buf, int startFrame, float gain, float pan) {
        if (startFrame >= totalFrames || startFrame + buf.length <= 0) {
            return;
        }
        float panL = (float) Math.cos((pan + 1.0) * 0.25 * Math.PI) * gain;
        float panR = (float) Math.sin((pan + 1.0) * 0.25 * Math.PI) * gain;
        int i0 = Math.max(0, -startFrame);
        int i1 = Math.min(buf.length, totalFrames - startFrame);
        for (int i = i0; i < i1; i++) {
            float s = buf[i];
            int out = startFrame + i;
            left[out] += s * panL;
            right[out] += s * panR;
        }
    }

    private void mixStereoBuffer(float[] bufL, float[] bufR, int startFrame, float gain) {
        int len = bufL.length;
        if (startFrame >= totalFrames || startFrame + len <= 0) {
            return;
        }
        int i0 = Math.max(0, -startFrame);
        int i1 = Math.min(len, totalFrames - startFrame);
        for (int i = i0; i < i1; i++) {
            int out = startFrame + i;
            left[out] += bufL[i] * gain;
            right[out] += bufR[i] * gain;
        }
    }

    private static float[] tableFor(Wave wave) {
        return switch (wave) {
            case SINE -> SIN_TABLE;
            case WARM_SAW -> WARM_SAW_TABLE;
            case BRIGHT_SAW -> BRIGHT_SAW_TABLE;
            case SOFT_SQUARE -> SOFT_SQUARE_TABLE;
            case TRIANGLE -> TRI_TABLE;
            case PAD -> PAD_TABLE;
            case BELL -> BELL_TABLE;
        };
    }

    private static float softLimit(float x) {
        float abs = Math.abs(x);
        if (abs <= 0.84f) {
            return x;
        }
        // Smooth rational knee saturating asymptotically toward 1.0
        float over = (abs - 0.84f) / 0.16f;
        float limited = 0.84f + 0.16f * (over / (1.0f + over));
        return x < 0.0f ? -limited : limited;
    }

    private static long xorshift(long x) {
        x ^= (x << 13);
        x ^= (x >>> 7);
        x ^= (x << 17);
        return x;
    }

    private static void initWavetables() {
        for (int i = 0; i < TABLE_SIZE; i++) {
            double p = (TWO_PI * i) / TABLE_SIZE;
            SIN_TABLE[i] = (float) Math.sin(p);

            double warmSaw = 0.0;
            for (int h = 1; h <= 14; h++) {
                double roll = Math.cos((h - 1) * Math.PI / 28.0);
                warmSaw += (Math.sin(h * p) / h) * roll;
            }
            WARM_SAW_TABLE[i] = (float) (warmSaw * 0.62);

            double brightSaw = 0.0;
            for (int h = 1; h <= 24; h++) {
                double roll = Math.cos((h - 1) * Math.PI / 48.0);
                brightSaw += (Math.sin(h * p) / h) * roll;
            }
            BRIGHT_SAW_TABLE[i] = (float) (brightSaw * 0.60);

            double sq = 0.0;
            for (int h = 1; h <= 13; h += 2) {
                double roll = Math.cos((h - 1) * Math.PI / 28.0);
                sq += (Math.sin(h * p) / h) * roll;
            }
            SOFT_SQUARE_TABLE[i] = (float) (sq * 0.78);

            TRI_TABLE[i] = (float) (Math.sin(p) - (1.0 / 9.0) * Math.sin(3.0 * p) + (1.0 / 25.0) * Math.sin(5.0 * p));

            PAD_TABLE[i] = (float) (0.58 * Math.sin(p) + 0.24 * Math.sin(2.0 * p)
                + 0.12 * Math.sin(3.0 * p) + 0.06 * Math.sin(4.0 * p));

            BELL_TABLE[i] = (float) (0.62 * Math.sin(p) + 0.24 * Math.sin(2.0 * p + 0.4)
                + 0.14 * Math.sin(3.0 * p) + 0.08 * Math.sin(5.0 * p));
        }
    }

    private static float[] buildKick(double startHz, double endHz, double durationSec, double pitchTau) {
        int frames = (int) (durationSec * SAMPLE_RATE);
        float[] out = new float[frames];
        double phase = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double freq = endHz + (startHz - endHz) * Math.exp(-t / pitchTau);
            phase += TWO_PI * freq / SAMPLE_RATE;
            double env = Math.min(1.0, t / 0.0012) * Math.exp(-t / (durationSec * 0.34));
            double click = Math.sin(TWO_PI * 1900.0 * t) * Math.exp(-t / 0.0025) * 0.24;
            double body = Math.tanh((Math.sin(phase) * 1.35 + click) * env);
            double fade = i > frames - 200 ? (frames - i) / 200.0 : 1.0;
            out[i] = (float) (body * fade);
        }
        return out;
    }

    private static float[] buildSnare() {
        int frames = (int) (0.185 * SAMPLE_RATE);
        float[] out = new float[frames];
        double phase = 0.0;
        long rng = 0x534E4152L;
        double hp = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double bodyFreq = 165.0 + 135.0 * Math.exp(-t / 0.010);
            phase += TWO_PI * bodyFreq / SAMPLE_RATE;
            double body = Math.sin(phase) * Math.exp(-t / 0.028) * 0.65;

            rng = xorshift(rng);
            double n = ((rng >>> 40) * (1.0 / (1L << 23)) - 1.0);
            double wire = n - hp;
            hp += 0.24 * wire;
            double noise = wire * Math.min(1.0, t / 0.001) * Math.exp(-t / 0.048) * 0.72;

            double fade = i > frames - 220 ? (frames - i) / 220.0 : 1.0;
            out[i] = (float) (Math.tanh(body + noise) * fade);
        }
        return out;
    }

    private static float[][] buildStereoClap() {
        int frames = (int) (0.145 * SAMPLE_RATE);
        float[] l = new float[frames];
        float[] r = new float[frames];
        long rngL = 0xC1A91L;
        long rngR = 0xC1A92L;
        double lpL = 0.0, hpL = 0.0;
        double lpR = 0.0, hpR = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double env = (t >= 0.0 ? Math.exp(-t / 0.005) * 0.7 : 0.0)
                + (t >= 0.009 ? Math.exp(-(t - 0.009) / 0.005) * 0.75 : 0.0)
                + (t >= 0.018 ? Math.exp(-(t - 0.018) / 0.032) * 0.90 : 0.0);
            rngL = xorshift(rngL);
            rngR = xorshift(rngR);
            double nL = ((rngL >>> 40) * (1.0 / (1L << 23)) - 1.0);
            double nR = ((rngR >>> 40) * (1.0 / (1L << 23)) - 1.0);
            lpL += 0.44 * (nL - lpL);
            double bpL = lpL - hpL;
            hpL += 0.14 * bpL;
            lpR += 0.44 * (nR - lpR);
            double bpR = lpR - hpR;
            hpR += 0.14 * bpR;
            double fade = i > frames - 200 ? (frames - i) / 200.0 : 1.0;
            l[i] = (float) (Math.tanh(bpL * env * 1.4) * fade);
            r[i] = (float) (Math.tanh(bpR * env * 1.4) * fade);
        }
        return new float[][]{l, r};
    }

    private static float[] buildHiHat(double durationSec, double decayTau, long seed) {
        int frames = (int) (durationSec * SAMPLE_RATE);
        float[] out = new float[frames];
        long rng = seed;
        double hp1 = 0.0;
        double hp2 = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            rng = xorshift(rng);
            double n = ((rng >>> 40) * (1.0 / (1L << 23)) - 1.0);
            double d1 = n - hp1;
            hp1 += 0.58 * d1;
            double d2 = d1 - hp2;
            hp2 += 0.42 * d2;
            double env = Math.min(1.0, t / 0.0008) * Math.exp(-t / decayTau);
            double fade = i > frames - 120 ? (frames - i) / 120.0 : 1.0;
            out[i] = (float) (d2 * env * fade * 0.72);
        }
        return out;
    }

    private static float[][] buildStereoCrash() {
        int frames = (int) (1.15 * SAMPLE_RATE);
        float[] l = new float[frames];
        float[] r = new float[frames];
        long rngL = 0xC8A51L;
        long rngR = 0xC8A52L;
        double hpL = 0.0, hpR = 0.0;
        double[] freqs = {622.0, 912.0, 1345.0, 2110.0, 3290.0};
        double[] p = new double[freqs.length];
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double env = Math.min(1.0, t / 0.004) * Math.exp(-t / 0.32);
            rngL = xorshift(rngL);
            rngR = xorshift(rngR);
            double nL = ((rngL >>> 40) * (1.0 / (1L << 23)) - 1.0);
            double nR = ((rngR >>> 40) * (1.0 / (1L << 23)) - 1.0);
            double wL = nL - hpL;
            hpL += 0.36 * wL;
            double wR = nR - hpR;
            hpR += 0.36 * wR;
            double metal = 0.0;
            for (int k = 0; k < freqs.length; k++) {
                p[k] += TWO_PI * freqs[k] / SAMPLE_RATE;
                metal += Math.sin(p[k]) * 0.08;
            }
            double fade = i > frames - 600 ? (frames - i) / 600.0 : 1.0;
            l[i] = (float) ((wL * 0.52 + metal) * env * fade);
            r[i] = (float) ((wR * 0.52 - metal * 0.8) * env * fade);
        }
        return new float[][]{l, r};
    }

    private static float[] buildTom(double startHz, double endHz, double durationSec) {
        int frames = (int) (durationSec * SAMPLE_RATE);
        float[] out = new float[frames];
        double phase = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double f = endHz + (startHz - endHz) * Math.exp(-t / 0.025);
            phase += TWO_PI * f / SAMPLE_RATE;
            double env = Math.min(1.0, t / 0.0015) * Math.exp(-t / (durationSec * 0.36));
            double fade = i > frames - 150 ? (frames - i) / 150.0 : 1.0;
            out[i] = (float) (Math.sin(phase) * env * fade * 0.85);
        }
        return out;
    }
}
