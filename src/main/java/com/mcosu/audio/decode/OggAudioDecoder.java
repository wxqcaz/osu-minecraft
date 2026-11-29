package com.mcosu.audio.decode;

import com.mcosu.audio.api.AudioDecoder;
import com.mcosu.audio.api.PcmTrack;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.libc.LibCStdlib;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Locale;

/**
 * OGG Vorbis decoder powered by LWJGL's {@link STBVorbis} using direct native memory allocation
 * ({@link MemoryUtil#memAlloc}), gracefully handling missing LWJGL natives and malformed files.
 */
public final class OggAudioDecoder implements AudioDecoder {
    private static final int MAX_ENCODED_BYTES = 128 * 1024 * 1024; // 128 MB safety cap

    @Override
    public boolean supports(String filename) {
        if (filename == null) {
            return false;
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        return lower.endsWith(".ogg") || lower.endsWith(".oga");
    }

    @Override
    public PcmTrack decode(InputStream in, String filename) throws IOException {
        byte[] encodedBytes = in.readAllBytes();
        if (encodedBytes.length == 0) {
            throw new IOException("Empty OGG audio stream: " + filename);
        }
        if (encodedBytes.length > MAX_ENCODED_BYTES) {
            throw new IOException("OGG audio stream exceeds 128 MB safety limit: " + filename);
        }
        try {
            return StbVorbisBridge.decode(encodedBytes, filename);
        } catch (LinkageError e) {
            // Covers NoClassDefFoundError and UnsatisfiedLinkError when LWJGL STBVorbis natives are absent
            throw new IOException("OGG Vorbis decoding requires LWJGL STBVorbis natives: " + filename, e);
        } catch (RuntimeException e) {
            throw new IOException("Unexpected error decoding OGG Vorbis audio: " + filename, e);
        }
    }

    /**
     * Isolated nested class so referencing {@link OggAudioDecoder} never eagerly loads LWJGL native classes.
     */
    private static final class StbVorbisBridge {
        private static PcmTrack decode(byte[] data, String filename) throws IOException {
            ByteBuffer encoded = MemoryUtil.memAlloc(data.length);
            ShortBuffer decoded = null;
            try {
                encoded.put(data).flip();
                int channels;
                int sampleRate;
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer channelsBuf = stack.mallocInt(1);
                    IntBuffer sampleRateBuf = stack.mallocInt(1);
                    decoded = STBVorbis.stb_vorbis_decode_memory(encoded, channelsBuf, sampleRateBuf);
                    if (decoded == null) {
                        throw new IOException("STBVorbis failed to decode OGG audio: " + filename);
                    }
                    channels = channelsBuf.get(0);
                    sampleRate = sampleRateBuf.get(0);
                }

                if (channels < 1 || channels > 16) {
                    throw new IOException("Unsupported OGG Vorbis channel count (" + channels + "): " + filename);
                }
                int safeSampleRate = (sampleRate >= WavAudioDecoder.MIN_SAMPLE_RATE
                    && sampleRate <= WavAudioDecoder.MAX_SAMPLE_RATE)
                    ? sampleRate
                    : PcmTrack.STANDARD_SAMPLE_RATE;

                int totalSamples = decoded.remaining();
                if (totalSamples <= 0) {
                    return PcmTrack.silence(0, PcmTrack.STANDARD_SAMPLE_RATE);
                }
                short[] raw = new short[totalSamples];
                decoded.get(raw);
                return WavAudioDecoder.normalizeToStandardStereo(raw, totalSamples, channels, safeSampleRate);
            } finally {
                if (decoded != null) {
                    // CRITICAL: decoded.get(raw) advances position() to limit(). LibCStdlib.free(Buffer)
                    // uses memAddressSafe(buf) = base + position*2, freeing past the end of the malloc block
                    // and causing Windows 0xc0000374 STATUS_HEAP_CORRUPTION. Always free the exact base pointer
                    // returned by STBVorbis (CRT malloc) via memAddress0(decoded).
                    long baseAddr = MemoryUtil.memAddress0(decoded);
                    if (baseAddr != 0L) {
                        LibCStdlib.nfree(baseAddr);
                    }
                }
                MemoryUtil.memFree(encoded);
            }
        }
    }
}
