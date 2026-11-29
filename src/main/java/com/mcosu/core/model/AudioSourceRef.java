package com.mcosu.core.model;

import java.nio.file.Path;

/**
 * Location reference for a beatmap's audio track (procedural built-in, filesystem file, or .osz zip entry).
 */
public sealed interface AudioSourceRef permits AudioSourceRef.BuiltinRef, AudioSourceRef.FileRef, AudioSourceRef.ZipEntryRef {
    record BuiltinRef(String trackId) implements AudioSourceRef {}

    record FileRef(Path filePath) implements AudioSourceRef {}

    record ZipEntryRef(Path zipPath, String entryName) implements AudioSourceRef {}
}
