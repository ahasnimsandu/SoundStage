package com.soundstage.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * Decodes one audio file and plays it through the app's own renderer.
 *
 * <p>The app owns the whole path — decoder, renderer, output track — which is
 * why the renderer can touch the samples at all. That is also the limit: this
 * path only carries audio this app decoded. Another app's stream never passes
 * through here, because Android does not expose it.
 *
 * <p>Decoding runs on its own thread. Pausing stops both the feed and the output
 * track, so nothing is silently dropped while paused.
 */
final class PcmPlayer {

    interface Listener {
        void onReady(long durationMs);

        void onProgress(long positionMs);

        void onError(String message);

        void onEnded();
    }

    private final Context ctx;
    private final Binaural binaural;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private Listener listener;
    private Thread thread;
    private volatile boolean running;
    private volatile boolean paused;
    private volatile AudioTrack track;
    private volatile long positionMs;

    PcmPlayer(Context ctx, Binaural binaural) {
        this.ctx = ctx;
        this.binaural = binaural;
    }

    void setListener(Listener l) {
        this.listener = l;
    }

    boolean isPlaying() {
        return running && !paused;
    }

    /** Current playback position, in milliseconds. */
    long positionMs() {
        return positionMs;
    }

    void open(final Uri uri) {
        open(uri, 0L);
    }

    /** Start again at {@code startMs}; a seek is a short stop and restart. */
    void open(final Uri uri, final long startMs) {
        stop();
        positionMs = startMs < 0L ? 0L : startMs;
        running = true;
        paused = false;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                decode(uri, startMs);
            }
        }, "soundstage-decode");
        thread.start();
    }

    void play() {
        paused = false;
        synchronized (lock) {
            lock.notifyAll();
        }
        AudioTrack t = track;
        if (t != null) {
            try {
                t.play();
            } catch (IllegalStateException ignored) {
                // track went away between the read and the call
            }
        }
    }

    void pause() {
        paused = true;
        AudioTrack t = track;
        if (t != null) {
            try {
                t.pause();
            } catch (IllegalStateException ignored) {
                // already stopped
            }
        }
    }

    void stop() {
        running = false;
        synchronized (lock) {
            lock.notifyAll();
        }
        Thread t = thread;
        thread = null;
        if (t != null) {
            t.interrupt();
            try {
                t.join(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        releaseTrack(track);
        track = null;
    }

    private void releaseTrack(AudioTrack t) {
        if (t == null) return;
        try {
            t.pause();
            t.flush();
        } catch (Throwable ignored) {
            // already stopped
        }
        try {
            t.release();
        } catch (Throwable ignored) {
            // nothing left to do
        }
    }

    // ------------------------------------------------------------ decode

    private void decode(Uri uri, long startMs) {
        MediaExtractor extractor = null;
        MediaCodec decoder = null;
        AudioTrack out = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(ctx, uri, null);

            int trackIndex = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    trackIndex = i;
                    format = f;
                    break;
                }
            }
            if (trackIndex < 0 || format == null) {
                fail("This file has no audio track");
                return;
            }
            extractor.selectTrack(trackIndex);
            if (startMs > 0L) {
                try {
                    extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                } catch (Throwable ignored) {
                    // start from the beginning if the file cannot seek
                }
            }

            final long durationMs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? format.getLong(MediaFormat.KEY_DURATION) / 1000L : 0L;
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (listener != null) listener.onReady(durationMs);
                }
            });

            String mime = format.getString(MediaFormat.KEY_MIME);
            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(format, null, null, 0);
            decoder.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            boolean isFloat = false;

            short[] pcm = new short[8192];
            short[] rendered = new short[8192];
            long lastPosted = -1000L;

            while (running && !outputDone) {
                if (!inputDone) {
                    int inIndex = decoder.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer in = decoder.getInputBuffer(inIndex);
                        int size = in == null ? -1 : extractor.readSampleData(in, 0);
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = extractor.getSampleTime();
                            decoder.queueInputBuffer(inIndex, 0, size, pts, 0);
                            extractor.advance();
                        }
                    }
                }

                int outIndex = decoder.dequeueOutputBuffer(info, 10000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = decoder.getOutputFormat();
                    sampleRate = of.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                            ? of.getInteger(MediaFormat.KEY_SAMPLE_RATE) : sampleRate;
                    channels = of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                            ? of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : channels;
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        isFloat = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                == AudioFormat.ENCODING_PCM_FLOAT;
                    }
                    binaural.setSampleRate(sampleRate);
                    releaseTrack(out);
                    out = buildTrack(sampleRate);
                    track = out;
                } else if (outIndex >= 0) {
                    ByteBuffer buf = decoder.getOutputBuffer(outIndex);
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);

                        int frameBytes = Math.max(1, channels) * (isFloat ? 4 : 2);
                        int frames = info.size / frameBytes;
                        if (frames > 0) {
                            if (pcm.length < frames * 2) {
                                pcm = new short[frames * 2];
                                rendered = new short[frames * 2];
                            }
                            copyToStereo(buf, isFloat, channels, frames, pcm);
                            binaural.process(pcm, frames, rendered);
                            if (out == null) {
                                // Some decoders skip the format-changed event.
                                out = buildTrack(sampleRate);
                                track = out;
                            }
                            awaitPlay();
                            if (running && out != null) {
                                int written = 0;
                                int total = frames * 2;
                                while (written < total && running) {
                                    int n = out.write(rendered, written, total - written);
                                    if (n <= 0) break;
                                    written += n;
                                }
                            }
                            long pos = info.presentationTimeUs / 1000L;
                            positionMs = pos;
                            if (pos - lastPosted >= 250L) {
                                lastPosted = pos;
                                final long p = pos;
                                main.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (listener != null) listener.onProgress(p);
                                    }
                                });
                            }
                        }
                    }
                    decoder.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }

            if (running) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (listener != null) listener.onEnded();
                    }
                });
            }
        } catch (Throwable t) {
            fail("Could not play this file (" + t.getClass().getSimpleName() + ")");
        } finally {
            running = false;
            if (track == out) track = null;
            releaseTrack(out);
            if (decoder != null) {
                try {
                    decoder.stop();
                } catch (Throwable ignored) {
                    // not started
                }
                try {
                    decoder.release();
                } catch (Throwable ignored) {
                    // nothing left
                }
            }
            if (extractor != null) extractor.release();
        }
    }

    private void awaitPlay() {
        synchronized (lock) {
            while (paused && running) {
                try {
                    lock.wait(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private AudioTrack buildTrack(int sampleRate) {
        int minBuffer = AudioTrack.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer < 0) minBuffer = 16384;
        int bytes = Math.max(minBuffer * 2, 32768);

        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(bytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        t.play();
        return t;
    }

    /** Any decoder layout goes to interleaved stereo; mono is copied to both ears. */
    private static void copyToStereo(ByteBuffer buf, boolean isFloat, int channels,
            int frames, short[] out) {
        if (isFloat) {
            FloatBuffer fb = buf.asFloatBuffer();
            for (int i = 0; i < frames; i++) {
                float l = fb.get();
                float r = channels > 1 ? fb.get() : l;
                for (int c = 2; c < channels; c++) fb.get();
                out[i * 2] = clip(l);
                out[i * 2 + 1] = clip(r);
            }
        } else {
            ShortBuffer sb = buf.asShortBuffer();
            for (int i = 0; i < frames; i++) {
                short l = sb.get();
                short r = channels > 1 ? sb.get() : l;
                for (int c = 2; c < channels; c++) sb.get();
                out[i * 2] = l;
                out[i * 2 + 1] = r;
            }
        }
    }

    private static short clip(float v) {
        int s = (int) (v * 32767f);
        if (s > 32767) s = 32767;
        if (s < -32768) s = -32768;
        return (short) s;
    }

    private void fail(final String message) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onError(message);
            }
        });
    }
}
