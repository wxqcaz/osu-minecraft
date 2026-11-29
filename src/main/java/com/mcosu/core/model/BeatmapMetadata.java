package com.mcosu.core.model;

/**
 * Song and beatmap metadata from the [Metadata] section of a .osu file.
 */
public record BeatmapMetadata(
    String title,
    String titleUnicode,
    String artist,
    String artistUnicode,
    String creator,
    String version,
    String source,
    String tags
) {
    public BeatmapMetadata {
        title = title == null ? "" : title;
        titleUnicode = titleUnicode == null ? "" : titleUnicode;
        artist = artist == null ? "" : artist;
        artistUnicode = artistUnicode == null ? "" : artistUnicode;
        creator = creator == null ? "" : creator;
        version = version == null ? "" : version;
        source = source == null ? "" : source;
        tags = tags == null ? "" : tags;
    }

    public String displayTitle() {
        return !title.isBlank() ? title : (!titleUnicode.isBlank() ? titleUnicode : "Untitled");
    }

    public String displayArtist() {
        return !artist.isBlank() ? artist : (!artistUnicode.isBlank() ? artistUnicode : "Unknown");
    }

    public String displayVersion() {
        return !version.isBlank() ? version : "Normal";
    }

    public String fullDisplayName() {
        return displayArtist() + " - " + displayTitle() + " [" + displayVersion() + "]";
    }
}
