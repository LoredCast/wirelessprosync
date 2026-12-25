package io.github.loredcast.wirelessprosync.core;

import java.io.IOException;

/** What is needed to show and play a WAV recording. */
public final class WavFormat {
    public final int channels, sampleRate, frameBytes;
    public final long dataAt, frames;
    private final int bits;
    private final boolean isFloat;

    private WavFormat(int tag, int channels, int sampleRate, int bits, long dataAt, long dataLen) {
        this.channels = channels;
        this.sampleRate = sampleRate;
        this.bits = bits;
        this.isFloat = tag == 3;
        this.dataAt = dataAt;
        frameBytes = channels * bits / 8;
        frames = dataLen / frameBytes;
    }

    public long durationMs() {
        return frames * 1000 / sampleRate;
    }

    /** Walks the chunk headers. Returns null if this is not a WAV that can be played. */
    public static WavFormat parse(Fat32.Reader r, long size) throws IOException {
        byte[] b = new byte[24];
        if (size < 44) return null;
        r.readAt(0, b, 12);
        if (int32(b, 0) != 0x46464952 || int32(b, 8) != 0x45564157) return null; // RIFF, WAVE
        int tag = 0, channels = 0, rate = 0, bits = 0;
        long at = 12;
        for (int i = 0; i < 64 && at + 24 <= size; i++) {
            r.readAt(at, b, 24);
            int id = int32(b, 0);
            long len = int32(b, 4) & 0xFFFFFFFFL;
            if (id == 0x20746D66) { // "fmt "
                tag = int16(b, 8);
                channels = int16(b, 10);
                rate = int32(b, 12);
                bits = int16(b, 22);
            } else if (id == 0x61746164) { // "data"
                boolean ok = tag == 3 && bits == 32 || tag == 1 && (bits == 16 || bits == 24);
                if (!ok || channels < 1 || channels > 2 || rate < 8000 || rate > 192000) return null;
                return new WavFormat(tag, channels, rate, bits, at + 8, Math.min(len, size - at - 8));
            }
            at += 8 + len + (len & 1);
        }
        return null;
    }

    /** Converts raw audio to samples in -1..1 and returns how many there are. */
    public int decode(byte[] b, int bytes, float[] out) {
        int step = bits / 8, n = bytes / step;
        for (int i = 0, p = 0; i < n; i++, p += step) {
            float v;
            if (isFloat) {
                v = Float.intBitsToFloat(int32(b, p));
                v = v >= -1 && v <= 1 ? v : v > 1 ? 1 : v < -1 ? -1 : 0; // the last case is NaN
            } else if (step == 2) {
                v = (short) int16(b, p) / 32768f;
            } else {
                v = (b[p + 2] << 16 | (b[p + 1] & 0xFF) << 8 | b[p] & 0xFF) / 8388608f;
            }
            out[i] = v;
        }
        return n;
    }

    private static int int16(byte[] b, int p) {
        return b[p] & 0xFF | (b[p + 1] & 0xFF) << 8;
    }

    private static int int32(byte[] b, int p) {
        return int16(b, p) | int16(b, p + 2) << 16;
    }
}
