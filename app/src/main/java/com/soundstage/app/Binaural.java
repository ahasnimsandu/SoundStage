package com.soundstage.app;

/**
 * A small binaural renderer for stereo input.
 *
 * <p>It is a structural model, not a measured HRTF: the left and right input
 * channels become two virtual sources at ±{@code spread} degrees. Each source is
 * placed for each ear with three cues:
 *
 * <ul>
 *   <li><b>level</b> — an equal-power pan, so the near ear is louder;</li>
 *   <li><b>time</b> — a delay of up to 0.65 ms for the far ear, the range a real
 *       head produces at the sides;</li>
 *   <li><b>shadow</b> — a one-pole low-pass on the far ear, so high frequencies
 *       lose energy as the source moves behind the head.</li>
 * </ul>
 *
 * <p>Two early reflections per source, at 5.5 ms and 13.5 ms into the opposite
 * ear, add a sense of a room without a reverb tail. Head tracking rotates both
 * source angles, so the stage stays put when the phone turns.
 *
 * <p>Bypass copies the input to the output byte for byte, so the untouched
 * sound is always one switch away.
 */
final class Binaural {

    private static final int RING = 4096;
    private static final float MAX_ITD = 0.00065f;   // seconds, one ear at the side
    private static final float REFL_1 = 0.0055f;
    private static final float REFL_2 = 0.0135f;
    private static final float REFL_GAIN_1 = 0.22f;
    private static final float REFL_GAIN_2 = 0.14f;

    /** 4 rings: source 0/1 × ear 0/1. */
    private final float[][] ring = new float[4][RING];
    private final float[] lp = new float[4];
    private final float[] gain = new float[4];
    private final float[] alpha = new float[4];
    private final int[] delay = new int[4];
    private final int[] reflA = new int[4];
    private final int[] reflB = new int[4];

    private int write;
    private float sampleRate = 48000f;
    private boolean bypass = true;
    private float spread = 45f;
    private float room = 0.35f;
    private float yawTarget;
    private float yawNow;

    void setSampleRate(float sr) {
        if (sr > 8000f && sr < 384000f) sampleRate = sr;
    }

    void setBypass(boolean on) {
        bypass = on;
    }

    void setSpread(float degrees) {
        float v = degrees;
        if (v < 0f) v = 0f;
        if (v > 90f) v = 90f;
        spread = v;
    }

    void setRoom(float amount) {
        float v = amount;
        if (v < 0f) v = 0f;
        if (v > 1f) v = 1f;
        room = v;
    }

    /** Head rotation in degrees; the renderer follows it with a slow ease. */
    void setYaw(float degrees) {
        yawTarget = degrees;
    }

    void resetTracking() {
        yawTarget = 0f;
        yawNow = 0f;
    }

    /**
     * Render interleaved stereo.
     *
     * @param in     interleaved 16-bit stereo, at least {@code frames * 2} long
     * @param frames number of stereo frames
     * @param out    destination, at least {@code frames * 2} long
     */
    void process(short[] in, int frames, short[] out) {
        int n = frames * 2;
        if (bypass) {
            System.arraycopy(in, 0, out, 0, n);
            return;
        }

        yawNow += (yawTarget - yawNow) * 0.20f;

        float sr = sampleRate;
        int offA = Math.round(REFL_1 * sr);
        int offB = Math.round(REFL_2 * sr);

        for (int s = 0; s < 2; s++) {
            float base = s == 0 ? -spread : spread;
            float angle = base - yawNow;
            if (angle < -180f) angle += 360f;
            if (angle > 180f) angle -= 360f;

            double a = Math.toRadians(angle);
            float sin = (float) Math.sin(a);

            for (int e = 0; e < 2; e++) {
                int k = s * 2 + e;
                float pan = e == 0
                        ? (float) Math.sqrt(Math.max(0f, (1f - sin) * 0.5f))
                        : (float) Math.sqrt(Math.max(0f, (1f + sin) * 0.5f));
                gain[k] = pan;

                float shadow = e == 0 ? Math.max(0f, sin) : Math.max(0f, -sin);
                float cutoff = 18000f - 13000f * shadow;
                alpha[k] = (float) Math.exp(-2.0 * Math.PI * cutoff / sr);

                delay[k] = Math.round(MAX_ITD * (e == 0 ? (1f - sin) : (1f + sin)) * 0.5f * sr);
                if (delay[k] < 0) delay[k] = 0;
                if (delay[k] >= RING - 2 * offB - 8) delay[k] = RING - 2 * offB - 9;

                reflA[k] = delay[k] + offA;
                reflB[k] = delay[k] + offB;
            }
        }

        float rg1 = room * REFL_GAIN_1;
        float rg2 = room * REFL_GAIN_2;
        float[][] rings = ring;
        int w = write;

        for (int f = 0; f < frames; f++) {
            float left = in[f * 2] * (1f / 32768f);
            float right = in[f * 2 + 1] * (1f / 32768f);

            rings[0][w] = left;
            rings[1][w] = left;
            rings[2][w] = right;
            rings[3][w] = right;

            float outL = 0f;
            float outR = 0f;
            for (int k = 0; k < 4; k++) {
                float[] r = rings[k];
                float x = r[(w - delay[k] + RING * 2) % RING];
                float y = alpha[k] * lp[k] + (1f - alpha[k]) * x;
                lp[k] = y;
                float refl = rg1 * r[(w - reflA[k] + RING * 2) % RING]
                        + rg2 * r[(w - reflB[k] + RING * 2) % RING];
                float v = (y + refl) * gain[k];
                if ((k & 1) == 0) outL += v;
                else outR += v;
            }

            w++;
            if (w >= RING) w = 0;

            out[f * 2] = clip(outL);
            out[f * 2 + 1] = clip(outR);
        }
        write = w;
    }

    private static short clip(float v) {
        int s = (int) (v * 32767f);
        if (s > 32767) s = 32767;
        if (s < -32768) s = -32768;
        return (short) s;
    }
}
