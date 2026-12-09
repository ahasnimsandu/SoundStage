package com.soundstage.app;

/**
 * Damped harmonic spring, integrated with fixed sub-steps so a dropped frame
 * never changes how the motion feels.
 *
 * <p>Unlike {@code 1 - exp(-k*dt)} smoothing, a spring carries velocity, so a
 * value that is pushed hard arrives with a little weight and settles with a
 * small overshoot instead of decelerating into place like a grimace. That is
 * the single biggest difference between "animated" and "feels alive".
 *
 * <p>{@code omega} is the undamped angular frequency in rad/s (higher is
 * snappier); {@code zeta} is the damping ratio (1.0 = no overshoot, 0.7 =
 * one soft overshoot, 0.4 = springy and tactile).
 */
final class Spring {

    /** Largest integration step; keeps stiff springs stable at low frame rates. */
    private static final float H_MAX = 0.004f;
    private static final int STEPS_MAX = 32;

    float pos;
    float vel;
    float target;

    private final float omega;
    private final float zeta;

    Spring(float omega, float zeta) {
        this.omega = omega;
        this.zeta = zeta;
    }

    void snap(float value) {
        pos = value;
        vel = 0f;
        target = value;
    }

    /** Kick the spring, in units per second. */
    void impulse(float v) {
        vel += v;
    }

    void step(float dt) {
        if (dt <= 0f) return;

        int steps = (int) Math.ceil(dt / H_MAX);
        if (steps < 1) steps = 1;
        if (steps > STEPS_MAX) steps = STEPS_MAX;
        float h = dt / steps;

        float k = omega * omega;
        float c = 2f * zeta * omega;

        for (int i = 0; i < steps; i++) {
            float a = -k * (pos - target) - c * vel;
            vel += a * h;
            pos += vel * h;
        }
    }

    /** True while the spring is still visibly moving. */
    boolean isMoving(float epsilon) {
        return Math.abs(vel) > epsilon || Math.abs(target - pos) > epsilon;
    }
}
