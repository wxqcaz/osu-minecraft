package com.mcosu.audio.api;

import java.util.Map;
import java.util.OptionalDouble;

/**
 * Real-time low-latency music & polyphonic hitsound audio engine.
 */
public interface OsuAudioEngine extends AutoCloseable {
    void loadTrack(PcmTrack track);

    void play(double startMs, double playbackRate);

    void pause();

    void resume();

    void stop();

    void seekMs(double ms);

    void setVolumes(float master, float music, float effects);

    /**
     * Current hardware-synced song playback position in beatmap milliseconds, if actively playing.
     */
    OptionalDouble getPlaybackPositionMs();

    boolean isPlaying();

    void playEffect(SoundEffect effect, float volume);

    void playHitSounds(int hitSoundMask, float volume);

    void setSliderSlideActive(boolean active, float volume);

    /**
     * Replaces one or more procedural hitsound buffers with custom skin PCM buffers.
     * Unspecified effects retain their built-in defaults; an empty {@link PcmTrack} mutes that effect.
     */
    default void setCustomEffects(Map<SoundEffect, PcmTrack> customEffects) {}

    /**
     * Restores all hitsound effects to their procedural built-in defaults.
     */
    default void resetDefaultEffects() {}

    @Override
    void close();
}
