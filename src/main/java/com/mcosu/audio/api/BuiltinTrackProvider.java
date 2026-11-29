package com.mcosu.audio.api;

import java.util.List;

/**
 * Provides procedural built-in beatmaps (.osu v14 text) and their synthesized PCM audio tracks.
 */
public interface BuiltinTrackProvider {
    List<BuiltinMapSource> getBuiltinMapSources();

    PcmTrack synthesizeTrack(String trackId);
}
