package com.mcosu.audio.mixer;

import com.mcosu.audio.api.OsuAudioEngine;
import com.mcosu.audio.api.PcmTrack;
import com.mcosu.audio.api.SoundEffect;
import com.mcosu.core.model.HitSoundMask;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * Low-latency real-time 44.1 kHz stereo PCM audio mixer backed by a single {@link SourceDataLine}
 * on a {@link Thread#MAX_PRIORITY} daemon thread, with automatic headless silent-clock fallback
 * and lock-free custom skin hitsound swapping.
 */
public final class PcmMixerAudioEngine implements OsuAudioEngine {
    public static final int OUTPUT_SAMPLE_RATE = PcmTrack.STANDARD_SAMPLE_RATE;
    private static final int CHANNELS = 2;
    private static final int BYTES_PER_FRAME = CHANNELS * 2; // 16-bit stereo
    private static final int CHUNK_FRAMES = 256;             // ~5.8 ms mix quantum
    private static final int LINE_BUFFER_FRAMES = 1024;      // ~23.2 ms hardware buffer
    private static final int MAX_VOICES = 32;
    private static final float INV_32768 = 1.0f / 32768.0f;
    private static final short[] EMPTY_PCM = new short[0];

    private static final AudioFormat OUTPUT_FORMAT = new AudioFormat(
        OUTPUT_SAMPLE_RATE,
        16,
        CHANNELS,
        true,
        false
    );

    private final short[][] defaultEffectBuffers;
    private volatile short[][] activeEffectBuffers;
    private final Voice[] voices = new Voice[MAX_VOICES];
    private final Object stateLock = new Object();
    private final Object voiceLock = new Object();

    private final SourceDataLine line;
    private final Thread mixerThread;
    private final boolean headlessFallback;

    // Volume controls
    private volatile float masterVolume = 0.8f;
    private volatile float musicVolume = 0.7f;
    private volatile float effectsVolume = 0.85f;

    // Slider slide loop state
    private volatile boolean sliderSlideActive = false;
    private volatile float sliderSlideTargetVolume = 0.0f;
    private float sliderSlideCurrentGain = 0.0f;
    private int sliderSlideCursor = 0;

    // Music transport state (guarded by stateLock)
    private PcmTrack currentTrack = PcmTrack.silence(0, OUTPUT_SAMPLE_RATE);
    private boolean playing = false;
    private boolean paused = false;
    private double playbackRate = 1.0;
    private double trackFramePos = 0.0;
    private double playAnchorMs = 0.0;
    private long playAnchorNanos = 0L;
    private double pausedPosMs = 0.0;

    // Hardware synchronization snapshot (guarded by stateLock)
    private long totalOutputFramesWritten = 0L;
    private long lastChunkEndOutputFrame = 0L;
    private double lastChunkEndSongMs = 0.0;
    private long lastChunkWriteNanos = 0L;
    private long playStartOutputFrame = 0L;

    // Voice allocation sequence
    private long nextVoiceSeq = 1L;
    private volatile boolean closed = false;

    public PcmMixerAudioEngine() {
        EnumMap<SoundEffect, short[]> synthesized = HitsoundSynth.synthesizeAll();
        SoundEffect[] allEffects = SoundEffect.values();
        this.defaultEffectBuffers = new short[allEffects.length][];
        for (SoundEffect effect : allEffects) {
            short[] buf = synthesized.get(effect);
            this.defaultEffectBuffers[effect.ordinal()] = buf != null ? buf : EMPTY_PCM;
        }
        this.activeEffectBuffers = this.defaultEffectBuffers;

        for (int i = 0; i < MAX_VOICES; i++) {
            voices[i] = new Voice();
        }

        SourceDataLine openedLine = tryOpenLine();
        this.line = openedLine;
        this.headlessFallback = (openedLine == null);

        if (!headlessFallback) {
            Thread thread = new Thread(this::mixerLoop, "McOsu-AudioMixer");
            thread.setDaemon(true);
            thread.setPriority(Thread.MAX_PRIORITY);
            this.mixerThread = thread;
            thread.start();
        } else {
            this.mixerThread = null;
        }
    }

    private static SourceDataLine tryOpenLine() {
        try {
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, OUTPUT_FORMAT);
            if (!AudioSystem.isLineSupported(info)) {
                return null;
            }
            SourceDataLine sdl = (SourceDataLine) AudioSystem.getLine(info);
            sdl.open(OUTPUT_FORMAT, LINE_BUFFER_FRAMES * BYTES_PER_FRAME);
            sdl.start();
            return sdl;
        } catch (LineUnavailableException | IllegalArgumentException | SecurityException | IllegalStateException e) {
            return null;
        }
    }

    public boolean isHeadlessFallback() {
        return headlessFallback;
    }

    /**
     * Returns the currently active 44.1 kHz stereo PCM buffer for a sound effect (primarily for testing).
     */
    public short[] getActiveEffectBuffer(SoundEffect effect) {
        if (effect == null) {
            return EMPTY_PCM;
        }
        short[][] table = activeEffectBuffers;
        short[] buf = table[effect.ordinal()];
        return buf != null ? buf : EMPTY_PCM;
    }

    @Override
    public void setCustomEffects(Map<SoundEffect, PcmTrack> customEffects) {
        if (customEffects == null || customEffects.isEmpty()) {
            resetDefaultEffects();
            return;
        }
        short[][] next = Arrays.copyOf(defaultEffectBuffers, defaultEffectBuffers.length);
        for (Map.Entry<SoundEffect, PcmTrack> entry : customEffects.entrySet()) {
            SoundEffect effect = entry.getKey();
            PcmTrack track = entry.getValue();
            if (effect == null || track == null) {
                continue;
            }
            if (track.isEmpty()) {
                // Explicit empty/silent override (real osu! skins use blank .wav files to mute effects)
                next[effect.ordinal()] = EMPTY_PCM;
            } else {
                next[effect.ordinal()] = toOutputRateStereo(track);
            }
        }
        this.activeEffectBuffers = next;
    }

    @Override
    public void resetDefaultEffects() {
        this.activeEffectBuffers = this.defaultEffectBuffers;
    }

    @Override
    public void loadTrack(PcmTrack track) {
        PcmTrack safeTrack = track == null ? PcmTrack.silence(0, OUTPUT_SAMPLE_RATE) : track;
        synchronized (stateLock) {
            this.currentTrack = safeTrack;
            this.playing = false;
            this.paused = false;
            this.trackFramePos = 0.0;
            this.playAnchorMs = 0.0;
            this.pausedPosMs = 0.0;
            this.lastChunkEndSongMs = 0.0;
        }
    }

    @Override
    public void play(double startMs, double playbackRate) {
        if (closed) {
            return;
        }
        double safeRate = sanitizeRate(playbackRate);
        double safeStart = Double.isFinite(startMs) ? Math.max(0.0, startMs) : 0.0;
        synchronized (stateLock) {
            if (currentTrack == null || currentTrack.isEmpty()) {
                this.playing = false;
                this.paused = false;
                this.playbackRate = safeRate;
                this.trackFramePos = 0.0;
                this.playAnchorMs = 0.0;
                this.pausedPosMs = 0.0;
                this.lastChunkEndSongMs = 0.0;
                return;
            }
            double durationMs = currentTrack.durationMs();
            if (durationMs > 0.0 && safeStart >= durationMs) {
                this.playing = false;
                this.paused = false;
                this.playbackRate = safeRate;
                this.trackFramePos = currentTrack.frameCount();
                this.playAnchorMs = durationMs;
                this.pausedPosMs = durationMs;
                this.lastChunkEndSongMs = durationMs;
                return;
            }
            int sr = currentTrack.sampleRate();
            this.playbackRate = safeRate;
            this.trackFramePos = (safeStart / 1000.0) * sr;
            this.playAnchorMs = safeStart;
            this.playAnchorNanos = System.nanoTime();
            this.pausedPosMs = safeStart;
            this.lastChunkEndSongMs = safeStart;
            this.lastChunkEndOutputFrame = totalOutputFramesWritten;
            this.lastChunkWriteNanos = this.playAnchorNanos;
            this.playStartOutputFrame = totalOutputFramesWritten;
            this.paused = false;
            this.playing = true;
        }
    }

    @Override
    public void pause() {
        synchronized (stateLock) {
            if (!playing) {
                return;
            }
            double pos = computeCurrentPosMsLocked();
            this.pausedPosMs = pos;
            this.trackFramePos = (pos / 1000.0) * currentTrack.sampleRate();
            this.playing = false;
            this.paused = true;
        }
    }

    @Override
    public void resume() {
        if (closed) {
            return;
        }
        synchronized (stateLock) {
            if (!paused || currentTrack == null || currentTrack.isEmpty()) {
                return;
            }
            double durationMs = currentTrack.durationMs();
            double safePos = Double.isFinite(pausedPosMs) ? Math.max(0.0, pausedPosMs) : 0.0;
            if (durationMs > 0.0 && safePos >= durationMs) {
                this.paused = false;
                this.playing = false;
                return;
            }
            this.trackFramePos = (safePos / 1000.0) * currentTrack.sampleRate();
            this.playAnchorMs = safePos;
            this.playAnchorNanos = System.nanoTime();
            this.lastChunkEndSongMs = safePos;
            this.lastChunkEndOutputFrame = totalOutputFramesWritten;
            this.lastChunkWriteNanos = this.playAnchorNanos;
            this.playStartOutputFrame = totalOutputFramesWritten;
            this.paused = false;
            this.playing = true;
        }
    }

    @Override
    public void stop() {
        synchronized (stateLock) {
            this.playing = false;
            this.paused = false;
            this.trackFramePos = 0.0;
            this.playAnchorMs = 0.0;
            this.pausedPosMs = 0.0;
            this.lastChunkEndSongMs = 0.0;
        }
        this.sliderSlideActive = false;
        this.sliderSlideTargetVolume = 0.0f;
    }

    @Override
    public void seekMs(double ms) {
        double targetMs = Double.isFinite(ms) ? Math.max(0.0, ms) : 0.0;
        synchronized (stateLock) {
            if (currentTrack == null || currentTrack.isEmpty()) {
                this.trackFramePos = 0.0;
                this.playAnchorMs = 0.0;
                this.pausedPosMs = 0.0;
                this.lastChunkEndSongMs = 0.0;
                this.playing = false;
                return;
            }
            double durationMs = currentTrack.durationMs();
            if (durationMs > 0.0 && targetMs > durationMs) {
                targetMs = durationMs;
            }
            this.trackFramePos = (targetMs / 1000.0) * currentTrack.sampleRate();
            this.playAnchorMs = targetMs;
            this.playAnchorNanos = System.nanoTime();
            this.pausedPosMs = targetMs;
            this.lastChunkEndSongMs = targetMs;
            this.lastChunkEndOutputFrame = totalOutputFramesWritten;
            this.lastChunkWriteNanos = this.playAnchorNanos;
            this.playStartOutputFrame = totalOutputFramesWritten;
            if (durationMs > 0.0 && targetMs >= durationMs) {
                this.playing = false;
            }
        }
    }

    @Override
    public void setVolumes(float master, float music, float effects) {
        this.masterVolume = clamp01(master);
        this.musicVolume = clamp01(music);
        this.effectsVolume = clamp01(effects);
    }

    @Override
    public OptionalDouble getPlaybackPositionMs() {
        if (closed) {
            return OptionalDouble.empty();
        }
        synchronized (stateLock) {
            if (!playing) {
                return OptionalDouble.empty();
            }
            double pos = computeCurrentPosMsLocked();
            if (!playing) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(pos);
        }
    }

    @Override
    public boolean isPlaying() {
        if (closed) {
            return false;
        }
        synchronized (stateLock) {
            if (!playing) {
                return false;
            }
            if (headlessFallback) {
                computeCurrentPosMsLocked();
            }
            return playing;
        }
    }

    @Override
    public void playEffect(SoundEffect effect, float volume) {
        if (closed || effect == null) {
            return;
        }
        float clampedVol = clamp01(volume);
        if (clampedVol <= 0.0001f) {
            return;
        }
        if (effect == SoundEffect.SLIDER_SLIDE) {
            setSliderSlideActive(true, clampedVol);
            return;
        }
        short[][] table = this.activeEffectBuffers;
        short[] buf = table[effect.ordinal()];
        if (buf == null || buf.length < 2) {
            return;
        }
        synchronized (voiceLock) {
            Voice slot = null;
            Voice oldest = voices[0];
            for (Voice v : voices) {
                if (!v.active) {
                    slot = v;
                    break;
                }
                if (v.startSeq < oldest.startSeq) {
                    oldest = v;
                }
            }
            if (slot == null) {
                slot = oldest;
            }
            slot.buffer = buf;
            slot.framePos = 0;
            slot.volume = clampedVol;
            slot.startSeq = nextVoiceSeq++;
            slot.active = true;
        }
    }

    @Override
    public void playHitSounds(int hitSoundMask, float volume) {
        if (closed) {
            return;
        }
        float v = clamp01(volume);
        if (v <= 0.0001f) {
            return;
        }
        // Standard osu! always keeps tactile normal punch underneath layered additions
        if (HitSoundMask.hasNormal(hitSoundMask)) {
            playEffect(SoundEffect.HIT_NORMAL, v);
        } else {
            playEffect(SoundEffect.HIT_NORMAL, v * 0.72f);
        }
        if (HitSoundMask.hasWhistle(hitSoundMask)) {
            playEffect(SoundEffect.HIT_WHISTLE, v * 0.85f);
        }
        if (HitSoundMask.hasFinish(hitSoundMask)) {
            playEffect(SoundEffect.HIT_FINISH, v * 0.90f);
        }
        if (HitSoundMask.hasClap(hitSoundMask)) {
            playEffect(SoundEffect.HIT_CLAP, v * 0.90f);
        }
    }

    @Override
    public void setSliderSlideActive(boolean active, float volume) {
        if (closed) {
            return;
        }
        this.sliderSlideActive = active;
        this.sliderSlideTargetVolume = active ? clamp01(volume) : 0.0f;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        stop();

        if (line != null) {
            try {
                line.stop();
                line.flush();
                line.close();
            } catch (Exception ignored) {
                // Best-effort cleanup on shutdown
            }
        }
        if (mixerThread != null && mixerThread != Thread.currentThread()) {
            mixerThread.interrupt();
            try {
                mixerThread.join(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private double computeCurrentPosMsLocked() {
        if (currentTrack == null || currentTrack.isEmpty()) {
            playing = false;
            return 0.0;
        }
        if (headlessFallback || line == null) {
            double elapsedMs = ((System.nanoTime() - playAnchorNanos) / 1_000_000.0) * playbackRate;
            double posMs = playAnchorMs + Math.max(0.0, elapsedMs);
            double durationMs = currentTrack.durationMs();
            if (durationMs > 0.0 && posMs >= durationMs) {
                playing = false;
                return durationMs;
            }
            return posMs;
        }

        long hwFrame = line.getLongFramePosition();
        long writtenFrames = lastChunkEndOutputFrame;
        double durationMs = currentTrack.durationMs();

        // Guard against drivers where hardware frame counter stays at 0 before first buffer drains
        if (hwFrame == 0L && writtenFrames > LINE_BUFFER_FRAMES * 4L) {
            double fallbackElapsed = ((System.nanoTime() - lastChunkWriteNanos) / 1_000_000.0) * playbackRate;
            double est = lastChunkEndSongMs - (LINE_BUFFER_FRAMES * 1000.0 / OUTPUT_SAMPLE_RATE) * playbackRate + fallbackElapsed;
            return clampTrackPos(est, playAnchorMs, durationMs);
        }

        long bufferedOutputFrames = Math.clamp(writtenFrames - hwFrame, 0L, LINE_BUFFER_FRAMES * 2L);
        double bufferedLatencyMs = (bufferedOutputFrames * 1000.0 / OUTPUT_SAMPLE_RATE) * playbackRate;
        double audibleMs = lastChunkEndSongMs - bufferedLatencyMs;

        // While initial samples from play()/seekMs() are still traversing the output buffer, clamp at anchor
        if (writtenFrames - playStartOutputFrame < bufferedOutputFrames) {
            audibleMs = Math.max(playAnchorMs, audibleMs);
        }

        return clampTrackPos(audibleMs, playAnchorMs, durationMs);
    }

    private static double clampTrackPos(double posMs, double minAnchorMs, double durationMs) {
        double clamped = Math.max(0.0, Math.max(minAnchorMs, posMs));
        if (durationMs > 0.0 && clamped > durationMs) {
            clamped = durationMs;
        }
        return clamped;
    }

    private void mixerLoop() {
        final float[] mixL = new float[CHUNK_FRAMES];
        final float[] mixR = new float[CHUNK_FRAMES];
        final byte[] outBytes = new byte[CHUNK_FRAMES * BYTES_PER_FRAME];
        final float slideRampStep = 1.0f / (OUTPUT_SAMPLE_RATE * 0.010f); // 10 ms smooth ramp
        final int slideEffectOrdinal = SoundEffect.SLIDER_SLIDE.ordinal();

        while (!closed && !Thread.currentThread().isInterrupted()) {
            try {
                for (int i = 0; i < CHUNK_FRAMES; i++) {
                    mixL[i] = 0.0f;
                    mixR[i] = 0.0f;
                }

                float master = masterVolume;
                float musicGain = musicVolume;
                float fxGain = effectsVolume;

                // 1. Mix music track with fractional playback-rate linear interpolation
                synchronized (stateLock) {
                    if (playing && currentTrack != null && !currentTrack.isEmpty()) {
                        short[] pcm = currentTrack.interleavedStereo();
                        int trackFrames = pcm.length / 2;
                        int trackSr = currentTrack.sampleRate();
                        double step = playbackRate * (trackSr / (double) OUTPUT_SAMPLE_RATE);
                        double pos = trackFramePos;

                        for (int i = 0; i < CHUNK_FRAMES; i++) {
                            int i0 = (int) Math.floor(pos);
                            if (i0 >= trackFrames) {
                                playing = false;
                                pos = trackFrames;
                                break;
                            }
                            if (i0 >= 0) {
                                int i1 = Math.min(i0 + 1, trackFrames - 1);
                                float frac = (float) (pos - i0);
                                int off0 = i0 * 2;
                                int off1 = i1 * 2;
                                float l = (pcm[off0] + (pcm[off1] - pcm[off0]) * frac) * INV_32768;
                                float r = (pcm[off0 + 1] + (pcm[off1 + 1] - pcm[off0 + 1]) * frac) * INV_32768;
                                mixL[i] += l * musicGain;
                                mixR[i] += r * musicGain;
                            }
                            pos += step;
                        }

                        trackFramePos = pos;
                        totalOutputFramesWritten += CHUNK_FRAMES;
                        lastChunkEndOutputFrame = totalOutputFramesWritten;
                        lastChunkEndSongMs = (pos * 1000.0) / trackSr;
                        lastChunkWriteNanos = System.nanoTime();
                    } else {
                        totalOutputFramesWritten += CHUNK_FRAMES;
                    }
                }

                // 2. Mix active polyphonic one-shot SoundEffect voices
                synchronized (voiceLock) {
                    for (Voice v : voices) {
                        if (!v.active) {
                            continue;
                        }
                        short[] buf = v.buffer;
                        if (buf == null || buf.length < 2) {
                            v.active = false;
                            v.buffer = null;
                            continue;
                        }
                        int totalFrames = buf.length / 2;
                        int pos = v.framePos;
                        if (pos < 0 || pos >= totalFrames) {
                            v.active = false;
                            v.buffer = null;
                            continue;
                        }
                        float gain = v.volume * fxGain;
                        int count = Math.min(CHUNK_FRAMES, totalFrames - pos);
                        for (int i = 0; i < count; i++) {
                            int idx = (pos + i) * 2;
                            mixL[i] += buf[idx] * INV_32768 * gain;
                            mixR[i] += buf[idx + 1] * INV_32768 * gain;
                        }
                        pos += count;
                        if (pos >= totalFrames) {
                            v.active = false;
                            v.buffer = null;
                        } else {
                            v.framePos = pos;
                        }
                    }
                }

                // 3. Mix loopable SLIDER_SLIDE voice from active skin table with click-free ramp
                short[] slideBuf = activeEffectBuffers[slideEffectOrdinal];
                if (slideBuf != null && slideBuf.length >= 2) {
                    float target = sliderSlideActive ? sliderSlideTargetVolume : 0.0f;
                    if (target > 0.0001f || sliderSlideCurrentGain > 0.0001f) {
                        int slideFrames = slideBuf.length / 2;
                        int cursor = sliderSlideCursor;
                        if (cursor < 0 || cursor >= slideFrames) {
                            cursor = 0;
                        }
                        float curGain = sliderSlideCurrentGain;
                        for (int i = 0; i < CHUNK_FRAMES; i++) {
                            if (curGain < target) {
                                curGain = Math.min(target, curGain + slideRampStep);
                            } else if (curGain > target) {
                                curGain = Math.max(target, curGain - slideRampStep);
                            }
                            if (curGain > 0.0001f) {
                                int idx = cursor * 2;
                                float g = curGain * fxGain;
                                mixL[i] += slideBuf[idx] * INV_32768 * g;
                                mixR[i] += slideBuf[idx + 1] * INV_32768 * g;
                                cursor++;
                                if (cursor >= slideFrames) {
                                    cursor = 0;
                                }
                            }
                        }
                        sliderSlideCursor = cursor;
                        sliderSlideCurrentGain = curGain;
                    }
                } else {
                    sliderSlideCurrentGain = 0.0f;
                    sliderSlideCursor = 0;
                }

                // 4. Master gain + transparent soft-clipping + 16-bit LE stereo encoding
                for (int i = 0; i < CHUNK_FRAMES; i++) {
                    float l = softLimit(mixL[i] * master);
                    float r = softLimit(mixR[i] * master);
                    short sl = (short) Math.clamp(Math.round(l * 32767.0f), Short.MIN_VALUE, Short.MAX_VALUE);
                    short sr = (short) Math.clamp(Math.round(r * 32767.0f), Short.MIN_VALUE, Short.MAX_VALUE);
                    int byteIdx = i * 4;
                    outBytes[byteIdx] = (byte) (sl & 0xFF);
                    outBytes[byteIdx + 1] = (byte) ((sl >>> 8) & 0xFF);
                    outBytes[byteIdx + 2] = (byte) (sr & 0xFF);
                    outBytes[byteIdx + 3] = (byte) ((sr >>> 8) & 0xFF);
                }

                // 5. Write to SourceDataLine (blocks naturally at hardware playback pace)
                if (closed || !line.isOpen()) {
                    break;
                }
                line.write(outBytes, 0, outBytes.length);
            } catch (IllegalArgumentException | IllegalStateException e) {
                if (closed) {
                    break;
                }
            } catch (RuntimeException ignored) {
                if (closed) {
                    break;
                }
            }
        }
    }

    /**
     * Ensures custom skin effect buffers match 44.1 kHz stereo so pitch and timing stay exact.
     */
    private static short[] toOutputRateStereo(PcmTrack track) {
        short[] src = track.interleavedStereo();
        int srcFrames = src.length / 2;
        if (srcFrames <= 0) {
            return EMPTY_PCM;
        }
        int sr = track.sampleRate();
        if (sr == OUTPUT_SAMPLE_RATE) {
            int exactLen = srcFrames * 2;
            return src.length == exactLen ? Arrays.copyOf(src, exactLen) : Arrays.copyOf(src, exactLen);
        }
        int safeSr = Math.clamp(sr, 4000, 384000);
        int dstFrames = (int) Math.clamp(Math.round((srcFrames * (double) OUTPUT_SAMPLE_RATE) / safeSr),
            1L, OUTPUT_SAMPLE_RATE * 10L);
        short[] out = new short[dstFrames * 2];
        double ratio = safeSr / (double) OUTPUT_SAMPLE_RATE;
        for (int i = 0; i < dstFrames; i++) {
            double p = i * ratio;
            int i0 = (int) p;
            if (i0 >= srcFrames - 1) {
                int last = (srcFrames - 1) * 2;
                out[i * 2] = src[last];
                out[i * 2 + 1] = src[last + 1];
            } else {
                double frac = p - i0;
                int off0 = i0 * 2;
                int off1 = off0 + 2;
                double l = src[off0] + (src[off1] - src[off0]) * frac;
                double r = src[off0 + 1] + (src[off1 + 1] - src[off0 + 1]) * frac;
                out[i * 2] = (short) Math.clamp(Math.round(l), Short.MIN_VALUE, Short.MAX_VALUE);
                out[i * 2 + 1] = (short) Math.clamp(Math.round(r), Short.MIN_VALUE, Short.MAX_VALUE);
            }
        }
        return out;
    }

    /**
     * Transparent below 0.85, smoothly saturates peaks into (-1.0, 1.0) using tanh knee.
     */
    private static float softLimit(float x) {
        float abs = Math.abs(x);
        if (abs <= 0.85f) {
            return x;
        }
        float limited = 0.85f + 0.15f * (float) Math.tanh((abs - 0.85f) / 0.15f);
        return x < 0.0f ? -limited : limited;
    }

    private static double sanitizeRate(double rate) {
        if (!Double.isFinite(rate) || rate <= 0.0) {
            return 1.0;
        }
        return Math.clamp(rate, 0.25, 4.0);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.clamp(v, 0.0f, 1.0f);
    }

    private static final class Voice {
        short[] buffer;
        int framePos;
        float volume;
        long startSeq;
        boolean active;
    }
}
