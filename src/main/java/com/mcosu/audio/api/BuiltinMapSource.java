package com.mcosu.audio.api;

/**
 * Built-in beatmap definition emitted as standard .osu v14 text paired with a synthesized track ID.
 */
public record BuiltinMapSource(String id, String trackId, String osuContent) {}
