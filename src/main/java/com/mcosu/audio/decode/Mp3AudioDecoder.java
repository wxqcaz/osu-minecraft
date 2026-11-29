package com.mcosu.audio.decode;

import com.mcosu.audio.api.AudioDecoder;
import com.mcosu.audio.api.PcmTrack;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.DecoderException;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java MP3 decoder backed by JLayer ({@code javazoom:jlayer:1.0.1}), hardened against real-world
 * osu! {@code .osz} MP3 quirks (ID3v2 art, trailing ID3v1 tags, Xing/LAME headers, occasional malformed
 * frames, mono/non-44.1 kHz streams, and long marathon tracks without 2x array-doubling OOM).
 */
public final class Mp3AudioDecoder implements AudioDecoder {
    private static final int CHUNK_SAMPLES = 44100 * 2 * 4; // ~4 seconds stereo per chunk (~705 KB)
    private static final long MAX_TOTAL_SAMPLES = (long) WavAudioDecoder.MAX_NORMALIZED_FRAMES * 2L;
    private static final int MAX_CONSECUTIVE_BAD_FRAMES = 32;

    @Override
    public boolean supports(String filename) {
        if (filename == null) {
            return false;
        }
        return filename.toLowerCase(Locale.ROOT).endsWith(".mp3");
    }

    @Override
    public PcmTrack decode(InputStream in, String filename) throws IOException {
        try {
            return decodeWithJLayer(in, filename);
        } catch (LinkageError e) {
            throw new IOException("MP3 decoder runtime dependency (JLayer) is unavailable: " + filename, e);
        }
    }

    private static PcmTrack decodeWithJLayer(InputStream in, String filename) throws IOException {
        InputStream buffered = (in instanceof BufferedInputStream) ? in : new BufferedInputStream(in, 32768);
        Bitstream bitstream;
        try {
            bitstream = new Bitstream(buffered);
        } catch (RuntimeException e) {
            throw new IOException("Failed to initialize MP3 bitstream: " + filename, e);
        }

        Decoder decoder = new Decoder();
        List<short[]> chunks = new ArrayList<>();
        short[] currentChunk = new short[CHUNK_SAMPLES];
        int chunkPos = 0;
        long totalSamples = 0L;

        int channels = 2;
        int sampleRate = PcmTrack.STANDARD_SAMPLE_RATE;
        int decodedFrames = 0;
        int consecutiveErrors = 0;

        try {
            while (totalSamples < MAX_TOTAL_SAMPLES) {
                Header header;
                try {
                    header = bitstream.readFrame();
                } catch (BitstreamException | RuntimeException e) {
                    if (decodedFrames > 0) {
                        // Tolerate trailing ID3v1/junk/truncated tail after valid audio frames
                        break;
                    }
                    consecutiveErrors++;
                    if (consecutiveErrors >= MAX_CONSECUTIVE_BAD_FRAMES) {
                        throw new IOException("Failed to read MP3 bitstream header: " + filename, e);
                    }
                    continue;
                }
                if (header == null) {
                    break;
                }

                try {
                    Object decodedObj = decoder.decodeFrame(header, bitstream);
                    if (!(decodedObj instanceof SampleBuffer sb)) {
                        consecutiveErrors++;
                        continue;
                    }
                    short[] frameBuf = sb.getBuffer();
                    if (frameBuf == null) {
                        continue;
                    }
                    int frameLen = Math.min(sb.getBufferLength(), frameBuf.length);
                    int frameCh = sb.getChannelCount();
                    int frameSr = sb.getSampleFrequency();

                    if (frameLen <= 0 || frameCh < 1 || frameCh > 2) {
                        continue;
                    }
                    if (decodedFrames == 0) {
                        channels = frameCh;
                        sampleRate = (frameSr >= WavAudioDecoder.MIN_SAMPLE_RATE
                            && frameSr <= WavAudioDecoder.MAX_SAMPLE_RATE)
                            ? frameSr
                            : PcmTrack.STANDARD_SAMPLE_RATE;
                    } else if (frameCh != channels) {
                        // Skip corrupt mid-stream sync frame claiming mismatched channel count
                        consecutiveErrors++;
                        if (consecutiveErrors >= MAX_CONSECUTIVE_BAD_FRAMES) {
                            break;
                        }
                        continue;
                    }

                    // Ensure sample count aligns to whole frames
                    int alignedLen = (frameLen / channels) * channels;
                    long remainingCap = MAX_TOTAL_SAMPLES - totalSamples;
                    int toCopy = (int) Math.min(alignedLen, remainingCap);

                    int srcOff = 0;
                    while (srcOff < toCopy) {
                        int space = currentChunk.length - chunkPos;
                        if (space == 0) {
                            chunks.add(currentChunk);
                            currentChunk = new short[CHUNK_SAMPLES];
                            chunkPos = 0;
                            space = currentChunk.length;
                        }
                        int n = Math.min(space, toCopy - srcOff);
                        System.arraycopy(frameBuf, srcOff, currentChunk, chunkPos, n);
                        srcOff += n;
                        chunkPos += n;
                        totalSamples += n;
                    }

                    decodedFrames++;
                    consecutiveErrors = 0;
                } catch (DecoderException | RuntimeException e) {
                    // JLayer can throw ArrayIndexOutOfBoundsException / DecoderException on malformed frames
                    consecutiveErrors++;
                    if (consecutiveErrors >= MAX_CONSECUTIVE_BAD_FRAMES) {
                        if (decodedFrames > 0) {
                            break;
                        }
                        throw new IOException("Failed to decode MP3 frames: " + filename, e);
                    }
                } finally {
                    try {
                        bitstream.closeFrame();
                    } catch (RuntimeException ignored) {
                        // Guard against malformed frame teardown
                    }
                }
            }
        } finally {
            try {
                bitstream.close();
            } catch (BitstreamException | RuntimeException ignored) {
                // Ignore close error on already-consumed stream
            }
        }

        if (totalSamples <= 0L) {
            throw new IOException("MP3 stream contained no decodable audio frames: " + filename);
        }

        int finalLen = (int) Math.min(totalSamples, Integer.MAX_VALUE);
        short[] flat = new short[finalLen];
        int dstPos = 0;
        for (short[] chunk : chunks) {
            int n = Math.min(chunk.length, finalLen - dstPos);
            if (n <= 0) {
                break;
            }
            System.arraycopy(chunk, 0, flat, dstPos, n);
            dstPos += n;
        }
        if (chunkPos > 0 && dstPos < finalLen) {
            int n = Math.min(chunkPos, finalLen - dstPos);
            System.arraycopy(currentChunk, 0, flat, dstPos, n);
        }

        return WavAudioDecoder.normalizeToStandardStereo(flat, finalLen, channels, sampleRate);
    }
}
