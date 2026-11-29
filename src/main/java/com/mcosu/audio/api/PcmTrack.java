package com.mcosu.audio.api;

/**
 * Decoded or synthesized 16-bit signed interleaved stereo PCM audio track.
 */
public record PcmTrack(short[] interleavedStereo, int sampleRate) {
    public static final int STANDARD_SAMPLE_RATE = 44100;

    public PcmTrack {
        if (interleavedStereo == null) {
            interleavedStereo = new short[0];
        }
        if (sampleRate <= 0) {
            sampleRate = STANDARD_SAMPLE_RATE;
        }
    }

    public int frameCount() {
        return interleavedStereo.length / 2;
    }

    public double durationMs() {
        return (frameCount() * 1000.0) / sampleRate;
    }

    public boolean isEmpty() {
        return interleavedStereo.length < 2;
    }

    public static PcmTrack silence(double durationMs, int sampleRate) {
        int sr = sampleRate > 0 ? sampleRate : STANDARD_SAMPLE_RATE;
        int frames = Math.max(0, (int) Math.round((durationMs / 1000.0) * sr));
        return new PcmTrack(new short[frames * 2], sr);
    }
}
