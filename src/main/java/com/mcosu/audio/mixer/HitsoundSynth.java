package com.mcosu.audio.mixer;

import com.mcosu.audio.api.PcmTrack;
import com.mcosu.audio.api.SoundEffect;

import java.util.EnumMap;

/**
 * Procedural 44.1 kHz stereo PCM synthesizer for crisp, tactile osu! hitsounds and UI effects.
 */
public final class HitsoundSynth {
    public static final int SAMPLE_RATE = PcmTrack.STANDARD_SAMPLE_RATE;
    private static final double TWO_PI = Math.PI * 2.0;

    private HitsoundSynth() {}

    /**
     * Synthesizes all {@link SoundEffect} buffers once for zero-allocation mixing.
     */
    public static EnumMap<SoundEffect, short[]> synthesizeAll() {
        EnumMap<SoundEffect, short[]> map = new EnumMap<>(SoundEffect.class);
        for (SoundEffect effect : SoundEffect.values()) {
            map.put(effect, synthesize(effect));
        }
        return map;
    }

    /**
     * Synthesizes a single 44.1 kHz interleaved stereo 16-bit PCM buffer for the given effect.
     */
    public static short[] synthesize(SoundEffect effect) {
        return switch (effect) {
            case HIT_NORMAL -> synthHitNormal();
            case HIT_WHISTLE -> synthHitWhistle();
            case HIT_FINISH -> synthHitFinish();
            case HIT_CLAP -> synthHitClap();
            case SLIDER_TICK -> synthSliderTick();
            case SLIDER_SLIDE -> synthSliderSlideLoop();
            case COMBO_BREAK -> synthComboBreak();
            case SPINNER_BONUS -> synthSpinnerBonus();
            case FAIL -> synthFail();
            case UI_HOVER -> synthUiHover();
            case UI_CLICK -> synthUiClick();
        };
    }

    /**
     * Crisp woody/soft-drum osu! hit sound: punchy pitch-dropped low-mid body + short transient click.
     */
    private static short[] synthHitNormal() {
        int frames = msToFrames(72.0);
        double[] left = new double[frames];
        double[] right = new double[frames];
        XorShift rng = new XorShift(0x4849544EL);

        double phaseBody = 0.0;
        double phaseWood = 0.0;
        double bpPrev1 = 0.0;
        double bpPrev2 = 0.0;
        double lpPrev = 0.0;

        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double attack = Math.min(1.0, t / 0.0008);

            // Pitch-swept soft drum body (250 Hz -> 110 Hz)
            double bodyFreq = 110.0 + 145.0 * Math.exp(-t / 0.011);
            phaseBody += TWO_PI * bodyFreq / SAMPLE_RATE;
            double bodyEnv = attack * Math.exp(-t / 0.017);
            double body = (Math.sin(phaseBody) * 0.85 + Math.sin(phaseBody * 2.0) * 0.18) * bodyEnv;

            // Woody midrange knock (760 Hz -> 420 Hz)
            double woodFreq = 420.0 + 360.0 * Math.exp(-t / 0.0045);
            phaseWood += TWO_PI * woodFreq / SAMPLE_RATE;
            double woodEnv = attack * Math.exp(-t / 0.0065);
            double wood = Math.sin(phaseWood) * woodEnv * 0.42;

            // Crisp short stick transient (bandpassed noise)
            double n = rng.nextSigned();
            lpPrev += 0.42 * (n - lpPrev);
            double hp = lpPrev - bpPrev1;
            bpPrev1 += 0.18 * (lpPrev - bpPrev1);
            double click = (hp - bpPrev2 * 0.2) * attack * Math.exp(-t / 0.0032) * 0.65;
            bpPrev2 = hp;

            double fadeOut = endFade(i, frames, 120);
            double mono = (body * 0.78 + wood + click) * fadeOut;
            // Subtle tactile stereo width on transient only
            left[i] = mono + click * 0.08 * fadeOut;
            right[i] = mono - click * 0.08 * fadeOut;
        }
        return toStereoPcm(left, right, 0.90);
    }

    /**
     * Bright airy high-pitched harmonic shimmer.
     */
    private static short[] synthHitWhistle() {
        int frames = msToFrames(150.0);
        double[] left = new double[frames];
        double[] right = new double[frames];
        XorShift rng = new XorShift(0x57484953L);

        double p1 = 0.0;
        double p2 = 0.0;
        double p3 = 0.0;
        double hpState = 0.0;

        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double env = Math.min(1.0, t / 0.004) * Math.exp(-t / 0.042);
            double vib = 1.0 + 0.006 * Math.sin(TWO_PI * 18.0 * t);

            p1 += TWO_PI * (2093.0 * vib) / SAMPLE_RATE; // C7
            p2 += TWO_PI * (3136.0 * vib) / SAMPLE_RATE; // G7
            p3 += TWO_PI * (4186.0 * vib) / SAMPLE_RATE; // C8

            double n = rng.nextSigned();
            double air = n - hpState;
            hpState += 0.35 * air;
            double breath = air * Math.min(1.0, t / 0.002) * Math.exp(-t / 0.022) * 0.14;

            double shimmerL = (Math.sin(p1) * 0.55 + Math.sin(p2 + 0.3) * 0.30 + Math.sin(p3) * 0.15) * env;
            double shimmerR = (Math.sin(p1 + 0.15) * 0.55 + Math.sin(p2) * 0.30 + Math.sin(p3 + 0.4) * 0.15) * env;

            double fadeOut = endFade(i, frames, 200);
            left[i] = (shimmerL * 0.65 + breath) * fadeOut;
            right[i] = (shimmerR * 0.65 - breath * 0.7) * fadeOut;
        }
        return toStereoPcm(left, right, 0.72);
    }

    /**
     * Wide cymbal/crash wash with fast musical decay.
     */
    private static short[] synthHitFinish() {
        int frames = msToFrames(280.0);
        double[] left = new double[frames];
        double[] right = new double[frames];
        XorShift rngL = new XorShift(0x46494E4CL);
        XorShift rngR = new XorShift(0x46494E52L);

        double[] metalFreqs = {587.0, 845.0, 1218.0, 1795.0, 2670.0, 3910.0};
        double[] metalPhases = new double[metalFreqs.length];

        double hpL = 0.0;
        double hpR = 0.0;
        double bodyPhase = 0.0;

        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double attack = Math.min(1.0, t / 0.002);
            double washEnv = attack * Math.exp(-t / 0.082);
            double punchEnv = attack * Math.exp(-t / 0.024);

            // Metallic inharmonic cymbal ring
            double metalL = 0.0;
            double metalR = 0.0;
            for (int k = 0; k < metalFreqs.length; k++) {
                metalPhases[k] += TWO_PI * metalFreqs[k] / SAMPLE_RATE;
                double v = Math.sin(metalPhases[k]) * (0.22 / (1.0 + k * 0.35));
                if ((k & 1) == 0) {
                    metalL += v;
                    metalR += v * 0.7;
                } else {
                    metalL += v * 0.7;
                    metalR += v;
                }
            }

            // High-passed stereo noise shimmer
            double rawL = rngL.nextSigned();
            double rawR = rngR.nextSigned();
            double noiseL = rawL - hpL;
            hpL += 0.28 * noiseL;
            double noiseR = rawR - hpR;
            hpR += 0.28 * noiseR;

            // Low-end crash impact thump
            double bodyFreq = 130.0 + 90.0 * Math.exp(-t / 0.014);
            bodyPhase += TWO_PI * bodyFreq / SAMPLE_RATE;
            double thump = Math.sin(bodyPhase) * punchEnv * 0.35;

            double fadeOut = endFade(i, frames, 440);
            left[i] = (thump + (noiseL * 0.58 + metalL * 0.45) * washEnv) * fadeOut;
            right[i] = (thump + (noiseR * 0.58 + metalR * 0.45) * washEnv) * fadeOut;
        }
        return toStereoPcm(left, right, 0.80);
    }

    /**
     * Snappy layered handclap transient (3 micro-bursts + crisp bandpassed tail).
     */
    private static short[] synthHitClap() {
        int frames = msToFrames(105.0);
        double[] left = new double[frames];
        double[] right = new double[frames];
        XorShift rngL = new XorShift(0x434C4150L);
        XorShift rngR = new XorShift(0x434C5032L);

        double lpL = 0.0, hpL = 0.0;
        double lpR = 0.0, hpR = 0.0;

        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;

            // Multi-hand micro-flam envelope
            double env = 0.0;
            env += burstEnv(t, 0.000, 0.0045) * 0.85;
            env += burstEnv(t, 0.0085, 0.0045) * 0.75;
            env += burstEnv(t, 0.0165, 0.0050) * 0.90;
            env += burstEnv(t, 0.0220, 0.0220) * 0.80;

            double nL = rngL.nextSigned();
            double nR = rngR.nextSigned();
            // Bandpass roughly 1.0 kHz - 4.2 kHz
            lpL += 0.46 * (nL - lpL);
            double bpL = lpL - hpL;
            hpL += 0.14 * bpL;

            lpR += 0.46 * (nR - lpR);
            double bpR = lpR - hpR;
            hpR += 0.14 * bpR;

            double fadeOut = endFade(i, frames, 200);
            double common = (bpL + bpR) * 0.5;
            left[i] = (common * 0.72 + bpL * 0.28) * env * fadeOut;
            right[i] = (common * 0.72 + bpR * 0.28) * env * fadeOut;
        }
        return toStereoPcm(left, right, 0.85);
    }

    /**
     * Light tactile tick click for slider ticks.
     */
    private static short[] synthSliderTick() {
        int frames = msToFrames(34.0);
        double[] left = new double[frames];
        double[] right = new double[frames];
        XorShift rng = new XorShift(0x5449434BL);

        double phase = 0.0;
        double lp = 0.0;

        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double attack = Math.min(1.0, t / 0.0005);
            double freq = 720.0 + 780.0 * Math.exp(-t / 0.0038);
            phase += TWO_PI * freq / SAMPLE_RATE;

            double tone = Math.sin(phase) * attack * Math.exp(-t / 0.0062);
            double n = rng.nextSigned();
            lp += 0.38 * (n - lp);
            double click = (n - lp) * attack * Math.exp(-t / 0.0020) * 0.25;

            double fadeOut = endFade(i, frames, 80);
            double s = (tone * 0.72 + click) * fadeOut;
            left[i] = s;
            right[i] = s;
        }
        return toStereoPcm(left, right, 0.68);
    }

    /**
     * Smooth subtle mathematically seamless loopable resonant swoosh for slider slides.
     * Built exclusively from integer-cycle harmonics over the exact loop length so wraparound has zero clicks.
     */
    private static short[] synthSliderSlideLoop() {
        int frames = msToFrames(360.0);
        double[] left = new double[frames];
        double[] right = new double[frames];
        XorShift rng = new XorShift(0x534C4944L);

        // Sum 28 integer-cycle partials inside a warm resonant band (320 Hz - 1650 Hz)
        int numPartials = 28;
        int[] cycles = new int[numPartials];
        double[] amp = new double[numPartials];
        double[] phaseL = new double[numPartials];
        double[] phaseR = new double[numPartials];

        double periodSec = frames / (double) SAMPLE_RATE;
        for (int k = 0; k < numPartials; k++) {
            double targetFreq = 320.0 + k * 48.0;
            cycles[k] = Math.max(1, (int) Math.round(targetFreq * periodSec));
            // Smooth resonant bell centered around 720 Hz
            double norm = (targetFreq - 720.0) / 360.0;
            amp[k] = Math.exp(-0.5 * norm * norm) * (0.65 + 0.35 * Math.abs(rng.nextSigned()));
            phaseL[k] = rng.nextUnit() * TWO_PI;
            phaseR[k] = phaseL[k] + (rng.nextSigned() * 0.85);
        }

        for (int i = 0; i < frames; i++) {
            double u = i / (double) frames; // exact [0, 1) cycle
            // Gentle 1-cycle LFO shimmer per loop
            double lfoL = 0.84 + 0.16 * Math.sin(TWO_PI * u);
            double lfoR = 0.84 + 0.16 * Math.sin(TWO_PI * u + 1.1);

            double sumL = 0.0;
            double sumR = 0.0;
            for (int k = 0; k < numPartials; k++) {
                double arg = TWO_PI * cycles[k] * u;
                sumL += Math.sin(arg + phaseL[k]) * amp[k];
                sumR += Math.sin(arg + phaseR[k]) * amp[k];
            }
            left[i] = sumL * lfoL;
            right[i] = sumR * lfoR;
        }
        return toStereoPcm(left, right, 0.32);
    }

    /**
     * Short downward pitch-drop break tone for combo breaks.
     */
    private static short[] synthComboBreak() {
        int frames = msToFrames(310.0);
        double[] left = new double[frames];
        double[] right = new double[frames];

        double p1 = 0.0;
        double p2 = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double env = Math.min(1.0, t / 0.008) * Math.exp(-t / 0.095);

            double f1 = 155.0 + 365.0 * Math.exp(-t / 0.075);
            double f2 = f1 * 1.1892; // minor third tension
            p1 += TWO_PI * f1 / SAMPLE_RATE;
            p2 += TWO_PI * f2 / SAMPLE_RATE;

            double osc1 = Math.sin(p1) + 0.25 * Math.sin(p1 * 2.0);
            double osc2 = Math.sin(p2) + 0.20 * Math.sin(p2 * 2.0);
            double fadeOut = endFade(i, frames, 400);

            left[i] = (osc1 * 0.65 + osc2 * 0.35) * env * fadeOut;
            right[i] = (osc1 * 0.50 + osc2 * 0.50) * env * fadeOut;
        }
        return toStereoPcm(left, right, 0.78);
    }

    /**
     * Sparkling rising chime for spinner bonus rotations.
     */
    private static short[] synthSpinnerBonus() {
        int frames = msToFrames(175.0);
        double[] left = new double[frames];
        double[] right = new double[frames];

        double[] freqs = {1046.50, 1318.51, 1567.98, 2093.00}; // C6 E6 G6 C7
        double[] starts = {0.000, 0.016, 0.032, 0.048};

        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double sumL = 0.0;
            double sumR = 0.0;
            for (int n = 0; n < freqs.length; n++) {
                double dt = t - starts[n];
                if (dt >= 0.0) {
                    double env = Math.min(1.0, dt / 0.002) * Math.exp(-dt / 0.055);
                    double tone = Math.sin(TWO_PI * freqs[n] * dt) * 0.75
                        + Math.sin(TWO_PI * freqs[n] * 2.0 * dt) * 0.25;
                    double pan = -0.35 + (n / 3.0) * 0.70;
                    sumL += tone * env * (1.0 - pan * 0.35);
                    sumR += tone * env * (1.0 + pan * 0.35);
                }
            }
            double fadeOut = endFade(i, frames, 240);
            left[i] = sumL * fadeOut;
            right[i] = sumR * fadeOut;
        }
        return toStereoPcm(left, right, 0.76);
    }

    /**
     * Dramatic low descending synth tone on gameplay fail.
     */
    private static short[] synthFail() {
        int frames = msToFrames(540.0);
        double[] left = new double[frames];
        double[] right = new double[frames];

        double pMain = 0.0;
        double pDet = 0.0;
        double pSub = 0.0;
        double lpL = 0.0;
        double lpR = 0.0;

        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double env = Math.min(1.0, t / 0.015) * Math.exp(-t / 0.21);

            double f = 58.0 + 180.0 * Math.exp(-t / 0.16);
            pMain += TWO_PI * f / SAMPLE_RATE;
            pDet += TWO_PI * (f * 1.007) / SAMPLE_RATE;
            pSub += TWO_PI * (f * 0.5) / SAMPLE_RATE;

            // Band-limited warm saw approximation + sub
            double saw1 = Math.sin(pMain) + 0.48 * Math.sin(2.0 * pMain) + 0.28 * Math.sin(3.0 * pMain)
                + 0.16 * Math.sin(4.0 * pMain);
            double saw2 = Math.sin(pDet) + 0.48 * Math.sin(2.0 * pDet) + 0.28 * Math.sin(3.0 * pDet)
                + 0.16 * Math.sin(4.0 * pDet);
            double sub = Math.sin(pSub) * 0.65;

            // Closing low-pass filter sweep
            double cutoff = 0.03 + 0.22 * Math.exp(-t / 0.18);
            double rawL = (saw1 * 0.55 + sub) * env;
            double rawR = (saw2 * 0.55 + sub) * env;
            lpL += cutoff * (rawL - lpL);
            lpR += cutoff * (rawR - lpR);

            double fadeOut = endFade(i, frames, 600);
            left[i] = lpL * fadeOut;
            right[i] = lpR * fadeOut;
        }
        return toStereoPcm(left, right, 0.85);
    }

    /**
     * Crisp subtle UI hover tick.
     */
    private static short[] synthUiHover() {
        int frames = msToFrames(26.0);
        double[] left = new double[frames];
        double[] right = new double[frames];

        double phase = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double env = Math.min(1.0, t / 0.001) * Math.exp(-t / 0.0055);
            double freq = 1350.0 + 550.0 * Math.exp(-t / 0.003);
            phase += TWO_PI * freq / SAMPLE_RATE;
            double s = (Math.sin(phase) * 0.8 + Math.sin(phase * 2.0) * 0.2) * env * endFade(i, frames, 60);
            left[i] = s;
            right[i] = s;
        }
        return toStereoPcm(left, right, 0.42);
    }

    /**
     * Crisp subtle UI click pop.
     */
    private static short[] synthUiClick() {
        int frames = msToFrames(52.0);
        double[] left = new double[frames];
        double[] right = new double[frames];

        double p1 = 0.0;
        double p2 = 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) SAMPLE_RATE;
            double env1 = Math.min(1.0, t / 0.0008) * Math.exp(-t / 0.010);
            double env2 = Math.min(1.0, t / 0.002) * Math.exp(-t / 0.016);

            double f1 = 780.0 + 620.0 * (1.0 - Math.exp(-t / 0.004));
            p1 += TWO_PI * f1 / SAMPLE_RATE;
            p2 += TWO_PI * 1960.0 / SAMPLE_RATE;

            double s = (Math.sin(p1) * env1 * 0.72 + Math.sin(p2) * env2 * 0.28) * endFade(i, frames, 100);
            left[i] = s;
            right[i] = s;
        }
        return toStereoPcm(left, right, 0.62);
    }

    private static double burstEnv(double t, double startSec, double decaySec) {
        double dt = t - startSec;
        if (dt < 0.0) {
            return 0.0;
        }
        double attack = Math.min(1.0, dt / 0.0006);
        return attack * Math.exp(-dt / decaySec);
    }

    private static double endFade(int index, int totalFrames, int fadeFrames) {
        int remaining = totalFrames - 1 - index;
        if (remaining >= fadeFrames) {
            return 1.0;
        }
        return Math.max(0.0, remaining / (double) Math.max(1, fadeFrames));
    }

    private static int msToFrames(double ms) {
        return Math.max(1, (int) Math.round((ms / 1000.0) * SAMPLE_RATE));
    }

    private static short[] toStereoPcm(double[] left, double[] right, double targetPeak) {
        int frames = left.length;
        double maxAbs = 1e-9;
        for (int i = 0; i < frames; i++) {
            double a = Math.max(Math.abs(left[i]), Math.abs(right[i]));
            if (a > maxAbs) {
                maxAbs = a;
            }
        }
        double scale = targetPeak / maxAbs;
        short[] out = new short[frames * 2];
        for (int i = 0; i < frames; i++) {
            double l = Math.tanh(left[i] * scale);
            double r = Math.tanh(right[i] * scale);
            out[i * 2] = (short) Math.clamp(Math.round(l * 32767.0), Short.MIN_VALUE, Short.MAX_VALUE);
            out[i * 2 + 1] = (short) Math.clamp(Math.round(r * 32767.0), Short.MIN_VALUE, Short.MAX_VALUE);
        }
        return out;
    }

    private static final class XorShift {
        private long state;

        XorShift(long seed) {
            this.state = seed == 0L ? 0x9E3779B97F4A7C15L : seed;
        }

        long nextLong() {
            long x = state;
            x ^= (x << 13);
            x ^= (x >>> 7);
            x ^= (x << 17);
            state = x;
            return x;
        }

        double nextUnit() {
            return ((nextLong() >>> 11) * (1.0 / (1L << 53)));
        }

        double nextSigned() {
            return nextUnit() * 2.0 - 1.0;
        }
    }
}
