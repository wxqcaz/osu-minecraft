package com.mcosu.audio.decode;

import com.mcosu.audio.api.AudioDecoder;
import com.mcosu.audio.api.PcmTrack;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;

/**
 * Decodes PCM WAV streams (mono/stereo/multi-channel, 8/16/24/32-bit int or float, any sample rate,
 * including 0-frame silent osu! skin WAV overrides) into normalized 44.1 kHz 16-bit interleaved stereo
 * {@link PcmTrack}s.
 */
public final class WavAudioDecoder implements AudioDecoder {
    static final int MIN_SAMPLE_RATE = 4000;
    static final int MAX_SAMPLE_RATE = 384000;
    // Cap normalized output at 25 minutes of 44.1 kHz stereo to prevent integer overflow / OOM on corrupt headers
    static final int MAX_NORMALIZED_FRAMES = 25 * 60 * PcmTrack.STANDARD_SAMPLE_RATE;

    @Override
    public boolean supports(String filename) {
        if (filename == null) {
            return false;
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        return lower.endsWith(".wav") || lower.endsWith(".wave");
    }

    @Override
    public PcmTrack decode(InputStream in, String filename) throws IOException {
        byte[] rawFileBytes = in.readAllBytes();
        if (rawFileBytes.length == 0) {
            throw new IOException("Empty WAV audio stream: " + filename);
        }

        try (AudioInputStream rawStream = AudioSystem.getAudioInputStream(new ByteArrayInputStream(rawFileBytes))) {
            AudioFormat fmt = rawStream.getFormat();
            if (fmt == null) {
                throw new IOException("Missing WAV audio format header: " + filename);
            }
            AudioFormat.Encoding enc = fmt.getEncoding();

            // Directly unpack PCM_SIGNED / PCM_UNSIGNED / PCM_FLOAT (including 8/16/24/32-bit)
            if (enc.equals(AudioFormat.Encoding.PCM_SIGNED)
                || enc.equals(AudioFormat.Encoding.PCM_UNSIGNED)
                || enc.equals(AudioFormat.Encoding.PCM_FLOAT)) {
                byte[] pcmBytes = rawStream.readAllBytes();
                if (pcmBytes.length == 0) {
                    // Valid 44-byte silent WAV (widely used in osu! skins to mute default sounds)
                    return PcmTrack.silence(0, PcmTrack.STANDARD_SAMPLE_RATE);
                }
                short[] samples = unpackPcmToShorts(pcmBytes, fmt);
                int channels = sanitizeChannels(fmt.getChannels());
                int sampleRate = sanitizeSampleRate(fmt.getSampleRate());
                return normalizeToStandardStereo(samples, samples.length, channels, sampleRate);
            }

            // Fallback conversion (e.g., ALAW/ULAW WAV) via AudioSystem
            int channels = sanitizeChannels(fmt.getChannels());
            float rate = sanitizeSampleRate(fmt.getSampleRate());
            AudioFormat pcm16 = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                rate,
                16,
                channels,
                channels * 2,
                rate,
                false
            );
            try (AudioInputStream converted = AudioSystem.getAudioInputStream(pcm16, rawStream)) {
                byte[] pcmBytes = converted.readAllBytes();
                if (pcmBytes.length == 0) {
                    return PcmTrack.silence(0, PcmTrack.STANDARD_SAMPLE_RATE);
                }
                short[] samples = unpackPcmToShorts(pcmBytes, pcm16);
                return normalizeToStandardStereo(samples, samples.length, channels, Math.round(rate));
            }
        } catch (UnsupportedAudioFileException | IllegalArgumentException | ArrayIndexOutOfBoundsException
                 | NegativeArraySizeException e) {
            throw new IOException("Unsupported or malformed WAV audio format: " + filename, e);
        }
    }

    private static int sanitizeChannels(int rawChannels) throws IOException {
        if (rawChannels < 1 || rawChannels > 16) {
            throw new IOException("Unsupported WAV channel count: " + rawChannels);
        }
        return rawChannels;
    }

    private static int sanitizeSampleRate(float rawRate) {
        if (!Float.isFinite(rawRate) || rawRate <= 0.0f) {
            return PcmTrack.STANDARD_SAMPLE_RATE;
        }
        return Math.clamp(Math.round(rawRate), MIN_SAMPLE_RATE, MAX_SAMPLE_RATE);
    }

    private static short[] unpackPcmToShorts(byte[] bytes, AudioFormat fmt) throws IOException {
        int bits = fmt.getSampleSizeInBits();
        int bytesPerSample = bits / 8;
        if (bytesPerSample <= 0) {
            throw new IOException("Unsupported WAV sample bit depth: " + bits);
        }
        int sampleCount = bytes.length / bytesPerSample;
        short[] out = new short[sampleCount];
        boolean bigEndian = fmt.isBigEndian();
        AudioFormat.Encoding enc = fmt.getEncoding();

        if (enc.equals(AudioFormat.Encoding.PCM_FLOAT)) {
            if (bits == 32) {
                for (int i = 0; i < sampleCount; i++) {
                    int off = i * 4;
                    int raw = readInt32(bytes, off, bigEndian);
                    float f = Float.intBitsToFloat(raw);
                    out[i] = floatToShort(f);
                }
                return out;
            }
            if (bits == 64) {
                for (int i = 0; i < sampleCount; i++) {
                    int off = i * 8;
                    long raw = readInt64(bytes, off, bigEndian);
                    double d = Double.longBitsToDouble(raw);
                    out[i] = floatToShort((float) d);
                }
                return out;
            }
            throw new IOException("Unsupported PCM_FLOAT bit depth: " + bits);
        }

        boolean unsigned = enc.equals(AudioFormat.Encoding.PCM_UNSIGNED);
        switch (bits) {
            case 8 -> {
                for (int i = 0; i < sampleCount; i++) {
                    int v = unsigned ? ((bytes[i] & 0xFF) - 128) : bytes[i];
                    out[i] = (short) (v << 8);
                }
            }
            case 16 -> {
                for (int i = 0; i < sampleCount; i++) {
                    int off = i * 2;
                    int v = bigEndian
                        ? ((bytes[off] << 8) | (bytes[off + 1] & 0xFF))
                        : ((bytes[off + 1] << 8) | (bytes[off] & 0xFF));
                    if (unsigned) {
                        v = (v & 0xFFFF) - 32768;
                    }
                    out[i] = (short) v;
                }
            }
            case 24 -> {
                for (int i = 0; i < sampleCount; i++) {
                    int off = i * 3;
                    int b0 = bytes[off] & 0xFF;
                    int b1 = bytes[off + 1] & 0xFF;
                    int b2 = bytes[off + 2] & 0xFF;
                    int v = bigEndian ? ((b0 << 16) | (b1 << 8) | b2) : ((b2 << 16) | (b1 << 8) | b0);
                    if (unsigned) {
                        v -= 0x800000;
                    } else if ((v & 0x800000) != 0) {
                        v |= 0xFF000000;
                    }
                    out[i] = (short) (v >> 8);
                }
            }
            case 32 -> {
                for (int i = 0; i < sampleCount; i++) {
                    int off = i * 4;
                    int v = readInt32(bytes, off, bigEndian);
                    if (unsigned) {
                        long uv = (v & 0xFFFFFFFFL) - 0x80000000L;
                        out[i] = (short) (uv >> 16);
                    } else {
                        out[i] = (short) (v >> 16);
                    }
                }
            }
            default -> throw new IOException("Unsupported WAV PCM bit depth: " + bits);
        }
        return out;
    }

    private static int readInt32(byte[] b, int off, boolean bigEndian) {
        if (bigEndian) {
            return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
        }
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    private static long readInt64(byte[] b, int off, boolean bigEndian) {
        long res = 0L;
        if (bigEndian) {
            for (int k = 0; k < 8; k++) {
                res = (res << 8) | (b[off + k] & 0xFFL);
            }
        } else {
            for (int k = 7; k >= 0; k--) {
                res = (res << 8) | (b[off + k] & 0xFFL);
            }
        }
        return res;
    }

    private static short floatToShort(float f) {
        if (!Float.isFinite(f)) {
            return 0;
        }
        float clamped = Math.clamp(f, -1.0f, 1.0f);
        return (short) Math.clamp(Math.round(clamped * 32767.0f), Short.MIN_VALUE, Short.MAX_VALUE);
    }

    /**
     * Converts interleaved 16-bit PCM of arbitrary channel count & sample rate into
     * 44.1 kHz interleaved stereo {@link PcmTrack}. Shared across WAV, MP3, and OGG decoders.
     */
    static PcmTrack normalizeToStandardStereo(short[] samples, int sampleCount, int channels, int sampleRate) {
        if (samples == null || sampleCount <= 0) {
            return PcmTrack.silence(0, PcmTrack.STANDARD_SAMPLE_RATE);
        }
        int ch = Math.clamp(channels, 1, 16);
        int sr = sampleRate > 0 ? Math.clamp(sampleRate, MIN_SAMPLE_RATE, MAX_SAMPLE_RATE) : PcmTrack.STANDARD_SAMPLE_RATE;
        int safeCount = Math.min(samples.length, sampleCount);
        int srcFrames = Math.min(safeCount / ch, MAX_NORMALIZED_FRAMES);
        if (srcFrames <= 0) {
            return PcmTrack.silence(0, PcmTrack.STANDARD_SAMPLE_RATE);
        }

        // Fast path: already 44.1 kHz stereo
        if (ch == 2 && sr == PcmTrack.STANDARD_SAMPLE_RATE) {
            int exactLen = srcFrames * 2;
            short[] exact = (samples.length == exactLen) ? samples : Arrays.copyOf(samples, exactLen);
            return new PcmTrack(exact, PcmTrack.STANDARD_SAMPLE_RATE);
        }

        // Step 1: Convert to stereo interleaved at source sample rate
        short[] stereoSrc;
        if (ch == 2) {
            stereoSrc = samples;
        } else if (ch == 1) {
            stereoSrc = new short[srcFrames * 2];
            for (int i = 0; i < srcFrames; i++) {
                short s = samples[i];
                stereoSrc[i * 2] = s;
                stereoSrc[i * 2 + 1] = s;
            }
        } else {
            // Downmix multi-channel (take front L/R channels safely)
            stereoSrc = new short[srcFrames * 2];
            for (int i = 0; i < srcFrames; i++) {
                int base = i * ch;
                stereoSrc[i * 2] = samples[base];
                stereoSrc[i * 2 + 1] = (base + 1 < safeCount) ? samples[base + 1] : samples[base];
            }
        }

        if (sr == PcmTrack.STANDARD_SAMPLE_RATE) {
            int exactLen = srcFrames * 2;
            short[] exact = (stereoSrc.length == exactLen) ? stereoSrc : Arrays.copyOf(stereoSrc, exactLen);
            return new PcmTrack(exact, PcmTrack.STANDARD_SAMPLE_RATE);
        }

        // Step 2: Overflow-safe linear interpolation resample to 44.1 kHz
        int targetSr = PcmTrack.STANDARD_SAMPLE_RATE;
        long rawDstFrames = Math.round(((double) srcFrames * targetSr) / sr);
        int dstFrames = (int) Math.clamp(rawDstFrames, 1L, MAX_NORMALIZED_FRAMES);
        short[] resampled = new short[dstFrames * 2];
        double ratio = sr / (double) targetSr;

        for (int i = 0; i < dstFrames; i++) {
            double srcPos = i * ratio;
            int i0 = (int) srcPos;
            if (i0 >= srcFrames - 1) {
                int last = (srcFrames - 1) * 2;
                resampled[i * 2] = stereoSrc[last];
                resampled[i * 2 + 1] = stereoSrc[last + 1];
            } else {
                double frac = srcPos - i0;
                int off0 = i0 * 2;
                int off1 = off0 + 2;
                double l = stereoSrc[off0] + (stereoSrc[off1] - stereoSrc[off0]) * frac;
                double r = stereoSrc[off0 + 1] + (stereoSrc[off1 + 1] - stereoSrc[off0 + 1]) * frac;
                resampled[i * 2] = (short) Math.clamp(Math.round(l), Short.MIN_VALUE, Short.MAX_VALUE);
                resampled[i * 2 + 1] = (short) Math.clamp(Math.round(r), Short.MIN_VALUE, Short.MAX_VALUE);
            }
        }

        return new PcmTrack(resampled, targetSr);
    }
}
