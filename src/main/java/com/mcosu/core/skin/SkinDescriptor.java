package com.mcosu.core.skin;

import java.nio.file.Path;

/**
 * Metadata and filesystem location for a built-in or user-installed osu! skin.
 */
public record SkinDescriptor(
    String id,
    String name,
    String author,
    boolean builtin,
    String builtinStyle,
    Path skinDir,
    SkinIni ini
) {
    public SkinDescriptor {
        id = id == null ? SkinManager.DEFAULT_SKIN_ID : id;
        name = (name == null || name.isBlank()) ? id : name;
        author = author == null ? "" : author;
        builtinStyle = builtinStyle == null ? "" : builtinStyle;
        ini = ini == null ? SkinIni.defaults() : ini;
    }
}
