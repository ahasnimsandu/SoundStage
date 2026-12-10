package com.soundstage.app;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.util.Log;

/**
 * Captures the phone's own audio playback and renders it.
 *
 * <p>This is the only way an app can touch another app's sound: Android 10 and
 * up lets a user hand a MediaProjection to an app, and that projection can be
 * used as an audio capture source for playback streams. Nothing goes through
 * the microphone, so there is no room noise and no feedback howl — but there is
 * a delay, because the sound is captured, processed and then played again.
 *
 * <p>Two limits are real and are said on the screen:
 * <ul>
 *   <li>An app can refuse to be captured ({@code allowAudioPlaybackCapture}).
 *       When it does, the capture reads silence.</li>
 *   <li>Delay is roughly one capture buffer plus one playback buffer. With the
 *       1024-frame buffers here that is about 50 ms of buffer time, plus the
 *       platform's own mix latency.</li>
 * </ul>
 */
final class LiveCapture {

    private static final String TAG = "LiveCapture";
    private static final int SR = 44100;
    private static final int FRAMES = 1024;

    interface Listener {
        void onLiveError(String message);
    }

    private final Context ctx;
    private final Binaural binaural;

    private MediaProjection projection;
    private AudioRecord record;
    private AudioTrack track;
    private Thread thread;
    private volatile boolean running;

    LiveCapture(Context ctx, Binaural binaural) {
        this.ctx = ctx;
        this.binaural = binaural;
    }

    boolean isRunning() {
        return running;
    }

    /**
     * Starts capture. Must be called after the service is in the foreground
     * with the mediaProjection type, and with the result of the consent dialog.
     */
    boolean start(int resultCode, Intent data, Listener listener) {
        if (Build.VERSION.SDK_INT < 29) {
            listener.onLiveError("Live capture needs Android 10 or newer.");
            return false;
        }
        try {
            MediaProjectionManager mgr = (MediaProjectionManager)
                    ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mgr == null) {
                listener.onLiveError("This phone has no capture service.");
                return false;
            }
            projection = mgr.getMediaProjection(resultCode, data);
            if (projection == null) {
                listener.onLiveError("Screen capture was refused.");
                return false;
            }

            AudioPlaybackCaptureConfiguration cfg =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .build();

            AudioFormat inFormat = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SR)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();

            int minIn = AudioRecord.getMinBufferSize(SR,
                    AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            record = new AudioRecord.Builder()
                    .setAudioFormat(inFormat)
                    .setBufferSizeInBytes(Math.max(minIn * 2, FRAMES * 8))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                listener.onLiveError("This phone refused the audio capture source.");
                stop();
                return false;
            }

            AudioFormat outFormat = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SR)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build();

            int minOut = AudioTrack.getMinBufferSize(SR,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(outFormat)
                    .setBufferSizeInBytes(Math.max(minOut * 2, FRAMES * 8))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();

            binaural.setSampleRate(SR);
            record.startRecording();
            track.play();
            running = true;

            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    pump();
                }
            }, "soundstage-live");
            thread.start();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "live capture failed", t);
            listener.onLiveError("Live capture failed (" + t.getClass().getSimpleName() + ").");
            stop();
            return false;
        }
    }

    private void pump() {
        short[] in = new short[FRAMES * 2];
        short[] out = new short[FRAMES * 2];
        while (running) {
            int n;
            try {
                n = record.read(in, 0, in.length);
            } catch (Throwable t) {
                break;
            }
            if (n <= 0) {
                if (n == AudioRecord.ERROR_INVALID_OPERATION
                        || n == AudioRecord.ERROR_BAD_VALUE
                        || n == AudioRecord.ERROR_DEAD_OBJECT) {
                    break;
                }
                continue;
            }
            int frames = n / 2;
            if (frames <= 0) continue;
            binaural.process(in, frames, out);
            try {
                track.write(out, 0, frames * 2);
            } catch (Throwable t) {
                break;
            }
        }
        running = false;
    }

    void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) {
            try {
                t.join(400L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (record != null) {
            try {
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop();
                }
            } catch (Throwable ignored) {
                // already stopped
            }
            try {
                record.release();
            } catch (Throwable ignored) {
                // already released
            }
            record = null;
        }
        if (track != null) {
            try {
                track.stop();
            } catch (Throwable ignored) {
                // already stopped
            }
            try {
                track.release();
            } catch (Throwable ignored) {
                // already released
            }
            track = null;
        }
        if (projection != null) {
            try {
                projection.stop();
            } catch (Throwable ignored) {
                // already stopped
            }
            projection = null;
        }
    }
}
