package io.github.loredcast.wirelessprosync;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;

import io.github.loredcast.wirelessprosync.core.Fat32;
import io.github.loredcast.wirelessprosync.core.WavFormat;

/** Plays one recording straight from the transmitter. Its methods are called on the main thread. */
final class Player {
    static final int BARS = 120;
    private static final int CHUNK_FRAMES = 2048;

    private final AudioManager audio;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioFocusRequest focus;
    private Session session;
    String error;

    Player(Context c, Runnable changed) {
        this.changed = changed;
        audio = c.getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(f -> {
                    if (f < 0) pause();
                }, main).build();
    }

    private static AudioAttributes attributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    Take take() {
        return session == null ? null : session.take;
    }

    boolean playing() {
        return session != null && session.playing;
    }

    /** Loudest sample near each point of the recording, 0..1; filled in while it plays. */
    float[] peaks() {
        return session == null ? null : session.peaks;
    }

    long positionMs() {
        if (session == null) return 0;
        long seek = session.seekTo;
        return (seek >= 0 ? seek : session.position) * 1000 / session.wav.sampleRate;
    }

    void open(Take t) {
        close();
        if (t.wav == null || t.wav.frames == 0) return;
        error = null;
        session = new Session(t);
        new Thread(session::play, "player").start();
        new Thread(session::scanPeaks, "peaks").start();
        resume();
    }

    void toggle() {
        if (playing()) pause();
        else resume();
    }

    private void resume() {
        if (session == null) return;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        session.set(true);
        changed.run();
    }

    void pause() {
        if (session == null || !session.playing) return;
        session.set(false);
        audio.abandonAudioFocusRequest(focus);
        changed.run();
    }

    void seekMs(long ms) {
        if (session != null) session.seek(ms * session.wav.sampleRate / 1000);
    }

    void close() {
        if (session == null) return;
        session.stop();
        session = null;
        audio.abandonAudioFocusRequest(focus);
        changed.run();
    }

    private void failed(Session s, String why) {
        main.post(() -> {
            if (session != s) return;
            close();
            error = why;
            changed.run();
        });
    }

    private final class Session {
        final Take take;
        final WavFormat wav;
        final float[] peaks = new float[BARS];
        volatile boolean playing, stopped;
        /** Frames; seekTo is -1 when there is nothing to do. */
        volatile long position, seekTo = -1;

        Session(Take t) {
            take = t;
            wav = t.wav;
        }

        synchronized void set(boolean play) {
            playing = play;
            notifyAll();
        }

        synchronized void seek(long frame) {
            seekTo = Math.max(0, Math.min(frame, wav.frames));
            notifyAll();
        }

        synchronized void stop() {
            stopped = true;
            notifyAll();
        }

        void play() {
            AudioTrack track = null;
            try {
                Fat32.Reader r = take.card.fs.open(take.entry);
                int mask = wav.channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
                int min = AudioTrack.getMinBufferSize(wav.sampleRate, mask, AudioFormat.ENCODING_PCM_FLOAT);
                track = new AudioTrack.Builder().setAudioAttributes(attributes())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(wav.sampleRate)
                                .setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                        .setBufferSizeInBytes(Math.max(min, wav.sampleRate * wav.channels * 4 / 4)).build();
                byte[] raw = new byte[CHUNK_FRAMES * wav.frameBytes];
                float[] pcm = new float[CHUNK_FRAMES * wav.channels];
                long next = 0, origin = 0; // next frame to read; frame at which the track was last flushed
                int head = 0, tail = 0;
                while (!stopped) {
                    long seek;
                    synchronized (this) {
                        seek = seekTo;
                        if (seek < 0 && !playing) {
                            track.pause();
                            wait();
                            continue;
                        }
                    }
                    if (seek >= 0) {
                        track.pause();
                        track.flush();
                        head = track.getPlaybackHeadPosition();
                        position = origin = next = seek;
                        synchronized (this) {
                            if (seekTo == seek) seekTo = -1;
                        }
                        continue;
                    }
                    if (next < wav.frames) {
                        track.play();
                        int want = (int) Math.min(CHUNK_FRAMES, wav.frames - next) * wav.frameBytes;
                        int n = r.readAt(wav.dataAt + next * wav.frameBytes, raw, want);
                        int samples = wav.decode(raw, n, pcm);
                        int w = track.write(pcm, 0, samples, AudioTrack.WRITE_BLOCKING);
                        if (w < 0) throw new IOException("Audio output failed");
                        next += w / wav.channels;
                    } else {
                        track.stop(); // plays out what is buffered
                        Thread.sleep(30);
                    }
                    long at = origin + ((track.getPlaybackHeadPosition() - head) & 0xFFFFFFFFL);
                    // A stopped track may report 0 when it is done, or never reach the last frame.
                    tail = next < wav.frames ? 0 : tail + 1;
                    if (tail > 0 && (at >= wav.frames || at < position || tail > 40)) {
                        synchronized (this) {
                            playing = false;
                            if (seekTo < 0) seekTo = 0;
                        }
                        main.post(() -> {
                            if (session != this || playing) return;
                            audio.abandonAudioFocusRequest(focus);
                            changed.run();
                        });
                    } else {
                        position = Math.min(at, wav.frames);
                    }
                }
            } catch (IOException | RuntimeException e) {
                Log.w("WirelessProSync", "Playback of " + take.entry.name, e);
                if (!stopped) failed(this, "Playback stopped: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (track != null) track.release();
            }
        }

        /** Samples the recording at regular points; reading all of it would take minutes. */
        void scanPeaks() {
            try {
                Fat32.Reader r = take.card.fs.open(take.entry);
                byte[] raw = new byte[512 * wav.frameBytes];
                float[] pcm = new float[512 * wav.channels];
                for (int i = 0; i < BARS && !stopped; i++) {
                    long frame = wav.frames * i / BARS;
                    int n = r.readAt(wav.dataAt + frame * wav.frameBytes, raw,
                            (int) Math.min(512, wav.frames - frame) * wav.frameBytes);
                    float max = 0;
                    for (int k = wav.decode(raw, n, pcm) - 1; k >= 0; k--) max = Math.max(max, Math.abs(pcm[k]));
                    peaks[i] = max;
                }
            } catch (IOException e) {
                Log.i("WirelessProSync", "No waveform: " + e.getMessage());
            }
        }
    }
}
