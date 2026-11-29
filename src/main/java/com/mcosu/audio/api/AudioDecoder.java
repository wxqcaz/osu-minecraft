package com.mcosu.audio.api;

import java.io.IOException;
import java.io.InputStream;

/**
 * Format-specific audio decoder producing normalized 16-bit stereo PCM tracks.
 */
public interface AudioDecoder {
    boolean supports(String filename);

    PcmTrack decode(InputStream in, String filename) throws IOException;
}
